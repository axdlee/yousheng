package com.yousheng.live.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.db.CategorySkipStat
import com.yousheng.live.core.data.db.SkipReasonStat
import com.yousheng.live.core.model.Material
import com.yousheng.live.engine.preference.PreferenceMath
import com.yousheng.live.engine.scheduler.DEPRIORITIZE_SKIP_RATE
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsEmpty
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.components.YsStatusPill
import com.yousheng.live.ui.theme.GoldPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PrefState(val stats: List<CategorySkipStat>, val names: Map<String, String>, val disliked: List<Material>, val themes: List<Pair<String, Int>>, val skipStats: List<SkipReasonStat>)

/** 智能偏好 / 连续性记忆：只记录收藏、屏蔽、跳过与最近主题，可查看、可重置；不建观众画像。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PreferenceScreen(onBack: () -> Unit) {
    var st by remember { mutableStateOf<PrefState?>(null) }
    var version by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(version) {
        st = withContext(Dispatchers.IO) {
            val db = AppGraph.db
            val stats = db.playEventDao().categorySkipStats()
            val disliked = db.materialDao().byIds(db.playEventDao().repeatedlySkipped(2))
            val recent = db.materialDao().byIds(db.playEventDao().recentCompletes(60).mapNotNull { it.materialId })
            val themes = recent.flatMap { it.tagList }.groupingBy { it }.eachCount().toList().sortedByDescending { it.second }.take(12)
            PrefState(stats, db.categoryDao().all().associate { it.id to it.name }, disliked, themes, db.playEventDao().skipReasonStats())
        }
    }
    val cs = MaterialTheme.colorScheme
    val snackbar = remember { SnackbarHostState() }
    var confirmReset by remember { mutableStateOf<String?>(null) }
    val doReset: (String) -> Unit = { which ->
        confirmReset = null
        scope.launch {
            withContext(Dispatchers.IO) { if (which == "all") AppGraph.db.playEventDao().deleteAll() else AppGraph.db.playEventDao().deleteSkips() }
            version++
            snackbar.showSnackbar(if (which == "all") "已清除全部播放记录，栏目跳过率与「连续被跳过」会重新累计" else "已清除跳过记录，被让位的栏目恢复原来的位置")
        }
    }
    if (confirmReset != null) {
        val all = confirmReset == "all"
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmReset = null },
            title = { Text(if (all) "清除全部播放记录？" else "清除跳过记录？") },
            text = { Text(if (all) "播放历史、会话复盘与平台数据一起清掉，无法恢复；素材、方案与设置不动。" else "只清跳过事件：栏目跳过率归零，「连续被跳过」的素材重新出现；收藏与播放历史保留。") },
            confirmButton = { TextAction("清除", onClick = { doReset(if (all) "all" else "skips") }) },
            dismissButton = { TextAction("取消", onClick = { confirmReset = null }) },
        )
    }

    YsScaffold(title = "智能偏好", onBack = onBack, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        YsScrollColumn(padding) {
            YsSectionLabel("栏目跳过率", help = "跳过率 ≥" + (DEPRIORITIZE_SKIP_RATE * 100).toInt() + "% 的栏目让位，样本 ≥3 条才计。只记录收藏、屏蔽、跳过与最近主题，不建立观众画像")
            val stats = st?.stats?.sortedByDescending { PreferenceMath.skipRate(it.skips, it.total) }
            YsCard {
                if (stats.isNullOrEmpty()) YsEmpty("暂无播放记录")
                stats?.forEachIndexed { i, s ->
                    if (i > 0) Hairline()
                    val rate = PreferenceMath.skipRate(s.skips, s.total)
                    val deprioritized = rate >= DEPRIORITIZE_SKIP_RATE
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(st?.names?.get(s.categoryId) ?: s.categoryId, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                        Text(
                            buildAnnotatedString {
                                append("跳过 " + s.skips + " / " + s.total + "   ")
                                withStyle(SpanStyle(color = if (deprioritized) cs.error else cs.onSurfaceVariant, fontWeight = FontWeight.SemiBold)) { append((rate * 100).toInt().toString() + "%") }
                                if (deprioritized) withStyle(SpanStyle(color = cs.error, fontSize = 12.sp)) { append(" 让位") }
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurfaceVariant),
                        )
                    }
                }
            }
            YsSectionLabel("跳过原因", help = "跳过事件按原因结构化记录：只有手动换下一条 / 被点播打断算观众不爱听，切到只听音乐、留白、屏蔽、缺素材、播放错误都不计入跳过率")
            YsCard {
                val rows = st?.skipStats.orEmpty().sortedByDescending { it.count }
                if (rows.isEmpty()) Text("暂无跳过记录", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                rows.forEach { r ->
                    val name = r.reason?.let { x -> runCatching { com.yousheng.live.core.model.SkipReason.valueOf(x).label() }.getOrNull() } ?: "早期记录（按备注判断）"
                    val sec = r.avgPosMs?.let { "平均听到 " + (it / 1000).toInt() + " 秒" } ?: ""
                    // 名称一行、统计一行：大字号下不再把「平均听到」拆成两行
                    Column(Modifier.padding(vertical = 2.dp)) {
                        Text("· " + name, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                        Text(r.count.toString() + " 次" + if (sec.isNotBlank()) " · " + sec else "", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
            }
            YsSectionLabel("连续被跳过的素材", help = "连续被跳过 2 次的素材已不再出现")
            YsCard {
                st?.disliked?.forEach { m ->
                    Text(buildAnnotatedString { withStyle(SpanStyle(color = GoldPrimary)) { append("· ") }; append(m.title) }, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                }
                if (st?.disliked?.isEmpty() != false) Text("无", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            }
            YsSectionLabel("最近主题")
            YsCard {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    st?.themes?.forEach { (t, n) -> YsStatusPill(t + "×" + n, live = false) }
                    // 没有主题时别留一个空卡片
                    if (st?.themes?.isEmpty() != false) Text("暂无：直播里切换过的主题会记在这里", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
            YsCard {
                Text("重置", style = YsCardTitleStyle())
                // 两钮并排会把「清除全部播放记录」截成省略号，改为上下堆叠各占满行
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    YsSecondaryButton("清除跳过记录", onClick = { confirmReset = "skips" }, fill = true)
                    YsSecondaryButton("清除全部播放记录", onClick = { confirmReset = "all" }, fill = true)
                }
            }
        }
    }
}

/** 行间发丝线（设计稿 .skip-row 的 border-bottom） */
@Composable
private fun Hairline() = HorizontalDivider(color = LineSubtle, thickness = 1.dp)
