package com.yousheng.live.feature.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.feature.plan.InField
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.feature.plan.YsStyledSlider
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsSectionLabel

private val MODE_OPTIONS = listOf("fixed" to "固定音色", "random" to "随机池", "ai" to "AI 搭配")

/** F-16 音色管理页：选择方式 / 固定音色 / 停顿倍率三张卡 + 音色卡列表；统一测试句试听为底部抽屉。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceProfileScreen(onBack: () -> Unit, vm: VoiceProfileViewModel = viewModel(factory = VoiceProfileViewModel.factory())) {
    val voices by vm.voices.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var editing by remember { mutableStateOf<VoiceProfile?>(null) }
    var previewing by remember { mutableStateOf<VoiceProfile?>(null) }
    var pending by remember { mutableStateOf<Pair<VoiceProfile, String>?>(null) }
    val preview by vm.previewResult.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }

    YsScaffold(
        title = "音色管理",
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                YsCard {
                    YsSectionLabel("选择方式")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((k, label) in MODE_OPTIONS) YsPill(label, prefs.voiceMode == k, { vm.setMode(k) })
                    }
                    Text(
                        when (prefs.voiceMode) {
                            "random" -> "每条内容从收藏的音色里稳定随机（没收藏则用自定义音色）；同一条始终同一音色，便于命中缓存"
                            "ai" -> "按素材的音色提示与标签匹配音色标签，匹配不到用固定音色"
                            else -> "所有内容用同一个音色"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 22.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (prefs.voiceMode == "fixed") item {
                YsCard {
                    YsSectionLabel("固定音色（下一条生效）")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        voices.forEach { v -> YsPill(v.displayName, prefs.voiceId == v.id, { vm.setFixed(v.id) }) }
                    }
                }
            }
            item {
                YsCard {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("停顿倍率：" + prefs.pauseScale + "%", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                        Text("（剧本停顿与段落间静音）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("50%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        YsStyledSlider(
                            value = prefs.pauseScale.toFloat(), onValueChange = { vm.setPauseScale(it.toInt()) }, valueRange = 50f..200f, steps = 14,
                            modifier = Modifier.weight(1f),
                        )
                        Text("200%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            items(voices, key = { it.id }) { v -> VoiceCard(v, onFavorite = { vm.toggleFavorite(v) }, onPreview = { previewing = v }, onCopy = { vm.copy(v) }, onEdit = { editing = v }, onDelete = { vm.delete(v) }) }
        }
    }

    // 统一测试句试听：不进入直播队列
    previewing?.let { v ->
        var choice by remember(v.id) { mutableStateOf(0) }
        var custom by remember(v.id) { mutableStateOf("") }
        val sheet = rememberModalBottomSheetState()
        ModalBottomSheet(onDismissRequest = { previewing = null }, sheetState = sheet) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 22.dp, bottom = 34.dp).navigationBarsPadding()) {
                Text("试听「" + v.displayName + "」", style = YsCardTitleStyle())
                Text("统一测试句（不进入直播队列）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
                VoiceProfileViewModel.TEST_SENTENCES.forEachIndexed { i, (label, text) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
                        RadioButton(selected = choice == i, onClick = { choice = i }, modifier = Modifier.padding(top = 2.dp))
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                            Text(text, style = MaterialTheme.typography.labelSmall.copy(lineHeight = 19.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    if (i < VoiceProfileViewModel.TEST_SENTENCES.lastIndex) HorizontalDivider(color = LineSubtle)
                }
                YsField(value = custom, onValueChange = { custom = it; choice = -1 }, placeholder = "或自己写一句", modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                    YsSecondaryButton("取消", { previewing = null })
                    YsPrimaryButton("试听", {
                        val text = custom.ifBlank { VoiceProfileViewModel.TEST_SENTENCES[choice.coerceAtLeast(0)].second }
                        pending = v to text; vm.preview(v, text); previewing = null
                    }, fill = false)
                }
            }
        }
    }

    preview?.let { r ->
        AlertDialog(
            onDismissRequest = { vm.dismissPreview() },
            title = { Text(if (r.status == CommandStatus.NEED_CONFIRM) "直播进行中" else "试听") },
            text = { Text(r.message) },
            confirmButton = {
                if (r.status == CommandStatus.NEED_CONFIRM) {
                    TextAction("仍然试听", {
                        pending?.let { (pv, pt) -> vm.preview(pv, pt, force = true) }
                        vm.dismissPreview()
                    })
                } else TextAction("好", { vm.dismissPreview() })
            },
            dismissButton = { if (r.status == CommandStatus.NEED_CONFIRM) TextAction("取消", { vm.dismissPreview() }, color = MaterialTheme.colorScheme.onSurface) },
        )
    }

    editing?.let { v ->
        VoiceEditDialog(v, onDismiss = { editing = null }) { vm.save(it); editing = null }
    }
}

private fun paramsBrief(v: VoiceProfile): String? = v.params.takeIf { it.isNotBlank() }?.let { "预设 " + it }

/** 设计稿 .card.vcard：名 + 收藏 pill；一行元信息；试听 / 复制 / 编辑 / 删除 chips。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceCard(v: VoiceProfile, onFavorite: () -> Unit, onPreview: () -> Unit, onCopy: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    YsCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                v.displayName + if (v.builtin) " · 内置" else " · 自定义",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f),
            )
            YsPill(if (v.favorite) "已收藏" else "收藏", v.favorite, onFavorite, icon = Icons.Outlined.Star)
        }
        Text(
            listOfNotNull(
                v.tags.takeIf { it.isNotBlank() }?.let { "标签：" + it },
                "语速 " + v.speed,
                "speakerId " + v.speakerId,
                paramsBrief(v),
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 19.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            YsPill("试听", false, onPreview, icon = Icons.Outlined.PlayArrow, soft = true)
            YsPill("复制", false, onCopy, icon = Icons.Outlined.ContentCopy)
            YsPill("编辑", false, onEdit, icon = Icons.Outlined.Edit)
            if (!v.builtin) YsPill("删除", false, onDelete, icon = Icons.Outlined.Delete)
        }
    }
}

@Composable
private fun VoiceEditDialog(v: VoiceProfile, onDismiss: () -> Unit, onSave: (VoiceProfile) -> Unit) {
    var name by remember { mutableStateOf(v.displayName) }
    var tags by remember { mutableStateOf(v.tags) }
    var speed by remember { mutableStateOf(v.speed) }
    var emotion by remember { mutableStateOf(v.param("emotion")) }
    var instruction by remember { mutableStateOf(v.param("instruction")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (v.builtin) "编辑内置预设（仅速度 / 标签 / 表演参数）" else "编辑音色预设") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                InField("名称") { YsField(value = name, onValueChange = { name = it }, placeholder = "", enabled = !v.builtin) }
                InField("标签（逗号分隔，AI 搭配用它匹配素材提示）") { YsField(value = tags, onValueChange = { tags = it }, placeholder = "") }
                InField("语速 " + "%.2f".format(speed)) {
                    YsStyledSlider(value = speed, onValueChange = { speed = (it * 100).toInt() / 100f }, valueRange = 0.7f..1.3f)
                }
                InField("情绪预设（如 温暖、欢快；引擎支持时生效）") { YsField(value = emotion, onValueChange = { emotion = it }, placeholder = "") }
                InField("朗读指令（如 像聊天一样自然）") { YsField(value = instruction, onValueChange = { instruction = it }, placeholder = "") }
                if (v.builtin) Text("speakerId " + v.speakerId + " 不可改；要换发音人请用「复制」后改副本", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextAction("保存", onClick = {
            val p = kotlinx.serialization.json.JsonObject(
                listOfNotNull(
                    emotion.takeIf { it.isNotBlank() }?.let { "emotion" to kotlinx.serialization.json.JsonPrimitive(it) },
                    instruction.takeIf { it.isNotBlank() }?.let { "instruction" to kotlinx.serialization.json.JsonPrimitive(it) },
                ).toMap()
            )
            onSave(v.copy(displayName = name.trim(), tags = tags.trim(), speed = speed, params = p.toString()))
        }) },
        dismissButton = { TextAction("取消", onDismiss, color = MaterialTheme.colorScheme.onSurface) },
    )
}

private fun VoiceProfile.param(key: String): String =
    runCatching { (kotlinx.serialization.json.Json.parseToJsonElement(params) as? kotlinx.serialization.json.JsonObject)?.get(key)?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } }.getOrNull().orEmpty()
