package com.yousheng.live.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.PlanCodec
import com.yousheng.live.core.data.SettingsRepository
import com.yousheng.live.core.data.db.AiCallLogDao
import com.yousheng.live.core.data.db.KnowledgeDao
import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.core.model.Category
import com.yousheng.live.core.model.KnowledgeItem
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.engine.ai.AiMissingPrompt
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.PlanGenerator
import com.yousheng.live.engine.ai.ProfileAssistant
import java.util.UUID
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 主播设定：使用者一句话说清「我是谁、播什么」，云端 AI 帮忙填档案、知识库初稿、解读风格与节目方案；
 * 全部结果先进草稿区，使用者确认后才入库，不编造事实（缺的信息以「待补充」占位）。
 */
class ProfileViewModel(
    private val settings: SettingsRepository,
    private val knowledge: KnowledgeDao,
    private val calls: AiCallLogDao,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {
    private val assistant = ProfileAssistant(AppGraph.llmClient)
    private val planGen = PlanGenerator(AppGraph.llmClient)

    val profile = settings.settings.map { it.profile }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BroadcasterProfile.DEFAULT)
    val configured = settings.llm.map { it.isConfigured }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val categories = AppGraph.db.categoryDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val busy = MutableStateFlow(false)
    val message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val draft = MutableStateFlow<ProfileAssistant.Draft?>(null)
    val knowledgeDraft = MutableStateFlow<List<ProfileAssistant.KnowledgeDraft>>(emptyList())
    val styleDraft = MutableStateFlow<List<ProfileAssistant.StyleDraft>>(emptyList())
    val planDraft = MutableStateFlow<PlanGenerator.Draft?>(null)

    private suspend fun ready(): Boolean {
        if (busy.value) { message.emit("正在处理上一项，稍等"); return false }
        if (!configured.value) { AiMissingPrompt.show(); return false }
        return true
    }

    /** 一句话 → 档案草稿（不直接保存） */
    fun aiFill(sentence: String) = viewModelScope.launch {
        val s = sentence.trim()
        if (s.isEmpty()) { message.emit("先用一两句话介绍你自己和直播内容"); return@launch }
        if (!ready()) return@launch
        busy.value = true
        val logs = ArrayList<AiCallLog>()
        // categories 是 WhileSubscribed 的 StateFlow，页面未订阅时为空列表，AI 调用必须直接读库
        val cats = AppGraph.db.categoryDao().all()
        val r = assistant.draftFromSentence(settings.llmConfig(), s, profile.value, cats.map { it.name }) { logs += it }
        logs.forEach { calls.insert(it) }
        r.onSuccess { draft.value = it; message.emit("已按你的描述填好草稿，确认后点「保存档案」") }
            .onFailure { message.emit("AI 填写失败：" + LlmClient.redact(it.message)) }
        busy.value = false
    }

    fun discardDraft() { draft.value = null }

    fun save(p: BroadcasterProfile) = viewModelScope.launch {
        settings.setProfile(p)
        message.emit("主播设定已保存，之后生成内容都会按它来")
    }

    fun resetToDefault() = viewModelScope.launch {
        settings.setProfile(BroadcasterProfile.DEFAULT)
        message.emit("已恢复默认（" + BroadcasterProfile.DEFAULT.topicLine() + "）")
    }

    fun applyKnowledge(items: List<ProfileAssistant.KnowledgeDraft>) = viewModelScope.launch {
        val now = clock()
        items.forEach { knowledge.upsert(KnowledgeItem(id = "kn-" + UUID.randomUUID().toString().take(8), title = it.title, content = it.content, category = it.category, confirmed = false, createdAt = now, updatedAt = now)) }
        knowledgeDraft.value = emptyList()
        message.emit("已加入知识库 " + items.size + " 条（待确认），到「主播知识库」核对")
    }

    fun applyStyles(styles: List<ProfileAssistant.StyleDraft>) = viewModelScope.launch {
        val now = clock()
        styles.forEach { knowledge.upsert(KnowledgeItem(id = "kn-" + UUID.randomUUID().toString().take(8), title = it.title, content = it.prompt, category = "style", confirmed = false, createdAt = now, updatedAt = now)) }
        styleDraft.value = emptyList()
        message.emit("已加入解读风格 " + styles.size + " 条（待确认）")
    }

    fun addCategories(list: List<ProfileAssistant.CategoryDraft>) = viewModelScope.launch {
        AppGraph.db.categoryDao().insertAll(list.map { Category(id = "cat-" + UUID.randomUUID().toString().take(8), name = it.name, description = it.description, sortOrder = 90, builtin = false) })
        message.emit("已新增栏目 " + list.size + " 个")
    }

    fun aiStyles() = viewModelScope.launch {
        if (!ready()) return@launch
        busy.value = true
        val logs = ArrayList<AiCallLog>()
        val r = assistant.draftStyles(settings.llmConfig(), profile.value) { logs += it }
        logs.forEach { calls.insert(it) }
        r.onSuccess { styleDraft.value = it; message.emit("生成了 " + it.size + " 个风格，确认后加入知识库") }
            .onFailure { message.emit("风格生成失败：" + LlmClient.redact(it.message)) }
        busy.value = false
    }

    fun aiKnowledge() = viewModelScope.launch {
        if (!ready()) return@launch
        busy.value = true
        val logs = ArrayList<AiCallLog>()
        val r = assistant.draftKnowledge(settings.llmConfig(), profile.value) { logs += it }
        logs.forEach { calls.insert(it) }
        r.onSuccess { knowledgeDraft.value = it; message.emit("生成了 " + it.size + " 条知识库初稿，核对后入库") }
            .onFailure { message.emit("知识库生成失败：" + LlmClient.redact(it.message)) }
        busy.value = false
    }

    fun aiPlan() = viewModelScope.launch {
        if (!ready()) return@launch
        busy.value = true
        val logs = ArrayList<AiCallLog>()
        val theme = assistant.planThemeOf(profile.value)
        val names = AppGraph.db.planDao().all().map { it.name }
        val r = planGen.generate(settings.llmConfig(), theme, "贴合主播档案与观众", AppGraph.db.categoryDao().all(), names) { logs += it }
        logs.forEach { calls.insert(it) }
        r.onSuccess { planDraft.value = it; message.emit("方案草案「" + it.name + "」共 " + it.segments.size + " 段，确认后保存") }
            .onFailure { message.emit("方案生成失败：" + LlmClient.redact(it.message)) }
        busy.value = false
    }

    fun discardPlan() { planDraft.value = null }

    fun applyPlan() = viewModelScope.launch {
        val d = planDraft.value ?: return@launch
        val now = clock()
        AppGraph.db.planDao().upsert(ProgramPlan(id = "plan-" + UUID.randomUUID().toString().take(6), name = d.name, description = d.description, builtin = false, segmentsJson = PlanCodec.encodeSegments(d.segments), createdAt = now, updatedAt = now))
        planDraft.value = null
        message.emit("方案「" + d.name + "」已保存，到「方案」页可用")
    }

    companion object {
        fun factory(): ViewModelProvider.Factory = viewModelFactory { initializer { ProfileViewModel(AppGraph.settings, AppGraph.db.knowledgeDao(), AppGraph.db.aiCallLogDao()) } }
    }
}