package com.yousheng.live.feature.studio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.GenerationJob
import com.yousheng.live.core.model.GenerationMode
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.ProductionStatus
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.SegmentUnit
import com.yousheng.live.feature.plan.DropdownField
import com.yousheng.live.feature.plan.InField
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.engine.ai.CreativeAssistant
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsEmpty
import com.yousheng.live.ui.components.YsEmptyGuide
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsRows
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.theme.YsSerif
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.components.YsSwitchRow
import com.yousheng.live.ui.components.clickableNoRipple
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldPrimary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val MODE_LABELS = listOf(GenerationMode.MANUAL to "自定义", GenerationMode.THEME to "换个主题", GenerationMode.FRESH to "今日全新", GenerationMode.LIGHT to "轻量焕新")

/** AI 创作室（F-12/F-13/F-14）：五张功能卡 + 生成任务 / 待审核 / 最近调用三组列表。 */
@Composable
fun StudioScreen(onBack: () -> Unit, onOpenSettings: () -> Unit, vm: StudioViewModel = viewModel(factory = StudioViewModel.factory())) {
    val jobs by vm.jobs.collectAsStateWithLifecycle()
    val unreviewed by vm.unreviewed.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val configured by vm.configured.collectAsStateWithLifecycle()
    val autoReview by vm.autoReview.collectAsStateWithLifecycle()
    val callLog by vm.callLog.collectAsStateWithLifecycle()
    val todayTokens by vm.todayTokens.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val draft by vm.planDraft.collectAsStateWithLifecycle()
    val catDrafts by vm.categoryDrafts.collectAsStateWithLifecycle()
    val story by vm.workStory.collectAsStateWithLifecycle()
    val today by vm.todayTheme.collectAsStateWithLifecycle()
    val styles by vm.styles.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }

    var mode by rememberSaveable { mutableStateOf(GenerationMode.MANUAL.name) }
    var categoryId by rememberSaveable { mutableStateOf("") }
    var theme by rememberSaveable { mutableStateOf("") }
    var goal by rememberSaveable { mutableStateOf("") }
    var features by rememberSaveable { mutableStateOf("") }
    var count by rememberSaveable { mutableStateOf("3") }
    var style by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var rewriteCount by rememberSaveable { mutableStateOf("5") }

    YsScaffold(
        title = "AI 创作室",
        onBack = onBack,
        actions = { TextAction("AI 设置", onOpenSettings) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                YsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("生成内容", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                        if (!configured) Text("未配置 AI 服务", color = Danger, style = MaterialTheme.typography.labelSmall)
                        else Text("今日 " + todayTokens + " tokens", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ModePills(mode) { mode = it }
                    TodayThemeBlock(
                        dateLine = vm.todayLine, today = today, busy = busy,
                        onPropose = { vm.proposeTodayTheme() },
                        onUse = { t ->
                            mode = GenerationMode.THEME.name; theme = t.theme; goal = t.goal
                            vm.generate(StudioViewModel.Form(GenerationMode.THEME, categoryId, t.theme, t.goal, count.toIntOrNull()?.coerceIn(1, 20) ?: 3, style))
                        },
                        onDiscard = { vm.discardTodayTheme() },
                    )
                    DropdownField(

                        label = "栏目", selected = categoryId.ifBlank { null }, options = categories.map { it.id to it.name },
                        onSelect = { categoryId = it ?: "" }, placeholder = "选择栏目",
                    )
                    InField("主题（如：选材的经验）") { YsField(value = theme, onValueChange = { theme = it }, placeholder = "") }
                    InField("目标 / 想表达什么（可选）") { YsField(value = goal, onValueChange = { goal = it }, placeholder = "") }
                    InField("风格（如：聊天感、温暖）") { YsField(value = style, onValueChange = { style = it }, placeholder = "") }
                    InField("条数", Modifier.width(140.dp)) { YsField(value = count, onValueChange = { count = it.filter(Char::isDigit).take(2) }, placeholder = "") }
                    YsSwitchRow("生成后自动入库", help = "默认开：写好的直接入库可播；关掉则进「待审核」，确认后才播", checked = autoReview, onChange = { on -> vm.setAutoReview(on) })
                    YsPrimaryButton(if (busy) "生成中…" else "开始生成", {
                        vm.generate(StudioViewModel.Form(GenerationMode.valueOf(mode), categoryId, theme, goal, count.toIntOrNull()?.coerceIn(1, 20) ?: 3, style))
                    }, enabled = !busy && configured)
                }
            }
            item {
                // 解读式改写（用户 2026-12-19 方向调整）：不是朗读，让 AI 像解读主播一样讲现有的原创/导入素材
                YsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("解读式改写", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                        YsHelpTip("沿用上方栏目与风格，把还没解读过的素材逐条写成解读式播讲稿（开场拉人、联系生活、关键句嵌入、情感与断句标注）；产物为新素材，审核后进素材池，原作保留。")
                    }
                    if (styles.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            styles.take(4).forEach { s -> YsPill(s, style == s, { style = if (style == s) "" else s }) }
                        }
                    } else Text("还没有解读风格：到「主播知识库 → 解读风格」添加，或先用默认栏目策略", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                        InField("改写条数", Modifier.weight(1f)) { YsField(value = rewriteCount, onValueChange = { rewriteCount = it.filter(Char::isDigit).take(2) }, placeholder = "") }
                        YsPrimaryButton(if (busy) "处理中…" else "开始改写", { vm.rewrite(categoryId, rewriteCount.toIntOrNull() ?: 5, style) }, enabled = !busy && configured && categoryId.isNotBlank(), modifier = Modifier.weight(1f))
                    }
                }
            }
            item {
                YsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("生成方案", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                        YsHelpTip("按上方的主题 / 目标编排一组栏目，生成草案；保存后才进方案库")
                    }
                    YsPrimaryButton("生成方案草案", { vm.generatePlan(theme, goal) }, enabled = !busy && configured)
                    draft?.let { d ->
                        Column(Modifier.fillMaxWidth().startBar(GoldPrimary).padding(start = 14.dp, top = 6.dp)) {
                            Text("「" + d.name + "」", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium))
                            Text(d.description, style = MaterialTheme.typography.bodySmall.copy(lineHeight = 22.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                            d.segments.forEachIndexed { i, seg ->
                                val catName = categories.firstOrNull { it.id == seg.categoryId }?.name ?: seg.categoryId
                                Column(Modifier.padding(vertical = 8.dp)) {
                                    Text((i + 1).toString() + ". " + catName, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                                    Text(segmentSummary(seg), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                }
                                if (i < d.segments.lastIndex) HorizontalDivider(color = LineSubtle)
                            }
                            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                YsSecondaryButton("保存到方案库", { vm.savePlan() }, modifier = Modifier.weight(1f), fill = true)
                                YsSecondaryButton("丢弃", { vm.discardPlan() }, modifier = Modifier.weight(1f), fill = true)
                            }
                        }
                    }
                }
            }
            item {
                // 风格扩展：AI 建议新栏目，主播确认后加入栏目库
                YsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("风格扩展", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                        YsHelpTip("AI 参考已有栏目与主题建议 3 个新栏目；确认后才加入栏目库，不会自动生成内容")
                    }
                    YsPrimaryButton("建议新栏目", { vm.suggestCategories(theme) }, enabled = !busy && configured)
                    catDrafts.forEach { d ->
                        Row(Modifier.fillMaxWidth().startBar(LineSubtle).padding(start = 14.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.Bottom) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    buildAnnotatedString {
                                        append(d.name)
                                        withStyle(SpanStyle(color = GoldPrimary, fontSize = 12.sp)) { append(" · " + d.style) }
                                    },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                )
                                Text(d.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, end = 8.dp))
                            }
                            TextAction("加入栏目", { vm.addCategory(d) })
                        }
                    }
                }
            }
            item {
                // 作品故事 / 取名（PRD「作品图片 → 作品故事」）
                YsCard {
                    Text("作品故事 / 取名", style = YsCardTitleStyle())
                    InField("作品特点（材质、工序、寓意…一两句）") {
                        YsField(value = features, onValueChange = { features = it }, placeholder = "", singleLine = false, maxLines = 6)
                    }
                    YsPrimaryButton("生成名字与故事", { vm.generateWorkStory(features) }, enabled = !busy && configured)
                    story?.let { w ->
                        Column(Modifier.fillMaxWidth().startBar(GoldPrimary).padding(start = 14.dp, top = 6.dp)) {
                            w.names.forEach { Text("「" + it.name + "」" + it.meaning, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium)) }
                            Text(w.story, style = MaterialTheme.typography.bodySmall.copy(lineHeight = 22.sp), color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 6.dp))
                            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                w.names.forEach { n -> YsSecondaryButton("存为「" + n.name + "」", { vm.saveWorkStory(n.name) }) }
                            }
                        }
                    }
                }
            }

            item { YsSectionLabel("生成任务") }
            if (jobs.isEmpty()) item { YsEmptyGuide("还没有生成任务", "点上面的功能卡发起一次：写好的按「自动入库」开关直接入库可播，关掉开关则先进「待审核」。") }
            else item {
                YsRows {
                    jobs.forEachIndexed { i, j ->
                        JobRow(j, onCancel = { vm.cancel(j.id) }, onRetry = { vm.retry(j.id) })
                        if (i < jobs.lastIndex) HorizontalDivider(color = LineSubtle)
                    }
                }
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    YsSectionLabel("待审核（" + unreviewed.size + "）", modifier = Modifier.weight(1f))
                    if (unreviewed.isNotEmpty()) {
                        TextAction("全选", { selected = unreviewed.map { it.id }.toSet() })
                        TextAction("清空", { selected = emptySet() })
                    }
                }
            }
            if (unreviewed.isNotEmpty()) {
                item {
                    YsRows {
                        unreviewed.forEachIndexed { i, m ->
                            UnreviewedRow(
                                m, categoryName = categories.firstOrNull { it.id == m.categoryId }?.name ?: m.categoryId, checked = m.id in selected,
                                onCheck = { on -> selected = if (on) selected + m.id else selected - m.id }, onPlay = { vm.play(m) },
                            )
                            if (i < unreviewed.lastIndex) HorizontalDivider(color = LineSubtle)
                        }
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        YsPrimaryButton("入库 (" + selected.size + ")", { vm.approve(selected.toList()); selected = emptySet() }, enabled = selected.isNotEmpty(), fill = false)
                        YsSecondaryButton("拒绝", { vm.reject(selected.toList()); selected = emptySet() }, enabled = selected.isNotEmpty())
                    }
                }
            }

            item { YsSectionLabel("最近调用") }
            if (callLog.isEmpty()) item { YsEmpty("还没有调用记录") }
            else item {
                YsRows {
                    callLog.forEachIndexed { i, c ->
                        CallRow(c)
                        if (i < callLog.lastIndex) HorizontalDivider(color = LineSubtle)
                    }
                }
            }
        }
    }
}

/** 设计稿 .draft / .sug：左侧 2dp 竖线的引用块。 */
private fun Modifier.startBar(color: Color): Modifier = drawBehind { drawRect(color, size = Size(2.dp.toPx(), size.height)) }

private fun segmentSummary(seg: ProgramSegment): String =
    (if (seg.unit == SegmentUnit.MINUTES) seg.value.toString() + " 分钟" else seg.value.toString() + " 条") + (if (seg.gapSeconds > 0) " · 间隔 " + seg.gapSeconds + " 秒" else "")

@Composable
private fun ModePills(mode: String, onPick: (String) -> Unit) {

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((m, label) in MODE_LABELS) YsPill(label, mode == m.name, { onPick(m.name) })
    }
}

/** 今日主题（PRD 特色功能）：按日期 / 档案 / 最近讲过的内容定选题；确认后用「换个主题」模式生成到未审核。 */
@Composable
private fun TodayThemeBlock(dateLine: String, today: CreativeAssistant.TodayTheme?, busy: Boolean, onPropose: () -> Unit, onUse: (CreativeAssistant.TodayTheme) -> Unit, onDiscard: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("今日主题 · " + dateLine, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextAction(if (busy) "选题中…" else if (today == null) "AI 选题" else "换一个", onPropose)
        }
        if (today != null) {
            Text(today.theme, style = MaterialTheme.typography.titleMedium, fontFamily = YsSerif)
            if (today.reason.isNotBlank()) Text(today.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (today.goal.isNotBlank()) Text("想让大家：" + today.goal, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                YsSecondaryButton("按这个主题生成", { onUse(today) }, enabled = !busy)
                TextAction("不用了", onDiscard)
            }
        }
    }
}

/** 设计稿 .row.job：标题行（模式 · 状态 · 进度，按状态着色）+ 详情/时间 + 取消 / 重试。 */

@Composable
private fun JobRow(j: GenerationJob, onCancel: () -> Unit, onRetry: () -> Unit) {
    val statusColor = when (j.status) {
        ProductionStatus.FAILED, ProductionStatus.CANCELLED -> Danger
        ProductionStatus.AUDIO_READY, ProductionStatus.TEXT_READY -> GoldPrimary
        else -> MaterialTheme.colorScheme.onSurface
    }
    val detail = listOf(j.categoryId, j.theme, j.goal).filter { it.isNotBlank() }.joinToString(" / ")
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                modeLabel(j.mode) + " · " + statusLabel(j.status) + " · " + j.gotCount + "/" + j.requestedCount + " 条",
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = statusColor,
            )
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(fmtTime(j.updatedAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
            }
            j.message?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
        }
        if (j.status == ProductionStatus.GENERATING || j.status == ProductionStatus.REVIEWING) TextAction("取消", onCancel, danger = true)
        if (j.status == ProductionStatus.FAILED || j.status == ProductionStatus.CANCELLED) TextAction("重试", onRetry)
    }
}

/** 设计稿 .row.unrev：复选 + 标题/「栏目 · 文本 N 字」+ 试听图标。 */
@Composable
private fun UnreviewedRow(m: Material, categoryName: String, checked: Boolean, onCheck: (Boolean) -> Unit, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onCheck)
        Column(Modifier.weight(1f).clickableNoRipple(onPlay).padding(start = 4.dp)) {
            Text(m.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(categoryName + " · 文本 " + (m.speechText ?: m.displayText ?: "").length + " 字", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        }
        YsIconButton(Icons.Outlined.PlayArrow, "试听", onPlay, tint = GoldPrimary)
    }
}

/** 设计稿 .row.call：「时间  用途  模型」+ tok / 耗时（失败红字）。 */
@Composable
private fun CallRow(c: AiCallLog) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(fmtTime(c.at) + "  " + c.purpose + "  " + c.model, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (if (c.ok) "✓ " else "✗ ") + (c.promptTokens + c.completionTokens) + " tok · " + c.latencyMs + " ms",
                style = MaterialTheme.typography.labelSmall, color = if (c.ok) MaterialTheme.colorScheme.onSurfaceVariant else Danger, modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

private fun modeLabel(m: GenerationMode) = when (m) {
    GenerationMode.MANUAL -> "自定义"; GenerationMode.THEME -> "换主题"; GenerationMode.FRESH -> "今日全新"
    GenerationMode.LIGHT -> "轻量焕新"; GenerationMode.REPLENISH -> "补货"; GenerationMode.REWRITE -> "解读式改写"
}
private fun statusLabel(s: ProductionStatus) = when (s) {
    ProductionStatus.PENDING -> "等待"; ProductionStatus.GENERATING -> "生成中"; ProductionStatus.REVIEWING -> "审核中"
    ProductionStatus.TEXT_READY -> "文本就绪"; ProductionStatus.SYNTHESIZING -> "合成中"; ProductionStatus.AUDIO_READY -> "音频就绪"
    ProductionStatus.FAILED -> "失败"; ProductionStatus.CANCELLED -> "已取消"
}
private fun fmtTime(at: Long) = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(at))