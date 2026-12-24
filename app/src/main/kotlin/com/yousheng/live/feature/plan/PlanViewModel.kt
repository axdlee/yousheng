package com.yousheng.live.feature.plan

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.PlanRepository
import com.yousheng.live.core.data.PlanCodec
import com.yousheng.live.core.data.SettingsRepository
import com.yousheng.live.core.data.EditorDraft
import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.PlanRevision
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.core.model.SegmentUnit
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.AiMissingPrompt
import com.yousheng.live.engine.ai.PlanGenerator
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.feature.playback.PlaybackLink
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch

/** 方案列表行：附带段落摘要、无库存栏目名（修复入口）。 */
data class PlanRow(
    val plan: ProgramPlan,
    val segments: List<ProgramSegment>,
    val categoryNames: Map<String, String>,
    val stock: Map<String, Int>,
) {
    fun segmentLabel(seg: ProgramSegment): String = when (seg.kind) {
        SegmentKind.SPEECH -> (categoryNames[seg.categoryId] ?: seg.categoryId) + if (seg.unit == com.yousheng.live.core.model.SegmentUnit.MINUTES) " " + seg.value + " 分钟" else " ×" + seg.value
        SegmentKind.MUSIC -> "音乐 " + seg.value + " 分钟"
        SegmentKind.SILENCE -> "留白 " + seg.value + " 分钟"
    }
    val lowStock: List<ProgramSegment> get() = segments.filter { it.kind == SegmentKind.SPEECH && (stock[it.categoryId] ?: 0) == 0 }
    val summary: String get() = segments.joinToString(" → ") { segmentLabel(it) }
}

/** 编辑器状态：draft 的字段可直接改，save() 时整体写入。 */
data class PlanEditorState(
    val loading: Boolean = true,
    val planId: String? = null,
    val builtin: Boolean = false,
    val revision: Long = 1,
    val name: String = "",
    val description: String = "",
    val speed: Float = 1f,
    val defaultVoiceId: String? = null,
    val defaultAiRatio: Int? = null,
    val defaultFreshness: Int? = null,
    val segments: List<ProgramSegment> = emptyList(),
    val dirty: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val revisions: List<PlanRevision> = emptyList(),
    val newPlan: Boolean = false,
) {
    val valid: Boolean get() = name.isNotBlank() && segments.isNotEmpty()
}

/** 编辑页草稿（第二十轮）：方案名 / 描述 / 速度 / 默认音色与配额 / 段列表，与编辑页能改的字段一一对应 */
@kotlinx.serialization.Serializable
internal data class PlanDraft(
    val planId: String?, val newPlan: Boolean, val name: String, val description: String, val speed: Float,
    val defaultVoiceId: String?, val defaultAiRatio: Int?, val defaultFreshness: Int?, val segments: List<ProgramSegment>,
)

class PlanViewModel(private val repo: PlanRepository, private val settings: SettingsRepository, private val savedState: SavedStateHandle? = null) : ViewModel() {
    private fun rememberDraft() {
        val st = _editor.value
        savedState?.set(EditorDraft.KEY, EditorDraft.encode(PlanDraft(st.planId, st.newPlan, st.name, st.description, st.speed, st.defaultVoiceId, st.defaultAiRatio, st.defaultFreshness, st.segments)))
    }

    /** 进程被回收后重建：同一方案（或同一个新建页）上次未保存的草稿优先于库里的内容（第二十轮审查） */
    private fun PlanEditorState.withDraft(id: String?): PlanEditorState {
        val d = EditorDraft.decode<PlanDraft>(savedState?.get<String>(EditorDraft.KEY)) ?: return this
        if (d.planId != id || d.newPlan != (id == null)) return this
        return copy(name = d.name, description = d.description, speed = d.speed, defaultVoiceId = d.defaultVoiceId, defaultAiRatio = d.defaultAiRatio, defaultFreshness = d.defaultFreshness, segments = d.segments, dirty = true)
    }

    private val stock = MutableStateFlow<Map<String, Int>>(emptyMap())
    private val categories = MutableStateFlow<Map<String, String>>(emptyMap())

    val rows: StateFlow<List<PlanRow>> = combine(repo.observePlans(), stock, categories) { plans, s, c -> plans.map { PlanRow(it, repo.segmentsOf(it), c, s) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val categoryNames: StateFlow<Map<String, String>> = categories.asStateFlow()

    private val _editor = MutableStateFlow(PlanEditorState())
    val editor: StateFlow<PlanEditorState> = _editor.asStateFlow()

    init { viewModelScope.launch { categories.value = AppGraph.db.categoryDao().all().associate { c -> c.id to c.name }; stock.value = repo.stockByCategory() } }


    fun refreshStock() { viewModelScope.launch { stock.value = repo.stockByCategory() } }

    fun open(id: String?) {
        viewModelScope.launch {
            // 旋转重建页面会再调一次：同一方案（或正在新建）已加载就不重载，未保存的修改不丢（第六轮审计）
            val cur = _editor.value
            if (!cur.loading && (if (id == null) cur.newPlan else cur.planId == id)) return@launch
            if (id == null) {
                _editor.value = PlanEditorState(loading = false, newPlan = true, name = "新方案", dirty = true).withDraft(id)
                return@launch
            }
            val p = repo.plan(id) ?: run { _editor.value = PlanEditorState(loading = false, message = "方案不存在"); return@launch }
            _editor.value = PlanEditorState(
                loading = false, planId = p.id, builtin = p.builtin, revision = p.revision, name = p.name, description = p.description, speed = p.speed,
                defaultVoiceId = p.defaultVoiceId, defaultAiRatio = p.defaultAiRatio, defaultFreshness = p.defaultFreshness,
                segments = repo.segmentsOf(p), revisions = repo.revisions(p.id),
            ).withDraft(id)
        }
    }

    private fun edit(block: (PlanEditorState) -> PlanEditorState) { _editor.value = block(_editor.value).copy(dirty = true, message = null); rememberDraft() }
    fun setName(v: String) = edit { it.copy(name = v, dirty = true) }
    fun setDescription(v: String) = edit { it.copy(description = v) }
    fun setSpeed(v: Float) = edit { it.copy(speed = (v * 100).toInt() / 100f) }
    fun setDefaultAiRatio(v: Int?) = edit { it.copy(defaultAiRatio = v) }
    fun setDefaultFreshness(v: Int?) = edit { it.copy(defaultFreshness = v) }
    fun setDefaultVoice(v: String?) = edit { it.copy(defaultVoiceId = v) }

    fun moveSegment(from: Int, to: Int) = edit { st ->
        if (from !in st.segments.indices || to !in st.segments.indices) st else st.copy(segments = st.segments.toMutableList().apply { add(to, removeAt(from)) })
    }
    fun removeSegment(i: Int) = edit { it.copy(segments = it.segments.filterIndexed { idx, _ -> idx != i }) }
    fun duplicateSegment(i: Int) = edit { st ->
        st.segments.getOrNull(i)?.let { s -> st.copy(segments = st.segments.toMutableList().apply { add(i + 1, s.copy(id = "seg-" + System.nanoTime())) }) } ?: st
    }
    /** 加段：讲说段挂第一个栏目；音乐 / 留白段按分钟计（默认 5 / 2 分钟），不挂栏目 */
    fun addSegment(kind: SegmentKind = SegmentKind.SPEECH) = edit { st ->
        val seg = if (kind == SegmentKind.SPEECH) ProgramSegment(id = "seg-" + System.nanoTime(), categoryId = categoryNames.value.keys.firstOrNull() ?: "")
        else ProgramSegment(id = "seg-" + System.nanoTime(), kind = kind, unit = SegmentUnit.MINUTES, value = if (kind == SegmentKind.MUSIC) 5 else 2)
        st.copy(segments = st.segments + seg)
    }
    fun updateSegment(i: Int, seg: ProgramSegment) = edit { st -> st.copy(segments = st.segments.mapIndexed { idx, s -> if (idx == i) seg else s }) }

    /** 方案编辑器：一句话让 AI 用现有栏目重排这份方案；结果先写进编辑器（dirty），点「保存」才落库。 */
    fun aiArrange(sentence: String) = viewModelScope.launch {
        val s = sentence.trim()
        if (s.isEmpty()) return@launch
        val st0 = _editor.value
        if (st0.busy) return@launch
        val cfg = settings.llmConfig()
        if (!cfg.isConfigured) { AiMissingPrompt.show(); return@launch }
        _editor.value = st0.copy(busy = true, message = null)
        val logs = ArrayList<AiCallLog>()
        val names = AppGraph.db.planDao().all().map { it.name }
        val r = planGen.generate(cfg, s, "在现有方案「" + st0.name + "」的基础上按这句话调整：保留仍合适的栏目，按这句话调整取舍、顺序与每段条数", AppGraph.db.categoryDao().all(), names) { logs += it }
        logs.forEach { AppGraph.db.aiCallLogDao().insert(it) }
        r.onSuccess { d ->
            _editor.value = _editor.value.copy(name = d.name, description = d.description, segments = d.segments, busy = false, dirty = true, message = "AI 已重排为 " + d.segments.size + " 段，确认后点「保存」才生效")
            rememberDraft()
        }.onFailure { e ->
            _editor.value = _editor.value.copy(busy = false, message = "AI 重排失败：" + LlmClient.redact(e.message))
        }
    }

    fun save() {
        val st = _editor.value
        if (!st.valid || st.busy) return
        viewModelScope.launch {
            _editor.value = st.copy(busy = true)
            val saved = try {
                val base = st.planId?.let { repo.plan(it) } ?: ProgramPlan(id = "", name = st.name, segmentsJson = "[]", createdAt = 0, updatedAt = 0)
                val plan = base.copy(name = st.name.trim(), description = st.description.trim(), speed = st.speed, defaultVoiceId = st.defaultVoiceId, defaultAiRatio = st.defaultAiRatio, defaultFreshness = st.defaultFreshness)
                if (st.planId == null) {
                    // 新建：先建再保存一次，让 speed/默认配额与首版快照一致
                    val id = repo.create(plan.name, plan.description, st.segments)
                    val created = repo.plan(id) ?: error("方案创建失败")
                    repo.save(created.copy(speed = plan.speed, defaultVoiceId = plan.defaultVoiceId, defaultAiRatio = plan.defaultAiRatio, defaultFreshness = plan.defaultFreshness), null, "编辑器保存")
                } else repo.save(plan, st.segments, "编辑器保存")
            } catch (e: Exception) { _editor.value = st.copy(busy = false, message = "保存失败：" + e.message); return@launch }
            savedState?.remove<String>(EditorDraft.KEY)
            _editor.value = st.copy(busy = false, dirty = false, planId = saved.id, newPlan = false, builtin = saved.builtin, revision = saved.revision, message = "已保存（版本 " + saved.revision + "）", revisions = repo.revisions(saved.id))
            refreshStock()
        }
    }

    fun undo() {
        val id = _editor.value.planId ?: return
        viewModelScope.launch {
            val restored = repo.undo(id)
            if (restored == null) { _editor.value = _editor.value.copy(message = "没有可撤销的历史版本"); return@launch }
            savedState?.remove<String>(EditorDraft.KEY)
            _editor.value = _editor.value.copy(name = restored.name, revision = restored.revision, segments = repo.segmentsOf(restored), dirty = false, message = "已撤销到版本 " + (restored.revision - 1), revisions = repo.revisions(id))
            refreshStock()
        }
    }

    /** 复制 / 删除都要有回执：此前点了没有任何提示，用户不知道有没有成功（v0.4.4） */
    fun duplicate(id: String) = viewModelScope.launch {
        val name = repo.plan(id)?.name
        val nid = repo.duplicate(id)
        if (nid != null && name != null) toast.emit("已复制为「" + name + "（副本）」") else toast.emit("复制失败：方案不存在")
    }

    fun delete(id: String) {
        viewModelScope.launch {
            val p = repo.plan(id) ?: return@launch
            try {
                repo.delete(p); refreshStock()
                if (com.yousheng.live.core.data.AppGraph.settings.settings.first().lastPlanId == id) com.yousheng.live.core.data.AppGraph.settings.setPlan("")
                toast.emit("已删除方案「" + p.name + "」")
            } catch (e: Exception) { _editor.value = _editor.value.copy(message = e.message) }
        }
    }

    /** 使用方案：记住为默认；若正在播放则通过命令在当前条结束后切换，否则直接开始播放。 */
    fun usePlan(context: Context, id: String) {
        viewModelScope.launch {
            PlaybackLink.state.value.let { s ->
                if (s.phase == com.yousheng.live.core.model.SessionState.IDLE || s.phase == com.yousheng.live.core.model.SessionState.STOPPED) {
                    AppGraph.settings.setPlan(id)
                    PlaybackLink.start(context, id)
                } else {
                    PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.SET_PRESET, CommandSource.UI, ApplyMode.AFTER_ITEM, mapOf("id" to id)))
                }
            }
        }
    }

    /** 试听栏目：从该栏目随机挑一条试听（试听播放器，不进直播队列、不打断当前播讲，不改方案）。 */
    fun previewSegment(seg: ProgramSegment, now: Boolean) {
        viewModelScope.launch {
            val pick = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                AppGraph.db.materialDao().byCategory(seg.categoryId).filter { it.speechText.isNotBlank() }.randomOrNull()
            } ?: run {
                // 结果走根级提示条（与 PlaybackLink.send 一致），编辑器本身不弹对话框
                val name = com.yousheng.live.engine.command.LocalCommandParser.categoryNameOf(seg.categoryId) ?: seg.categoryId
                PlaybackLink.emitResult(CommandResult("preview:" + System.currentTimeMillis(), com.yousheng.live.core.model.CommandStatus.FAILED, "栏目「" + name + "」还没有可试听的素材，先到素材库或创作室添加"))
                return@launch
            }
            previewMaterial(pick.id, now)
        }
    }

    fun previewMaterial(materialId: String, now: Boolean) {
        viewModelScope.launch { PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.PREVIEW, CommandSource.UI, ApplyMode.NOW, mapOf("materialId" to materialId))) }
    }

    fun adjust(action: String, minutes: Int) {
        viewModelScope.launch { PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.ADJUST_PLAN, CommandSource.UI, args = mapOf("action" to action, "minutes" to minutes.toString()))) }
    }

    // —— PRD 特色功能「一句话创建节目」：一句话 → 模型用现有栏目编排 → 试听 / 保存 ——
    private val planGen = PlanGenerator(AppGraph.llmClient)
    val planDraft = MutableStateFlow<PlanGenerator.Draft?>(null)
    val composing = MutableStateFlow(false)
    val toast = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** 空库起步：放入示例方案（示例内容包不随包自动种入，ADR 0019） */
    fun importSample() = viewModelScope.launch {
        val n = com.yousheng.live.core.data.SeedData.importInto(AppGraph.db)
        com.yousheng.live.engine.command.LocalCommandParser.loadLexicon(AppGraph.db)
        toast.emit(if (n > 0) "已放入示例方案与 " + n + " 条素材，随时可删" else "示例内容已都在库里了")
    }

    fun compose(sentence: String) = viewModelScope.launch {
        // 连点保护：标志必须设在第一个挂起点（llmConfig 读 DataStore）之前，第二次点击进来直接退出
        if (composing.value) return@launch
        val s = sentence.trim()
        if (s.isEmpty()) return@launch
        val cfg = settings.llmConfig()
        if (!cfg.isConfigured) { AiMissingPrompt.show(); return@launch }
        composing.value = true
        val logs = ArrayList<AiCallLog>()
        val names = AppGraph.db.planDao().all().map { it.name }
        val r = planGen.generate(cfg, s, "按这句话的意思安排今天的听感：想轻松就多故事少知识，想学东西就多手艺与方法；只用已有栏目", AppGraph.db.categoryDao().all(), names) { logs += it }
        logs.forEach { AppGraph.db.aiCallLogDao().insert(it) }
        r.onSuccess { planDraft.value = it; toast.emit("草案「" + it.name + "」共 " + it.segments.size + " 段：先试听，满意再保存") }
            .onFailure { toast.emit("编排失败：" + LlmClient.redact(it.message)) }
        composing.value = false
    }

    fun discardDraft() { planDraft.value = null }

    /** 保存草案为新方案；preview=true 时顺便用它开始播讲（空闲）或在当前条结束后切换（按钮「保存并播放」）。 */
    fun saveDraft(context: Context, preview: Boolean) = viewModelScope.launch {
        val d = planDraft.value ?: return@launch
        val id = "plan-" + java.util.UUID.randomUUID().toString().take(6)
        val now = System.currentTimeMillis()
        AppGraph.db.planDao().upsert(ProgramPlan(id = id, name = d.name, description = d.description, builtin = false, segmentsJson = PlanCodec.encodeSegments(d.segments), createdAt = now, updatedAt = now))
        planDraft.value = null
        toast.emit("方案「" + d.name + "」已保存")
        if (preview) usePlan(context, id)
    }

    companion object {
        fun factory() = viewModelFactory { initializer { PlanViewModel(AppGraph.plans, AppGraph.settings, createSavedStateHandle()) } }
    }
}