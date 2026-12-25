package com.yousheng.live.feature.material

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.ImportRow
import com.yousheng.live.engine.ai.ContentSpec
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.feature.plan.SynthDialog
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.feature.plan.DropdownField
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsDialogProps
import com.yousheng.live.ui.components.YsBrandHeader
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsEmpty
import com.yousheng.live.ui.components.YsEmptyGuide
import com.yousheng.live.ui.components.YsFab
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsStatusPill
import com.yousheng.live.ui.components.clickableNoRipple
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ORIGIN_LABELS = listOf(MaterialOrigin.CURATED to "精选", MaterialOrigin.USER to "我的", MaterialOrigin.AI to "AI", MaterialOrigin.AI_COMMENTARY to "AI 点评")

/** F-10 素材库页（根页）：品牌页头 + 四格工具（导入/导出/去重/回收站）+ 筛选卡 + 栏目胶囊 + 素材卡列表；多选时批量栏挂在底栏之上。 */
@Composable
fun MaterialScreen(vm: MaterialViewModel = viewModel(factory = MaterialViewModel.factory()), onEdit: (id: String?, defaultCategoryId: String?) -> Unit, autoImportPath: String? = null, onOpenStudio: () -> Unit = {}, onOpenCategories: () -> Unit = {}, initialCategory: String? = null, bottomBar: @Composable () -> Unit = {}) {
    val state by vm.list.collectAsState()
    val f by vm.filterState.collectAsState()
    val sel by vm.selection.collectAsState()
    // 多选态下系统返回先退出多选，不直接离开素材库（第二十轮）
    BackHandler(enabled = sel.isNotEmpty()) { vm.selection.value = emptySet() }
    // 回收站是个「视图」，系统返回先回到素材库，不直接离开页面（v0.4.4：此前进回收站后只能再点一次格子才能出去）
    BackHandler(enabled = sel.isEmpty() && f.trash) { vm.setFilter { it.copy(trash = false) } }
    val importRows by vm.importRows.collectAsState()
    val all by vm.allLive.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // 脚本导入入口：Activity 带 autoImport 参数进入本页后自动执行一次
    // 这两个一次性动作只在首次进入时做：旋转重建页面不能再导入一遍 / 把用户已改的筛选重置回初始栏目（第六轮审计）
    // 记「上一次处理过的值」而不是布尔标记：同一个路径/栏目只做一次，换了新值仍要处理
    var importedPath by rememberSaveable { mutableStateOf<String?>(null) }
    var appliedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(autoImportPath) { if (autoImportPath != null && importedPath != autoImportPath) { importedPath = autoImportPath; vm.importAuto(context, autoImportPath) } }
    // 从「栏目管理 → 看素材」进入：直接按该栏目筛选
    LaunchedEffect(initialCategory) { if (initialCategory != null && appliedCategory != initialCategory) { appliedCategory = initialCategory; vm.setFilter { it.copy(categoryId = initialCategory) } } }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }
    // 预合成「完成」回执（presynth:*）走 MainActivity 根级 snackbar，页面不再重复提示

    var menuOpen by rememberSaveable { mutableStateOf(false) }
    // 筛选面板默认收起（12-22 走查：默认展开时首屏全是筛选、看不到一条素材）；按钮上标出激活的筛选数
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val activeFilters = f.tags.size + f.origins.size + f.authors.size + f.emotions.size + f.durations.size + f.played.size + (if (f.favoriteOnly) 1 else 0) + (if (f.pinnedOnly) 1 else 0) + (if (f.unreviewedOnly) 1 else 0) + (if (f.sketchOnly) 1 else 0)
    var tagDialog by rememberSaveable { mutableStateOf(false) }
    var moveDialog by rememberSaveable { mutableStateOf(false) }
    var synthDialog by rememberSaveable { mutableStateOf(false) }
    // 已有语音缓存的素材（卡片显示「重新合成」）
    val audioIds by remember { AppGraph.db.audioCacheDao().observeMaterialIds() }.collectAsState(initial = emptyList())
    var blockTarget by remember { mutableStateOf<Material?>(null) }
    var deleteTarget by remember { mutableStateOf<Material?>(null) }
    var confirmHardBatch by rememberSaveable { mutableStateOf(false) }
    var dedupeGroups by remember { mutableStateOf<List<List<Material>>?>(null) }
    var showAi by rememberSaveable { mutableStateOf(false) }
    var showWrite by rememberSaveable { mutableStateOf(false) }
    var exportItems by remember { mutableStateOf<List<Material>>(emptyList()) }

    fun exportScope(): List<Material> = if (sel.isNotEmpty()) state.items.filter { it.id in sel } else state.items.filter { it.deletedAt == null }

    val exportJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = vm.exportJson(exportItems)
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } }
            snackbar.showSnackbar("已导出 " + exportItems.size + " 条（JSON）")
        }
    }
    val exportCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = vm.exportCsv(exportItems)
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } }
            snackbar.showSnackbar("已导出 " + exportItems.size + " 条（CSV）")
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val (bytes, name) = withContext(Dispatchers.IO) {
                val b = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                val n = context.contentResolver.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: (uri.lastPathSegment ?: "import.txt")
                b to n
            }
            vm.parseImport(bytes, name)
        }
    }

    // 筛选生效时标题报「筛选出 N 条 / 共 M 条」，否则用户看不出筛选有没有起作用（第九轮验证发现）
    val filtered = state.items.size
    // 小窗 / 分屏（< 320dp）时标题不带条数，条数并进问候语，否则「素材库 105 条」被省略成「素材库 …」（第二十一轮）
    val narrow = LocalConfiguration.current.screenWidthDp < 320
    val total = if (f.trash) state.trashTotal else state.liveTotal
    val heading = (if (f.trash) "回收站" + (if (narrow) "" else " " + state.trashTotal + " 条") else if (activeFilters > 0) "筛选出 " + filtered + " 条" + (if (narrow) "" else " / 共 " + state.liveTotal + " 条") else "素材库" + (if (narrow) "" else " " + state.liveTotal + " 条")) + (if (sel.isNotEmpty()) " · 已选 " + sel.size else "")
    // 页头问候：各来源的在线条数
    val byOrigin = remember(all) { all.filter { it.deletedAt == null }.groupBy { it.origin } }
    val greet = (if (narrow) "共 " + total + " 条 · " else "") + ORIGIN_LABELS.mapNotNull { (o, label) -> byOrigin[o]?.size?.takeIf { it > 0 }?.let { label + " " + it } }.joinToString(" · ")

    YsScaffold(
        title = heading,
        bottomBar = {
            Column {
                if (sel.isNotEmpty()) BatchBar(
                    count = sel.size, trash = f.trash,
                    onTags = { tagDialog = true },
                    onMove = { moveDialog = true },
                    onPlay = { vm.play(sel.toList()); vm.clearSelection() },
                    onSynth = { synthDialog = true },
                    onPin = { vm.batchPin(sel.toList()) },
                    onDelete = { if (f.trash) confirmHardBatch = true else vm.deleteSelected() },
                    onRestore = { vm.restore(sel.toList()) },
                    onCancel = { vm.clearSelection() },
                )
                bottomBar()
            }
        },
        showTopBar = false,
        snackbarHost = { SnackbarHost(snackbar) },
        // 新建素材默认带当前筛选的栏目（只选了一个栏目时；B1）：此前一律落「未分类」，用户得在编辑页再改一次
        // 多选态不画新建钮：批栏已是焦点，宽胶囊只会盖住卡片右下的合成 / 更多按钮（v0.4.4 实测）
        floatingActionButton = { if (!f.trash && sel.isEmpty()) YsFab("新建素材", Icons.Rounded.Add) { onEdit(null, f.categoryId ?: f.categoryIds.singleOrNull()) } },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = padding.calculateTopPadding() + 10.dp, bottom = padding.calculateBottomPadding() + 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                YsBrandHeader(heading, greet, actions = {
                    if (sel.isNotEmpty()) TextAction("全选", { vm.selectAllVisible() })
                    if (f.trash) TextAction("返回素材库", { vm.setFilter { it.copy(trash = false) } })
                    else TextAction("栏目", onClick = onOpenCategories)
                })
            }
            item {
                ToolGrid {
                    ToolTile("导入", Icons.Rounded.FileDownload, Modifier.weight(1f)) { importLauncher.launch(arrayOf("application/json", "text/*", "application/csv", "application/octet-stream")) }
                    Box(Modifier.weight(1f)) {
                        ToolTile("导出", Icons.Rounded.FileUpload) { menuOpen = true }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("导出 JSON" + if (sel.isNotEmpty()) "（已选 " + sel.size + " 条）" else "（当前列表）") }, onClick = { exportItems = exportScope(); menuOpen = false; exportJson.launch("yousheng-materials.json") })
                            DropdownMenuItem(text = { Text("导出 CSV" + if (sel.isNotEmpty()) "（已选 " + sel.size + " 条）" else "（当前列表）") }, onClick = { exportItems = exportScope(); menuOpen = false; exportCsv.launch("yousheng-materials.csv") })
                        }
                    }
                    ToolTile("去重", Icons.Rounded.ContentCopy, Modifier.weight(1f)) { scope.launch { dedupeGroups = vm.nearDuplicateGroups() } }
                    // 回收站是开关：进去后格子高亮，再点一次或系统返回都回素材库（原图标 Difference 看着像「新增文件」）
                    ToolTile("回收站", Icons.Rounded.Delete, Modifier.weight(1f), selected = f.trash) { vm.setFilter { it.copy(trash = !it.trash) }; vm.clearSelection() }
                }
            }
            if (!f.trash) {
                // 就地 AI：只有原文、没有讲解的条目（简注不播），在这里直接交给 AI 写成节目稿
                item {
                    val aiBusy by vm.aiBusy.collectAsState()
                    val aiMsg by vm.aiMsg.collectAsState()
                    val styles by vm.styles.collectAsState()
                    val autoReview by vm.autoReview.collectAsState()
                    // 待讲解范围跟随栏目筛选（单选或多选都算）
                    val pendingHere = remember(all, f.categoryId, f.categoryIds) {
                        all.filter { it.deletedAt == null && (f.categoryId == null || it.categoryId == f.categoryId) && (f.categoryIds.isEmpty() || it.categoryId in f.categoryIds) && ContentSpec.isSketch(it) && "已讲解" !in it.tagList }
                    }
                    val catName = f.categoryId?.let { id -> state.categories[id] ?: id } ?: f.categoryIds.singleOrNull()?.let { id -> state.categories[id] ?: id }
                    val scope = (catName?.let { "「" + it + "」" } ?: if (f.categoryIds.size > 1) "所选 " + f.categoryIds.size + " 个栏目" else "全库") + " " + pendingHere.size + " 条待讲解"
                    YsCard {
                        YsRow(
                            title = "AI 写成节目稿", icon = Icons.Rounded.AutoAwesome,
                            subtitle = if (aiBusy) "正在写，每条约一分钟…" else scope,
                            value = if (aiBusy) "…" else null,
                            onClick = { vm.loadStyles(); showAi = true }, enabled = !aiBusy,
                            help = "诗词、历史这类素材库里的种子只有原文和一句话，直接播太单薄。AI 按主播档案写成一段讲得透的节目稿，原素材标「已讲解」。",
                        )
                        if (aiMsg != null) Text(aiMsg!!, style = MaterialTheme.typography.bodySmall, color = if (aiMsg!!.startsWith("已写成")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (showAi) AiTalkSheet(
                        title = "AI 写成节目稿", scope = scope, styles = styles, autoReview = autoReview, busy = aiBusy,
                        onDismiss = { showAi = false }, onStart = { n, st -> showAi = false; vm.aiExplain(f.categoryId?.let { listOf(it) } ?: f.categoryIds.toList(), n, st) },
                    )
                    // 选了（恰好一个）栏目后多一条路：让 AI 直接给这个栏目写新内容（不是改写已有条目）
                    val writeCat = f.categoryId ?: f.categoryIds.singleOrNull()
                    if (catName != null) YsRow(
                        title = "AI 写新内容", icon = Icons.Rounded.AutoAwesome,
                        subtitle = if (aiBusy) "正在写，每条约一分钟…" else "给「" + catName + "」写几条新节目稿（按栏目规则与主播档案）",
                        value = if (aiBusy) "…" else null,
                        onClick = { vm.loadStyles(); showWrite = true }, enabled = !aiBusy,
                        help = "这是让 AI 直接写新素材，不是改写已有素材；写好的按「自动入库」设置直接入库或先进「未审核」。",
                    )
                    if (showWrite && catName != null) AiTalkSheet(
                        title = "AI 写新内容", scope = "「" + catName + "」· " + (if (autoReview) "写好的直接入库" else "写好的先进「未审核」，确认后才播"), countLabel = "写几条",
                        styles = styles, autoReview = autoReview, busy = aiBusy,
                        onDismiss = { showWrite = false }, onStart = { n, st -> showWrite = false; vm.aiWriteNew(writeCat ?: "", n, st) },
                    )
                }
                item {
                    YsCard {
                        YsField(value = f.query, onValueChange = { vm.setQuery(it) }, placeholder = "搜索标题或正文")
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextAction(if (showFilters) "收起筛选" else if (activeFilters > 0) "筛选 · " + activeFilters else "筛选", { showFilters = !showFilters })
                            Spacer(Modifier.weight(1f))
                            YsSecondaryButton("随机抽取 3 条试听", { vm.randomPreview(3) }, icon = Icons.Rounded.PlayArrow)
                        }
                        if (showFilters) FilterPanel(state, f, vm)
                    }
                }
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { YsPill("全部", f.categoryId == null && f.categoryIds.isEmpty() && !f.sketchOnly, { vm.setFilter { it.copy(categoryId = null, categoryIds = emptySet(), sketchOnly = false) } }) }
                        if (state.sketchTotal > 0) item { YsPill("待讲解 " + state.sketchTotal, f.sketchOnly, { vm.setFilter { it.copy(sketchOnly = !it.sketchOnly) } }, icon = Icons.Rounded.AutoAwesome, soft = true) }
                        // 栏目多选：胶囊可多选（用户 12-22：要能一次筛几个栏目）
                        items(state.categories.entries.filter { it.value.isNotEmpty() }.sortedBy { it.value }, key = { it.key }) { (id, name) ->
                            YsPill(name, vm.categorySelected(id), { vm.toggleCategory(id) })
                        }
                        item { YsPill("管理栏目", false, onOpenCategories, soft = true) }
                    }
                }
            }
            if (f.tags.isNotEmpty()) {
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.allTags.filter { it in f.tags }, key = { it }) { t -> YsPill("#" + t, true, { vm.setFilter { it.copy(tags = it.tags - t) } }, soft = true) }
                    }
                }
            }
            if (!state.loading && state.items.isEmpty()) item {
                val noFilter = f.query.isBlank() && f.categoryId == null && f.categoryIds.isEmpty() && f.tags.isEmpty() && f.origins.isEmpty() && !f.favoriteOnly && !f.pinnedOnly && !f.unreviewedOnly && !f.sketchOnly
                when {
                    f.trash -> YsEmpty("回收站是空的")
                    // 库本身是空的：给「导入」和「AI 起草」两条路，而不是一句「没有匹配」
                    noFilter -> YsEmptyGuide(
                        "素材库还是空的", "三种起步方式：放入示例内容包（通用生活内容，随时可删）；用上面的「导入」放自己的素材包（JSON / CSV）；或到 AI 创作室按主播档案起草。AI 生成的内容默认直接入库（可在 AI 设置里改成先审核）。",
                        icon = Icons.Rounded.LibraryAdd,
                        primary = "导入示例内容包" to { vm.importSample() },
                        secondary = "AI 起草" to onOpenStudio,
                    )
                    else -> YsEmpty("没有匹配的素材", title = "换个筛选试试")
                }
            }
            items(state.items, key = { it.id }) { m ->
                YsCard(contentPadding = 14.dp) {
                    MaterialRow(
                        m = m, categoryName = state.categories[m.categoryId] ?: m.categoryId, blocked = m.id in state.blocked,
                        selected = m.id in sel, selectionMode = sel.isNotEmpty(), audioReady = m.id in audioIds,
                        onClick = { if (sel.isNotEmpty()) vm.toggleSelect(m.id) else onEdit(m.id, m.categoryId) },
                        onToggleSelect = { vm.toggleSelect(m.id) },
                        onPreview = { vm.preview(m) },
                        onPlay = { vm.play(listOf(m.id)) },
                        onSynth = { vm.preSynth(listOf(m.id), force = audioIds.contains(m.id)) },
                        onFav = { vm.toggleFavorite(m) },
                        onPin = { vm.togglePinned(m) },
                        onBlock = { blockTarget = m },
                        onDelete = { deleteTarget = m },
                        onUnblock = { vm.unblock(m.id) },
                        onRestore = { vm.restore(listOf(m.id)) },
                        trash = f.trash,
                    )
                }
            }
        }
    }

    if (tagDialog) TagDialog(onDismiss = { tagDialog = false }, onApply = { add, remove -> vm.batchTags(add, remove); tagDialog = false })
    if (moveDialog) MoveDialog(categories = state.categories.entries.sortedBy { it.value }.map { it.key to it.value }, onDismiss = { moveDialog = false }, onApply = { id -> vm.batchMove(id); moveDialog = false })
    if (synthDialog) SynthDialog(count = sel.size, cached = sel.count { it in audioIds }, onDismiss = { synthDialog = false }, onSynth = { force -> vm.preSynth(sel.toList(), force); synthDialog = false; vm.clearSelection() })

    blockTarget?.let { m ->
        var reason by rememberSaveable(m.id) { mutableStateOf("") }
        AlertDialog(
        modifier = Modifier.imePadding(), properties = YsDialogProps,
            onDismissRequest = { blockTarget = null },
            title = { Text("屏蔽「" + m.title + "」？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("自动排播不再选用这条素材，卡片仍保留在列表里，可随时点「解除屏蔽」恢复排播。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    YsField(value = reason, onValueChange = { reason = it }, placeholder = "原因（可选）")
                }
            },
            confirmButton = { TextAction("屏蔽", { vm.block(m, reason.ifBlank { null }); blockTarget = null }, danger = true) },
            dismissButton = { TextAction("取消", { blockTarget = null }) },
        )
    }
    if (confirmHardBatch) com.yousheng.live.ui.components.YsConfirmDialog(
        title = "彻底删除所选 " + sel.size + " 条？",
        text = "从回收站彻底删除，素材、它的语音缓存与播放记录关联一起清掉，无法恢复。",
        onConfirm = { confirmHardBatch = false; vm.hardDeleteSelected() }, onDismiss = { confirmHardBatch = false },
    )
    deleteTarget?.let { m ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(if (f.trash) "彻底删除「" + m.title + "」？" else "把「" + m.title + "」移入回收站？") },
            text = { Text(if (f.trash) "不可恢复。" else "软删除，可在回收站恢复。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) },
            confirmButton = {
                TextAction("删除", {
                    if (f.trash) vm.hardDelete(m.id) else {
                        // 单条删除：只把这一条交给批量删除，保留用户已勾选的其它条目
                        val keep = vm.selection.value - m.id
                        vm.selection.value = setOf(m.id)
                        vm.deleteSelected()
                        vm.selection.value = keep
                    }
                    deleteTarget = null
                }, danger = true)
            },
            dismissButton = { TextAction("取消", { deleteTarget = null }) },
        )
    }
    dedupeGroups?.let { groups ->
        AlertDialog(
            onDismissRequest = { dedupeGroups = null },
            title = { Text(if (groups.isEmpty()) "没有发现近似重复" else "近似重复 " + groups.size + " 组（SimHash 汉明距离 ≤ 3）") },
            text = {
                if (groups.isEmpty()) {
                    Text("素材库很干净。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    // 不能套 verticalScroll：LazyColumn 拿到无限高度约束会抛 IllegalStateException（第六轮审计：库里有近似重复时点「去重」闪退）
                    LazyColumn {
                        items(groups, key = { it.first().id }) { g ->
                            var expanded by remember(g.first().id) { mutableStateOf(false) }
                            Column(Modifier.padding(vertical = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        g.size.toString() + " 条相似：" + g.first().title,
                                        Modifier.weight(1f).clickableNoRipple { expanded = !expanded }.padding(vertical = 12.dp),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                                    )
                                    TextAction("保留首条，删其余", { vm.deleteDuplicates(g.first().id, g) })
                                }
                                if (expanded) g.drop(1).forEach { Text("· " + it.title, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextAction("关闭", { dedupeGroups = null }) },
        )
    }
    importRows?.let { rows -> ImportDialog(rows, onCancel = { vm.cancelImport() }, onCommit = { skip -> vm.commitImport(skip) }) }
}

/** 四格工具：小窗 / 分屏（< 360dp）自动换成 2×2，不让文字挤成两行（第二十一轮） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolGrid(content: @Composable FlowRowScope.() -> Unit) {
    val cols = if (LocalConfiguration.current.screenWidthDp < 360) 2 else 4
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = cols, content = content)
}

/** 设计稿 .tools 四格：金图标 + 12sp 文字的小卡。 */
@Composable
private fun ToolTile(label: String, icon: ImageVector, modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit) {
    // 选中态（回收站开着）：金色薄雾盖在卡片上 + 文字变金，与胶囊选中同一套语言
    YsCard(
        modifier = modifier.clickableNoRipple(onClick).then(if (selected) Modifier.drawWithContent { drawContent(); drawRect(GoldPrimary.copy(alpha = 0.14f)) } else Modifier),
        contentPadding = 10.dp,
    ) {
        Icon(icon, contentDescription = label, tint = GoldPrimary, modifier = Modifier.size(22.dp).align(Alignment.CenterHorizontally))
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (selected) GoldPrimary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

/** 筛选面板：来源、收藏/必播/未审核、标签（最多 40 个，soft 胶囊）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterPanel(state: MaterialListState, f: MaterialFilter, vm: MaterialViewModel) {
    val hasCondition = f.tags.isNotEmpty() || f.origins.isNotEmpty() || f.favoriteOnly || f.pinnedOnly || f.unreviewedOnly || f.categoryId != null || f.categoryIds.isNotEmpty() || f.sketchOnly || f.authors.isNotEmpty() || f.emotions.isNotEmpty() || f.durations.isNotEmpty() || f.played.isNotEmpty()
    var tagsExpanded by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((o, label) in ORIGIN_LABELS) {
                YsPill(label, o in f.origins, { vm.setFilter { it.copy(origins = if (o in it.origins) it.origins - o else it.origins + o) } })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                YsPill("收藏", f.favoriteOnly, { vm.setFilter { it.copy(favoriteOnly = !it.favoriteOnly) } })
                YsPill("必播", f.pinnedOnly, { vm.setFilter { it.copy(pinnedOnly = !it.pinnedOnly) } })
                YsPill("未审核", f.unreviewedOnly, { vm.setFilter { it.copy(unreviewedOnly = !it.unreviewedOnly) } })
            }
            if (hasCondition) TextAction("清除全部", { vm.setFilter { MaterialFilter(query = it.query, trash = it.trash) } })
        }
        // PRD F-10 补齐：作者 / 情绪 / 时长档 / 使用时间（第九轮审计）；作者与情绪来自库里实际填过的值
        if (state.allAuthors.size > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("作者", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.allAuthors.take(12).forEach { a -> YsPill(a, a in f.authors, { vm.setFilter { it.copy(authors = if (a in it.authors) it.authors - a else it.authors + a) } }, soft = true) }
                }
            }
        }
        if (state.allEmotions.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("情绪", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.allEmotions.take(12).forEach { e -> YsPill(e, e in f.emotions, { vm.setFilter { it.copy(emotions = if (e in it.emotions) it.emotions - e else it.emotions + e) } }, soft = true) }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("时长", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("short" to "≤1 分钟", "mid" to "1–3 分钟", "long" to ">3 分钟").forEach { (k, label) ->
                    YsPill(label, k in f.durations, { vm.setFilter { it.copy(durations = if (k in it.durations) it.durations - k else it.durations + k) } })
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("使用时间", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("never" to "未播过", "week" to "7 天内播过", "month" to "30 天内播过").forEach { (k, label) ->
                    YsPill(label, k in f.played, { vm.setFilter { it.copy(played = if (k in it.played) it.played - k else it.played + k) } })
                }
            }
        }
        // 标签墙默认只露前 12 个（用户 12-22：默认显示太多）；已选中的标签始终可见
        if (state.allTags.isNotEmpty()) {
            val chosen = state.allTags.filter { it in f.tags }
            // 收起态 = 已选标签 + 前 12 个；展开态 = 全部（12-22 走查：原先选过标签就再也收不起来）
            val shown = if (tagsExpanded) (chosen + state.allTags).distinct() else (chosen + state.allTags.take(12)).distinct()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("标签", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                val expanded = tagsExpanded
                if (state.allTags.size > 12) TextAction(if (expanded) "收起" else "展开全部 " + state.allTags.size + " 个", { tagsExpanded = !tagsExpanded })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shown.forEach { t ->
                    YsPill("#" + t, t in f.tags, { vm.setFilter { it.copy(tags = if (t in it.tags) it.tags - t else it.tags + t) } }, soft = true)
                }
            }
        }
    }
}

/** 素材卡：可点的头部（勾选框 + 标题 + 元信息 + 播讲正文，长按进入多选）+ 细线下的右侧工具列。 */
@Composable
private fun MaterialRow(
    m: Material, categoryName: String, blocked: Boolean, selected: Boolean, selectionMode: Boolean, audioReady: Boolean,
    onClick: () -> Unit, onToggleSelect: () -> Unit, onPreview: () -> Unit, onPlay: () -> Unit, onSynth: () -> Unit, onFav: () -> Unit, onPin: () -> Unit,
    onBlock: () -> Unit, onDelete: () -> Unit, onUnblock: () -> Unit, onRestore: () -> Unit, trash: Boolean,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        // 卡内边距 14 + 4 = 横向 18（设计稿 .mat）
        // 手势点击对无障碍不可见（TalkBack 没有可点的「编辑」，uiautomator 也不把它算成可点节点）：补上语义动作并把标题/元信息并进同一个节点（第十六轮）
        Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            .semantics(mergeDescendants = true) { role = Role.Button; onClick(label = "编辑素材") { onClick(); true }; onLongClick(label = "多选") { onToggleSelect(); true } }
            .pointerInput(m.id) { detectTapGestures(onTap = { onClick() }, onLongPress = { onToggleSelect() }) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) Checkbox(checked = selected, onCheckedChange = { onToggleSelect() }, modifier = Modifier.semantics { contentDescription = "选中：" + m.title })
        Column(Modifier.weight(1f)) {
            Text(m.title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            // 元信息：红 = 已驳回 / 已屏蔽，金 = 语音状态（待讲解的简注 / 已合成 / 未合成，此前从卡片上看不出哪些能直接播）
            val parts: List<Pair<String, Int>> = buildList {
                add(categoryName to 0)
                if (m.tagList.isNotEmpty()) add(m.tagList.take(3).joinToString(" ") { "#" + it } to 0)
                if (m.origin != MaterialOrigin.CURATED) add((ORIGIN_LABELS.firstOrNull { it.first == m.origin }?.second ?: "") to 0)
                if (m.reviewStatus != ReviewStatus.APPROVED) add((if (m.reviewStatus == ReviewStatus.REJECTED) "已驳回" else "未审核") to (if (m.reviewStatus == ReviewStatus.REJECTED) 1 else 0))
                if (m.playCount > 0) add(("播过 " + m.playCount + " 次") to 0)
                if (!trash) add((if (ContentSpec.isSketch(m)) "待讲解" else if (audioReady) "语音已合成" else "未合成语音") to (if (ContentSpec.isSketch(m) || audioReady) 2 else 0))
                if (blocked) add("已屏蔽" to 1)
            }.filter { it.first.isNotEmpty() }
            Text(
                buildAnnotatedString {
                    parts.forEachIndexed { i, (t, kind) ->
                        if (i > 0) append(" · ")
                        withStyle(SpanStyle(color = when (kind) { 1 -> Danger; 2 -> GoldPrimary; else -> muted })) { append(t) }
                    }
                },
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            // 设计稿 .mat .speech：正文色（非弱化色），两行截断
            if (m.speechText.isNotBlank() && m.speechText != m.title) Text(m.speechText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Spacer(Modifier.height(4.dp))
    // 工具行只放日常动作（收藏 / 必播 / 播放 / 合成），屏蔽与删除收进「更多」：此前图标钮 + 「屏蔽」文字钮 + 红垃圾桶三种风格挤在一行，误触多（v0.4.4）
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        if (!trash) {
            YsIconButton(if (m.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder, contentDescription = if (m.favorite) "取消收藏" else "收藏", onClick = onFav, tint = if (m.favorite) GoldPrimary else muted)
            YsIconButton(Icons.Rounded.PushPin, contentDescription = if (m.pinned) "取消必播" else "必播", onClick = onPin, tint = if (m.pinned) GoldPrimary else muted)
            // 「播放」= 进直播队列立即播（计播放次数）；卡片不再放「试听」（与播放并存易混，快速试听走搜索旁「随机抽取 3 条试听」）。
            // 单条合成：有缓存 = 重新合成（灰），没有 = 合成（金）
            YsIconButton(Icons.Rounded.PlayCircle, contentDescription = "播放", onClick = onPlay, tint = GoldPrimary)
            YsIconButton(Icons.Rounded.GraphicEq, contentDescription = if (audioReady) "重新合成语音" else "合成语音", onClick = onSynth, tint = if (audioReady) muted else GoldPrimary)
            if (blocked) TextAction("解除屏蔽", onUnblock)
            MoreMenu(m.id, if (blocked) listOf("移入回收站" to onDelete) else listOf("屏蔽…" to onBlock, "移入回收站" to onDelete), dangerLast = true)
        } else {
            if (blocked) TextAction("解除屏蔽", onUnblock)
            TextAction("恢复", onRestore)
            MoreMenu(m.id, listOf("彻底删除" to onDelete), dangerLast = true)
        }
    }
}

/** 卡片「更多」菜单：低频 / 不可逆动作收在这里，最后一项红色 */
@Composable
private fun MoreMenu(id: String, entries: List<Pair<String, () -> Unit>>, dangerLast: Boolean) {
    var open by remember(id) { mutableStateOf(false) }
    Box {
        YsIconButton(Icons.Rounded.MoreVert, contentDescription = "更多操作", onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            entries.forEachIndexed { i, (label, action) ->
                DropdownMenuItem(text = { Text(label, color = if (dangerLast && i == entries.lastIndex) Danger else Color.Unspecified) }, onClick = { open = false; action() })
            }
        }
    }
}

/** 设计稿 .batch：底栏之上的批量操作条。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchBar(count: Int, trash: Boolean, onPlay: () -> Unit, onTags: () -> Unit, onMove: () -> Unit, onSynth: () -> Unit, onPin: () -> Unit, onDelete: () -> Unit, onRestore: () -> Unit, onCancel: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column {
            HorizontalDivider(color = LineSubtle)
            // 动作自动换行（此前横向滚动，「删除所选 / 取消」常在屏外看不见，v0.4.4）
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                Text("已选 " + count, style = MaterialTheme.typography.titleMedium, modifier = Modifier.align(Alignment.CenterVertically))
                if (!trash) TextAction("播放所选", onPlay)
                if (!trash) TextAction("合成语音", onSynth)
                if (!trash) TextAction("改栏目", onMove)
                if (!trash) TextAction("必播", onPin)
                if (!trash) TextAction("标签", onTags)
                if (trash) TextAction("恢复", onRestore)
                TextAction(if (trash) "彻底删除所选" else "删除所选", onDelete, danger = true)
                TextAction("取消", onCancel, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/** 批量改栏目：选一个目标栏目，确认后所选素材整体移过去（PRD 素材库「批量编辑」）。 */
@Composable
private fun MoveDialog(categories: List<Pair<String, String>>, onDismiss: () -> Unit, onApply: (String) -> Unit) {
    var picked by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("移到栏目") },
        text = { DropdownField(label = "栏目", selected = picked, options = categories, onSelect = { picked = it }, placeholder = "选择栏目") },
        confirmButton = { TextAction("移动", { picked?.let(onApply) }, enabled = picked != null) },
        dismissButton = { TextAction("取消", onDismiss, color = MaterialTheme.colorScheme.onSurfaceVariant) },
    )
}

/** 批量标签：输入逗号分隔，"+" 开头为添加、"-" 开头为移除，无前缀为添加。 */

@Composable
private fun TagDialog(onDismiss: () -> Unit, onApply: (List<String>, List<String>) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
    modifier = Modifier.imePadding(), properties = YsDialogProps,
        onDismissRequest = onDismiss,
        title = { Text("批量标签") },
        text = { YsField(value = text, onValueChange = { text = it }, placeholder = "如：+治愈, 睡前, -旧标签") },
        confirmButton = {
            TextAction("应用", {
                val tokens = text.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
                onApply(tokens.filterNot { it.startsWith("-") }.map { it.removePrefix("+") }.filter { it.isNotEmpty() }, tokens.filter { it.startsWith("-") && it.length > 1 }.map { it.drop(1) })
            })
        },
        dismissButton = { TextAction("取消", onDismiss, color = MaterialTheme.colorScheme.onSurface) },
    )
}

/** 导入预览：重复/近似标记 + 是否跳过精确重复。 */
@Composable
private fun ImportDialog(rows: List<ImportRow>, onCancel: () -> Unit, onCommit: (Boolean) -> Unit) {
    var skipDup by remember { mutableStateOf(true) }
    val dup = rows.count { it.duplicate }
    val near = rows.count { it.near.isNotEmpty() }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("导入预览：" + rows.size + " 条") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("精确重复 " + dup + " 条，近似重复 " + near + " 条", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.heightIn(min = 44.dp).toggleable(value = skipDup, role = Role.Checkbox, onValueChange = { skipDup = it }), verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = skipDup, onCheckedChange = null); Text("跳过与库内完全相同的素材") }
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    items(rows.take(200)) { r ->
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Text(r.material.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val flags = buildList { if (r.duplicate) add("重复"); if (r.near.isNotEmpty()) add("近似：" + r.near.take(2).joinToString("、")) }
                            if (flags.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { flags.forEach { YsStatusPill(it, live = false) } }
                        }
                    }
                }
            }
        },
        confirmButton = { TextAction("导入 " + (if (skipDup) rows.size - dup else rows.size) + " 条", { onCommit(skipDup) }) },
        dismissButton = { TextAction("取消", onCancel, color = MaterialTheme.colorScheme.onSurface) },
    )
}

/** 「AI 写成节目稿」参数面板：风格取主播知识库里已确认的解读风格；[showCount]=false 时只写一条（编辑器单条起草） */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AiTalkSheet(
    title: String, scope: String, styles: List<String>, autoReview: Boolean, busy: Boolean, showCount: Boolean = true, countLabel: String = "每个栏目写几条",
    onDismiss: () -> Unit, onStart: (count: Int, style: String?) -> Unit,
) {
    var style by remember { mutableStateOf<String?>(null) }
    var count by remember { mutableStateOf(2) }
    // 连点保护（第十六轮）：面板收起动画期间还能再点一下「开始」，同 tag 作业会被顶掉重排、白发一次请求
    var fired by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, style = YsCardTitleStyle())
            Text(scope, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (showCount) {
                Text(countLabel, style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(1, 2, 4).forEach { n -> YsPill(n.toString() + " 条", count == n, { count = n }) } }
            }
            Text("风格", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                YsPill("默认", style == null, { style = null })
                styles.forEach { s -> YsPill(s, style == s, { style = if (style == s) null else s }) }
            }
            Text(if (autoReview) "写好的直接入库" else "写好的先进「未审核」，确认后才播", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                YsSecondaryButton("取消", onDismiss, modifier = Modifier.weight(1f), fill = true)
                YsPrimaryButton(if (busy) "正在写…" else "开始", { if (!fired) { fired = true; onStart(if (showCount) count else 1, style) } }, enabled = !busy, modifier = Modifier.weight(1f))
            }
        }
    }
}
