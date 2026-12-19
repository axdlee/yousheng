package com.yousheng.live.feature.plan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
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
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsStatusPill
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldPrimary

import java.util.Date

/** F-08 方案库（根页）：品牌页头 + 说明段 + 每方案一张卡（标题行 / 状态胶囊 / 摘要 / 缺库存 / 版本 / 播放与编辑）；无库存栏目给修复入口；使用 = 记住并播放/条目结束后切换。 */
@Composable
fun PlanScreen(vm: PlanViewModel = viewModel(factory = PlanViewModel.factory()), onEdit: (String?) -> Unit, onOpenMaterials: () -> Unit, bottomBar: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val rows by vm.rows.collectAsState()
    val playback by PlaybackLink.state.collectAsState()
    var deleteTarget by remember { mutableStateOf<PlanRow?>(null) }
    val active = playback.phase != SessionState.IDLE && playback.phase != SessionState.STOPPED
    val playing = if (active) rows.firstOrNull { it.plan.id == playback.planId } else null
    val idle = !active

    YsScaffold(
        title = "节目编排",
        bottomBar = bottomBar,
        showTopBar = false,
        floatingActionButton = { YsPrimaryButton("新建方案", onClick = { onEdit(null) }, icon = Icons.Outlined.Add, fill = false) },
    ) { padding ->
        YsScrollColumn(padding) {
            YsBrandHeader("节目编排", rows.size.toString() + " 个方案" + (playing?.let { " · 正在播放「" + it.plan.name + "」" } ?: ""))
            Text("每个方案是一组栏目顺序；播放时按方案逐段选材，库存不足自动放宽并说明原因。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            rows.forEach { row ->
                val current = active && playback.planId == row.plan.id
                YsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(row.plan.name, style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                        YsIconButton(Icons.Outlined.ContentCopy, contentDescription = "复制方案", onClick = { vm.duplicate(row.plan.id) }, tint = GoldPrimary)
                        if (!row.plan.builtin) YsIconButton(Icons.Outlined.Delete, contentDescription = "删除方案", onClick = { deleteTarget = row }, tint = Danger)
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
                            TextAction("去素材库", onOpenMaterials)
                        }
                    }
                    // 种子方案带的是固定时间戳（2023-11），不是用户改过的：只标「内置方案」，别显示一个假日期
                    val meta = if (row.plan.updatedAt <= 0) "" else if (row.plan.updatedAt < 1_701_000_000_000L) "内置方案 · 版本 " + row.plan.revision else "版本 " + row.plan.revision + " · " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(Date(row.plan.updatedAt))
                    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        YsSecondaryButton(if (idle) "使用并播放" else "当前条结束后切换", { vm.usePlan(context, row.plan.id) }, enabled = !current, icon = Icons.Outlined.PlayArrow, modifier = Modifier.weight(1f), fill = true)
                        YsSecondaryButton("编辑", { onEdit(row.plan.id) }, icon = Icons.Outlined.Edit, modifier = Modifier.weight(1f), fill = true)
                    }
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