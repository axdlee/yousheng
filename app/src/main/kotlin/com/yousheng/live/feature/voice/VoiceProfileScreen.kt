package com.yousheng.live.feature.voice

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.VoiceCatalog
import com.yousheng.live.engine.tts.TtsVoice
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import com.yousheng.live.engine.tts.SuxinLightTtsEngine
import com.yousheng.live.feature.plan.InField
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.feature.plan.YsStyledSlider
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsRows
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.feature.settings.CloudTtsSheet
import com.yousheng.live.ui.components.YsSectionLabel

private val MODE_OPTIONS = listOf("fixed" to "固定音色", "random" to "随机池", "ai" to "AI 搭配")

/**
 * F-16 音色管理：引擎状态 → 克隆入口 → 选择方式 / 固定音色 / 停顿倍率 → 按引擎分组的音色卡
 * （本地克隆 / 模型示例 / 云端）。每个音色显示中文雅名 + 原名 + 归属，不可用的写明原因；试听为底部抽屉。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceProfileScreen(onBack: () -> Unit, vm: VoiceProfileViewModel = viewModel(factory = VoiceProfileViewModel.factory())) {
    val voices by vm.voices.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val cloudReady by vm.cloudReady.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var editing by remember { mutableStateOf<VoiceProfile?>(null) }
    var previewing by remember { mutableStateOf<VoiceProfile?>(null) }
    var pending by remember { mutableStateOf<Pair<VoiceProfile, String>?>(null) }
    var confirmDelete by remember { mutableStateOf<VoiceProfile?>(null) }
    var showClone by remember { mutableStateOf(false) }
    var showCloud by remember { mutableStateOf(false) }
    if (showCloud) CloudTtsSheet(onDismiss = { showCloud = false })
    var pickingFixed by remember { mutableStateOf(false) }
    var showEngine by remember { mutableStateOf(false) }
    val preview by vm.previewResult.collectAsStateWithLifecycle()
    val entries = rememberVoiceEntries(voices, prefs.ttsEngine)
    // 禁用的音色单独放最后一组：上面的组与选音色面板只列启用中的
    val enabledEntries = entries.filterNot { it.profile.disabled }
    val disabledEntries = entries.filter { it.profile.disabled }
    val bundle by com.yousheng.live.engine.model.BundledModels.progress.collectAsState()
    // 从「语音控制」导入模型包回来时页面还留在返回栈里，remember 不会重算：回到前台时重算一次就绪状态
    var resumeTick by remember { mutableStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { resumeTick++; onPauseOrDispose { } }
    val readiness = rememberLocalReadiness(emptyList(), bundle.finished to resumeTick)   // 读盘放 IO 线程
    val localReady = readiness.zipReady
    val suxinReady = readiness.suxinReady
    val matchaReady = readiness.matchaReady
    val mossReady = readiness.mossReady

    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }

    // 三组：本地克隆（用户导入）/ 模型示例 / 云端；顺序固定，用户一眼知道声音从哪来
    val localClones = enabledEntries.filter { it.meta.family == VoiceCatalog.FAMILY_LOCAL && !it.meta.sample }
    val samples = enabledEntries.filter { it.meta.sample }
    val cloud = enabledEntries.filter { it.meta.family == VoiceCatalog.FAMILY_CLOUD }

    YsScaffold(
        title = "音色管理",
        onBack = onBack,
        actions = { TextAction("克隆", { showClone = true }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                YsRows {
                    YsRow(
                        title = "播讲引擎", icon = Icons.Outlined.GraphicEq,
                        help = when (prefs.ttsEngine) { "zipvoice" -> "只用本地 ZipVoice：离线、零流量"; "suxin-light" -> "只用本地 Suxin-Light：固定轻量音色，离线运行"; com.yousheng.live.engine.tts.MatchaTtsEngine.ID -> "只用本地 Matcha-Baker：固定中文女声，离线运行、合成快"; com.yousheng.live.engine.tts.moss.MossTtsEngine.ID -> "只用本地 MOSS-TTS-Nano：18 个内置音色，离线运行，不做克隆"; "cloud" -> "只用云端：需网络与 Key"; else -> "自动：云端优先（音质好、不发热），没配 Key 或云端失败时本地兜底" },
                        value = when (prefs.ttsEngine) { "zipvoice" -> "本地 ZipVoice"; "suxin-light" -> "本地 Suxin-Light"; com.yousheng.live.engine.tts.MatchaTtsEngine.ID -> "本地 Matcha-Baker"; com.yousheng.live.engine.tts.moss.MossTtsEngine.ID -> "本地 MOSS"; "cloud" -> "云端"; else -> "自动" },
                        onClick = { showEngine = true },
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "本地 ZipVoice", icon = Icons.Outlined.RecordVoiceOver,
                        subtitle = when {
                            bundle.running -> "正在释放内置模型 " + bundle.percent + "%（" + bundle.filesDone + "/" + bundle.filesTotal + "）…"
                            localReady -> null
                            else -> "模型文件缺失，本地音色暂时用不了（models/zipvoice-distill-int8）"
                        },
                        help = "音色 = 参考音频 + 参考文本，可无限克隆",
                        value = if (localReady) "就绪" else "缺失",
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "本地 Suxin-Light", icon = Icons.Outlined.RecordVoiceOver,
                        subtitle = if (suxinReady) "固定轻量音色，可离线备用；中文优先，英文支持较弱" else "模型文件缺失（models/suxin-light）",
                        help = "固定音色 sx:light；不提供 ZipVoice 的零样本克隆，英文仅适合短句试听",
                        value = if (suxinReady) "就绪" else "缺失",
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "本地 Matcha-Baker", icon = Icons.Outlined.RecordVoiceOver,
                        subtitle = if (matchaReady) "固定中文女声，合成快，可离线备用" else "模型文件缺失（语音控制页可下载，或 zip 导入）",
                        help = "固定音色 mt:baker；不做克隆，中文朗读最稳",
                        value = if (matchaReady) "就绪" else "缺失",
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "本地 MOSS-TTS-Nano", icon = Icons.Outlined.RecordVoiceOver,
                        subtitle = if (mossReady) "18 个内置音色（中 / 英 / 日），LLM 式语音模型，可离线备用" else "模型文件缺失（语音控制页可下载，约 684 MB，或 zip 导入）",
                        help = "内置音色 moss:君浩 等；不做克隆，48 kHz 输出；100M 参数，比 Matcha 慢、比 ZipVoice 快",
                        value = if (mossReady) "就绪" else "缺失",
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "云端 CosyVoice2",
 icon = Icons.Outlined.Star,
                        subtitle = if (cloudReady) "8 个预设 + 云端克隆" else "还没填 API Key（AI 设置 · 播讲声音，或语音控制）",
                        help = "填了 Key 才能借云端的声音",
                        value = if (cloudReady) "已配置" else "未配置",
                    )
                }
            }
            item {
                YsPrimaryButton("克隆一个音色", { showClone = true }, icon = Icons.Outlined.MicNone)
            }
            item {
                YsCard {
                    YsSectionLabel("选择方式", help = when (prefs.voiceMode) {
                        "random" -> "每条内容从收藏的音色里稳定随机（没收藏则用自定义音色）；同一条始终同一音色，便于命中缓存"
                        "ai" -> "按素材的音色提示与标签匹配音色标签，匹配不到用固定音色"
                        else -> "所有内容用同一个音色"
                    })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((k, label) in MODE_OPTIONS) YsPill(label, prefs.voiceMode == k, { vm.setMode(k) })
                    }
                    if (prefs.voiceMode == "fixed") {
                        val fixed = entries.firstOrNull { it.profile.id == prefs.voiceId }
                        YsRow(
                            title = "固定音色", icon = Icons.Outlined.RecordVoiceOver,
                            subtitle = fixed?.reason ?: fixed?.meta?.note,
                            help = "点一下选，下一条就用它",
                            value = fixed?.meta?.name ?: "未选",
                            onClick = { pickingFixed = true },
                        )
                    }
                }
            }
            item {
                YsCard {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("停顿倍率：" + prefs.pauseScale + "%", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                        YsHelpTip("控制剧本停顿与段落间静音的时长", modifier = Modifier.align(Alignment.CenterVertically))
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
            if (localClones.isNotEmpty()) {
                item { YsSectionLabel("本地克隆 · " + localClones.size + " 个", more = "可改名 / 删") }
                items(localClones, key = { it.profile.id }) { e ->
                    VoiceCard(e, onFavorite = { vm.toggleFavorite(e.profile) }, onPreview = { previewing = e.profile }, onEdit = { editing = e.profile }, onDelete = { confirmDelete = e.profile }, onSetMain = { vm.setFixed(e.profile.id) }, onToggleDisabled = { vm.setDisabled(e.profile, true) })
                }
            }
            if (samples.isNotEmpty()) {
                item { YsSectionLabel("模型自带示例", help = "只作对照基准，不用于正式播讲") }
                items(samples, key = { it.profile.id }) { e ->
                    VoiceCard(e, onFavorite = { vm.toggleFavorite(e.profile) }, onPreview = { previewing = e.profile }, onEdit = null, onDelete = null, onSetMain = { vm.setFixed(e.profile.id) }, onToggleDisabled = { vm.setDisabled(e.profile, true) })
                }
            }
            item { YsSectionLabel("云端 · 预设与克隆" + if (cloudReady) "" else "（未配置）", help = "预设只有 CosyVoice2 有；自己克隆的云端音色（CosyVoice2 / MOSS-TTSD）点「克隆」上传，删除会连服务商账号里的一起删", more = if (cloudReady) null else "填 Key", onMore = { showCloud = true }) }
            items(cloud, key = { it.profile.id }) { e ->
                VoiceCard(e, onFavorite = { vm.toggleFavorite(e.profile) }, onPreview = { previewing = e.profile }, onEdit = { editing = e.profile }, onDelete = if (e.profile.params.startsWith("speech:")) ({ confirmDelete = e.profile }) else null, onCopy = { vm.copy(e.profile) }, onSetMain = { vm.setFixed(e.profile.id) }, onToggleDisabled = { vm.setDisabled(e.profile, true) })
            }
            if (disabledEntries.isNotEmpty()) {
                item { YsSectionLabel("已禁用 · " + disabledEntries.size + " 个", help = "禁用的音色不参与固定音色、随机池、AI 搭配和遥控选音色；不删除，随时点「启用」恢复") }
                items(disabledEntries, key = { it.profile.id }) { e ->
                    VoiceCard(e, onFavorite = { vm.toggleFavorite(e.profile) }, onPreview = { previewing = e.profile }, onEdit = { editing = e.profile }, onDelete = null, onSetMain = { vm.setFixed(e.profile.id) }, onToggleDisabled = { vm.setDisabled(e.profile, false) })
                }
            }
        }
    }

    confirmDelete?.let { v ->
        val cloudClone = v.params.startsWith("speech:")
        com.yousheng.live.ui.components.YsConfirmDialog(
            title = "删除音色「" + v.displayName + "」？",
            text = if (cloudClone) "这是你在云端服务商上传的克隆音色，删除会连服务商账号里的一起删，之后云端与本地都用不了；要再用得重新上传参考音频。" else "本地克隆的参考音频与参考文本一起删掉，无法恢复；用它合成过的语音缓存会一并作废。",
            onConfirm = { confirmDelete = null; if (cloudClone) vm.delete(v) else vm.deleteLocal(v.id) }, onDismiss = { confirmDelete = null },
        )
    }
    if (pickingFixed) {
        VoicePickerSheet(
            title = "固定音色", entries = enabledEntries, selectedId = prefs.voiceId, allowNone = false,
            onPick = { vm.setFixed(it); pickingFixed = false }, onManage = { pickingFixed = false }, onDismiss = { pickingFixed = false },
        )
    }
    if (showEngine) {
        EngineDialog(prefs.ttsEngine, onPick = { vm.setEngine(it); showEngine = false }, onDismiss = { showEngine = false })
    }
    if (showClone) {
        // 收起面板时放弃进行中的录音，避免后台继续录满 12 秒后悄悄生成音色（第二十轮）
        CloneSheet(vm, cloudReady = cloudReady, onDismiss = { vm.cancelRecord(); showClone = false }, onConfigureCloud = { showCloud = true })
    }

    // 统一测试句试听：不进入直播队列
    previewing?.let { v ->
        var choice by remember(v.id) { mutableStateOf(0) }
        var custom by remember(v.id) { mutableStateOf("") }
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sentences = remember { VoiceProfileViewModel.testSentences() }
        ModalBottomSheet(onDismissRequest = { previewing = null }, sheetState = sheet) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 22.dp, bottom = 24.dp).navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("试听「" + VoiceCatalog.meta(v).name + "」", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                    YsHelpTip("统一测试句，不进入直播队列")
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    sentences.forEachIndexed { i, (label, text) ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { choice = i }.padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
                            RadioButton(selected = choice == i, onClick = null, modifier = Modifier.padding(top = 2.dp))
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                                Text(text, style = MaterialTheme.typography.labelSmall.copy(lineHeight = 19.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                            }
                        }
                        if (i < sentences.lastIndex) HorizontalDivider(color = LineSubtle)
                    }
                    YsField(value = custom, onValueChange = { custom = it; choice = -1 }, placeholder = "或自己写一句", modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                    YsSecondaryButton("取消", { previewing = null })
                    YsPrimaryButton("试听", {
                        val text = custom.ifBlank { sentences[choice.coerceAtLeast(0)].second }
                        pending = v to text; vm.preview(v, text); previewing = null
                    }, fill = false)
                }
            }
        }
    }

    // 试听成功不弹对话框（声音本身就是反馈），失败/需确认才弹
    // APPLIED 与 QUEUED（已接单、合成好自动开播）都用 snackbar；只有失败/需确认才弹对话框
    preview?.let { r -> if (r.status == CommandStatus.APPLIED || r.status == CommandStatus.QUEUED) LaunchedEffect(r) { snackbar.showSnackbar(r.message); vm.dismissPreview() } }
    preview?.takeIf { it.status != CommandStatus.APPLIED && it.status != CommandStatus.QUEUED }?.let { r ->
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
        VoiceEditDialog(v, onSaveRef = { vm.saveReferenceText(v.id, it) }, onRename = { vm.rename(v.id, it) }, onDismiss = { editing = null }) { vm.save(it); editing = null }
    }
}

/** 引擎选择（与首页同一套口径） */
@Composable
internal fun EngineDialog(current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("播讲引擎") },
        text = {
            Column {
                listOf("auto" to "自动（云端优先）", "zipvoice" to "只用本地 ZipVoice", "suxin-light" to "只用本地 Suxin-Light（中文优先，英文较弱）", com.yousheng.live.engine.tts.MatchaTtsEngine.ID to "只用本地 Matcha-Baker（固定中文女声）", com.yousheng.live.engine.tts.moss.MossTtsEngine.ID to "只用本地 MOSS-TTS-Nano（18 个内置音色）", "cloud" to "只用云端").forEach { (k, label) ->
                    // 整行可点（真机实测只点单选圈很难命中，用户点了文字没反应）
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick(k) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = current == k, onClick = null)
                        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 6.dp).weight(1f).heightIn(min = 48.dp).padding(top = 12.dp, bottom = 12.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextAction("取消", onDismiss, color = MaterialTheme.colorScheme.onSurface) },
    )
}

/** 克隆音色：录 12 秒 / 选音频文件 → 本地 ZipVoice 零样本克隆，或直接上传到云端（CosyVoice2 / MOSS-TTSD 都支持克隆）；本地目标还能借云端预设的声音 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CloneSheet(vm: VoiceProfileViewModel, cloudReady: Boolean, onDismiss: () -> Unit, onConfigureCloud: () -> Unit = {}) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    // 克隆目标：null = 本地 ZipVoice；否则是云端模型 id
    var target by remember { mutableStateOf<String?>(null) }
    val msg by vm.cloneMsg.collectAsState()
    val rec by vm.recording.collectAsState()
    val cloning by vm.cloning.collectAsState()
    var micOk by remember { mutableStateOf(com.yousheng.live.feature.overlay.PttController.hasMicPermission(context)) }
    val askMic = com.yousheng.live.ui.components.rememberPermissionRequest(android.Manifest.permission.RECORD_AUDIO, "麦克风") { g, _ -> micOk = g }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { if (target == null) vm.importVoice(uri, name, text) else vm.cloneToCloud(uri, name, text, target!!) }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val cs = MaterialTheme.colorScheme

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (target == null) "克隆本地音色" else "克隆到云端", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                YsHelpTip(if (target == null) "零样本克隆：给 3–12 秒清晰的中文单人语音 + 这段话一字不差的原文，就能用这个声音念任何内容。声音留在手机里，离线可用；本地模型对英文和轻声偏弱。" else "把参考音频上传到硅基流动账号，用云端模型合成：音质更好、不吃手机算力，但要联网、按量计费。建议 8–10 秒单人、无底噪；CosyVoice2 与 MOSS-TTSD 都能克隆。")
            }
            // 360dp + 1.3× 时三枚芯片放不进一行，第三枚「MOSS-TTSD」曾被裁成一条竖边（第十四轮）
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                YsPill("本地 ZipVoice", target == null, { target = null }, enabled = !rec && !cloning)
                vm.cloudCloneModels.forEach { (m, label) -> YsPill(label, target == m, { target = m }, enabled = !rec && !cloning, fit = com.yousheng.live.ui.components.YsPillFit.Keep) }
            }
            if (target != null && !cloudReady) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("云端 TTS 还没填 API Key", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                YsSecondaryButton("去填 Key", onConfigureCloud)
            }
            YsField(value = name, onValueChange = { name = it }, placeholder = "给这个声音起个名字，如：老周", label = "名字", modifier = Modifier.fillMaxWidth())
            YsField(value = text, onValueChange = { text = it }, placeholder = if (target == null) "音频里说的那句话，一字不差（当前模型不支持英文）" else "音频里说的那句话，一字不差", label = "参考文本", singleLine = false, maxLines = 3, modifier = Modifier.fillMaxWidth())
            // 弹层里可用宽度更小：放不下就上下叠成整行（1.3× 360dp 曾省略成「选音频…」）
            com.yousheng.live.ui.components.YsButtonRow(
                left = { m -> YsSecondaryButton(if (rec) (if (target == null) "停止并导入" else "停止并上传") else "录 12 秒", {
                    if (!micOk) askMic() else vm.toggleRecord(name, text, target)
                }, icon = Icons.Outlined.MicNone, enabled = (text.isNotBlank() || rec) && (target == null || cloudReady), modifier = m, fill = true) },
                right = { m -> YsSecondaryButton("选音频文件", { pickAudio.launch(arrayOf("audio/*")) }, icon = Icons.Outlined.RecordVoiceOver, enabled = text.isNotBlank() && !rec && (target == null || cloudReady), modifier = m, fill = true) },
            )
            if (target == null) {
                HorizontalDivider(color = LineSubtle)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("或者借一个云端的声音", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
                    YsHelpTip("点一个预设：云端念参考句后自动导入成本地音色，名字取预设雅名；想更像本人可多试两次。")
                }
                if (!cloudReady) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("云端 TTS 还没填 API Key", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                    YsSecondaryButton("去填 Key", onConfigureCloud)
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(VoiceCatalog.CLOUD_PRESETS.keys.toList()) { k ->
                            YsPill((VoiceCatalog.cloudPresetName(k) ?: k) + " · " + VoiceCatalog.cloudPresetNote(k).substringAfter("· ").trim(), false, { vm.cloneFromCloud(VoiceCatalog.cloudPresetOriginal(k)) }, enabled = !cloning && !rec)
                        }
                    }
                }
            }
            if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = cs.primary)
            Spacer(Modifier.height(4.dp))
            YsSecondaryButton("关闭", onDismiss, fill = true)
        }
    }
}

/** 音色卡：头像 + 雅名 + 原名 · 归属；不可用写原因；试听 / 收藏 / 设为主音色 /（可删的）编辑、删除 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceCard(
    e: VoiceEntry, onFavorite: () -> Unit, onPreview: () -> Unit, onEdit: (() -> Unit)?, onDelete: (() -> Unit)?,
    onCopy: (() -> Unit)? = null, onSetMain: () -> Unit, onToggleDisabled: (() -> Unit)? = null,
) {
    val v = e.profile
    val meta = e.meta
    val cs = MaterialTheme.colorScheme
    YsCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            VoiceAvatar(meta.name, dim = !e.usable)
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(meta.name, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = if (e.usable) cs.onSurface else cs.onSurfaceVariant)
                Text(
                    listOfNotNull(meta.original?.let { "原名 " + it }, meta.note).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall.copy(lineHeight = 18.sp), color = cs.onSurfaceVariant,
                )
            }
            YsPill(if (v.favorite) "已收藏" else "收藏", v.favorite, onFavorite, icon = Icons.Outlined.Star)
        }
        // 自动停用的本地克隆：说清是参考文本的问题并指向「编辑」，而不是笼统的「已禁用」
        e.fixHint?.let { Text("需修正 · " + it + " — 点「编辑」改成中文参考文本", style = MaterialTheme.typography.labelSmall.copy(lineHeight = 18.sp), color = cs.error) }
            ?: (if (v.disabled) Text("已禁用 · 不参与选声音，点「启用」恢复", style = MaterialTheme.typography.labelSmall.copy(lineHeight = 18.sp), color = cs.onSurfaceVariant)
            else e.reason?.let { Text("不可用：" + it, style = MaterialTheme.typography.labelSmall.copy(lineHeight = 18.sp), color = cs.error) })
        // 操作行：等宽文字芯片，一行放下，不换行（图标 + 长文案会把「删除」挤到第二行）
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val actions = listOfNotNull(
                "试听" to onPreview,
                "设为主音色" to onSetMain,
                onCopy?.let { "复制" to it },
                onEdit?.let { "编辑" to it },
                onDelete?.let { "删除" to it },
                onToggleDisabled?.let { (if (v.disabled) "启用" else "禁用") to it },
            )
            actions.forEach { (label, onClick) ->
                // 「启用 / 禁用」在音色不可用时也要能点（禁用的音色本身 usable=false）
                VoiceActionChip(label, onClick, enabled = e.usable || label == "启用" || label == "禁用" || (label == "编辑" && e.fixHint != null), modifier = Modifier.weight(1f))
            }
        }
    }
}

/** 等宽文字操作芯片：40dp 高、12sp、乌木底细描边；主操作（试听）用金色 */
@Composable
private fun VoiceActionChip(text: String, onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val primary = text == "试听"
    Box(
        modifier.height(40.dp).clip(RoundedCornerShape(20.dp))
            .background(if (primary) cs.primary.copy(alpha = if (enabled) 1f else 0.35f) else cs.surfaceVariant.copy(alpha = 0.6f))
            .border(1.dp, if (primary) Color.Transparent else LineSubtle, RoundedCornerShape(20.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp, fontSize = 12.sp), color = if (primary) cs.onPrimary else cs.onSurface, maxLines = 1)
    }
}

/** 编辑：本地克隆可改名 + 改参考文本；其余改名字/标签/语速/表演参数 */
@Composable
private fun VoiceEditDialog(v: VoiceProfile, onSaveRef: (String) -> Unit, onRename: (String) -> Unit, onDismiss: () -> Unit, onSave: (VoiceProfile) -> Unit) {
    val isLocalUser = v.id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX) && !v.id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX)
    val context = LocalContext.current
    var name by remember { mutableStateOf(VoiceCatalog.meta(v).name) }
    var ref by remember { mutableStateOf(if (isLocalUser) ZipVoiceTtsEngine.referenceTextOf(context, TtsVoice(v.id, 0, "", "zh")) else "") }
    var refError by remember { mutableStateOf<String?>(null) }
    var tags by remember { mutableStateOf(v.tags) }
    var speed by remember { mutableStateOf(v.speed) }
    var emotion by remember { mutableStateOf(v.param("emotion")) }
    var instruction by remember { mutableStateOf(v.param("instruction")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            val note = when { isLocalUser -> "参考音频本身不能替换；换声音请重新克隆一个。"; v.builtin -> "云端预设的发音人不可改；要换发音人请用「复制」后改副本"; else -> null }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (isLocalUser) "编辑本地音色" else "编辑音色预设")
                if (note != null) YsHelpTip(note)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                InField("名字") { YsField(value = name, onValueChange = { name = it }, placeholder = "", enabled = isLocalUser || !v.builtin) }
                if (isLocalUser) InField("参考文本（音频里说的话，一字不差；含英文会不可用）") {
        YsField(value = ref, onValueChange = { ref = it; refError = null }, placeholder = "", singleLine = false, maxLines = 3)
        refError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
    }
                InField("标签（逗号分隔，AI 搭配用它匹配素材提示）") { YsField(value = tags, onValueChange = { tags = it }, placeholder = "") }
                InField("语速 " + "%.2f".format(speed)) {
                    YsStyledSlider(value = speed, onValueChange = { speed = (it * 100).toInt() / 100f }, valueRange = 0.7f..1.3f)
                }
                InField("情绪预设（如 温暖、欢快；引擎支持时生效）") { YsField(value = emotion, onValueChange = { emotion = it }, placeholder = "") }
                InField("朗读指令（如 像聊天一样自然）") { YsField(value = instruction, onValueChange = { instruction = it }, placeholder = "") }
            }
        },
        confirmButton = {
            TextAction("保存", onClick = {
                if (isLocalUser) {
                    val n = name.trim()
                    // 参考文本含英文字母：本地模型对英文参考会失控（12-21 男声克隆变女声的根因之一），当场拦下并说明
                    if (ref.any { it in 'A'..'Z' || it in 'a'..'z' }) { refError = "参考文本里有英文字母，本地引擎用不了这个音色：改成中文说法（如 OK → 好的）"; return@TextAction }
                    if (n.isNotEmpty() && n != v.displayName) onRename(n)
                    if (ref.trim() != ZipVoiceTtsEngine.referenceTextOf(context, TtsVoice(v.id, 0, "", "zh"))) onSaveRef(ref)
                    onSave(v.copy(tags = tags.trim(), speed = speed, params = paramsOf(emotion, instruction).toString()))
                } else {
                    val p = paramsOf(emotion, instruction)
                    onSave(v.copy(displayName = name.trim(), tags = tags.trim(), speed = speed, params = p.toString()))
                }
            })
        },
        dismissButton = { TextAction("取消", onDismiss, color = MaterialTheme.colorScheme.onSurface) },
    )
}

private fun paramsOf(emotion: String, instruction: String) = kotlinx.serialization.json.JsonObject(
    listOfNotNull(
        emotion.takeIf { it.isNotBlank() }?.let { "emotion" to kotlinx.serialization.json.JsonPrimitive(it) },
        instruction.takeIf { it.isNotBlank() }?.let { "instruction" to kotlinx.serialization.json.JsonPrimitive(it) },
    ).toMap()
)

private fun VoiceProfile.param(key: String): String =
    runCatching { (kotlinx.serialization.json.Json.parseToJsonElement(params) as? kotlinx.serialization.json.JsonObject)?.get(key)?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } }.getOrNull().orEmpty()