package com.yousheng.live.feature.studio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.MaterialRepository
import com.yousheng.live.core.data.SettingsRepository
import com.yousheng.live.core.data.db.AiCallLogDao
import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.Category
import com.yousheng.live.core.model.GenerationJob
import com.yousheng.live.core.model.GenerationMode
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.engine.ai.ContentDirector
import com.yousheng.live.engine.ai.CreativeAssistant
import com.yousheng.live.engine.ai.AiJobRunner
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.PlanGenerator
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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

    val jobs = director.recentJobs(30).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val unreviewed = materials.observeUnreviewed().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val categories = materials.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val configured = settings.llm.map { it.isConfigured }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val autoReview = settings.aiSettings.map { it.autoReview }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val callLog = calls.recent(30).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val dayStart = clock().let { now -> java.util.Calendar.getInstance().apply { timeInMillis = now; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis }
    /** 今日已用 token（调用记录只保留 30 条，够看趋势；精确值以 tokensSince 为准）。 */
    val todayTokens = callLog.map { list -> list.filter { it.at >= dayStart }.sumOf { it.promptTokens + it.completionTokens } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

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
        val r = director.refresh(
            form.mode, form.categoryId.ifBlank { null }, form.theme.ifBlank { null }, form.goal.ifBlank { null },
            form.count, sessionId = null, config = cfg, style = form.style.ifBlank { null }, autoReview = review,
        )
        _message.emit(r.fold({ it.job.message ?: "已完成" }, { "生成失败：" + LlmClient.redact(it.message) }))
    }

    fun setAutoReview(on: Boolean) = viewModelScope.launch { settings.setAutoReview(on) }

    /** 已确认的解读风格（知识库 style），供改写时指定 */
    val styles = AppGraph.db.knowledgeDao().observeAll().map { list -> list.filter { it.confirmed && it.category == "style" }.map { it.title } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 解读式改写：把某栏目还没解读过的素材逐条写成解读式播讲稿（每条一次 LLM 调用，默认 5 条） */
    fun rewrite(categoryId: String, count: Int, styleName: String?) = viewModelScope.launch {
        if (categoryId.isBlank()) { _message.emit("请先选择栏目"); return@launch }
        if (!configured.value) { _message.emit("尚未配置 AI 服务，请先到 AI 设置填写"); return@launch }
        AiJobRunner.submit("studio-rewrite", "改写讲解稿") {
            val r = director.rewrite(categoryId, count.coerceIn(1, 10), settings.llmConfig(), settings.aiSettings.first().autoReview, styleName?.takeIf { it.isNotBlank() })
            _message.emit(r.fold({ it.job.message ?: "已完成" }, { "改写失败：" + LlmClient.redact(it.message) }))
        }
    }


    // —— F-11 AI 生成方案：草案先预览，确认后保存到方案库（builtin=false） ——
    private val planGen = PlanGenerator(AppGraph.llmClient)
    val planDraft = MutableStateFlow<PlanGenerator.Draft?>(null)
    private val planNames = AppGraph.db.planDao().observeAll().map { list -> list.map { it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun generatePlan(theme: String, goal: String) = viewModelScope.launch {
        if (!configured.value) { _message.emit("尚未配置 AI 服务，请先到 AI 设置填写"); return@launch }
        _busy.value = true
        val logs = ArrayList<AiCallLog>()
        val r = planGen.generate(settings.llmConfig(), theme, goal, categories.value, planNames.value) { logs += it }
        logs.forEach { calls.insert(it) }
        r.onSuccess { planDraft.value = it; _message.emit("方案草案「" + it.name + "」已生成，共 " + it.segments.size + " 段") }
            .onFailure { _message.emit("方案生成失败：" + LlmClient.redact(it.message)) }
        _busy.value = false
    }

    fun discardPlan() { planDraft.value = null }

    // —— 阶段 05：风格扩展（AI 建议新栏目）与作品故事 / 取名 ——
    private val assistant = CreativeAssistant(AppGraph.llmClient)
    val categoryDrafts = MutableStateFlow<List<CreativeAssistant.CategoryDraft>>(emptyList())
    val workStory = MutableStateFlow<CreativeAssistant.WorkStory?>(null)

    // —— 今日主题（PRD 特色功能）：按日期 / 档案 / 最近讲过的内容定选题，再用「换个主题」模式生成 ——
    val todayTheme = MutableStateFlow<CreativeAssistant.TodayTheme?>(null)
    val todayLine: String = run {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = clock() }
        val season = when (cal.get(java.util.Calendar.MONTH) + 1) { 12, 1, 2 -> "冬"; 3, 4, 5 -> "春"; 6, 7, 8 -> "夏"; else -> "秋" }
        java.text.SimpleDateFormat("M月d日 EEEE", java.util.Locale.CHINA).format(java.util.Date(cal.timeInMillis)) + "，" + season + "季"
    }

    fun proposeTodayTheme() = viewModelScope.launch {
        if (!configured.value) { _message.emit("尚未配置 AI 服务，请先到 AI 设置填写"); return@launch }
        _busy.value = true
        val logs = ArrayList<AiCallLog>()
        val recent = withContext(Dispatchers.IO) { materials.allLive().sortedByDescending { it.createdAt }.take(30).map { it.title } }
        assistant.todayTheme(settings.llmConfig(), todayLine, recent) { logs += it }
            .onSuccess { todayTheme.value = it }
            .onFailure { _message.emit("今日主题失败：" + LlmClient.redact(it.message)) }
        logs.forEach { calls.insert(it) }
        _busy.value = false
    }

    fun discardTodayTheme() { todayTheme.value = null }

    fun suggestCategories(theme: String) = viewModelScope.launch {
        if (!configured.value) { _message.emit("尚未配置 AI 服务，请先到 AI 设置填写"); return@launch }
        _busy.value = true
        val logs = ArrayList<AiCallLog>()
        val existing = categories.value.map { it.name }
        assistant.suggestCategories(settings.llmConfig(), existing, theme) { logs += it }
            .onSuccess { categoryDrafts.value = it; _message.emit(if (it.isEmpty()) "模型没有给出可用的新栏目" else "建议了 " + it.size + " 个新栏目，确认后加入") }
            .onFailure { _message.emit("建议栏目失败：" + LlmClient.redact(it.message)) }
        logs.forEach { calls.insert(it) }
        _busy.value = false
    }

    /** 主播确认后加入栏目库：builtin=false，排序靠后；加入后不会自动生成素材。 */
    fun addCategory(d: CreativeAssistant.CategoryDraft) = viewModelScope.launch {
        AppGraph.db.categoryDao().insertAll(listOf(Category(id = "cat-" + java.util.UUID.randomUUID().toString().take(8), name = d.name, description = d.description, sortOrder = 90, builtin = false, purpose = d.purpose, tone = d.tone, example = d.example, musicHint = d.music)))
        categoryDrafts.value = categoryDrafts.value - d
        _message.emit("已加入栏目「" + d.name + "」，可在编排里使用；素材需先生成")
    }

    fun generateWorkStory(features: String) = viewModelScope.launch {
        if (!configured.value) { _message.emit("尚未配置 AI 服务，请先到 AI 设置填写"); return@launch }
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

    fun savePlan() = viewModelScope.launch {
        val d = planDraft.value ?: return@launch
        AppGraph.plans.create(d.name, d.description, d.segments)
        planDraft.value = null
        _message.emit("已保存到方案库「" + d.name + "」，可在首页选择后开始")
    }

    fun retry(jobId: String) = viewModelScope.launch {
        director.findJob(jobId)?.let { j -> generate(Form(j.mode, j.categoryId, j.theme, j.goal, j.requestedCount)) }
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