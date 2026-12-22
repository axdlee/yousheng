package com.yousheng.live.engine.ai

import com.yousheng.live.core.data.MaterialRepository
import com.yousheng.live.core.data.db.YouShengDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.GenerationJob
import com.yousheng.live.core.model.GenerationMode
import com.yousheng.live.core.model.GenerationRequest
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.ProductionStatus
import com.yousheng.live.core.model.ReviewStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * 内容导演（F-13）：把「焕新 / 换主题 / 库存补货 / 手动创作」统一成一条生成作业流水线，
 * 记录到 generation_jobs，并把产物入库（默认 UNREVIEWED，自动审核开关打开时直接 APPROVED）。
 *
 * 状态推进：PENDING → GENERATING → REVIEWING → TEXT_READY（→ 服务合成后 AUDIO_READY）；失败 FAILED，取消 CANCELLED。
 * 作业互斥：同一时刻只允许一个生成作业，避免并发打满 LLM 配额与 CPU。
 */
class ContentDirector(
    private val db: YouShengDatabase,
    private val repo: MaterialRepository,
    private val generator: ContentGenerator,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val jobs get() = db.generationJobDao()

    /** 人设 = 主播档案（主题/背景/特长/语气/观众/禁忌）+ 知识库里已确认的 persona 条目 */
    /** 栏目规则里除篇幅 / 语气 / 禁止项之外的提示，并成一条「栏目规则」事实进提示词。 */
    private fun ruleLine(rule: com.yousheng.live.core.model.Category?): String? {
        rule ?: return null
        val parts = listOf("语速" to rule.pace, "音色" to rule.voiceHint, "音乐" to rule.musicHint, "原创比例" to rule.originalRatio, "事实规则" to rule.factRule, "示例" to rule.example)
            .filter { it.second.isNotBlank() }.map { it.first + "：" + it.second }
        return if (parts.isEmpty()) null else "栏目规则（用户定义）：" + parts.joinToString("；")
    }

    private fun personaWithProfile(knowledgePersona: List<String>): String =

        (listOf(com.yousheng.live.core.model.BroadcasterProfileRuntime.current.personaBlock()) + knowledgePersona).filter { it.isNotBlank() }.joinToString("\n")
    private val mutex = Mutex()
    private val cancelled = HashSet<String>()

    /** 最近作业（含进行中），供 UI 显示「正在准备新内容…」与取消按钮。 */
    fun recentJobs(limit: Int = 20): Flow<List<GenerationJob>> = jobs.recent(limit)

    /** 清掉已结束的生成记录（进行中的不动），返回条数；创作室「清除已结束」 */
    suspend fun clearFinishedJobs(): Int = jobs.deleteFinished()
    /** 作业总数：创作室「生成任务」分页用（已加载数 < 总数 才显示「加载更多」）。 */
    fun jobCount(): Flow<Int> = jobs.observeCount()
    suspend fun hasActive(): Boolean = jobs.active().isNotEmpty()
    suspend fun findJob(id: String): GenerationJob? = jobs.byId(id)
    suspend fun lastJob(): GenerationJob? = jobs.recent(1).first().firstOrNull()

    fun cancel(jobId: String) { cancelled += jobId }

    /** 通知栏「全部取消」：作业表里所有「生成中」标成已取消，并让正在跑的循环在下一条之前停下 */
    suspend fun cancelAllActive(reason: String = "已取消") = withContext(Dispatchers.IO) {
        val now = clock()
        jobs.active().forEach { cancelled += it.id; jobs.updateStatus(it.id, ProductionStatus.CANCELLED, now, reason) }
    }

    /** 应用启动时调用：上个进程留下的「进行中」作业已不可能完成，标成失败（可重试），避免列表里堆满僵尸「生成中」。 */
    suspend fun failStaleJobs() = withContext(Dispatchers.IO) {
        val now = clock()
        jobs.active().forEach { jobs.updateStatus(it.id, ProductionStatus.FAILED, now, "应用重启，作业中断（可点重试）") }
    }

    data class Outcome(val job: GenerationJob, val items: List<Material>, val rejected: List<Pair<String, String>>)

    /**
     * 发起一次生成。[count] 上限 10；[existing] 传入用于去重的已有素材（默认全库在用素材）。
     * 失败不抛：作业记 FAILED，返回 Result.failure。
     */
    suspend fun refresh(
        mode: GenerationMode,
        categoryId: String?,
        theme: String? = null,
        goal: String? = null,
        count: Int = 3,
        sessionId: String? = null,
        config: LlmConfig,
        style: String? = null,
        autoReview: Boolean = true,
        extraRequest: GenerationRequest.() -> GenerationRequest = { this },
    ): Result<Outcome> = mutex.withLock {
        val id = UUID.randomUUID().toString()
        val now = clock()
        val job = GenerationJob(
            id = id, at = now, updatedAt = now, mode = mode, categoryId = categoryId ?: "", theme = theme ?: "", goal = goal ?: "",
            requestedCount = count, gotCount = 0, status = ProductionStatus.PENDING, message = "", materialIds = "", sessionId = sessionId ?: "",
        )
        cancelled -= id
        jobs.upsert(job)
        try {
            jobs.updateStatus(id, ProductionStatus.GENERATING, clock(), "")
            val cats = repo.categories()
            // 重试旧任务时记录的栏目可能已被删除：产物归「未分类」，不写进不存在的栏目（第十轮审计）
            val cat = (categoryId ?: cats.firstOrNull()?.id ?: "thoughts").let { c -> if (cats.any { it.id == c }) c else com.yousheng.live.core.data.UNCATEGORIZED_ID }
            // 栏目规则（PRD「每个分类可定义」）：用户填了的项覆盖引擎默认，没填的沿用
            val rule = cats.firstOrNull { it.id == cat }
            val live = repo.allLive()
            val sameCat = live.filter { it.categoryId == cat }
            // 主播工作室：只有「已确认」的知识条目进提示词（事实/FAQ 引用、persona 定口吻、forbidden 作禁题）
            val confirmed = db.knowledgeDao().confirmed()
            val base = GenerationRequest(
                categoryId = cat, duoHost = com.yousheng.live.core.data.AppGraph.settings.settings.first().duoVoiceId.isNotBlank(), theme = theme ?: "", goal = goal?.takeIf { it.isNotBlank() } ?: rule?.purpose.orEmpty(), count = if (cat in ContentSpec.interpretive) count.coerceIn(1, 4) else count.coerceIn(1, 10), style = style ?: "",
                sourceRefs = emptyList(),
                referenceExamples = sameCat.filter { it.origin.name == "CURATED" }.shuffled().take(3).map { it.title },
                excludeFingerprints = live.sortedByDescending { it.createdAt }.take(60).map { it.normalizedHash },
                voiceHints = emptyList(),
                knowledgeFacts = confirmed.filter { it.category != "persona" && it.category != "forbidden" && it.category != "style" }.map { it.title + "：" + it.content } + listOfNotNull(ruleLine(rule)),
                persona = personaWithProfile(confirmed.filter { it.category == "persona" }.map { it.content }),
                topics = com.yousheng.live.core.model.BroadcasterProfileRuntime.current.topics,
                forbiddenTopics = confirmed.filter { it.category == "forbidden" }.map { it.title } + rule?.forbidden.orEmpty().split('、', '，', ',', '；', ';').map { it.trim() }.filter { it.isNotEmpty() },
                styles = confirmed.filter { it.category == "style" }.map { it.title + "：" + it.content } + listOfNotNull(rule?.tone?.takeIf { it.isNotBlank() }?.let { "栏目语气：" + it }),
                interpret = cat in interpretiveCategories,
                // 篇幅：栏目规则填了就用规则的，否则交给 ContentSpec 按栏目定（讲解类 500–1200 字）
                lengthRange = rule?.defaultLength.orEmpty(),
                timeOfDay = timeOfDay(),
            ).let(extraRequest)
            val logs = ArrayList<AiCallLog>()
            val result = generator.generate(base, config, live, recentTitles = live.sortedByDescending { it.createdAt }.take(30).map { it.title }) { logs += it }
            logs.forEach { db.aiCallLogDao().insert(it) }
            if (cancelled.contains(id)) {
                jobs.updateStatus(id, ProductionStatus.CANCELLED, clock(), "已取消")
                return Result.failure(LlmException("已取消", null, false))
            }
            jobs.updateStatus(id, ProductionStatus.REVIEWING, clock(), "")
            val saved = result.items.map { m ->
                val status = if (autoReview) ReviewStatus.APPROVED else ReviewStatus.UNREVIEWED
                repo.save(m.copy(reviewStatus = status))
            }
            val text = buildString {
                append("生成 ").append(saved.size).append(" 条")
                if (result.rejected.isNotEmpty()) append("，拒绝 ").append(result.rejected.size).append(" 条：").append(result.rejected.joinToString("；") { it.first + "（" + it.second + "）" })
            }
            jobs.updateStatus(id, ProductionStatus.TEXT_READY, clock(), text)
            val done = job.copy(
                updatedAt = clock(), gotCount = saved.size, status = ProductionStatus.TEXT_READY, message = text,
                materialIds = saved.joinToString(",") { it.id },
            )
            jobs.upsert(done)
            Result.success(Outcome(done, saved, result.rejected))
        } catch (e: CancellationException) {
            // 协程被取消（AiJobRunner 同 tag 重提 / 全部取消）：只标自己这条，再把异常抛回去让作业层收尾，别吞成 FAILED
            jobs.updateStatus(id, ProductionStatus.CANCELLED, clock(), "已取消")
            throw e
        } catch (e: Exception) {
            val msg = LlmClient.friendly(e)
            // 被取消时 HTTP 请求返回后才抛 CancellationException，不能让协程异常文案盖掉「已取消」
            if (cancelled.contains(id)) jobs.updateStatus(id, ProductionStatus.CANCELLED, clock(), "已取消")
            else jobs.updateStatus(id, ProductionStatus.FAILED, clock(), msg)
            Result.failure(e)
        }
    }

    /** 解读式改写：把栏目里还没解读过的原创/导入素材，逐条交给模型写成解读式播讲稿（新素材，tag「解读」），一个作业汇总。 */
    suspend fun rewrite(
        categoryId: String,
        limit: Int = 5,
        config: LlmConfig,
        autoReview: Boolean = true,
        styleName: String? = null,
        onlyIds: List<String> = emptyList(),
        onlySketches: Boolean = false,
    ): Result<Outcome> = mutex.withLock {
        val id = UUID.randomUUID().toString()
        val now = clock()
        val job = GenerationJob(
            id = id, at = now, updatedAt = now, mode = GenerationMode.REWRITE, categoryId = categoryId, theme = styleName ?: "", goal = "解读式改写",
            requestedCount = limit, gotCount = 0, status = ProductionStatus.PENDING, message = "", materialIds = "", sessionId = "",
        )
        cancelled -= id
        jobs.upsert(job)
        try {
            jobs.updateStatus(id, ProductionStatus.GENERATING, clock(), "")
            val live = repo.allLive()
            // 简注（只有原文/一句话，撑不起讲解）最优先写成节目；已讲解过的源不再重复改写
            val sources = live.filter { it.categoryId == categoryId && it.origin != com.yousheng.live.core.model.MaterialOrigin.AI && "解读" !in it.tagList && "已讲解" !in it.tagList }
                .filter { onlyIds.isNotEmpty() || !onlySketches || ContentSpec.isSketch(it) }
                .filter { onlyIds.isEmpty() || it.id in onlyIds }
                .sortedWith(compareBy<Material> { if (ContentSpec.isSketch(it)) 0 else 1 }.thenBy { it.lastPlayedAt ?: 0L }.thenBy { it.createdAt })
                .take(limit.coerceIn(1, 10))
            if (sources.isEmpty()) {
                jobs.updateStatus(id, ProductionStatus.FAILED, clock(), "这个栏目没有需要讲解的素材（AI 产物、已标「解读」或「已讲解」的不再改写）")
                return@withLock Result.failure(LlmException("没有需要讲解的素材", null, false))
            }
            val confirmed = db.knowledgeDao().confirmed()
            val styles = confirmed.filter { it.category == "style" && (styleName == null || it.title == styleName) }.map { it.title + "：" + it.content }
            val facts = confirmed.filter { it.category != "persona" && it.category != "forbidden" && it.category != "style" }.map { it.title + "：" + it.content }
            val persona = personaWithProfile(confirmed.filter { it.category == "persona" }.map { it.content })
            val forbidden = confirmed.filter { it.category == "forbidden" }.map { it.title }
            val savedAll = ArrayList<Material>()
            val rejectedAll = ArrayList<Pair<String, String>>()
            val logs = ArrayList<AiCallLog>()
            val recentTitles = live.sortedByDescending { it.createdAt }.take(30).map { it.title }
            val explained = HashSet<String>()
            for (src in sources) {
                if (cancelled.contains(id)) break
                val base = GenerationRequest(
                    categoryId = categoryId, duoHost = com.yousheng.live.core.data.AppGraph.settings.settings.first().duoVoiceId.isNotBlank(), goal = if (ContentSpec.isSketch(src)) "讲解式播讲" else "解读式改写", count = 1, style = styleName ?: "", lengthRange = "",
                    excludeFingerprints = live.sortedByDescending { it.createdAt }.take(60).map { it.normalizedHash },
                    knowledgeFacts = facts, persona = persona, topics = com.yousheng.live.core.model.BroadcasterProfileRuntime.current.topics, forbiddenTopics = forbidden, styles = styles,
                    interpret = true, sourceTitle = src.title, sourceText = src.speechText, timeOfDay = timeOfDay(),
                )
                // runCatching 连 CancellationException 一起吞：作业被取消时必须原样抛出，否则会把「取消」记成「失败」
                val result = try { Result.success(generator.generate(base, config, live + savedAll, recentTitles = recentTitles) { logs += it }) } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (t: Throwable) { Result.failure(t) }
                result.getOrNull()?.let { r ->
                    if (r.items.isNotEmpty()) explained += src.id
                    r.items.forEach { m -> savedAll += m.copy(tags = (m.tags.split(',').filter { it.isNotBlank() } + "解读").distinct().joinToString(","), author = src.author?.takeIf { it.isNotBlank() && it != "AI" } ?: "AI", factRefs = listOfNotNull("解读自：" + src.title, m.factRefs).joinToString("；")) }
                    rejectedAll += r.rejected.map { it.first + "（改写自 " + src.title + "）" to it.second }
                }
            }
            logs.forEach { db.aiCallLogDao().insert(it) }
            if (cancelled.contains(id)) {
                jobs.updateStatus(id, ProductionStatus.CANCELLED, clock(), "已取消")
                return@withLock Result.failure(LlmException("已取消", null, false))
            }
            jobs.updateStatus(id, ProductionStatus.REVIEWING, clock(), "")
            val status = if (autoReview) ReviewStatus.APPROVED else ReviewStatus.UNREVIEWED
            val saved = savedAll.map { repo.save(it.copy(reviewStatus = status)) }
            // 源素材标「已讲解」：简注仍不直接播，但素材库与后续改写都知道它已有节目稿
            if (explained.isNotEmpty()) repo.setTags(explained.toList(), add = listOf("已讲解"), remove = emptyList())
            val text = buildString {
                append("解读式改写 ").append(saved.size).append(" 条（源 ").append(sources.size).append(" 条）")
                if (rejectedAll.isNotEmpty()) append("，拒绝 ").append(rejectedAll.size).append(" 条：").append(rejectedAll.joinToString("；") { it.first + "（" + it.second + "）" })
            }
            jobs.updateStatus(id, ProductionStatus.TEXT_READY, clock(), text)
            val done = job.copy(updatedAt = clock(), gotCount = saved.size, status = ProductionStatus.TEXT_READY, message = text, materialIds = saved.joinToString(",") { it.id })
            jobs.upsert(done)
            Result.success(Outcome(done, saved, rejectedAll))
        } catch (e: CancellationException) {
            // 协程被取消（AiJobRunner 同 tag 重提 / 全部取消）：只标自己这条，再把异常抛回去让作业层收尾，别吞成 FAILED
            jobs.updateStatus(id, ProductionStatus.CANCELLED, clock(), "已取消")
            throw e
        } catch (e: Exception) {
            val msg = LlmClient.friendly(e)
            // 被取消时 HTTP 请求返回后才抛 CancellationException，不能让协程异常文案盖掉「已取消」
            if (cancelled.contains(id)) jobs.updateStatus(id, ProductionStatus.CANCELLED, clock(), "已取消")
            else jobs.updateStatus(id, ProductionStatus.FAILED, clock(), msg)
            Result.failure(e)
        }
    }

    /**
     * 编辑器里的「AI 写成节目稿」：只以这一条为底稿起草，不建作业、不入库；
     * 保留源素材的 id/来源/审核状态，原文进 displayText，节目稿进 speechText，保存与否由用户在编辑器里决定。
     */
    suspend fun draftFrom(src: Material, config: LlmConfig, styleName: String? = null): Material = withContext(Dispatchers.IO) {
        val confirmed = db.knowledgeDao().confirmed()
        val styles = confirmed.filter { it.category == "style" && (styleName == null || it.title == styleName) }.map { it.title + "：" + it.content }
        val facts = confirmed.filter { it.category != "persona" && it.category != "forbidden" && it.category != "style" }.map { it.title + "：" + it.content }
        val persona = personaWithProfile(confirmed.filter { it.category == "persona" }.map { it.content })
        val forbidden = confirmed.filter { it.category == "forbidden" }.map { it.title }
        val live = repo.allLive()
        val base = GenerationRequest(
            categoryId = src.categoryId, duoHost = com.yousheng.live.core.data.AppGraph.settings.settings.first().duoVoiceId.isNotBlank(), goal = if (ContentSpec.isSketch(src)) "讲解式播讲" else "解读式改写", count = 1, style = styleName ?: "", lengthRange = "",
            excludeFingerprints = live.sortedByDescending { it.createdAt }.take(60).map { it.normalizedHash },
            knowledgeFacts = facts, persona = persona, topics = com.yousheng.live.core.model.BroadcasterProfileRuntime.current.topics, forbiddenTopics = forbidden, styles = styles,
            interpret = true, sourceTitle = src.title, sourceText = src.speechText, timeOfDay = timeOfDay(),
        )
        val r = generator.generate(base, config, live)
        val m = r.items.firstOrNull() ?: throw LlmException(r.rejected.joinToString("；") { it.first + "（" + it.second + "）" }.ifBlank { "AI 没有给出可用内容" }, null, false)
        m.copy(
            id = src.id, categoryId = src.categoryId, origin = src.origin, reviewStatus = src.reviewStatus, createdAt = src.createdAt,
            tags = (src.tagList + m.tagList + "解读").distinct().joinToString(","),
            author = src.author?.takeIf { it.isNotBlank() && it != "AI" } ?: m.author, sourceUrl = src.sourceUrl,
            factRefs = listOfNotNull(src.factRefs?.takeIf { it.isNotBlank() }, "解读自：" + src.title).joinToString("；"),
        )
    }

    companion object {
        /** 内容型栏目默认走解读式；笑话/谜语/对话保持原本的节奏型策略 */
        val interpretiveCategories: Set<String> = ContentSpec.interpretive
        fun timeOfDay(hour: Int = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)): String = when (hour) {
            in 5..10 -> "早上"; in 11..13 -> "中午"; in 14..17 -> "下午"; in 18..22 -> "晚上"; else -> "深夜"
        }
    }

    /** 服务合成完成后回写：首批可播音频就绪即视为作业 AUDIO_READY。 */
    suspend fun markAudioReady(jobId: String) {
        val j = jobs.byId(jobId) ?: return
        if (j.status == ProductionStatus.TEXT_READY) jobs.updateStatus(jobId, ProductionStatus.AUDIO_READY, clock(), j.message)
    }
}