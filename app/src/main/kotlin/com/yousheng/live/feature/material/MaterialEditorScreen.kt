package com.yousheng.live.feature.material

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.engine.ai.ContentSpec
import com.yousheng.live.feature.plan.DropdownField
import com.yousheng.live.feature.plan.InField
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.theme.GoldPrimary
import kotlinx.coroutines.flow.map

private val ORIGIN_PICK = listOf(MaterialOrigin.USER to "我的", MaterialOrigin.CURATED to "精选", MaterialOrigin.AI to "AI", MaterialOrigin.AI_COMMENTARY to "AI 点评")

/** F-10 素材编辑：单张长表单卡——原文与 TTS 文本分开、栏目、标签、来源、情绪/语气、音色/音乐提示。 */
@Composable
fun MaterialEditorScreen(materialId: String?, onBack: () -> Unit, defaultCategoryId: String? = null, vm: MaterialViewModel = viewModel(factory = MaterialViewModel.factory())) {
    LaunchedEffect(materialId) { vm.openEditor(materialId, defaultCategoryId) }
    val st by vm.editor.collectAsState()
    // VM 的提示走顶栏下的 snackbar：表单很长，放在页尾的消息用户看不到
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }
    val categories by remember { AppGraph.db.categoryDao().observeAll().map { list -> list.map { it.id to it.name } } }.collectAsState(initial = emptyList())
    var confirmBack by remember { mutableStateOf(false) }
    var showAi by remember { mutableStateOf(false) }
    val aiBusy by vm.aiBusy.collectAsState()
    val styles by vm.styles.collectAsState()
    val m = st.material
    val dirty = m != null && (if (materialId == null) (m.title.isNotBlank() || m.speechText.isNotBlank() || m.tags.isNotBlank()) else m != st.original)
    // 系统返回键/预测性返回手势也要走「未保存」确认，不能只拦顶栏的箭头（第六轮审计）
    BackHandler(enabled = dirty) { confirmBack = true }

    YsScaffold(
        title = if (materialId == null) "新建素材" else "编辑素材",
        onBack = { if (dirty) confirmBack = true else onBack() },
        actions = { TextAction("保存", { m?.let { vm.save(it, onBack) } }, enabled = m != null && m.title.isNotBlank() && !st.saving) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (m == null) { Box(Modifier.fillMaxSize().padding(padding)); return@YsScaffold }
        YsScrollColumn(padding) {
            YsCard {
                InField("标题（必填）") { YsField(value = m.title, onValueChange = { vm.patch(m.copy(title = it)) }, placeholder = "") }
                InField("显示原文（可选，空则同标题）") {
                    YsField(value = m.displayText, onValueChange = { vm.patch(m.copy(displayText = it)) }, placeholder = "", singleLine = false, maxLines = 6)
                }
                InField("播讲正文（实际朗读的内容，空则同显示原文）") {
                    YsField(value = m.speechText, onValueChange = { vm.patch(m.copy(speechText = it)) }, placeholder = "", singleLine = false, maxLines = 14)
                }
                // 就地 AI：任何栏目都能以当前正文为底稿起草 / 重写（之前只放开诗词类栏目，其他栏目找不到入口）
                run {
                    val sketch = ContentSpec.isSketch(m)
                    YsRow(
                        title = if (sketch) "AI 写成节目稿" else "AI 按这段重写", icon = Icons.Rounded.AutoAwesome,
                        subtitle = if (aiBusy) "正在写…" else if (sketch) "这条只有 " + m.speechText.trim().length + " 字，直接播太单薄；本栏目节目稿 " + ContentSpec.rangeOf(m.categoryId) + " 字" else "保留立意，按栏目篇幅重写（" + ContentSpec.rangeOf(m.categoryId) + " 字）",
                        onClick = { vm.loadStyles(); showAi = true }, enabled = !aiBusy && m.speechText.isNotBlank(),
                        help = "以当前正文为底稿、按主播档案和风格写成一段讲得透的节目稿；原文进「显示原文」，写完可再改，保存才生效。",
                    )
                    if (showAi) AiTalkSheet(
                        title = if (sketch) "AI 写成节目稿" else "AI 按这段重写", scope = "以当前正文为底稿", styles = styles, autoReview = true, busy = aiBusy, showCount = false,
                        onDismiss = { showAi = false }, onStart = { _, st -> showAi = false; vm.aiDraft(st) },
                    )
                }
                DropdownField(
                    label = "栏目", selected = m.categoryId.let { id -> categories.firstOrNull { it.first == id }?.second ?: id },
                    options = categories, onSelect = { id -> vm.patch(m.copy(categoryId = id ?: "user")) },
                )
                InField("标签（逗号分隔）") { YsField(value = m.tags, onValueChange = { vm.patch(m.copy(tags = it)) }, placeholder = "") }
                InField("来源") { OriginPills(m.origin) { vm.patch(m.copy(origin = it)) } }
                InField("作者") { YsField(value = m.author.orEmpty(), onValueChange = { vm.patch(m.copy(author = it.ifBlank { null })) }, placeholder = "") }
                InField("来源链接") { YsField(value = m.sourceUrl.orEmpty(), onValueChange = { vm.patch(m.copy(sourceUrl = it.ifBlank { null })) }, placeholder = "https://") }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    InField("情绪（如 治愈）", Modifier.weight(1f)) { YsField(value = m.emotion.orEmpty(), onValueChange = { vm.patch(m.copy(emotion = it.ifBlank { null })) }, placeholder = "") }
                    InField("语气（如 温柔）", Modifier.weight(1f)) { YsField(value = m.tone.orEmpty(), onValueChange = { vm.patch(m.copy(tone = it.ifBlank { null })) }, placeholder = "") }
                }
                InField("音色提示（如 温柔女声）") { YsField(value = m.voiceHint.orEmpty(), onValueChange = { vm.patch(m.copy(voiceHint = it.ifBlank { null })) }, placeholder = "") }
                InField("音乐提示（如 古风）") { YsField(value = m.musicHint.orEmpty(), onValueChange = { vm.patch(m.copy(musicHint = it.ifBlank { null })) }, placeholder = "") }
                Text(
                    "预计时长约 " + (m.speechText.length / 4) + " 秒（按每秒 4 字估算）",
                    style = MaterialTheme.typography.bodySmall, color = GoldPrimary, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth(),
                )
            }
            // 语音动作：不用退出编辑页再去列表找这条
            YsSectionLabel("试听与合成", help = "三个动作都先保存；试听走试听播放器不打断播讲，合成只进缓存，立即播放会插到直播队列最前面")
            YsCard {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    YsSecondaryButton("试听", onClick = { vm.saveThen(m, "开始试听", { vm.previewId(m.id) }) }, modifier = Modifier.weight(1f), fill = true, enabled = !st.saving)
                    YsSecondaryButton("合成语音", onClick = { vm.saveThen(m, "正在合成", { vm.preSynth(listOf(m.id)) }) }, modifier = Modifier.weight(1f), fill = true, enabled = !st.saving)
                    YsSecondaryButton("立即播放", onClick = { vm.saveThen(m, "马上播这条", { vm.play(listOf(m.id)) }) }, modifier = Modifier.weight(1f), fill = true, enabled = !st.saving)
                }
            }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OriginPills(origin: MaterialOrigin, onPick: (MaterialOrigin) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((o, label) in ORIGIN_PICK) YsPill(label, origin == o, { onPick(o) })
    }
}
