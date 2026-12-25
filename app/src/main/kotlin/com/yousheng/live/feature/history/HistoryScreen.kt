package com.yousheng.live.feature.history

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.HistoryEdu
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.unit.sp
import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.engine.command.Command
import com.yousheng.live.feature.playback.PlaybackLink
import kotlinx.coroutines.launch
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.core.model.PlayEvent
import com.yousheng.live.core.model.PlayEventType
import com.yousheng.live.core.model.SkipReason
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsDialogProps
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.clickableNoRipple
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsEmpty
import com.yousheng.live.ui.components.YsEmptyGuide
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsRows
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.components.YsShape
import com.yousheng.live.ui.components.YsStatusPill
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ListPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 72.dp)

/** 播放历史 / 复盘：会话列表卡片，点开看统计、手工录入的平台数据与时间轴。 */
@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
fun HistoryScreen(onBack: () -> Unit, onOpenHome: () -> Unit = {}, onEditMaterial: (String) -> Unit = {}, vm: HistoryViewModel = viewModel(factory = HistoryViewModel.factory())) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val sessionTotal by vm.sessionTotal.collectAsStateWithLifecycle()
    val planNames by vm.planNames.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val detail by vm.detail.collectAsStateWithLifecycle()
    // 会话复盘是页内二级视图：系统返回先回到列表，与顶栏箭头一致（第二十轮）
    BackHandler(enabled = selected != null) { vm.select(null) }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }
    val cs = MaterialTheme.colorScheme

    YsScaffold(
        title = if (selected == null) "播放历史 / 复盘" else "会话复盘",
        onBack = { if (selected == null) onBack() else vm.select(null) },
        actions = { if (selected != null) TextAction("列表", { vm.select(null) }) else YsHelpTip("本地自动记录每次开始/结束、跳过、收藏与接管；平台数据需手工录入，没有观众数据时只展示播放质量") },
    ) { padding ->
        if (selected == null) {
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = ListPadding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (sessions.isEmpty()) item {
                    YsEmptyGuide("还没有播放记录", "在首页点「开始」播一次，这里就会记下每次开始/结束、跳过、收藏与人工接管；复盘时按方案看时长和跳过率。", icon = Icons.Rounded.HistoryEdu, primary = "去首页" to onOpenHome)
                }
                items(sessions, key = { it.id }) { s ->
                    // 设计稿 .sess：纵向 14 / 横向 18
                    YsCard(Modifier.clip(YsShape.Card).clickableNoRipple { vm.select(s.id) }, contentPadding = 14.dp) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text((planNames[s.planId] ?: s.planId) + " · " + stateLabel(s.state), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    // 同一天只写一次日期；暂停 / 接管中未结束的场次不叫「进行中」
                                    fmt.format(Date(s.startedAt)) + (s.endedAt?.let {
                                        val day = SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(it)) == SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(s.startedAt))
                                        " → " + (if (day) SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(it)) else fmt.format(Date(it))) + "（" + ((it - s.startedAt).coerceAtLeast(0L) / 60000) + " 分钟）"
                                    } ?: if (s.state == SessionState.PLAYING) "（进行中）" else "（未结束）"),
                                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                if (sessions.isNotEmpty() && sessions.size < sessionTotal) item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        TextAction("加载更多（还有 " + (sessionTotal - sessions.size) + " 场）", { vm.loadMoreSessions() })
                    }
                }
            }
        } else {
            val d = detail
            // 时间轴一次最多画 40 条，长会话点「显示更多」再续；统计仍按整场事件算
            var shownEvents by remember(selected) { mutableStateOf(40) }
    var metricToDelete by remember { mutableStateOf<Long?>(null) }
    var eventTarget by remember { mutableStateOf<PlayEvent?>(null) }
            // 弹层必须放在 LazyColumn 外：它原本写在首个 item 里，统计卡滚出屏幕时该 item 被回收，点时间轴行什么都不出来（第二十轮）
            Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = ListPadding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item {
                    val s = d?.summary
                    YsCard {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Stat("播出", s?.played ?: 0, Modifier.weight(1f))
                            Stat("跳过", s?.skipped ?: 0, Modifier.weight(1f))
                            Stat("收藏", s?.favorites ?: 0, Modifier.weight(1f))
                            Stat("接管", s?.takeovers ?: 0, Modifier.weight(1f))
                            Stat("重复", s?.repeated ?: 0, Modifier.weight(1f))
                        }
                    }
                }
                item {
                    var show by remember { mutableStateOf(false) }
                    YsCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("平台数据", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                            YsHelpTip("平台在线/点赞/评论需手工录入；没有观众数据时只展示播放质量")
                            TextAction("录入一条", { show = true })
                        }
                    }
                    if (show) MetricDialog(onDismiss = { show = false }) { v, l, c, n -> vm.addMetric(selected!!, v, l, c, n); show = false }
                    metricToDelete?.let { id ->
                        com.yousheng.live.ui.components.YsConfirmDialog(
                            title = "删除这条平台数据？", text = "手工录入的在线 / 点赞 / 评论记录删掉就没了。",
                            onConfirm = { metricToDelete = null; vm.deleteMetric(id) }, onDismiss = { metricToDelete = null },
                        )
                    }
                }
                items(d?.metrics.orEmpty(), key = { "m" + it.id }) { m ->
                    YsCard {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            // 设计稿 .metric p：标签（在线/点赞/评论）用弱化色，数值用正文色
                            Text(
                                buildAnnotatedString {
                                    append(fmt.format(Date(m.at)) + "  ")
                                    withStyle(SpanStyle(color = cs.onSurfaceVariant)) { append("在线 ") }
                                    append(m.viewers.toString()); append("  ")
                                    withStyle(SpanStyle(color = cs.onSurfaceVariant)) { append("点赞 ") }
                                    append(m.likes.toString()); append("  ")
                                    withStyle(SpanStyle(color = cs.onSurfaceVariant)) { append("评论 ") }
                                    append(m.comments.toString())
                                    if (m.note.isNotBlank()) { append("  "); append(m.note) }
                                },
                                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                            )
                            TextAction("删除", { metricToDelete = m.id }, danger = true)
                        }
                    }
                }
                item { YsSectionLabel("时间轴") }
                item {
                    val events = d?.events.orEmpty()
                    YsRows {
                        events.take(shownEvents).forEachIndexed { i, ev ->
                            if (i > 0) Hairline()
                            EventRow(ev, d?.titles.orEmpty(), fmt, onClick = if (ev.materialId != null) ({ eventTarget = ev }) else null)
                        }
                    }
                }
                if (d != null && d.events.size > shownEvents) item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        TextAction("显示更多（还有 " + (d.events.size - shownEvents) + " 条）", { shownEvents += 40 })
                    }
                }
            }
            // 时间轴行点开：对这条素材 重播 / 收藏 / 本场不再播 / 去编辑（闭环审计 A③）
                    val target = eventTarget?.materialId?.let { id -> id to (d?.titles?.get(id) ?: "这条内容") }
                    if (target != null) {
                        val (mid, title) = target
                        val fav = mid in d?.favorites.orEmpty()
                        val ctx = LocalContext.current
                        val scope = rememberCoroutineScope()
                        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        val run: (CommandAction, Map<String, String>) -> Unit = { a, args ->
                            scope.launch { PlaybackLink.send(ctx, Command(a, CommandSource.UI, ApplyMode.NOW, args)); eventTarget = null }
                        }
                        ModalBottomSheet(onDismissRequest = { eventTarget = null }, sheetState = sheet) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(title, style = MaterialTheme.typography.titleMedium)
                                Text("这条记录对应的素材可以马上重播、收藏，或让它本场不再出现", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(10.dp))
                                YsRow("重播这条", icon = Icons.Rounded.Replay, subtitle = "立即结束当前内容并播这条", showChevron = false, onClick = { run(CommandAction.PLAY_MATERIALS, mapOf("ids" to mid)) })
                                YsRow(if (fav) "取消收藏" else "收藏", icon = if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, subtitle = if (fav) "取消后不再优先排进节目" else "收藏的素材优先排进节目", showChevron = false, onClick = { run(CommandAction.FAVORITE_CURRENT, mapOf("materialId" to mid, "value" to (!fav).toString())) })
                                YsRow("本场不再播放", icon = Icons.Rounded.Block, subtitle = "跳过它，下一场恢复", showChevron = false, onClick = { run(CommandAction.BLOCK_CURRENT, mapOf("materialId" to mid, "sessionOnly" to "true")) })
                                YsRow("编辑素材", icon = Icons.Rounded.Edit, showChevron = false, onClick = { eventTarget = null; onEditMaterial(mid) })
                            }
                        }
                    }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: Int, modifier: Modifier) {
    Column(modifier) {
        Text(value.toString(), style = MaterialTheme.typography.headlineMedium.copy(fontSize = 32.sp))
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 时间轴行：时间 | 事件类型胶囊（开始/收藏/接管 高亮）| 内容 */
@Composable
private fun EventRow(ev: PlayEvent, titles: Map<String, String>, fmt: SimpleDateFormat, onClick: (() -> Unit)? = null) {
    val what = titles[ev.materialId] ?: ev.note ?: ""
    val live = ev.type == PlayEventType.START || ev.type == PlayEventType.FAVORITE || ev.type == PlayEventType.TAKEOVER_BEGIN
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clip(YsShape.Tile).clickableNoRipple(onClick = onClick) else Modifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(fmt.format(Date(ev.at)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(84.dp))
        Spacer(Modifier.width(10.dp))
        YsStatusPill(if (ev.type == PlayEventType.SKIP) "跳过 · " + skipLabel(ev) else typeLabel(ev.type), live = live)
        Spacer(Modifier.width(10.dp))
        Text(
            if (what.isBlank()) "—" else what,
            style = MaterialTheme.typography.bodyMedium, color = if (what.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun MetricDialog(onDismiss: () -> Unit, onSave: (Int, Int, Int, String) -> Unit) {
    var viewers by remember { mutableStateOf("") }
    var likes by remember { mutableStateOf("") }
    var comments by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    AlertDialog( modifier = Modifier.imePadding(), properties = YsDialogProps,onDismissRequest = onDismiss, title = { Text("录入平台数据") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            YsField(value = viewers, onValueChange = { viewers = it }, placeholder = "在线/观看")
            YsField(value = likes, onValueChange = { likes = it }, placeholder = "点赞")
            YsField(value = comments, onValueChange = { comments = it }, placeholder = "评论")
            YsField(value = note, onValueChange = { note = it }, placeholder = "备注（时段/停留等）", singleLine = false, maxLines = 4)
        }
    }, confirmButton = { TextAction("保存", { onSave(viewers.toIntOrNull() ?: 0, likes.toIntOrNull() ?: 0, comments.toIntOrNull() ?: 0, note) }) }, dismissButton = { TextAction("取消", onDismiss, color = MaterialTheme.colorScheme.onSurface) })
}

/** 行间发丝线（设计稿 .ev 的 border-bottom） */
@Composable
private fun Hairline() = HorizontalDivider(color = LineSubtle, thickness = 1.dp)

private fun skipLabel(ev: PlayEvent): String = ev.reason?.let { r -> runCatching { SkipReason.valueOf(r).label() }.getOrNull() } ?: ev.note ?: "手动换下一条"

private fun typeLabel(t: PlayEventType) = when (t) {
    PlayEventType.START -> "开始"; PlayEventType.COMPLETE -> "播完"; PlayEventType.SKIP -> "跳过"; PlayEventType.FAVORITE -> "收藏"; PlayEventType.UNFAVORITE -> "取消收藏"; PlayEventType.BLOCK -> "屏蔽"
    PlayEventType.TAKEOVER_BEGIN -> "真人接管"; PlayEventType.TAKEOVER_END -> "接管结束"; PlayEventType.PAUSE -> "暂停"; PlayEventType.RESUME -> "继续"
    PlayEventType.PRESET_CHANGE -> "换方案"; PlayEventType.PLAN_EXHAUSTED -> "方案播尽"; PlayEventType.SEGMENT_EXHAUSTED -> "栏目播尽"
}

private fun stateLabel(s: SessionState) = when (s) {
    SessionState.IDLE -> "未开始"; SessionState.PLAYING -> "播放中"; SessionState.PAUSED -> "暂停"; SessionState.TAKEOVER -> "真人接管"
    SessionState.MUSIC_ONLY -> "只听音乐"; SessionState.SILENCE -> "静音"; SessionState.STOPPED -> "已结束"
}
