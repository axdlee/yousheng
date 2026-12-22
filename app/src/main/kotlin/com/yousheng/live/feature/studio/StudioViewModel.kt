package com.yousheng.live.feature.studio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.engine.ai.AiMissingPrompt
import com.yousheng.live.core.data.LimitPager
import com.yousheng.live.core.data.MaterialRepository
import com.yousheng.live.core.data.SettingsRepository
import com.yousheng.live.core.data.db.AiCallLogDao
import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.GenerationJob
import com.yousheng.live.core.model.GenerationMode
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.engine.ai.ContentDirector
import com.yousheng.live.engine.ai.CreativeAssistant
import com.yousheng.live.engine.ai.AiJobRunner
import com.yousheng.live.engine.ai.LlmClient
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** AI 创作室：手动生成 / 批量生成、作业列表与取消、未审核产物的审核入库、今日 token 用量。 */
class StudioViewModel(
    private val director: ContentDirector,
    private val materials: MaterialRepository,
    private val settings: SettingsRepository,
    private val calls: AiCallLogDao,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    /** 记录型长列表分页（每页 30 条）：点「加载更多」把 LIMIT 调大一页重新查 */
    private val jobPager = LimitPager(30)
    private val callPager = LimitPager(30)
    val jobs = jobPager.flow { director.recentJobs(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val jobTotal = director.jobCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val unreviewed = materials.observeUnreviewed().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val categories = materials.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val configured = settings.llm.map { it.isConfigured }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val autoReview = settings.aiSettings.map { it.autoReview }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    val callLog = callPager.flow { calls.recent(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val callTotal = calls.observeCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun loadMoreJobs() = jobPager.more()
    fun loadMoreCalls() = callPager.more()

    /** 当天零点每次重算：此前是构造时算死的 val，页面停过午夜「今日已用」不归零（第六轮审计） */
    private fun dayStart(): Long = clock().let { now -> java.util.Calendar.getInstance().apply { timeInMillis = now; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis }
    /** 今日已用 token：按 ai_call_log 全天精确求和（原先只统计最近 30 条调用记录，调用多了会少算）。 */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val todayTokens = com.yousheng.live.core.data.dayStartFlow(clock).flatMapLatest { calls.observeTokensSince(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val message = _message
    private val _busy = MutableStateFlow(false)
    /** 页面内短操作（方案草案 / 建议栏目等）或应用级后台作业（写节目稿 / 改写）任一在进行即为忙；后台作业由 AiJobRunner 承载，退出页面也继续 */
    val busy = combine(_busy, AiJobRunner.tasks) { b, t -> b || t.isNotEmpty() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    data class Form(
        val mode: GenerationMode = GenerationMode.MANUAL,
        val categoryId: String = "",
        val theme: String = "",
        val goal: String = "",
        val count: Int = 3,
        val style: String = "",
    )

    /** 生成走应用级后台作业：退出创作室、切后台都不中断，通知栏有进度与「全部取消」 */
    fun generate(form: Form) = AiJobRunner.submit("studio-generate", "写节目稿") {
        val cfg = settings.llmConfig()
        val review = settings.aiSettings.first().autoReview
        val r = try { director.refresh(
            form.mode, form.categoryId.ifBlank { null }, form.theme.ifBlank { null }, form.goal.ifBlank { null },
            form.count, sessionId = null, config = cfg, style = form.style.ifBlank { null }, autoReview = review,
        ) } catch (e: CancellationException) { _message.tryEmit("已取消"); throw e }
        // 被取消不是失败：文案只说「已取消」
        _message.emit(r.fold({ it.job.message ?: "已完成" }, { if (it.message == "已取消") "已取消" else "生成失败：" + LlmClient.friendly(it) }))
    }

    fun setAutoReview(on: Boolean) = viewModelScope.launch { settings.setAutoReview(on) }

    // —— 阶段 05：作品故事 / 取名 ——
    private val assistant = CreativeAssistant(AppGraph.llmClient)
    val workStory = MutableStateFlow<CreativeAssistant.WorkStory?>(null)

    // —— 今日主题（PRD 特色功能）：按日期 / 档案 / 最近讲过的内容定选题，再用「换个主题」模式生成 ——
    val todayTheme = MutableStateFlow<CreativeAssistant.TodayTheme?>(null)
    private fun lineFor(now: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
        val season = when (cal.get(java.util.Calendar.MONTH) + 1) { 12, 1, 2 -> "冬"; 3, 4, 5 -> "春"; 6, 7, 8 -> "夏"; else -> "秋" }
        return java.text.SimpleDateFormat("M月d日 EEEE", java.util.Locale.CHINA).format(java.util.Date(cal.timeInMillis)) + "，" + season + "季"
    }
    /** 日期行随零点刷新（此前是构造期算死的 val，页面停过午夜日期不变） */
    val todayLine: kotlinx.coroutines.flow.StateFlow<String> = com.yousheng.live.core.data.dayStartFlow(clock).map { lineFor(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), lineFor(clock()))

    fun proposeTodayTheme() = viewModelScope.launch {
        if (_busy.value) return@launch   // 连点保护（第十六轮）
        if (!configured.value) { AiMissingPrompt.show(); return@launch }
        _busy.value = true
        val logs = ArrayList<AiCallLog>()
        val recent = withContext(Dispatchers.IO) { materials.allLive().sortedByDescending { it.createdAt }.take(30).map { it.title } }
        assistant.todayTheme(settings.llmConfig(), todayLine.value, recent) { logs += it }
            .onSuccess { todayTheme.value = it }
            .onFailure { _message.emit("今日主题失败：" + LlmClient.redact(it.message)) }
        logs.forEach { calls.insert(it) }
        _busy.value = false
    }

    fun discardTodayTheme() { todayTheme.value = null }

    fun generateWorkStory(features: String) = viewModelScope.launch {
        if (_busy.value) return@launch   // 连点保护（第十六轮）
        if (!configured.value) { AiMissingPrompt.show(); return@launch }
        if (features.isBlank()) { _message.emit("先写一两句作品特点"); return@launch }
        _busy.value = true
        val logs = ArrayList<AiCallLog>()
        assistant.workStory(settings.llmConfig(), features) { logs += it }
            .onSuccess { workStory.value = it; _message.emit("已生成 " + it.names.size + " 个候选名与作品故事") }
            .onFailure { _message.emit("作品故事失败：" + LlmClient.redact(it.message)) }
        logs.forEach { calls.insert(it) }
        _busy.value = false
    }

    /** 保存为「作品故事」栏目的 AI 素材，需审核后才进素材池。 */
    fun saveWorkStory(name: String) = viewModelScope.launch {
        val w = workStory.value ?: return@launch
        materials.save(materials.draft(title = name.ifBlank { w.names.firstOrNull()?.name ?: "作品故事" }, displayText = w.story, categoryId = "work-story", tags = listOf("作品故事", "AI"), origin = MaterialOrigin.AI, tone = "温暖"))
        workStory.value = null
        _message.emit("已保存为作品故事素材，审核通过后进入素材池")
    }

    fun clearFinishedJobs() = viewModelScope.launch {
        val n = director.clearFinishedJobs()
        _message.emit(if (n == 0) "没有已结束的记录" else "已清除 $n 条已结束的生成记录")
    }

    /** 重试按原作业类型走：改写作业重试仍是改写（此前一律走 refresh，重试一次就变成一批原创，源素材还挂在「待讲解」） */
    fun retry(jobId: String) = viewModelScope.launch {
        val j = director.findJob(jobId) ?: return@launch
        if (j.mode != GenerationMode.REWRITE) { generate(Form(j.mode, j.categoryId, j.theme, j.goal, j.requestedCount)); return@launch }
        AiJobRunner.submit("studio-rewrite", "改写讲解稿") {
            val cfg = settings.llmConfig()
            val review = settings.aiSettings.first().autoReview
            val r = director.rewrite(j.categoryId, j.requestedCount, cfg, review, styleName = j.theme.ifBlank { null })
            _message.emit(r.fold({ "改写完成：" + (it.job.message ?: "已完成") }, { if (it.message == "已取消") "已取消" else "改写失败：" + LlmClient.friendly(it) }))
        }
    }

    fun cancel(jobId: String) = director.cancel(jobId)

    fun approve(ids: List<String>) = viewModelScope.launch {
        materials.setReview(ids, ReviewStatus.APPROVED)
        _message.emit("已入库 " + ids.size + " 条（下次装池时进入素材池）")
    }

    fun reject(ids: List<String>) = viewModelScope.launch {
        materials.setReview(ids, ReviewStatus.REJECTED)
        _message.emit("已拒绝 " + ids.size + " 条")
    }

    fun play(mat: Material) {
        // 试听：复用探针之外的正式播放链路——插播到当前会话（没有会话时提示）
        viewModelScope.launch {
            val r = com.yousheng.live.feature.playback.PlaybackLink.send(AppGraph.appCtx,
                com.yousheng.live.engine.command.Command(
                    action = com.yousheng.live.core.model.CommandAction.INSERT_SEGMENT, source = com.yousheng.live.core.model.CommandSource.UI,
                    args = mapOf("materialId" to mat.id, "when" to "now"),
                ),
            )
            _message.emit(r.message)
        }
    }

    companion object {
        fun factory(): ViewModelProvider.Factory = viewModelFactory {
            initializer { StudioViewModel(AppGraph.director, AppGraph.materials, AppGraph.settings, AppGraph.db.aiCallLogDao()) }
        }
    }
}