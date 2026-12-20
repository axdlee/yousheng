package com.yousheng.live.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.PlanCodec
import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.core.model.Category
import com.yousheng.live.core.model.GenerationMode
import com.yousheng.live.core.model.KnowledgeItem
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.engine.ai.AiJobRunner
import com.yousheng.live.engine.ai.LlmConfig
import com.yousheng.live.engine.ai.LlmPreset
import com.yousheng.live.engine.ai.LlmProtocol
import com.yousheng.live.engine.ai.LlmProviders
import com.yousheng.live.engine.ai.PlanGenerator
import com.yousheng.live.engine.ai.ProfileAssistant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class OnboardStep { WELCOME, AI, PROFILE, INIT, DONE }

/** 云端 AI 表单；apiKey 留空表示沿用已保存的 Key。 */
data class AiForm(
    val preset: String = "",
    val baseUrl: String = "",
    val path: String = "/v1/chat/completions",
    val model: String = "",
    val apiKey: String = "",
    val protocol: LlmProtocol = LlmProtocol.OPENAI,
) {
    val configured: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank()
    fun toConfig(savedKey: String) = LlmConfig(
        baseUrl = baseUrl.trim(), path = path.trim().ifBlank { protocol.defaultPath }, model = model.trim(), apiKey = apiKey.trim().ifBlank { savedKey },
        protocol = protocol, providerId = LlmProviders.match(protocol, baseUrl, path)?.id ?: LlmProviders.CUSTOM,
    )
}

data class ProfileForm(val name: String = "", val topics: String = "", val background: String = "", val tone: String = "", val audience: String = "") {
    val filled: Boolean get() = name.isNotBlank() && topics.isNotBlank()
}

enum class ItemStatus { WAITING, RUNNING, DONE, FAILED }

data class InitItem(val title: String, val detail: String = "", val status: ItemStatus = ItemStatus.WAITING, val note: String = "")

/** 首次引导：欢迎 → 云端 AI → 主播档案 → 一键初始化 → 声音说明；「先逛逛」同样标记已完成，可从「更多 · 使用引导」重看。 */
class OnboardingViewModel : ViewModel() {
    private val settings = AppGraph.settings
    private val assistant = ProfileAssistant(AppGraph.llmClient)
    private val planGen = PlanGenerator(AppGraph.llmClient)
    private var profile = BroadcasterProfile.DEFAULT
    private var specialties: List<String> = emptyList()
    private var avoid: List<String> = emptyList()

    val step = MutableStateFlow(OnboardStep.WELCOME)
    val ai = MutableStateFlow(AiForm())
    val aiTesting = MutableStateFlow(false)
    /** (成功?, 文案) */
    val aiTest = MutableStateFlow<Pair<Boolean, String>?>(null)
    val sentence = MutableStateFlow("")
    val drafting = MutableStateFlow(false)
    val draft = MutableStateFlow<ProfileAssistant.Draft?>(null)
    val profileForm = MutableStateFlow(ProfileForm())
    // 初始化跑在应用级后台作业里，进度放在类级别：中途离开引导页再回来，看到的还是同一份进度
    val items = initItemsState
    val initRunning = initRunningState
    val message = MutableStateFlow<String?>(null)

    /** 服务商预设（OpenAI / Anthropic 格式都支持，见 LlmProviders） */
    val presets = LlmProviders.all

    /** 拉取到的模型列表：进页面先回显上次缓存，点「拉取模型列表」刷新 */
    val models = MutableStateFlow<List<String>>(emptyList())
    val fetchingModels = MutableStateFlow(false)
    val modelMsg = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            val c = settings.llmConfig()
            ai.value = AiForm(baseUrl = c.baseUrl, path = c.path, model = c.model, apiKey = c.apiKey, protocol = c.protocol)
            models.value = settings.llmModelCache.first()
            val p = settings.settings.first().profile
            if (!p.isDefault) profileForm.value = ProfileForm(p.name, p.topics.joinToString("、"), p.background, p.tone, p.audience)
        }
    }

    fun restart() { step.value = OnboardStep.WELCOME }

    fun applyPreset(p: LlmPreset) {
        ai.value = ai.value.copy(preset = p.label, protocol = p.protocol, baseUrl = p.baseUrl, path = p.path, model = p.model)
        aiTest.value = null
        modelMsg.value = null
    }

    /** 用户 2026-12-20：能拉模型列表的服务商不让用户手填模型名 */
    fun fetchModels() = viewModelScope.launch {
        fetchingModels.value = true
        modelMsg.value = "拉取中…"
        val cfg = ai.value.toConfig(settings.llmConfig().apiKey).copy(timeoutSec = 20)
        val r = runCatching { AppGraph.llmClient.listModels(cfg) }
        fetchingModels.value = false
        r.fold(
            { list -> settings.saveLlmModelCache(list); models.value = list; modelMsg.value = "已拉取 " + list.size + " 个模型，点「选」挑一个" },
            { modelMsg.value = "拉取失败：" + (it.message ?: it.javaClass.simpleName) },
        )
    }

    fun testConnection() = viewModelScope.launch {
        aiTesting.value = true
        aiTest.value = null
        val saved = settings.llmConfig().apiKey
        val cfg = ai.value.toConfig(saved).copy(timeoutSec = 20, dailyTokenLimit = Long.MAX_VALUE)
        val r = runCatching { AppGraph.llmClient.chat(cfg, listOf("user" to "只回复两个字：收到"), purpose = "connection_test") }
        aiTesting.value = false
        aiTest.value = r.fold(
            { true to "成功：" + it.content.take(40) + "（" + it.latencyMs + " ms，模型 " + it.model + "）" },
            { false to "失败：" + (it.message ?: it.javaClass.simpleName) },
        )
    }

    fun saveAiAndNext() = viewModelScope.launch {
        if (ai.value.configured) settings.saveLlm(ai.value.toConfig(settings.llmConfig().apiKey))
        step.value = OnboardStep.PROFILE
    }

    fun skipAi() { step.value = OnboardStep.PROFILE }

    /** 一句话 → 档案草案（含栏目/知识库/风格），失败时提示手动填写。 */
    fun draftProfile() = viewModelScope.launch {
        val s = sentence.value.trim()
        if (s.length < 6) { message.value = "再多说一句：做什么、给谁看、什么语气"; return@launch }
        val cfg = settings.llmConfig()
        if (!cfg.isConfigured) { message.value = "还没配置云端 AI：先手动填写，或回上一步配置"; return@launch }
        drafting.value = true
        val existing = AppGraph.db.categoryDao().all().map { it.name }
        val r = assistant.draftFromSentence(cfg, s, BroadcasterProfile.DEFAULT, existing)
        drafting.value = false
        r.fold(
            { d ->
                draft.value = d
                specialties = d.profile.specialties
                avoid = d.profile.avoid
                profileForm.value = ProfileForm(d.profile.name, d.profile.topics.joinToString("、"), d.profile.background, d.profile.tone, d.profile.audience)
            },
            { e -> message.value = "整理失败：" + (e.message ?: e.javaClass.simpleName) + "，可先手动填写" },
        )
    }

    fun useProfileAndNext() = viewModelScope.launch {
        val f = profileForm.value
        if (!f.filled) { message.value = "至少填主播名和主题"; return@launch }
        val p = BroadcasterProfile(
            name = f.name.trim().take(12), topics = splitTopics(f.topics), background = f.background.trim(),
            specialties = specialties, tone = f.tone.trim(), audience = f.audience.trim(), avoid = avoid,
        )
        settings.setProfile(p)
        profile = p
        step.value = OnboardStep.INIT
        startInit()
    }

    /** 一键初始化：栏目 / 知识库 / 风格 / 方案草案 / 第一批素材，逐项落库并显示状态；没配 AI 时各项标为跳过。 */
    private fun startInit() = AiJobRunner.submit("onboard-init", "首次初始化") {
        try { runInit() } finally { initRunning.value = false }
    }

    private suspend fun runInit() {
        initRunning.value = true
        val cfg = withContext(Dispatchers.IO) { settings.llmConfig() }
        val aiOk = cfg.isConfigured
        val skip = "未配置云端 AI，稍后在「AI 创作室」补做"
        val list = mutableListOf(
            InitItem("建议栏目", "按档案补几个贴合你主题的栏目"),
            InitItem("知识库初稿", "进了「主播知识库」，直接生效"),
            InitItem("解读风格", "老朋友聊天 / 匠人视角 / 冷知识趣谈 …"),
            InitItem("节目方案草案", "按档案编排一张方案并设为当前"),
            InitItem("第一批素材", "每个新栏目 1 条，直接入库可播"),
        )
        items.value = list.toList()
        suspend fun run(i: Int, block: suspend () -> Pair<Boolean, String>) {
            list[i] = list[i].copy(status = ItemStatus.RUNNING); items.value = list.toList()
            val (ok, note) = try {
                if (!aiOk) false to skip else withContext(Dispatchers.IO) { block() }
            } catch (e: Exception) { false to (e.message ?: e.javaClass.simpleName) }
            list[i] = list[i].copy(status = if (ok) ItemStatus.DONE else ItemStatus.FAILED, note = note); items.value = list.toList()
        }
        val db = AppGraph.db
        var d = draft.value
        var newCats: List<Category> = emptyList()
        run(0) {
            if (d == null) d = assistant.draftFromSentence(cfg, sentence.value.ifBlank { profile.topicLine() + "，" + profile.background }, profile, db.categoryDao().all().map { it.name }).getOrNull()
            val drafts = d?.categories.orEmpty().filter { c -> db.categoryDao().all().none { it.name == c.name } }
            var sort = (db.categoryDao().all().maxOfOrNull { it.sortOrder } ?: 0) + 10
            newCats = drafts.map { Category(id = "cat-" + UUID.randomUUID().toString().take(8), name = it.name, description = it.description, sortOrder = sort, builtin = false).also { sort += 10 } }
            if (newCats.isNotEmpty()) db.categoryDao().insertAll(newCats)
            true to (if (newCats.isEmpty()) "内置栏目够用，没有新增" else newCats.joinToString("、") { it.name })
        }
        run(1) {
            // 重跑引导时不重复加同名的知识条目
            val known = db.knowledgeDao().allTitles().toSet()
            val ks = d?.knowledge.orEmpty().filter { it.title !in known }
            val now = System.currentTimeMillis()
            ks.forEach { db.knowledgeDao().upsert(KnowledgeItem(id = "kn-" + UUID.randomUUID().toString().take(8), title = it.title, content = it.content, category = it.category, confirmed = true, createdAt = now, updatedAt = now)) }
            true to (when { d?.knowledge.orEmpty().isEmpty() -> "这次没有产出，可到知识库手动加"; ks.isEmpty() -> "已有的都在，没有重复加"; else -> ks.size.toString() + " 条" })
        }
        run(2) {
            val known = db.knowledgeDao().allTitles().toSet()
            val ss = d?.styles.orEmpty().filter { it.title !in known }
            val now = System.currentTimeMillis()
            ss.forEach { db.knowledgeDao().upsert(KnowledgeItem(id = "kn-" + UUID.randomUUID().toString().take(8), title = it.title, content = it.prompt, category = "style", confirmed = true, createdAt = now, updatedAt = now)) }
            true to (if (ss.isEmpty()) { if (d?.styles.orEmpty().isEmpty()) "用默认风格库" else "已有的都在，没有重复加" } else ss.joinToString("、") { it.title })
        }
        run(3) {
            val r = planGen.generate(cfg, assistant.planThemeOf(profile), "", db.categoryDao().all(), db.planDao().all().map { it.name })
            val pd = r.getOrThrow()
            val now = System.currentTimeMillis()
            val id = "plan-" + UUID.randomUUID().toString().take(6)
            db.planDao().upsert(ProgramPlan(id = id, name = pd.name, description = pd.description, builtin = false, segmentsJson = PlanCodec.encodeSegments(pd.segments), createdAt = now, updatedAt = now))
            settings.setPlan(id)
            true to "「" + pd.name + "」，" + pd.segments.size + " 段"
        }
        run(4) {
            val cats = newCats.ifEmpty { db.categoryDao().all().filter { it.builtin }.take(3) }
            var okCount = 0
            for (c in cats) {
                AppGraph.director.refresh(GenerationMode.MANUAL, c.id, assistant.planThemeOf(profile), null, 1, null, cfg, null, true).getOrNull()?.let { if (it.items.isNotEmpty()) okCount++ }
            }
            (okCount > 0) to (if (okCount == 0) "没生成出来，可到创作室重试" else okCount.toString() + " 条，可直接播")
        }
    }

    fun toDone() { step.value = OnboardStep.DONE }

    fun finish() = viewModelScope.launch { settings.setOnboarded(true) }

    /** 「先逛逛」也算完成引导，避免每次启动都弹。 */
    fun browseFirst() = viewModelScope.launch { settings.setOnboarded(true) }

    companion object {
        private val initRunningState = MutableStateFlow(false)
        private val initItemsState = MutableStateFlow<List<InitItem>>(emptyList())
        fun factory() = viewModelFactory { initializer { OnboardingViewModel() } }

        /** 主题按顿号 / 逗号 / 分号 / 空白拆分。 */
        fun splitTopics(s: String): List<String> = s.split('、', '，', ',', '；', ';', '\n', ' ').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}
