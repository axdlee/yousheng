package com.yousheng.live.feature.plan

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.OrderMode
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.core.model.SegmentUnit
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsRows
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldPrimary
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** F-08 方案编辑器：基本信息 + 可拖动排序的栏目列表 + 高级项折叠 + 版本撤销。 */
@Composable
fun PlanEditorScreen(
    planId: String?,
    onBack: () -> Unit,
    vm: PlanViewModel = viewModel(factory = PlanViewModel.factory()),
) {
    LaunchedEffect(planId) { vm.open(planId) }
    val st by vm.editor.collectAsState()
    val categoryNames by vm.categoryNames.collectAsState()
    val voices by remember { AppGraph.db.voiceProfileDao().observeActive() }.collectAsState(initial = emptyList())
    val snackbar = remember { SnackbarHostState() }
    var editingIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var confirmBack by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf<Int?>(null) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    // 「一句话重排」默认折叠成一行：编辑器的正事是名称与段落顺序，AI 是辅助；展开后记住直到离开页面（v0.4.4）
    var showAi by rememberSaveable { mutableStateOf(false) }
    var aiLine by rememberSaveable { mutableStateOf("") }
    val allTags = remember { mutableStateListOf<String>() }
    LaunchedEffect(Unit) { allTags.addAll(AppGraph.db.materialDao().allLive().flatMap { it.tagList }.distinct().sorted()) }
    LaunchedEffect(st.message) { st.message?.let { snackbar.showSnackbar(it) } }
    // 系统返回键/预测性返回手势也要走「未保存」确认，不能只拦顶栏的箭头（第六轮审计）
    BackHandler(enabled = st.dirty) { confirmBack = true }

    YsScaffold(
        title = if (st.newPlan) "新建方案" else st.name.ifBlank { "方案" },
        onBack = { if (st.dirty) confirmBack = true else onBack() },
        snackbarHost = { SnackbarHost(snackbar) },
        actions = {
            YsIconButton(Icons.AutoMirrored.Rounded.Undo, contentDescription = "撤销到上一版", onClick = { vm.undo() }, tint = GoldPrimary, enabled = st.revisions.isNotEmpty() && !st.newPlan)
            TextAction("保存", { vm.save() }, enabled = st.valid && st.dirty && !st.busy)
        },
    ) { padding ->
        if (st.loading) return@YsScaffold
        YsScrollColumn(padding) {
            if (!showAi) {
                YsCard {
                    YsRow(
                        title = "一句话重排这份方案", icon = Icons.Rounded.AutoAwesome,
                        subtitle = "说一句想怎么调，AI 用现有栏目重排段落",
                        onClick = { showAi = true },
                        help = "用一句话说你想怎么调，AI 会用现有栏目重排段落；结果先写进编辑器，点「保存」才生效",
                    )
                }
            }
            YsCard {
                if (showAi) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("一句话重排这份方案", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                    YsHelpTip("用一句话说你想怎么调，AI 会用现有栏目重排段落；结果先写进编辑器，点「保存」才生效")
                    TextAction("收起", { showAi = false })
                }
                InField("比如：晚上 40 分钟，轻松一点，少讲知识多讲故事") {
                    YsField(value = aiLine, onValueChange = { aiLine = it }, placeholder = "")
                }
                YsSecondaryButton(
                    if (st.busy) "AI 正在重排…" else "AI 重排",
                    { vm.aiArrange(aiLine) },
                    enabled = aiLine.isNotBlank() && !st.busy,
                    icon = Icons.Rounded.AutoAwesome,
                    modifier = Modifier.fillMaxWidth(),
                    fill = true,
                )
                }
                HorizontalDivider(color = LineSubtle)
                InField("方案名称") { YsField(value = st.name, onValueChange = vm::setName, placeholder = "") }
                InField("一句话描述（可选）") { YsField(value = st.description, onValueChange = vm::setDescription, placeholder = "") }
            }
            YsCard {
                Text("语速 " + "%.2f".format(st.speed) + "×", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("0.7×", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // 0.7–1.4 与播放器变速范围一致（ADR 0023：语速走 Media3 变速），此前编辑器只给到 1.3
                    YsStyledSlider(value = st.speed, onValueChange = vm::setSpeed, valueRange = 0.7f..1.4f, steps = 13, modifier = Modifier.weight(1f))
                    Text("1.4×", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownField(
                    label = "默认音色（可选）", selected = st.defaultVoiceId?.let { id -> voices.firstOrNull { it.id == id }?.displayName },
                    options = voices.map { it.id to it.displayName }, onSelect = vm::setDefaultVoice, allowClear = true,
                )
            }
            YsCard {
                // 高级项折叠：整行可点，chevron 随展开切换
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("高级", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    YsHelpTip("设置本方案默认的 AI 比例与新鲜度，不填则跟随全局默认")
                    Spacer(Modifier.width(8.dp))
                    YsIconButton(if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = if (showAdvanced) "收起高级" else "展开高级", onClick = { showAdvanced = !showAdvanced }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (showAdvanced) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (st.defaultAiRatio == null) "AI 比例：跟随全局默认" else "AI 比例 " + st.defaultAiRatio + "%", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextAction("恢复默认", { vm.setDefaultAiRatio(null) })
                    }
                    YsStyledSlider(value = (st.defaultAiRatio ?: 60).toFloat(), onValueChange = { vm.setDefaultAiRatio(it.roundToInt()) }, valueRange = 0f..100f)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (st.defaultFreshness == null) "新鲜度：跟随全局默认" else "新鲜度 " + st.defaultFreshness + "%", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextAction("恢复默认", { vm.setDefaultFreshness(null) })
                    }
                    YsStyledSlider(value = (st.defaultFreshness ?: 70).toFloat(), onValueChange = { vm.setDefaultFreshness(it.roundToInt()) }, valueRange = 0f..100f)
                }
            }
            YsSectionLabel("栏目顺序", help = "长按栏目左侧手柄拖动，可调整播放顺序")
            val segments = st.segments
            reorderableList(items = segments, onMove = vm::moveSegment) { index, seg ->
                YsCard(contentPadding = 10.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DragHandle(index, seg.id)
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text((index + 1).toString() + ". " + segmentTitle(seg, categoryNames), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                            Text(segmentDetails(seg).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider(color = LineSubtle, modifier = Modifier.padding(start = 44.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        // 说「这一段」而不是「栏目」：编辑 / 复制 / 删的是方案里的段，栏目本身不动（与栏目管理页区分）
                        if (seg.kind == SegmentKind.SPEECH) YsIconButton(Icons.Rounded.PlayArrow, contentDescription = "试听这一段", onClick = { vm.previewSegment(seg, now = false) }, tint = GoldPrimary)
                        YsIconButton(Icons.Rounded.Edit, contentDescription = "编辑这一段", onClick = { editingIndex = index }, tint = GoldPrimary)
                        YsIconButton(Icons.Rounded.ContentCopy, contentDescription = "复制这一段", onClick = { vm.duplicateSegment(index) }, tint = GoldPrimary)
                        YsIconButton(Icons.Rounded.Delete, contentDescription = "删除这一段", onClick = { confirmRemove = index }, tint = Danger)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                YsSecondaryButton("添加栏目", { vm.addSegment(); editingIndex = segments.size }, icon = Icons.Rounded.Add, modifier = Modifier.weight(1.2f), fill = true)
                // 之前两个按钮都是加讲说段，音乐 / 留白段只能进编辑页改类型才能得到
                YsSecondaryButton("音乐段", { vm.addSegment(com.yousheng.live.core.model.SegmentKind.MUSIC); editingIndex = segments.size }, modifier = Modifier.weight(0.8f), fill = true)
                YsSecondaryButton("留白段", { vm.addSegment(com.yousheng.live.core.model.SegmentKind.SILENCE); editingIndex = segments.size }, modifier = Modifier.weight(0.8f), fill = true)
                confirmRemove?.let { i ->
                    com.yousheng.live.ui.components.YsConfirmDialog(
                        title = "删除第 " + (i + 1) + " 段？", text = "只从这份方案里拿掉这一段（保存后才生效），栏目与素材本身不动。",
                        onConfirm = { confirmRemove = null; vm.removeSegment(i) }, onDismiss = { confirmRemove = null },
                    )
                }
            }
            if (st.revisions.isNotEmpty()) {
                YsSectionLabel("历史版本")
                YsCard { YsRows {
                    st.revisions.forEachIndexed { i, r ->
                        YsRow(
                            title = "版本 " + r.revision + " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(r.savedAt)),
                            subtitle = r.reason,
                            trailing = if (i == 0) ({ TextAction("撤销到这版", { vm.undo() }) }) else null,
                        )
                    }
                } }
            }
        }
    }
    editingIndex?.let { i ->
        st.segments.getOrNull(i)?.let { seg ->
            SegmentEditorDialog(
                initial = seg, categoryNames = categoryNames, allTags = allTags, voices = voices,
                onDismiss = { editingIndex = null },
                onSave = { vm.updateSegment(i, it); editingIndex = null },
            )
        }
    }
    if (confirmBack) {
        AlertDialog(
            onDismissRequest = { confirmBack = false },
            title = { Text("放弃未保存的修改？") },
            confirmButton = { TextAction("放弃", { confirmBack = false; onBack() }, danger = true) },
            dismissButton = { TextAction("继续编辑", { confirmBack = false }) },
        )
    }
}

private fun segmentTitle(seg: ProgramSegment, names: Map<String, String>): String = when (seg.kind) {
    SegmentKind.SPEECH -> (names[seg.categoryId] ?: seg.categoryId) + if (seg.unit == SegmentUnit.MINUTES) " " + seg.value + " 分钟" else " ×" + seg.value
    SegmentKind.MUSIC -> "音乐 " + seg.value + " 分钟"
    SegmentKind.SILENCE -> "留白 " + seg.value + " 分钟"
}

/** 栏目卡第二行：顺序模式 / 间隔 / 标签 / AI 比例 / 新鲜度 / 时间段（音乐与留白只写类型） */
private fun segmentDetails(seg: ProgramSegment): List<String> = buildList {
    if (seg.kind == SegmentKind.SPEECH) {
        add(when (seg.orderMode) { OrderMode.LOOP -> "顺序循环"; OrderMode.RANDOM -> "随机"; OrderMode.SMART -> "智能" })
        if (seg.gapSeconds > 0) add("间隔 " + seg.gapSeconds + " 秒")
        if (seg.tagFilter.isNotEmpty()) add("标签 " + seg.tagFilter.joinToString("/"))
        if (seg.aiRatio != null) add("AI " + seg.aiRatio + "%")
        if (seg.freshness != null) add("新鲜 " + seg.freshness + "%")
        if (seg.allowedStartMinutes != null && seg.allowedEndMinutes != null) add(clock(seg.allowedStartMinutes) + "–" + clock(seg.allowedEndMinutes))
    } else add(if (seg.kind == SegmentKind.MUSIC) "背景音乐" else "静音留白")
}

private fun clock(minutes: Int): String = "%02d:%02d".format(minutes / 60, minutes % 60)

/** 可拖动排序的列表：每项通过 onSizeChanged 记录高度，拖动手柄累计位移超过半个条目就交换。 */
@Composable
private fun <T> reorderableList(items: List<T>, onMove: (Int, Int) -> Unit, itemContent: @Composable (Int, T) -> Unit) {
    val heights = remember { mutableStateMapOf<Int, Int>() }
    val density = LocalDensity.current
    val dragState = remember { DragState(heights) }
    dragState.onMove = { from, to -> onMove(from, to) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEachIndexed { index, item ->
            Box(
                Modifier.graphicsLayer { translationY = if (dragState.draggingIndex == index) dragState.offset else 0f }
                    .zIndex(if (dragState.draggingIndex == index) 1f else 0f)
                    .onSizeChanged { if (dragState.draggingIndex != index) heights[index] = it.height },
            ) {
                CompositionLocalProvider(LocalDragState provides dragState) { itemContent(index, item) }
            }
        }
    }
}

/** 拖动状态：draggingIndex 对应的条目随 offset 平移；累计位移超过半个条目高度就与相邻条目交换。 */
private class DragState(val heights: MutableMap<Int, Int>) {
    var draggingIndex by mutableIntStateOf(-1)
    var offset by mutableFloatStateOf(0f)
    var onMove: (Int, Int) -> Unit = { _, _ -> }
    fun start(index: Int) { draggingIndex = index; offset = 0f }
    fun end() { draggingIndex = -1; offset = 0f }
    fun drag(delta: Float) {
        offset += delta
        val from = draggingIndex
        val h = heights[from] ?: return
        while (abs(offset) > h / 2f) {
            val dir = sign(offset).toInt()
            val to = from + dir
            if (to < 0 || !heights.containsKey(to)) { offset = 0f; break }
            onMove(from, to)
            draggingIndex = to
            offset -= h * dir
            return
        }
    }
}

private val LocalDragState = compositionLocalOf<DragState?> { null }

/** 44dp 拖动手柄：长按后上下拖动排序。 */
@Composable
private fun DragHandle(index: Int, key: String) {
    val ds = LocalDragState.current
    Icon(
        Icons.Rounded.DragHandle, contentDescription = "拖动排序", tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(4.dp)
            .pointerInput(key) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { ds?.start(index) },
                    onDragEnd = { ds?.end() },
                    onDragCancel = { ds?.end() },
                    onDrag = { change, amount -> change.consume(); ds?.drag(amount.y) },
                )
            },
    )
}