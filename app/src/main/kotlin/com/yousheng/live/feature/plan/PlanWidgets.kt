package com.yousheng.live.feature.plan

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.OrderMode
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.core.model.SegmentUnit
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsDialogProps
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsShape
import com.yousheng.live.ui.components.clickableNoRipple
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldPrimary
import kotlin.math.roundToInt

/** 设计稿 .infield：12sp 灰标签在上，输入控件在下（gap 6）。 */
@Composable
internal fun InField(label: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, letterSpacing = 0.7.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.runtime.CompositionLocalProvider(com.yousheng.live.ui.components.LocalYsFieldDesc provides label) { content() }
    }
}

/** 批量合成：只补缺的，还是全部重新合成（换了音色 / 改了多音字规则后用得上）。素材页批量栏与栏目页「合成语音」共用。 */
@Composable
internal fun SynthDialog(count: Int, cached: Int, scope: String = "已选", onDismiss: () -> Unit, onSynth: (force: Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("合成语音 · " + count + " 条") },
        text = { Text(scope + " " + count + " 条，其中 " + cached + " 条已有语音。合成在后台进行，完成后提示。", style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (cached > 0) TextAction("全部重新合成 " + count + " 条", { onSynth(true) }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextAction(if (cached > 0) "只补缺的 " + (count - cached) + " 条" else "开始合成 " + count + " 条", { onSynth(false) }, enabled = cached < count)
            }
        },
        dismissButton = { TextAction("取消", onDismiss, color = MaterialTheme.colorScheme.onSurfaceVariant) },
    )
}

/** 设计稿 .textbtn：44dp 高文字钮，默认金色，danger 红，对话框次要按钮传 onSurface。 */
@Composable
internal fun TextAction(text: String, onClick: () -> Unit, enabled: Boolean = true, danger: Boolean = false, color: Color = GoldPrimary, modifier: Modifier = Modifier) {
    TextButton(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 44.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = if (danger) Danger else color, disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
    ) { Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

/** 设计稿 .slider：3dp 轨（金色进度）+ 18dp 墨白圆滑块，与 YsSliderRow 同款；供需要自定义范围/步进的页面使用。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun YsStyledSlider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0, onValueChangeFinished: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Slider(
        value = value, onValueChange = onValueChange, modifier = modifier.height(44.dp), valueRange = valueRange, steps = steps, onValueChangeFinished = onValueChangeFinished,
        thumb = { Box(Modifier.size(18.dp).shadow(3.dp, CircleShape).background(cs.onSurface, CircleShape)) },
        track = { state ->
            val fraction = if (state.valueRange.endInclusive > state.valueRange.start) ((state.value - state.valueRange.start) / (state.valueRange.endInclusive - state.valueRange.start)) else 0f
            Box(
                Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(cs.surfaceVariant)
                    .drawBehind { drawRect(GoldPrimary, size = size.copy(width = size.width * fraction)) },
            )
        },
    )
}

/** 下拉选择（可选清空）：设计稿 .dd —— 48dp 夜色胶囊，左文字右 chevron，菜单挂在正下方；selected 传显示名或 id 均可。 */
@Composable
fun DropdownField(label: String, selected: String?, options: List<Pair<String, String>>, onSelect: (String?) -> Unit, allowClear: Boolean = false, placeholder: String = "（不指定）") {
    var expanded by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val name = options.firstOrNull { it.first == selected }?.second ?: selected
    InField(label) {
        Box {
            Row(
                Modifier.fillMaxWidth().height(48.dp).clip(YsShape.Pill).background(cs.background).border(1.dp, LineSubtle, YsShape.Pill)
                    .clickableNoRipple { expanded = true }.padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    name ?: placeholder, style = MaterialTheme.typography.bodyLarge, color = if (name == null) cs.onSurfaceVariant else cs.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                if (allowClear) DropdownMenuItem(text = { Text("（不指定）") }, onClick = { onSelect(null); expanded = false })
                for ((id, n) in options) DropdownMenuItem(text = { Text(n) }, onClick = { onSelect(id); expanded = false })
            }
        }
    }
}

/** 栏目编辑：类型、栏目、单位/数量、顺序模式、间隔、音色/音乐提示；高级项默认折叠。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SegmentEditorDialog(
    initial: ProgramSegment,
    categoryNames: Map<String, String>,
    allTags: List<String>,
    voices: List<VoiceProfile>,
    onDismiss: () -> Unit,
    onSave: (ProgramSegment) -> Unit,
) {
    var seg by remember { mutableStateOf(initial) }
    var advanced by remember { mutableStateOf(false) }
    var materials by remember { mutableStateOf<List<Material>>(emptyList()) }
    LaunchedEffect(seg.categoryId) { materials = runCatching { AppGraph.db.materialDao().byCategory(seg.categoryId) }.getOrDefault(emptyList()) }
    val speech = seg.kind == SegmentKind.SPEECH
    AlertDialog(
    modifier = Modifier.imePadding(), properties = YsDialogProps,
        onDismissRequest = onDismiss,
        // 方案里的「段」不是栏目：标题与栏目管理页的「编辑栏目」区分开（v0.4.4）
        title = { Text("编辑这一段") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    YsPill("播讲", speech, { seg = seg.copy(kind = SegmentKind.SPEECH) })
                    YsPill("音乐", seg.kind == SegmentKind.MUSIC, { seg = seg.copy(kind = SegmentKind.MUSIC) })
                    YsPill("留白", seg.kind == SegmentKind.SILENCE, { seg = seg.copy(kind = SegmentKind.SILENCE) })
                }
                if (speech) {
                    DropdownField(
                        label = "栏目", selected = seg.categoryId.takeIf { it.isNotBlank() }?.let { categoryNames[it] ?: it },
                        options = categoryNames.map { (id, n) -> id to n }, onSelect = { seg = seg.copy(categoryId = it ?: "") },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            YsPill("按条数", seg.unit == SegmentUnit.COUNT, { seg = seg.copy(unit = SegmentUnit.COUNT) })
                            YsPill("按分钟", seg.unit == SegmentUnit.MINUTES, { seg = seg.copy(unit = SegmentUnit.MINUTES) })
                        }
                        Text(
                            if (seg.unit == SegmentUnit.COUNT) seg.value.toString() + " 条" else seg.value.toString() + " 分钟",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    YsStyledSlider(
                        value = seg.value.toFloat(), onValueChange = { seg = seg.copy(value = it.roundToInt()) },
                        valueRange = if (seg.unit == SegmentUnit.COUNT) 1f..20f else 1f..60f, steps = if (seg.unit == SegmentUnit.COUNT) 18 else 58,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        YsPill("顺序循环", seg.orderMode == OrderMode.LOOP, { seg = seg.copy(orderMode = OrderMode.LOOP) })
                        YsPill("随机", seg.orderMode == OrderMode.RANDOM, { seg = seg.copy(orderMode = OrderMode.RANDOM) })
                        YsPill("智能（冷却+配额）", seg.orderMode == OrderMode.SMART, { seg = seg.copy(orderMode = OrderMode.SMART) })
                    }
                    Text("条间间隔 " + seg.gapSeconds + " 秒", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    YsStyledSlider(value = seg.gapSeconds.toFloat(), onValueChange = { seg = seg.copy(gapSeconds = it.roundToInt()) }, valueRange = 0f..15f, steps = 14)
                } else {
                    YsStyledSlider(value = seg.value.toFloat(), onValueChange = { seg = seg.copy(value = it.roundToInt()) }, valueRange = 1f..60f, steps = 58)
                    Text(seg.value.toString() + " 分钟", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.End))
                }
                if (speech) {
                    InField("音色提示（可选，如：温柔女声）") {
                        YsField(value = seg.voiceHint ?: "", onValueChange = { seg = seg.copy(voiceHint = it.ifBlank { null }) }, placeholder = "温柔女声")
                    }
                    InField("音乐提示（可选，如：古风）") {
                        YsField(value = seg.musicHint ?: "", onValueChange = { seg = seg.copy(musicHint = it.ifBlank { null }) }, placeholder = "古风")
                    }
                    TextAction(if (advanced) "收起高级" else "高级：标签 / AI 比例 / 新鲜度 / 时间段 / 必播与排除", { advanced = !advanced }, modifier = Modifier.align(Alignment.Start))
                    if (advanced) {
                        if (allTags.isNotEmpty()) {
                            Text("标签筛选", style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                allTags.take(8).forEach { t ->
                                    YsPill(t, t in seg.tagFilter, { seg = seg.copy(tagFilter = if (t in seg.tagFilter) seg.tagFilter - t else seg.tagFilter + t) })
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (seg.aiRatio == null) "AI 比例：跟随方案" else "AI 比例 " + seg.aiRatio + "%", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            TextAction("跟随方案", { seg = seg.copy(aiRatio = null) })
                        }
                        YsStyledSlider(value = (seg.aiRatio ?: 60).toFloat(), onValueChange = { seg = seg.copy(aiRatio = it.roundToInt()) }, valueRange = 0f..100f)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (seg.freshness == null) "新鲜度：跟随方案" else "新鲜度 " + seg.freshness + "%", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            TextAction("跟随方案", { seg = seg.copy(freshness = null) })
                        }
                        YsStyledSlider(value = (seg.freshness ?: 70).toFloat(), onValueChange = { seg = seg.copy(freshness = it.roundToInt()) }, valueRange = 0f..100f)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("可用时间段", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            TextAction("全天", { seg = seg.copy(allowedStartMinutes = null, allowedEndMinutes = null) })
                        }
                        val start = seg.allowedStartMinutes ?: 0
                        val end = seg.allowedEndMinutes ?: 1439
                        Text(if (seg.allowedStartMinutes == null) "未限制（起点 " + clock2(start) + "）" else "起点 " + clock2(start), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        YsStyledSlider(value = start.toFloat(), onValueChange = { seg = seg.copy(allowedStartMinutes = it.roundToInt(), allowedEndMinutes = end) }, valueRange = 0f..1439f)
                        Text(if (seg.allowedEndMinutes == null) "未限制（终点 " + clock2(end) + "）" else "终点 " + clock2(end), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        YsStyledSlider(value = end.toFloat(), onValueChange = { seg = seg.copy(allowedEndMinutes = it.roundToInt(), allowedStartMinutes = start) }, valueRange = 0f..1439f)
                        if (materials.isNotEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("必播 / 排除", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                YsHelpTip("左勾选框 = 必播，右勾选框 = 排除；排除的素材不会被选中")
                            }
                            LazyColumn(Modifier.height(200.dp)) {
                                items(materials, key = { it.id }) { m ->
                                    val pinned = m.id in seg.pinnedMaterialIds
                                    val excluded = m.id in seg.excludedMaterialIds
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = pinned, modifier = Modifier.semantics { contentDescription = "必播：" + m.title }, onCheckedChange = {
                                            seg = seg.copy(pinnedMaterialIds = if (pinned) seg.pinnedMaterialIds - m.id else (seg.pinnedMaterialIds + m.id).distinct(), excludedMaterialIds = seg.excludedMaterialIds - m.id)
                                        })
                                        Checkbox(checked = excluded, modifier = Modifier.semantics { contentDescription = "排除：" + m.title }, onCheckedChange = {
                                            seg = seg.copy(excludedMaterialIds = if (excluded) seg.excludedMaterialIds - m.id else (seg.excludedMaterialIds + m.id).distinct(), pinnedMaterialIds = seg.pinnedMaterialIds - m.id)
                                        })
                                        Text(m.title, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextAction("确定", { onSave(seg) }, enabled = !speech || seg.categoryId.isNotBlank()) },
        dismissButton = { TextAction("取消", onDismiss, color = MaterialTheme.colorScheme.onSurface) },
    )
}

private fun clock2(minutes: Int): String = "%02d:%02d".format(minutes / 60, minutes % 60)
