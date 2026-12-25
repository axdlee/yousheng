package com.yousheng.live.feature.material

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.engine.ai.AiMissingPrompt
import com.yousheng.live.engine.ai.ContentSpec
import com.yousheng.live.engine.ai.AiJobRunner
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.LlmConfig
import com.yousheng.live.core.data.ImportRow
import com.yousheng.live.core.data.MaterialRepository
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import com.yousheng.live.core.data.EditorDraft
import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.core.model.BlockedMaterial
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.core.diag.ProbeLog
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** F-10 组合筛选：维度为空即不过滤；trash 切到回收站视图（软删除条目）。 */
data class MaterialFilter(
    val query: String = "",
    val categoryId: String? = null,
    /** 栏目多选（用户 12-22：要能一次筛几个栏目）；单选 categoryId 仍兼容栏目页「看素材」入口，两者取并集 */
    val categoryIds: Set<String> = emptySet(),
    val tags: Set<String> = emptySet(),
    val origins: Set<MaterialOrigin> = emptySet(),
    val favoriteOnly: Boolean = false,
    val pinnedOnly: Boolean = false,
    val unreviewedOnly: Boolean = false,
    val sketchOnly: Boolean = false,
    val trash: Boolean = false,
    /** PRD F-10 补齐（第九轮审计）：作者 / 情绪 / 时长档（short ≤1 分钟、mid 1–3 分钟、long >3 分钟）/ 使用时间（never 未播过、week 7 天内、month 30 天内） */
    val authors: Set<String> = emptySet(),
    val emotions: Set<String> = emptySet(),
    val durations: Set<String> = emptySet(),
    val played: Set<String> = emptySet(),
)

data class MaterialListState(
    val items: List<Material> = emptyList(),
    val liveTotal: Int = 0,
    val sketchTotal: Int = 0,
    val trashTotal: Int = 0,
    val allTags: List<String> = emptyList(),
    val allAuthors: List<String> = emptyList(),
    val allEmotions: List<String> = emptyList(),
    val categories: Map<String, String> = emptyMap(),
    val blocked: Map<String, BlockedMaterial> = emptyMap(),
    val loading: Boolean = true,
)

/** original = 打开时的那份；页面用它判断「有没有改过」（此前只要素材有内容就算 dirty，没改也会问要不要放弃） */
data class MaterialEditorState(val loading: Boolean = true, val material: Material? = null, val saving: Boolean = false, val original: Material? = null)

/** F-10 素材库：搜索/筛选/批量标签/删除/屏蔽/去重/导入导出；试听走 CommandDispatcher 插播。 */
/** 编辑页草稿（第二十轮）：只存编辑页能改的字段，其余字段以库里读到的为准 */
@kotlinx.serialization.Serializable
internal data class MaterialDraft(
    val id: String, val isNew: Boolean, val title: String, val displayText: String, val speechText: String, val categoryId: String, val tags: String,
    val origin: MaterialOrigin, val author: String?, val sourceUrl: String?, val emotion: String?, val tone: String?, val voiceHint: String?, val musicHint: String?,
) {
    fun applyTo(base: Material): Material = base.copy(
        title = title, displayText = displayText, speechText = speechText, categoryId = categoryId, tags = tags, origin = origin,
        author = author, sourceUrl = sourceUrl, emotion = emotion, tone = tone, voiceHint = voiceHint, musicHint = musicHint,
    )

    companion object {
        fun from(m: Material, isNew: Boolean) = MaterialDraft(
            m.id, isNew, m.title, m.displayText, m.speechText, m.categoryId, m.tags, m.origin, m.author, m.sourceUrl, m.emotion, m.tone, m.voiceHint, m.musicHint,
        )
    }
}

class MaterialViewModel(private val repo: MaterialRepository, private val savedState: SavedStateHandle? = null) : ViewModel() {
    /** 新建页的 original 也是一条不在库里的草稿，光看 id 分不出来，所以在 openEditor 里记一下 */
    private var editorIsNew: Boolean = false

    private fun rememberDraft() {
        val m = _editor.value.material ?: return
        savedState?.set(EditorDraft.KEY, EditorDraft.encode(MaterialDraft.from(m, isNew = editorIsNew)))
    }

    private val filter = MutableStateFlow(MaterialFilter())
    val filterState: StateFlow<MaterialFilter> = filter.asStateFlow()
    val selection = MutableStateFlow<Set<String>>(emptySet())
    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val message: SharedFlow<String> = _message
    private val _importRows = MutableStateFlow<List<ImportRow>?>(null)
    val importRows: StateFlow<List<ImportRow>?> = _importRows.asStateFlow()
    private val _editor = MutableStateFlow(MaterialEditorState())
    val editor: StateFlow<MaterialEditorState> = _editor.asStateFlow()

    // 全表（含回收站）只订阅一份：列表与页面上的来源统计/待讲解计数共用（第六轮审计：页面另起 observeAll 是第二份全表 Flow）
    private val allFlow = repo.observeAllWithTrash().shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)
    val allLive: StateFlow<List<Material>> = allFlow.map { l -> l.filter { it.deletedAt == null } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // 搜索框敲字 250 ms 防抖（清空时立即），筛选/全表扫描与排序放到 Default 线程：此前每次按键都在主线程全表过滤（第六轮审计）
    @OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val list: StateFlow<MaterialListState> = combine(allFlow, repo.observeBlocked(), filter.debounce { f -> if (f.query.isBlank()) 0L else 250L }) { all, blocked, f -> Triple(all, blocked, f) }
        .mapLatest { (all, blocked, f) -> buildState(all, blocked, f) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MaterialListState())

    /** 「待讲解」= 只有原文/简注、还没被写成节目稿的素材（简注不直接播，见 ContentSpec） */
    private fun pendingTalk(m: Material): Boolean = ContentSpec.isSketch(m) && "已讲解" !in m.tagList

    private suspend fun buildState(all: List<Material>, blocked: List<BlockedMaterial>, f: MaterialFilter): MaterialListState {
        val live = all.filter { it.deletedAt == null }
        val hits = if (f.query.isBlank()) null else repo.search(f.query).toSet()
        val categories = repo.categories().associate { it.id to it.name }
        val pool = all.filter { (f.trash && it.deletedAt != null) || (!f.trash && it.deletedAt == null) }
        val now = System.currentTimeMillis()
        val items = pool.filter { m ->
            (hits == null || m.id in hits) &&
                ((f.categoryId == null || m.categoryId == f.categoryId) && (f.categoryIds.isEmpty() || m.categoryId in f.categoryIds)) &&
                (f.origins.isEmpty() || m.origin in f.origins) &&
                (f.tags.isEmpty() || m.tagList.any { it in f.tags }) &&
                (!f.favoriteOnly || m.favorite) && (!f.pinnedOnly || m.pinned) &&
                (!f.unreviewedOnly || m.reviewStatus != ReviewStatus.APPROVED) &&
                (!f.sketchOnly || pendingTalk(m)) &&
                (f.authors.isEmpty() || m.author in f.authors) &&
                (f.emotions.isEmpty() || m.emotion in f.emotions) &&
                (f.durations.isEmpty() || f.durations.any { it == durationBucket(m) }) &&
                (f.played.isEmpty() || f.played.any { it == playedBucket(m, now) })
        }.sortedWith(compareByDescending<Material> { it.pinned }.thenByDescending { it.createdAt })
        return MaterialListState(
            items = items, liveTotal = live.size, sketchTotal = live.count { pendingTalk(it) }, trashTotal = all.size - live.size,
            allTags = live.asSequence().plus(pool.asSequence()).flatMap { it.tagList.asSequence() }.distinct().sorted().toList(), categories = categories,
            allAuthors = live.mapNotNull { it.author?.trim()?.takeIf { a -> a.isNotEmpty() } }.distinct().sorted(),
            allEmotions = live.mapNotNull { it.emotion?.trim()?.takeIf { e -> e.isNotEmpty() } }.distinct().sorted(),
            blocked = blocked.associateBy { it.materialId }, loading = false,
        )
    }

    fun setFilter(transform: (MaterialFilter) -> MaterialFilter) { filter.value = transform(filter.value) }

    // ---- 就地 AI：把简注写成节目稿（列表批量 / 编辑器单条），与创作室、服务补货走同一条 ContentDirector 链路 ----
    private val _aiBusy = MutableStateFlow(false)
    /** 本页单条起草 + 应用级后台作业（整库写成节目稿）任一在进行即为忙 */
    val aiBusy: StateFlow<Boolean> = combine(_aiBusy, AiJobRunner.tasks) { b, t -> b || t.isNotEmpty() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    private val _aiMsg = MutableStateFlow<String?>(null)
    val aiMsg: StateFlow<String?> = _aiMsg.asStateFlow()
    private val _styles = MutableStateFlow<List<String>>(emptyList())
    val styles: StateFlow<List<String>> = _styles.asStateFlow()
    val autoReview: StateFlow<Boolean> = AppGraph.settings.settings.map { it.aiAutoReview }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun loadStyles() = viewModelScope.launch { _styles.value = AppGraph.db.knowledgeDao().confirmed().filter { it.category == "style" }.map { it.title } }

    private suspend fun aiConfig(): LlmConfig {
        val cfg = AppGraph.settings.llmConfig()
        if (!cfg.isConfigured) AiMissingPrompt.show()
        return cfg
    }

    /** 批量：所选栏目（空 = 全部讲解类栏目）各写 count 条；产物按「自动入库」设置进未审核或直接入库 */
    /** 时长档：没填时长的按正文估算（220 ms/字） */
    private fun durationBucket(m: Material): String {
        val ms = m.durationMs ?: com.yousheng.live.core.data.TextNormalizer.estimateSpeechMs(m.speechText)
        return if (ms <= 60_000) "short" else if (ms <= 180_000) "mid" else "long"
    }

    /** 使用时间档：未播过 / 7 天内 / 30 天内（更早的记 old，筛选只关心最近用过没有） */
    private fun playedBucket(m: Material, now: Long): String {
        val at = m.lastPlayedAt ?: return "never"
        val d = (now - at).coerceAtLeast(0L)
        return if (d <= 7L * 86_400_000) "week" else if (d <= 30L * 86_400_000) "month" else "old"
    }

    fun aiExplain(categoryIds: List<String>, count: Int, styleName: String?) = viewModelScope.launch {
        if (_aiBusy.value) return@launch
        val cfg = aiConfig(); if (!cfg.isConfigured) return@launch
        val names = repo.categories().associate { it.id to it.name }
        val cats = categoryIds.filter { it.isNotEmpty() }.ifEmpty { names.keys.filter { it in ContentSpec.interpretive } }
        // 整库逐条写很慢：走应用级后台作业，退出素材页、切后台都不中断（通知栏有进度与「全部取消」）
        AiJobRunner.submit("material-explain", "写成节目稿") {
        _aiMsg.value = "正在后台写成节目稿，每条约一分钟，可以先去做别的…"
        var ok = 0
        val failed = ArrayList<String>()
        for (c in cats) {
            val r = AppGraph.director.rewrite(categoryId = c, limit = count, config = cfg, autoReview = autoReview.value, styleName = styleName, onlySketches = true)
            r.onSuccess { ok += it.items.size }.onFailure { if (it.message?.contains("没有需要讲解") != true) failed += names[c] + "：" + LlmClient.redact(it.message ?: "失败") }
        }
        _aiMsg.value = (if (ok > 0) "已写成 " + ok + " 条节目稿" + (if (autoReview.value) "，已入库" else "，在「未审核」里确认后开播") else "没有需要讲解的素材") +
            (if (failed.isNotEmpty()) "；" + failed.joinToString("，") else "")
        }
    }

    /** 空库起步：放入示例内容包（通用生活内容；示例包不随包自动种入，ADR 0019） */
    fun importSample() = viewModelScope.launch {
        val n = com.yousheng.live.core.data.SeedData.importInto(AppGraph.db)
        com.yousheng.live.engine.command.LocalCommandParser.loadLexicon(AppGraph.db)
        _message.emit(if (n > 0) "已放入示例内容包：" + n + " 条素材与示例方案，随时可删" else "示例内容已都在库里了")
    }

    /** 给一个栏目直接写 count 条新内容（原创节目稿，不是改写简注）：走应用级后台作业，退出页面也继续 */
    fun aiWriteNew(categoryId: String, count: Int, styleName: String?) = viewModelScope.launch {
        val cfg = aiConfig(); if (!cfg.isConfigured) return@launch
        val name = repo.categories().firstOrNull { it.id == categoryId }?.name ?: categoryId
        AiJobRunner.submit("material-write", "写「" + name + "」新内容") {
            _aiMsg.value = "正在后台给「" + name + "」写 " + count + " 条，每条约一分钟…"
            val r = AppGraph.director.refresh(com.yousheng.live.core.model.GenerationMode.MANUAL, categoryId, null, null, count, sessionId = null, config = cfg, style = styleName, autoReview = autoReview.value)
            _aiMsg.value = r.fold({ it.job.message ?: "已完成" }, { "生成失败：" + LlmClient.friendly(it) })
        }
    }

    /** 编辑器单条：以当前这条为底稿起草节目稿，只回填编辑器，保存与否由用户决定 */
    fun aiDraft(styleName: String?) = viewModelScope.launch {
        val src = _editor.value.material ?: return@launch
        if (_aiBusy.value) return@launch
        val cfg = aiConfig(); if (!cfg.isConfigured) return@launch
        _aiBusy.value = true
        runCatching { AppGraph.director.draftFrom(src, cfg, styleName) }
            .onSuccess { d -> _editor.value = _editor.value.copy(material = d); rememberDraft(); _message.emit("已写成节目稿，改一改再保存") }
            .onFailure { _message.emit("AI 没写出来：" + LlmClient.redact(it.message ?: "失败")) }
        _aiBusy.value = false
    }
    fun setQuery(q: String) = setFilter { it.copy(query = q) }
    fun toggleSelect(id: String) { selection.value = if (id in selection.value) selection.value - id else selection.value + id }
    fun selectAllVisible() { selection.value = list.value.items.map { it.id }.toSet() }
    fun clearSelection() { selection.value = emptySet() }

    fun toggleFavorite(m: Material) = viewModelScope.launch {
        // 以播放服务实时快照的 sessionId 为准：进程被杀留下的历史未闭合 session 行不该挂上新星标事件
        val sid = com.yousheng.live.feature.playback.PlaybackLink.state.value.sessionId
        withContext(Dispatchers.IO) { repo.setFavorite(m.id, !m.favorite, sid) }
    }
    fun togglePinned(m: Material) = viewModelScope.launch { repo.setPinned(m.id, !m.pinned) }

    fun batchTags(add: List<String>, remove: List<String>) = viewModelScope.launch {
        val ids = selection.value.toList()
        repo.setTags(ids, add, remove)
        selection.value = emptySet()
        _message.emit("已更新 " + ids.size + " 条素材的标签")
    }

    /** 批量设必播：调度优先选用（PRD 素材库「批量编辑」里的一键必播） */
    fun batchPin(ids: List<String>) = viewModelScope.launch {
        if (ids.isEmpty()) return@launch
        ids.forEach { repo.setPinned(it, true) }
        selection.value = emptySet()
        _message.emit("已把 " + ids.size + " 条设为必播，调度优先选用")
    }

    fun batchMove(categoryId: String) = viewModelScope.launch {
        val ids = selection.value.toList()
        repo.setCategory(ids, categoryId)
        selection.value = emptySet()
        _message.emit("已把 " + ids.size + " 条素材移到新栏目")
    }

    fun deleteSelected() = viewModelScope.launch {

        val n = selection.value.size
        repo.delete(selection.value.toList())
        selection.value = emptySet()
        _message.emit("已移入回收站 " + n + " 条")
    }

    fun block(m: Material, reason: String?) = viewModelScope.launch { repo.block(m.id, reason); _message.emit("已屏蔽「" + m.title + "」，调度不再选用") }
    fun unblock(id: String) = viewModelScope.launch { repo.unblock(id); _message.emit("已解除屏蔽，恢复参与排播") }
    fun restore(ids: List<String>) = viewModelScope.launch { repo.restore(ids); selection.value = emptySet(); _message.emit("已恢复 " + ids.size + " 条") }
    fun hardDelete(id: String) = viewModelScope.launch { repo.hardDelete(id); _message.emit("已彻底删除") }
    /** 回收站里「彻底删除所选」：之前误接软删除，在回收站里等于什么都没做 */
    fun hardDeleteSelected() = viewModelScope.launch {
        val n = selection.value.size
        selection.value.toList().forEach { repo.hardDelete(it) }
        selection.value = emptySet()
        _message.emit("已彻底删除 " + n + " 条，无法恢复")
    }

    fun save(m: Material, onDone: () -> Unit) = viewModelScope.launch {
        _editor.value = _editor.value.copy(saving = true)
        val saved = runCatching { repo.save(m) }
        _editor.value = _editor.value.copy(saving = false)
        saved.onFailure {
            // 库写入失败（磁盘满 / 约束冲突）不能让页面闪退，留在编辑页并把原因告诉用户
            android.util.Log.e("YS/Material", "保存素材失败", it)
            _message.emit("保存失败：" + (it.message ?: it.javaClass.simpleName))
            return@launch
        }
        savedState?.remove<String>(EditorDraft.KEY)
        _message.emit("已保存「" + m.title + "」")
        onDone()
    }

    /** 编辑页底部「试听 / 合成语音 / 立即播放」：先落库（命令按库里的正文走），不离开页面 */
    fun saveThen(m: Material, done: String, action: suspend () -> Unit) = viewModelScope.launch {
        if (m.title.isBlank()) { _message.emit("先填标题再保存"); return@launch }
        runCatching { repo.save(m) }.onFailure {
            android.util.Log.e("YS/Material", "保存素材失败", it)
            _message.emit("保存失败：" + (it.message ?: it.javaClass.simpleName)); return@launch
        }
        repo.byId(m.id)?.let { saved -> _editor.value = _editor.value.copy(material = saved) }
        savedState?.remove<String>(EditorDraft.KEY)
        _message.emit("已保存，" + done)
        action()
    }

    /** [defaultCategoryId]：从素材库按某个栏目筛选时新建，默认就落在那个栏目，不用再从头选（v0.4.4） */
    fun openEditor(id: String?, defaultCategoryId: String? = null) = viewModelScope.launch {
        // 旋转重建页面会再调一次：同一条已加载就不重载，未保存的修改不丢（第六轮审计）
        val cur = _editor.value
        if (!cur.loading && cur.material != null && (id == null || cur.material?.id == id)) return@launch
        _editor.value = MaterialEditorState(loading = true)
        editorIsNew = id == null
        val m = if (id == null) repo.draft(title = "").let { d -> defaultCategoryId?.takeIf { it.isNotBlank() }?.let { d.copy(categoryId = it) } ?: d } else repo.byId(id)
        val loaded = m ?: repo.draft(title = "")
        // 进程被回收后重建：库里读到的只是已保存的内容，同一条（或同一个新建页）上次未保存的草稿优先（第二十轮审查）
        val draft = EditorDraft.decode<MaterialDraft>(savedState?.get<String>(EditorDraft.KEY))
            ?.takeIf { it.isNew == (id == null) && (id == null || it.id == loaded.id) }
        _editor.value = MaterialEditorState(loading = false, material = draft?.applyTo(loaded) ?: loaded, original = loaded)
    }

    fun patch(m: Material) {
        _editor.value = _editor.value.copy(material = m)
        rememberDraft()
    }

    /** 试听：走试听播放器（不进直播队列、不打断播讲、不计播放次数）；播讲中会先暂停、试完自动继续。 */
    fun preview(m: Material) = previewId(m.id)
    fun previewId(id: String) = viewModelScope.launch {
        // 回执由根级 snackbar 统一提示（原先页面再 emit 一次 → 「正在合成试听…」弹两遍，第十四轮 360dp 走查）
        PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.PREVIEW, CommandSource.UI, ApplyMode.NOW, mapOf("materialId" to id)))
    }

    suspend fun nearDuplicateGroups(): List<List<Material>> = withContext(Dispatchers.Default) { repo.nearDuplicates(repo.allLive()) }

    fun deleteDuplicates(keepId: String, group: List<Material>) = viewModelScope.launch {
        repo.delete(group.filter { it.id != keepId }.map { it.id })
        _message.emit("已删除 " + (group.size - 1) + " 条近似重复")
    }

    // ---------------------------------------------------------------- 导入 / 导出

    /** 编码校验：严格 UTF-8 失败则按 GB18030 解码（常见于 Windows 导出的 CSV/TXT）。 */
    fun decode(bytes: ByteArray): String {
        runCatching { StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString() }
            .getOrNull()?.let { return it.trimStart('\uFEFF') }
        return String(bytes, java.nio.charset.Charset.forName("GB18030")).trimStart('\uFEFF')
    }

    fun parseImport(bytes: ByteArray, fileName: String) = viewModelScope.launch {
        // 解析失败要说清原因（JSON 结构不对 / CSV 列不认识），不能一律「未能解析」
        val list = withContext(Dispatchers.Default) { runCatching { repo.parse(decode(bytes), fileName) } }
            .onFailure { android.util.Log.w("YS/Material", "导入文件解析失败 " + fileName, it) }
            .getOrElse { _message.emit("导入失败：" + (it.message ?: it.javaClass.simpleName)); return@launch }
        if (list.isEmpty()) { _message.emit("未能从文件解析出素材（支持 JSON 素材包 / CSV / TXT）"); return@launch }
        _importRows.value = repo.preview(list)
    }

    fun cancelImport() { _importRows.value = null }

    /** 脚本导入：读取本应用外部私有目录（getExternalFilesDir）下的相对路径文件，解析后跳过重复直接入库；结果写入 ProbeLog 供 adb 读取。
     *  文件由 scripts/import-pack.sh push 进来（需 chmod a+rX，ColorOS 对 adb push 的目录不给应用读权限）。 */
    fun importAuto(context: android.content.Context, relPath: String) = viewModelScope.launch {
        // 只认应用外部私有目录里面的文件：canonicalPath 校验挡掉 ../ 之类指向目录外的路径（审计 P1）；调用入口仅 debug 包
        val root = context.getExternalFilesDir(null) ?: run { _message.emit("导入目录不可用"); return@launch }
        val file = runCatching { java.io.File(root, relPath).canonicalFile }.getOrNull()
            ?.takeIf { it.path.startsWith(root.canonicalPath + "/") && it.isFile }
            ?: run { _message.emit("导入文件不存在：" + relPath); ProbeLog.add("IMPORT", "自动导入失败", mapOf("file" to relPath, "error" to "文件不存在或不在导入目录内")); return@launch }
        val list = runCatching { repo.parse(decode(file.readBytes()), file.name) }
            .onFailure { android.util.Log.w("YS/Material", "自动导入解析失败 " + relPath, it) }
            .getOrElse { _message.emit("导入失败：" + (it.message ?: it.javaClass.simpleName)); ProbeLog.add("IMPORT", "自动导入失败", mapOf("file" to relPath, "error" to (it.message ?: "解析异常"))); return@launch }
        if (list.isEmpty()) { _message.emit("未能从文件解析出素材：" + relPath); ProbeLog.add("IMPORT", "自动导入失败", mapOf("file" to relPath, "error" to "解析为空")); return@launch }
        val rows = repo.preview(list)
        val skipped = rows.count { it.duplicate }
        val n = runCatching { repo.commit(rows, true) }
            .onFailure { android.util.Log.w("YS/Material", "自动导入入库失败 " + relPath, it) }
            .getOrElse { _message.emit("导入失败：" + (it.message ?: it.javaClass.simpleName)); ProbeLog.add("IMPORT", "自动导入失败", mapOf("file" to relPath, "error" to (it.message ?: "入库异常"))); return@launch }
        ProbeLog.add("IMPORT", "自动导入完成", mapOf("file" to relPath, "parsed" to list.size, "imported" to n, "skipped" to skipped))
        _message.emit("已导入 " + n + " 条" + if (skipped > 0) "，跳过重复 " + skipped + " 条" else "")
    }

    fun commitImport(skipDuplicates: Boolean) = viewModelScope.launch {
        val rows = _importRows.value ?: return@launch
        val skipped = if (skipDuplicates) rows.count { it.duplicate } else 0
        val n = runCatching { repo.commit(rows, skipDuplicates) }
            .onFailure { android.util.Log.w("YS/Material", "导入入库失败", it) }
            .getOrElse { _message.emit("导入失败：" + (it.message ?: it.javaClass.simpleName)); return@launch }
        _importRows.value = null
        _message.emit("已导入 " + n + " 条" + if (skipped > 0) "，跳过重复 " + skipped + " 条" else "")
    }

    suspend fun exportJson(items: List<Material>): String = repo.exportJson(items)
    suspend fun exportCsv(items: List<Material>): String = repo.exportCsv(items)

    fun randomPick(n: Int): List<Material> = repo.randomPick(list.value.items.filter { it.deletedAt == null }, n, filter.value.categoryId)

    /** 随机抽取试听：取 n 条插播。 */
    /** 预合成：把所选素材的语音提前合进缓存，播到时不用等（服务返回排队结果，完成后再提示） */
    fun preSynth(ids: List<String>, force: Boolean = false) = viewModelScope.launch {
        if (ids.isEmpty()) return@launch
        // 回执由 MainActivity 根级 snackbar 统一提示（原先页面再 emit 一次 → 同一句话弹两遍）
        PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.PRE_SYNTH, CommandSource.UI, ApplyMode.NOW, mapOf("ids" to ids.joinToString(","), "force" to force.toString())))
    }

    /** 点播：所选素材立即插到最前面播（没开播先开场）；与「试听」不同，走直播队列、计播放次数 */
    fun play(ids: List<String>) = viewModelScope.launch {
        if (ids.isEmpty()) return@launch
        PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.PLAY_MATERIALS, CommandSource.UI, ApplyMode.NOW, mapOf("ids" to ids.joinToString(","))))
    }

    /** 当前栏目筛选（单选 + 多选合并）是否命中某栏目 */
    fun categorySelected(id: String): Boolean = filter.value.categoryId == id || id in filter.value.categoryIds

    fun toggleCategory(id: String) = setFilter { f ->
        val picked = f.categoryIds + id
        val ids = if (id in f.categoryIds) f.categoryIds - id else picked
        f.copy(categoryIds = ids, categoryId = null)
    }

    fun randomPreview(n: Int) = viewModelScope.launch {
        val picked = randomPick(n)
        if (picked.isEmpty()) { _message.emit("当前筛选下没有可抽取的素材"); return@launch }
        // 抽取试听走试听播放器（不进直播队列、不打断节目）；播放服务没起来时 send 会自动拉起
        // QUEUED = 服务已接单、合成好自动开播，不是失败（真机走查 12-20：曾把「正在合成试听…」显示成「试听失败」）；回执由根级 snackbar 提示
        PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.PREVIEW, CommandSource.UI, ApplyMode.NOW, mapOf("materialId" to picked.joinToString(",") { it.id })))
    }

    companion object {
        fun factory() = viewModelFactory { initializer { MaterialViewModel(AppGraph.materials, createSavedStateHandle()) } }
    }
}
