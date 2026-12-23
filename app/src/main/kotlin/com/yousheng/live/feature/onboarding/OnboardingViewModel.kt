package com.yousheng.live.feature.onboarding

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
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
    val configured: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank() && apiKey.isNotBlank()
    val canQuery: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank()
    fun toConfig(savedKey: String) = LlmConfig(
        baseUrl = baseUrl.trim(), path = path.trim().ifBlank { protocol.defaultPath }, model = model.trim(), apiKey = apiKey.trim().ifBlank { savedKey },
        protocol = protocol, providerId = LlmProviders.match(protocol, baseUrl, path)?.id ?: LlmProviders.CUSTOM,
    )
}

data class ProfileForm(val name: String = "", val topics: String = "", val background: String = "", val tone: String = "", val audience: String = "") {
    val filled: Boolean get() = name.isNotBlank() && topics.isNotBlank()
}

enum class ItemStatus { WAITING, RUNNING, DONE, FAILED, SKIPPED }

data class InitItem(val title: String, val detail: String = "", val status: ItemStatus = ItemStatus.WAITING, val note: String = "")

/** 库里已有内容的概况：重看引导进入 INIT 步时只展示、不自动重跑（闭环审计 A3） */
data class InitExisting(val materials: Int, val plans: Int)

/** 进入「一键初始化」步时是否直接开跑：首页「AI 一键建节目」明确要求建；否则只有空库才自动跑，库里已有内容先问一句 */
internal fun autoRunInit(force: Boolean, materials: Int, plans: Int): Boolean = force || (materials <= 0 && plans <= 0)

/** 首次引导：欢迎 → 云端 AI → 主播档案 → 一键初始化 → 声音说明；「先逛逛」同样标记已完成。
 *  从「更多 · 使用引导」重看时，库里已有内容就不自动重跑初始化，只在第 4 步给概况 + 「重新初始化」确认（闭环审计 A3）。 */
class OnboardingViewModel(private val startStep: String? = null, private val saved: SavedStateHandle? = null) : ViewModel() {
    private val settings = AppGraph.settings
    init {
        // 首页「AI 一键建节目」直接进第 4 步：用已有档案一键初始化，不用从头走引导
        startStep?.let { s -> OnboardStep.entries.firstOrNull { it.name == s }?.let { jumpTo(it) } }
    }

    /** 跳到某一步；跳到「一键初始化」时用当前已保存的档案进入（空库直接跑，库里已有内容先停下等确认） */
    fun jumpTo(step: OnboardStep) = viewModelScope.launch {
        if (step == OnboardStep.INIT) enterInit(force = startStep == OnboardStep.INIT.name)
        else setStep(step)
    }

    /** 进入「一键初始化」步。force = 首页「AI 一键建节目」明确要求建；否则库里已有内容就只给概况，等用户点「重新初始化」 */
    private suspend fun enterInit(force: Boolean) {
        profile = settings.settings.first().profile
        setStep(OnboardStep.INIT)
        if (initRunning.value) return
        val existing = withContext(Dispatchers.IO) { InitExisting(AppGraph.db.materialDao().count(), AppGraph.db.planDao().count()) }
        if (!autoRunInit(force, existing.materials, existing.plans)) {
            // 重看引导不该静默再建一个方案、再写一批素材（闭环审计 A3）
            initExisting.value = existing
        } else {
            initExisting.value = null
            startInit()
        }
    }

    /** 用户在确认对话框里点了「重新初始化」 */
    fun confirmInit() = viewModelScope.launch {
        initExisting.value = null
        if (!initRunning.value) startInit()
    }
    private val assistant = ProfileAssistant(AppGraph.llmClient)
    private val planGen = PlanGenerator(AppGraph.llmClient)
    private var profile = BroadcasterProfile.DEFAULT
    private var specialties: List<String> = emptyList()
    private var avoid: List<String> = emptyList()

    private fun initialStep(): OnboardStep = saved?.get<String>("ob_step")?.let { n -> OnboardStep.entries.firstOrNull { it.name == n } } ?: OnboardStep.WELCOME
    val step = MutableStateFlow(initialStep())
    val savedAiReady = MutableStateFlow(false)
    private fun setStep(s: OnboardStep) {
        message.value = null
        saved?.set("ob_step", s.name)
        step.value = s
    }
    fun goTo(s: OnboardStep) = setStep(s)
    /** 顶栏返回与系统返回统一走上一步；首屏交回默认返回。 */
    fun goPrev() {
        when (step.value) {
            OnboardStep.WELCOME -> Unit
            OnboardStep.AI -> setStep(OnboardStep.WELCOME)
            OnboardStep.PROFILE -> setStep(OnboardStep.AI)
            OnboardStep.INIT -> setStep(OnboardStep.PROFILE)
            OnboardStep.DONE -> {
                setStep(OnboardStep.INIT)
                if (items.value.isEmpty()) enterInitSafe()
            }
        }
    }
    private fun enterInitSafe() { viewModelScope.launch { enterInit(force = false) } }
    val ai = MutableStateFlow(AiForm())
    val aiTesting = MutableStateFlow(false)
    /** (成功?, 文案) */
    val aiTest = MutableStateFlow<Pair<Boolean, String>?>(null)
    val sentence = MutableStateFlow(saved?.get<String>("ob_sentence") ?: "")
    val drafting = MutableStateFlow(false)
    val draft = MutableStateFlow<ProfileAssistant.Draft?>(null)
    val profileForm = MutableStateFlow(saved?.get<String>("pf_name")?.let { ProfileForm(it, saved.get<String>("pf_topics") ?: "", saved.get<String>("pf_bg") ?: "", saved.get<String>("pf_tone") ?: "", saved.get<String>("pf_aud") ?: "") } ?: ProfileForm())
    // 初始化跑在应用级后台作业里，进度放在类级别：中途离开引导页再回来，看到的还是同一份进度
    val items = initItemsState
    val initRunning = initRunningState
    val initExisting = MutableStateFlow<InitExisting?>(null)
    val message = MutableStateFlow<String?>(null)

    /** 错误/提示走全局单条 snackbar（固定在底部操作条上方弹出，绝不被长表单滚出屏幕、不跨步残留） */
    fun notify(msg: String) {
        message.value = msg
        viewModelScope.launch { com.yousheng.live.feature.playback.PlaybackLink.snackbar.showSnackbar(msg, duration = androidx.compose.material3.SnackbarDuration.Long) }
    }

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
            savedAiReady.value = c.isConfigured
            models.value = settings.llmModelCache.first()
            launch { sentence.collect { saved?.set("ob_sentence", it) } }
            launch { profileForm.collect { f -> saved?.set("pf_name", f.name); saved?.set("pf_topics", f.topics); saved?.set("pf_bg", f.background); saved?.set("pf_tone", f.tone); saved?.set("pf_aud", f.audience) } }
            val p = settings.settings.first().profile
            if (!p.isDefault && saved?.get<String>("pf_name") == null) {
                profileForm.value = ProfileForm(p.name, p.topics.joinToString("、"), p.background, p.tone, p.audience)
                // 重看引导时点「下一步」会重新保存档案：把已有的特长/禁忌带回来，别被空列表覆盖
                specialties = p.specialties
                avoid = p.avoid
            }
        }
    }

    fun restart() = setStep(OnboardStep.WELCOME)

    fun onBaseUrlChange(v: String) {
        val cur = ai.value
        val otherDefault = if (cur.protocol == LlmProtocol.OPENAI) LlmProtocol.ANTHROPIC.defaultPath else LlmProtocol.OPENAI.defaultPath
        val p = if (cur.path.isBlank() || cur.path == otherDefault) cur.protocol.defaultPath else cur.path
        ai.value = cur.copy(baseUrl = v, path = p, preset = "")
        aiTest.value = null
    }

    fun applyPreset(p: LlmPreset) {
        ai.value = ai.value.copy(preset = p.label, protocol = p.protocol, baseUrl = p.baseUrl, path = p.path, model = p.model)
        aiTest.value = null
        modelMsg.value = null
    }

    /** 用户 2026-12-20：能拉模型列表的服务商不让用户手填模型名 */
    fun fetchModels() = viewModelScope.launch {
        if (!ai.value.configured) { modelMsg.value = if (!ai.value.canQuery) "先填接口地址和模型再拉取" else "先填上 API Key 再拉模型列表"; return@launch }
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
        if (!ai.value.configured) { aiTest.value = false to (if (!ai.value.canQuery) "先填接口地址和模型" else "先填上 API Key 再测试连接"); return@launch }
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
        if (!ai.value.configured) {
            notify(if (!ai.value.canQuery) "请把接口地址、模型和 API Key 填完整，或点下方「先跳过」" else "还没填 API Key：填上 Key 就能测试和保存，或点下方「先跳过」")
            return@launch
        }
        settings.saveLlm(ai.value.toConfig(settings.llmConfig().apiKey))
        savedAiReady.value = true
        setStep(OnboardStep.PROFILE)
    }

    fun skipAi() = viewModelScope.launch {
        savedAiReady.value = settings.llmConfig().isConfigured
        setStep(OnboardStep.PROFILE)
    }

    /** 一句话 → 档案草案（含栏目/知识库/风格），失败时提示手动填写。 */
    fun draftProfile() = viewModelScope.launch {
        val s = sentence.value.trim()
        if (s.length < 6) { notify("再多说一句：做什么、给谁看、什么语气"); return@launch }
        if (drafting.value) return@launch   // 连点保护（第十六轮）
        val cfg = settings.llmConfig()
        if (!cfg.isConfigured) { notify("还没接云端 AI：点「上一步」填 Key 让 AI 整理，或直接填下面的主播名和主题后点底部「保存并下一步」"); return@launch }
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
            { e -> notify("整理失败：" + (e.message ?: e.javaClass.simpleName) + "，可先手动填写") },
        )
    }

    fun useProfileAndNext() = viewModelScope.launch {
        val f = profileForm.value
        if (!f.filled) { notify("至少填主播名和主题"); return@launch }
        val p = BroadcasterProfile(
            name = f.name.trim().take(12), topics = splitTopics(f.topics), background = f.background.trim(),
            specialties = specialties, tone = f.tone.trim(), audience = f.audience.trim(), avoid = avoid,
        )
        settings.setProfile(p)
        profile = p
        enterInit(force = false)
    }

    /** 一键初始化：栏目 / 知识库 / 风格 / 方案草案 / 第一批素材，逐项落库并显示状态；没配 AI 时各项标为跳过。 */
    private fun startInit() = AiJobRunner.submit("onboard-init", "首次初始化") {
        try { runInit() } finally { initRunning.value = false }
    }

    private var initCfg: LlmConfig? = null
    private var initAiOk = false
    private var initDraft: ProfileAssistant.Draft? = null
    private var initNewCats: List<Category> = emptyList()

    private suspend fun runInit() {
        initRunning.value = true
        initCfg = withContext(Dispatchers.IO) { settings.llmConfig() }
        initAiOk = initCfg?.isConfigured == true
        initDraft = draft.value
        initNewCats = emptyList()
        items.value = listOf(
            InitItem("建议栏目", "按档案补几个贴合你主题的栏目"),
            InitItem("知识库初稿", "进了「主播知识库」，直接生效"),
            InitItem("解读风格", "老朋友聊天 / 匠人视角 / 冷知识趣谈 …"),
            InitItem("节目方案草案", "按档案编排一张方案并设为当前"),
            InitItem("第一批素材", "每个新栏目 1 条，直接入库可播"),
        )
        for (i in 0..4) runInitItem(i)
    }

    /** 单项失败后的「重试」：只重跑这一项；重跑前重读一次 AI 配置（用户可能刚去配好） */
    fun retryItem(index: Int) = viewModelScope.launch {
        if (initRunning.value) return@launch
        initRunning.value = true
        try {
            initCfg = withContext(Dispatchers.IO) { settings.llmConfig() }
            initAiOk = initCfg?.isConfigured == true
            runInitItem(index)
        } finally { initRunning.value = false }
    }

    private suspend fun runInitItem(index: Int) {
        val list = items.value.toMutableList()
        if (index !in list.indices) return
        list[index] = list[index].copy(status = ItemStatus.RUNNING, note = ""); items.value = list.toList()
        // 没配云端 AI：整项标「跳过」而不是失败，引导才能走到下一步（之后在 AI 创作室 / 主播设定页补做）
        if (!initAiOk) {
            list[index] = list[index].copy(status = ItemStatus.SKIPPED, note = "")
            items.value = list.toList()
            return
        }
        val (ok, note) = try {
            withContext(Dispatchers.IO) { initStep(index) }
        } catch (e: Exception) { false to (e.message ?: e.javaClass.simpleName) }
        list[index] = list[index].copy(status = if (ok) ItemStatus.DONE else ItemStatus.FAILED, note = note); items.value = list.toList()
    }

    /** 初始化五项各自的动作（拆成独立函数，失败项才能单独重试） */
    private suspend fun initStep(i: Int): Pair<Boolean, String> {
        val db = AppGraph.db
        val cfg = initCfg ?: return false to "未配置云端 AI"
        val d = initDraft
        return when (i) {
            0 -> {
                if (initDraft == null) initDraft = assistant.draftFromSentence(cfg, sentence.value.ifBlank { profile.topicLine() + "，" + profile.background }, profile, db.categoryDao().all().map { it.name }).getOrNull()
                val drafts = initDraft?.categories.orEmpty().filter { c -> db.categoryDao().all().none { it.name == c.name } }
                var sort = (db.categoryDao().all().maxOfOrNull { it.sortOrder } ?: 0) + 10
                initNewCats = drafts.map { Category(id = "cat-" + UUID.randomUUID().toString().take(8), name = it.name, description = it.description, sortOrder = sort, builtin = false).also { sort += 10 } }
                if (initNewCats.isNotEmpty()) db.categoryDao().insertAll(initNewCats)
                val note = if (initNewCats.isNotEmpty()) initNewCats.joinToString("、") { it.name }
                    else if (db.categoryDao().all().isEmpty()) { db.categoryDao().insertAll(com.yousheng.live.core.data.SeedData.categories); "没有新栏目，先放入示例栏目（之后可在「栏目」里改）" }
                    else "没有新栏目，沿用已有栏目"
                true to note
            }
            1 -> {
                // 重跑引导时不重复加同名的知识条目
                val known = db.knowledgeDao().allTitles().toSet()
                val ks = d?.knowledge.orEmpty().filter { it.title !in known }
                val now = System.currentTimeMillis()
                ks.forEach { db.knowledgeDao().upsert(KnowledgeItem(id = "kn-" + UUID.randomUUID().toString().take(8), title = it.title, content = it.content, category = it.category, confirmed = true, createdAt = now, updatedAt = now)) }
                true to (when { d?.knowledge.orEmpty().isEmpty() -> "这次没有产出，可到知识库手动加"; ks.isEmpty() -> "已有的都在，没有重复加"; else -> ks.size.toString() + " 条" })
            }
            2 -> {
                val known = db.knowledgeDao().allTitles().toSet()
                val ss = d?.styles.orEmpty().filter { it.title !in known }
                val now = System.currentTimeMillis()
                ss.forEach { db.knowledgeDao().upsert(KnowledgeItem(id = "kn-" + UUID.randomUUID().toString().take(8), title = it.title, content = it.prompt, category = "style", confirmed = true, createdAt = now, updatedAt = now)) }
                true to (if (ss.isEmpty()) { if (d?.styles.orEmpty().isEmpty()) "用默认风格库" else "已有的都在，没有重复加" } else ss.joinToString("、") { it.title })
            }
            3 -> {
                val r = planGen.generate(cfg, assistant.planThemeOf(profile), "", db.categoryDao().all(), db.planDao().all().map { it.name })
                val pd = r.getOrThrow()
                val now = System.currentTimeMillis()
                // 已有同名方案就沿用（不覆盖用户改过的编排），不再建第二个（闭环审计 A3）
                val same = db.planDao().all().firstOrNull { it.name == pd.name }
                if (same != null) {
                    settings.setPlan(same.id)
                    true to "「" + same.name + "」已存在，沿用"
                } else {
                    val id = "plan-" + UUID.randomUUID().toString().take(6)
                    db.planDao().upsert(ProgramPlan(id = id, name = pd.name, description = pd.description, builtin = false, segmentsJson = PlanCodec.encodeSegments(pd.segments), createdAt = now, updatedAt = now))
                    settings.setPlan(id)
                    true to "「" + pd.name + "」，" + pd.segments.size + " 段"
                }
            }
            else -> {
                val cats = initNewCats.ifEmpty { db.categoryDao().all().take(3) }
                var okCount = 0
                for (c in cats) {
                    AppGraph.director.refresh(GenerationMode.MANUAL, c.id, assistant.planThemeOf(profile), null, 1, null, cfg, null, true).getOrNull()?.let { if (it.items.isNotEmpty()) okCount++ }
                }
                (okCount > 0) to (if (okCount == 0) "没生成出来，可到创作室重试" else okCount.toString() + " 条，可直接播")
            }
        }
    }

    fun toDone() = setStep(OnboardStep.DONE)

    fun requestReinit() {
        initExisting.value = null
        if (!initRunning.value) startInit()
    }

    /** 纯离线路径：一键放入示例内容，自动选默认方案与默认音色（远山），不依赖云端 AI */
    fun importSamplePack() = viewModelScope.launch {
        val added = withContext(Dispatchers.IO) {
            val n = com.yousheng.live.core.data.SeedData.importInto(AppGraph.db)
            if (settings.settings.first().lastPlanId.isBlank()) {
                val plans = AppGraph.db.planDao().all()
                val pick = plans.firstOrNull { it.id == "plan-calm" } ?: plans.firstOrNull()
                if (pick != null) settings.setPlan(pick.id)
            }
            AppGraph.ensureDefaultVoice()
            com.yousheng.live.engine.command.LocalCommandParser.loadLexicon(AppGraph.db)
            n
        }
        val ex = initExisting.value
        if (ex != null) {
            val (m, p) = withContext(Dispatchers.IO) { AppGraph.db.materialDao().count() to AppGraph.db.planDao().count() }
            initExisting.value = InitExisting(m, p)
        }
        notify("已放入示例内容" + (if (added > 0) "（新增 " + added + " 条）" else "") + "，可以点「下一步」选声音了")
    }

    // 完成引导不再自动放示例内容包（用户 12-20：应用不该内置偏向某类人的内容）；库里没内容时首页给「AI 一键建节目 / 放入示例内容」两条路
    fun finish() = viewModelScope.launch { com.yousheng.live.engine.command.LocalCommandParser.loadLexicon(AppGraph.db); settings.setOnboarded(true) }

    /** 「先逛逛」也算完成引导，避免每次启动都弹。 */
    fun browseFirst() = finish()

    companion object {
        private val initRunningState = MutableStateFlow(false)
        private val initItemsState = MutableStateFlow<List<InitItem>>(emptyList())
        fun factory(startStep: String? = null) = viewModelFactory { initializer { OnboardingViewModel(startStep, createSavedStateHandle()) } }

        /** 主题按顿号 / 逗号 / 分号 / 空白拆分。 */
        fun splitTopics(s: String): List<String> = s.split('、', '，', ',', '；', ';', '\n', ' ').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}