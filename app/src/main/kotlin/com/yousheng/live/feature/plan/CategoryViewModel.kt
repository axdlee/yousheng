package com.yousheng.live.feature.plan

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import com.yousheng.live.core.data.EditorDraft
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.Category
import com.yousheng.live.engine.ai.CreativeAssistant
import com.yousheng.live.engine.ai.AiJobRunner
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.AiMissingPrompt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 栏目管理（PRD「用户可自定义栏目」+「每个分类可定义…」）：列表 / 编辑 / AI 补全规则。 */
/** 编辑页草稿（第二十轮）：13 个输入框 + 是否内置，按 Form 的字段顺序存 */
@kotlinx.serialization.Serializable
internal data class FormDraft(val id: String?, val fields: List<String>, val builtin: Boolean) {
    fun form(): CategoryViewModel.Form {
        val f = fields + List((13 - fields.size).coerceAtLeast(0)) { "" }
        return CategoryViewModel.Form(id, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11], f[12], builtin)
    }

    companion object {
        fun of(id: String?, f: CategoryViewModel.Form) = FormDraft(
            id, listOf(f.name, f.description, f.cooldownDays, f.purpose, f.defaultLength, f.tone, f.pace, f.voiceHint, f.musicHint, f.originalRatio, f.factRule, f.forbidden, f.example), f.builtin,
        )
    }
}

class CategoryViewModel(private val savedState: SavedStateHandle? = null) : ViewModel() {

    private val dao = AppGraph.db.categoryDao()
    val categories: StateFlow<List<Category>> = dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val aiConfigured = MutableStateFlow(false)
    val busy = MutableStateFlow(false)
    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val message: SharedFlow<String> = _message
    /** 每个栏目下未删除的素材数（列表行展示） */
    val counts: StateFlow<Map<String, Int>> = AppGraph.materials.observeAll().map { list -> list.filter { it.deletedAt == null }.groupingBy { it.categoryId }.eachCount() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    /** 已确认的解读风格（知识库 style），供「AI 写稿」指定 */
    val styles: StateFlow<List<String>> = AppGraph.db.knowledgeDao().observeAll().map { list -> list.filter { it.confirmed && it.category == "style" }.map { it.title } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val autoReview: StateFlow<Boolean> = AppGraph.settings.settings.map { it.aiAutoReview }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    /** 每个栏目可播素材 id（与 byCategory 同口径）与已有语音的素材 id：「合成语音」对话框据此算「只补缺的 / 全部重新合成」 */
    val playableIdsByCategory: StateFlow<Map<String, List<String>>> = AppGraph.db.materialDao().observeAll().map { l -> l.groupBy { it.categoryId }.mapValues { e -> e.value.map { it.id } } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    val audioIds: StateFlow<Set<String>> = AppGraph.db.audioCacheDao().observeMaterialIds().map { it.toSet() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** 给这个栏目直接写 count 条新内容（按栏目规则 + 主播档案）；应用级后台作业，退出页面也继续 */
    fun aiWrite(c: Category, count: Int, styleName: String?) = viewModelScope.launch {
        val cfg = AppGraph.settings.llmConfig()
        if (!cfg.isConfigured) { AiMissingPrompt.show(); return@launch }
        AiJobRunner.submit("category-write", "写「" + c.name + "」节目稿") {
            val review = AppGraph.settings.settings.first().aiAutoReview
            val r = AppGraph.director.refresh(com.yousheng.live.core.model.GenerationMode.MANUAL, c.id, null, null, count, sessionId = null, config = cfg, style = styleName, autoReview = review)
            _message.emit(r.fold({ it.job.message ?: "已完成" }, { "生成失败：" + LlmClient.friendly(it) }))
        }
    }

    data class Form(
        val id: String?, val name: String, val description: String, val cooldownDays: String,
        val purpose: String, val defaultLength: String, val tone: String, val pace: String, val voiceHint: String,
        val musicHint: String, val originalRatio: String, val factRule: String, val forbidden: String, val example: String,
        val builtin: Boolean,
    )

    init {
        viewModelScope.launch { aiConfigured.value = AppGraph.settings.llmConfig().isConfigured }
    }

    /** 编辑页的表单缓存：旋转/重建页面时从 VM 取回，13 个字段不丢（第六轮审计） */
    private var formCache: Pair<String?, Form>? = null
    fun cachedForm(id: String?): Form? = formCache?.takeIf { it.first == id }?.second
        ?: EditorDraft.decode<FormDraft>(savedState?.get<String>(EditorDraft.KEY))?.takeIf { it.id == id }?.form()
    fun rememberForm(id: String?, f: Form) { formCache = id to f; savedState?.set(EditorDraft.KEY, EditorDraft.encode(FormDraft.of(id, f))) }
    /** 打开时从库里读到的那份：页面用它判断「有没有改过」，旋转后仍以它为准 */
    private var initialCache: Pair<String?, Form>? = null
    fun initialForm(id: String?): Form? = initialCache?.takeIf { it.first == id }?.second

    suspend fun load(id: String?): Form {
        // 库里那一份总是要读：页面靠 initialForm 判断「改没改过」，进程重建后命中草稿时也不能漏（第二十轮审查）
        val db = id?.let { dao.byId(it) }?.let { c ->
            Form(c.id, c.name, c.description, c.cooldownDays.toString(), c.purpose, c.defaultLength, c.tone, c.pace, c.voiceHint, c.musicHint, c.originalRatio, c.factRule, c.forbidden, c.example, c.builtin)
        }
        if (db != null) initialCache = id to db
        cachedForm(id)?.let { return it }
        val c = db ?: Form(id, "", "", "7", "", "", "", "", "", "", "", "", "", "", false)
        rememberForm(id, c)
        if (db == null) initialCache = id to c
        return c
    }

    /** 返回 true 表示哪些字段已有值（编辑页用「AI 补全规则」时只填空着的） */
    fun save(form: Form, onDone: () -> Unit) = viewModelScope.launch {
        val name = form.name.trim()
        if (name.isEmpty()) { _message.emit("栏目名不能为空"); return@launch }
        val cooldown = form.cooldownDays.trim().toIntOrNull()?.coerceIn(1, 365) ?: 7
        val id = form.id ?: "cat-" + java.util.UUID.randomUUID().toString().take(8)
        val order = if (form.id == null) ((dao.all().maxOfOrNull { it.sortOrder } ?: 0) + 10) else (dao.byId(id)?.sortOrder ?: 90)
        dao.upsert(
            Category(
                id = id, name = name, description = form.description.trim(), sortOrder = order, builtin = form.builtin, cooldownDays = cooldown,
                purpose = form.purpose.trim(), defaultLength = form.defaultLength.trim(), tone = form.tone.trim(), pace = form.pace.trim(),
                voiceHint = form.voiceHint.trim(), musicHint = form.musicHint.trim(), originalRatio = form.originalRatio.trim(),
                factRule = form.factRule.trim(), forbidden = form.forbidden.trim(), example = form.example.trim(),
            )
        )
        _message.emit("已保存栏目「" + name + "」")
        com.yousheng.live.engine.command.LocalCommandParser.loadLexicon(AppGraph.db)
        savedState?.remove<String>(EditorDraft.KEY)
        onDone()
    }

    /** 空库起步：放入示例栏目（示例内容包不随包自动种入，ADR 0019） */
    fun importSample() = viewModelScope.launch {
        com.yousheng.live.core.data.SeedData.importInto(AppGraph.db)
        com.yousheng.live.engine.command.LocalCommandParser.loadLexicon(AppGraph.db)
        _message.emit("已放入示例栏目（含示例方案与素材），随时可删")
    }

    /** 一句话提示（Snackbar） */
    fun hint(text: String) { _message.tryEmit(text) }

    /** 预合成：把这个栏目下可播的素材逐条合成进缓存（素材多时一次最多 60 条），播到时不用等；force=true 先删旧缓存重新合成 */
    /** 点播这个栏目：从可播素材里随机抽几条立即播（没开播先开场） */
    fun play(c: Category, n: Int = 3) = viewModelScope.launch {
        val ids = playableIdsByCategory.value[c.id].orEmpty().shuffled().take(n)
        if (ids.isEmpty()) { _message.emit("「" + c.name + "」还没有可播的素材"); return@launch }
        com.yousheng.live.feature.playback.PlaybackLink.send(
            AppGraph.appCtx,
            com.yousheng.live.engine.command.Command(com.yousheng.live.core.model.CommandAction.PLAY_MATERIALS, com.yousheng.live.core.model.CommandSource.UI, com.yousheng.live.core.model.ApplyMode.NOW, mapOf("ids" to ids.joinToString(","))),
        )
    }

    fun preSynth(c: Category, force: Boolean = false) = viewModelScope.launch {
        val ids = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppGraph.db.materialDao().byCategory(c.id).map { it.id } }
        if (ids.isEmpty()) { _message.emit("「" + c.name + "」还没有可播的素材：先让 AI 写几条或导入"); return@launch }
        com.yousheng.live.feature.playback.PlaybackLink.send(
            AppGraph.appCtx,
            com.yousheng.live.engine.command.Command(com.yousheng.live.core.model.CommandAction.PRE_SYNTH, com.yousheng.live.core.model.CommandSource.UI, com.yousheng.live.core.model.ApplyMode.NOW, mapOf("ids" to ids.joinToString(","), "force" to force.toString())),
        )
        // 回执由根级 snackbar 统一提示，页面不再重复一次
    }

    /**
     * 删除栏目 = 级联清理（用户 12-20：栏目/方案/知识都该能删，删了下面的数据也要跟着删；内置栏目同样可删）：
     * 栏目下素材进回收站、节目方案里引用它的段一并去掉（段删光的方案删除、当前方案被删则清空选择）。
     */
    fun delete(id: String, onDone: () -> Unit) = viewModelScope.launch {
        val db = AppGraph.db
        val n = db.materialDao().countByCategory(id)
        if (n > 0) AppGraph.materials.delete(db.materialDao().allLive().filter { it.categoryId == id }.map { it.id })   // 走仓库：回收站与 FTS 一起同步（第五轮审计 D4）
        var plansDropped = 0; var plansTrimmed = 0
        val removedPlans = mutableSetOf<String>()
        for (p in db.planDao().all()) {
            val segs = runCatching { com.yousheng.live.core.data.PlanCodec.decodeSegments(p.segmentsJson) }.getOrDefault(emptyList())
            if (segs.none { it.categoryId == id }) continue
            val kept = segs.filter { it.categoryId != id }
            // 删方案连修订记录一起删；改段走 PlanRepository.save 留修订（此前直接 upsert，方案历史里查不到这次改动，第十轮审计）
            if (kept.isEmpty()) { db.planDao().delete(p.id); db.planRevisionDao().deleteByPlan(p.id); removedPlans += p.id; plansDropped++ }
            else { AppGraph.plans.save(p, kept, "删除栏目"); plansTrimmed++ }
        }
        dao.deleteAny(id)
        val cur = AppGraph.settings.settings.first()
        if (cur.lastPlanId in removedPlans) AppGraph.settings.setPlan("")
        com.yousheng.live.engine.command.LocalCommandParser.loadLexicon(db)
        _message.emit("已删除栏目：" + n + " 条素材进了回收站" + (if (plansDropped > 0) "，" + plansDropped + " 个方案已删除" else "") + (if (plansTrimmed > 0) "，" + plansTrimmed + " 个方案去掉了这个栏目的段" else ""))
        onDone()
    }

    /** AI 补全：只覆盖当前为空的规则字段，用户确认后仍需点保存 */
    fun aiFill(form: Form, onFilled: (Form) -> Unit) = viewModelScope.launch {
        if (busy.value) return@launch   // 连点保护：第十六轮审查
        val cfg = AppGraph.settings.llmConfig()
        android.util.Log.i("YS/AI", "category_rule start name=" + form.name + " configured=" + cfg.isConfigured)
        if (!cfg.isConfigured) { AiMissingPrompt.show(); return@launch }
        busy.value = true
        val calls = AppGraph.db.aiCallLogDao()
        val logs = mutableListOf<com.yousheng.live.core.model.AiCallLog>()
        CreativeAssistant(AppGraph.llmClient).categoryRule(cfg, form.name.ifBlank { "新栏目" }, form.description) { logs += it }
            .onSuccess { r ->
                onFilled(
                    form.copy(
                        purpose = r.purpose.ifBlank { form.purpose }, defaultLength = r.defaultLength.ifBlank { form.defaultLength }, tone = r.tone.ifBlank { form.tone },
                        pace = r.pace.ifBlank { form.pace }, voiceHint = r.voiceHint.ifBlank { form.voiceHint }, musicHint = r.musicHint.ifBlank { form.musicHint },
                        originalRatio = r.originalRatio.ifBlank { form.originalRatio }, factRule = r.factRule.ifBlank { form.factRule }, forbidden = r.forbidden.ifBlank { form.forbidden }, example = r.example.ifBlank { form.example },
                    )
                )
                _message.emit("已补全规则草案，确认后再保存")
            }
            .onFailure { _message.emit("补全失败：" + LlmClient.redact(it.message ?: "")) }
        logs.forEach { calls.insert(it) }
        busy.value = false
    }

    // —— 风格扩展（PRD 490）：AI 建议新栏目，用户确认后加入。2026-12-21 从 AI 创作室收敛到栏目管理 ——
    val suggestions = MutableStateFlow<List<CreativeAssistant.CategoryDraft>>(emptyList())
    val suggesting = MutableStateFlow(false)

    fun suggest() = viewModelScope.launch {
        val cfg = AppGraph.settings.llmConfig()
        if (!cfg.isConfigured) { AiMissingPrompt.show(); return@launch }
        suggesting.value = true
        val logs = mutableListOf<com.yousheng.live.core.model.AiCallLog>()
        CreativeAssistant(AppGraph.llmClient).suggestCategories(cfg, categories.value.map { it.name }, "") { logs += it }
            .onSuccess { suggestions.value = it; _message.emit(if (it.isEmpty()) "模型没有给出可用的新栏目" else "建议了 " + it.size + " 个新栏目，确认后加入") }
            .onFailure { _message.emit("建议栏目失败：" + LlmClient.redact(it.message ?: "")) }
        logs.forEach { AppGraph.db.aiCallLogDao().insert(it) }
        suggesting.value = false
    }

    /** 确认后才加入栏目库：builtin=false、排最后；不会自动生成素材。 */
    fun addSuggestion(d: CreativeAssistant.CategoryDraft) = viewModelScope.launch {
        dao.insertAll(listOf(Category(id = "cat-" + java.util.UUID.randomUUID().toString().take(8), name = d.name, description = d.description, sortOrder = 90, builtin = false, purpose = d.purpose, tone = d.tone, example = d.example, musicHint = d.music)))
        suggestions.value = suggestions.value - d
        _message.emit("已加入栏目「" + d.name + "」，可在编排里使用；素材需先生成")
    }

    fun dismissSuggestions() { suggestions.value = emptyList() }

    companion object {
        fun factory() = viewModelFactory { initializer { CategoryViewModel(createSavedStateHandle()) } }
    }
}
