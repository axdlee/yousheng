package com.yousheng.live.feature.plan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.core.model.SegmentUnit
import com.yousheng.live.ui.components.YsFab
import com.yousheng.live.ui.components.YsField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.ui.components.YsBrandHeader
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsEmptyGuide
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsStatusPill
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldPrimary

import java.util.Date

/** F-08 方案库（根页）：品牌页头 + 说明段 + 每方案一张卡（标题行 / 状态胶囊 / 摘要 / 缺库存 / 版本 / 播放与编辑）；无库存栏目给修复入口；使用 = 记住并播放/条目结束后切换。 */
@Composable
fun PlanScreen(vm: PlanViewModel = viewModel(factory = PlanViewModel.factory()), onEdit: (String?) -> Unit, onOpenMaterials: (String?) -> Unit, onOpenCategories: () -> Unit = {}, onOpenStudio: () -> Unit = {}, bottomBar: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val rows by vm.rows.collectAsState()
    val playback by PlaybackLink.state.collectAsState()
    var deleteTarget by remember { mutableStateOf<PlanRow?>(null) }
    val active = playback.phase != SessionState.IDLE && playback.phase != SessionState.STOPPED
    val playing = if (active) rows.firstOrNull { it.plan.id == playback.planId } else null
    val idle = !active
    val categoryNames by vm.categoryNames.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.toast.collect { snackbar.showSnackbar(it) } }

    YsScaffold(
        title = "节目编排",
        bottomBar = bottomBar,
        showTopBar = false,
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = { YsFab("新建方案", Icons.Rounded.Add) { onEdit(null) } },
    ) { padding ->
        YsScrollColumn(padding, bottomSpace = 104.dp) {
            YsBrandHeader(
                "节目编排", rows.size.toString() + " 个方案" + (playing?.let { " · 正在播放「" + it.plan.name + "」" } ?: ""),
                actions = {
                    TextAction("栏目", onClick = onOpenCategories)
                    YsHelpTip("每个方案是一组栏目顺序；播放时按方案逐段选材，库存不足自动放宽并说明原因。栏目规则在「栏目」里改。")
                },
            )
            ComposeCard(vm, categoryNames)
            if (rows.isEmpty()) YsEmptyGuide(
                "还没有节目方案", "一份方案就是一整晚的播出顺序：先播哪个栏目、后播哪个。可以让 AI 按一句话编排（上方），或先放入示例方案再改。",
                icon = Icons.Rounded.AutoAwesome,
                primary = "导入示例方案" to { vm.importSample() },
                secondary = "去 AI 创作室" to onOpenStudio,
            )
            rows.forEach { row ->
                val current = active && playback.planId == row.plan.id
                YsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(row.plan.name, style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                        YsIconButton(Icons.Rounded.ContentCopy, contentDescription = "复制方案", onClick = { vm.duplicate(row.plan.id) }, tint = GoldPrimary)
                        if (!row.plan.builtin) YsIconButton(Icons.Rounded.Delete, contentDescription = "删除方案", onClick = { deleteTarget = row }, tint = Danger)
                    }
                    if (row.plan.builtin || current) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (row.plan.builtin) YsStatusPill("内置", live = false)
                            if (current) YsStatusPill(if (playback.phase == SessionState.PLAYING) "播放中" else "已暂停", live = true)
                        }
                    }
                    if (row.plan.description.isNotBlank()) Text(row.plan.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(row.summary, style = MaterialTheme.typography.bodyMedium)
                    row.lowStock.forEach { seg ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("「" + (row.categoryNames[seg.categoryId] ?: seg.categoryId) + "」无可用素材", color = Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextAction("去素材库", { onOpenMaterials(seg.categoryId) })
                        }
                    }
                    // 种子方案带的是固定时间戳（2023-11），不是用户改过的：只标「内置方案」，别显示一个假日期
                    val meta = if (row.plan.updatedAt <= 0) "" else if (row.plan.updatedAt < 1_701_000_000_000L) "内置方案 · 版本 " + row.plan.revision else "版本 " + row.plan.revision + " · " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(Date(row.plan.updatedAt))
                    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // 窄屏放不下两个就上下叠放，不让「使用并播放」省略成「使用并…」
                    // 当前方案：按钮直说「正在使用」并禁用（此前是一颗没有解释的灰「使用并播放」）
                    com.yousheng.live.ui.components.YsButtonRow(
                        left = { m ->
                            val label = when { current -> if (playback.phase == SessionState.PLAYING) "正在播放这份方案" else "正在使用（已暂停）"; idle -> "使用并播放"; else -> "当前条结束后切换" }
                            YsSecondaryButton(label, { vm.usePlan(context, row.plan.id) }, enabled = !current, icon = Icons.Rounded.PlayArrow, modifier = m, fill = true)
                        },
                        right = { m -> YsSecondaryButton("编辑", { onEdit(row.plan.id) }, icon = Icons.Rounded.Edit, modifier = m, fill = true) },
                    )
                }
            }
        }
    }
    deleteTarget?.let { row ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除方案「" + row.plan.name + "」？") },
            text = { Text("只删除方案，不影响素材与历史记录。") },
            confirmButton = { TextAction("删除", { vm.delete(row.plan.id); deleteTarget = null }, danger = true) },
            dismissButton = { TextAction("取消", { deleteTarget = null }) },
        )
    }
}

/** PRD 特色功能「一句话创建节目」：一句话 → AI 用现有栏目编排 → 保存并播放 / 丢弃（按钮说的是什么就做什么，第八轮审计）。 */
@Composable
private fun ComposeCard(vm: PlanViewModel, categoryNames: Map<String, String>) {
    var sentence by remember { mutableStateOf("") }
    val draft by vm.planDraft.collectAsState()
    val composing by vm.composing.collectAsState()
    val context = LocalContext.current
    // 默认折叠成一行：这张卡常驻时占了首屏三分之一，方案列表被挤到下面；有草案 / 正在编排时自动展开（v0.4.4）
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (!expanded && draft == null && !composing) {
        YsCard {
            YsRow(
                title = "一句话创建节目", icon = Icons.Rounded.AutoAwesome,
                subtitle = "说一句今天想怎么听，AI 用已有栏目排一张方案",
                onClick = { expanded = true },
                help = "比如「今天想轻松一点，多讲点故事」。模型只用已有栏目排；满意就「保存并播放」，不满意直接丢弃。",
            )
        }
        return
    }
    YsCard {
        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
            Text("一句话创建节目", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
            if (draft == null && !composing) TextAction("收起", { expanded = false })
        }
        Text("说一句今天想怎么听，比如「今天想轻松一点，多讲点故事」。模型只用已有栏目排一张方案；满意就「保存并播放」，不满意直接丢弃。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        YsField(value = sentence, onValueChange = { sentence = it }, placeholder = "今天想轻松一点，多讲点故事", enabled = draft == null && !composing, singleLine = false, maxLines = 2)
        if (draft == null) {
            YsPrimaryButton(if (composing) "编排中…" else "用这句话编排", { vm.compose(sentence) }, enabled = sentence.isNotBlank() && !composing, icon = Icons.Rounded.AutoAwesome, fill = false)
        } else {
            val d = draft!!
            Text(d.name, style = YsCardTitleStyle())
            if (d.description.isNotBlank()) Text(d.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            d.segments.forEachIndexed { i, seg ->
                val cat = if (seg.kind == SegmentKind.SPEECH) (categoryNames[seg.categoryId] ?: seg.categoryId) + " " else ""
                val amount = if (seg.kind == SegmentKind.MUSIC) "音乐 " + seg.value + " 分钟" else if (seg.kind == SegmentKind.SILENCE) "留白 " + seg.value + " 分钟" else if (seg.unit == SegmentUnit.MINUTES) seg.value.toString() + " 分钟" else seg.value.toString() + " 条"
                Text((i + 1).toString() + "  " + cat + amount, style = MaterialTheme.typography.bodyMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                YsSecondaryButton("保存并播放", { vm.saveDraft(context, preview = true) }, icon = Icons.Rounded.PlayArrow, modifier = Modifier.weight(1f), fill = true)
                YsSecondaryButton("保存", { vm.saveDraft(context, preview = false) }, modifier = Modifier.weight(1f), fill = true)
                TextAction("丢弃", { vm.discardDraft() }, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
