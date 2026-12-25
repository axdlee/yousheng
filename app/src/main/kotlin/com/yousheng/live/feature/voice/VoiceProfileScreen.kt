package com.yousheng.live.feature.voice

import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import com.yousheng.live.ui.components.LocalYsFieldDesc
import com.yousheng.live.ui.components.YsDialogProps
import com.yousheng.live.ui.components.YsButtonRow
import com.yousheng.live.ui.components.YsHelpTitle
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.YsPillFit
import com.yousheng.live.ui.components.YsShape
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldInk
import com.yousheng.live.ui.theme.GoldPrimary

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
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MicNone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Star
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
    var confirmDelete by remember { mutableStateOf<VoiceProfile?>(null) }
    var showClone by remember { mutableStateOf(false) }
    var showCloud by remember { mutableStateOf(false) }
    if (showCloud) CloudTtsSheet(onDismiss = { showCloud = false })
    var pickingFixed by remember { mutableStateOf(false) }
    var showEngine by remember { mutableStateOf(false) }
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
                        title = "播讲引擎", icon = Icons.Rounded.GraphicEq,
                        help = when (prefs.ttsEngine) { "zipvoice" -> "只用本地 ZipVoice：离线、零流量"; "suxin-light" -> "只用本地 Suxin-Light：固定轻量音色，离线运行"; com.yousheng.live.engine.tts.MatchaTtsEngine.ID -> "只用本地 Matcha-Baker：固定中文女声，离线运行、合成快"; com.yousheng.live.engine.tts.moss.MossTtsEngine.ID -> "只用本地 MOSS-TTS-Nano：18 个内置音色，离线运行，不做克隆"; "cloud" -> "只用云端：需网络与 Key"; else -> "自动：云端优先（音质好、不发热），没配 Key 或云端失败时本地兜底" },
                        value = when (prefs.ttsEngine) { "zipvoice" -> "本地 ZipVoice"; "suxin-light" -> "本地 Suxin-Light"; com.yousheng.live.engine.tts.MatchaTtsEngine.ID -> "本地 Matcha-Baker"; com.yousheng.live.engine.tts.moss.MossTtsEngine.ID -> "本地 MOSS"; "cloud" -> "云端"; else -> "自动" },
                        onClick = { showEngine = true },
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "本地 ZipVoice", icon = Icons.Rounded.RecordVoiceOver,
                        subtitle = when {
                            bundle.running -> "正在释放内置模型 " + bundle.percent + "%（" + bundle.filesDone + "/" + bundle.filesTotal + "）…"
                            localReady -> null
                            else -> "未安装本地模型：到「语音控制」下载 ZipVoice（约 155 MB）即可离线克隆，或配在线 TTS"
                        },
                        help = "音色 = 参考音频 + 参考文本，可无限克隆",
                        value = if (localReady) "就绪" else "缺失",
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "本地 Suxin-Light", icon = Icons.Rounded.RecordVoiceOver,
                        subtitle = if (suxinReady) "固定轻量音色，可离线备用；中文优先，英文支持较弱" else "未安装 Suxin-Light 备用模型（可在「语音控制」页按需下载）",
                        help = "固定音色 sx:light；不提供 ZipVoice 的零样本克隆，英文仅适合短句试听",
                        value = if (suxinReady) "就绪" else "缺失",
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "本地 Matcha-Baker", icon = Icons.Rounded.RecordVoiceOver,
                        subtitle = if (matchaReady) "固定中文女声，合成快，可离线备用" else "模型文件缺失（语音控制页可下载，或 zip 导入）",
                        help = "固定音色 mt:baker；不做克隆，中文朗读最稳",
                        value = if (matchaReady) "就绪" else "缺失",
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "本地 MOSS-TTS-Nano", icon = Icons.Rounded.RecordVoiceOver,
                        subtitle = if (mossReady) "18 个内置音色（中 / 英 / 日），LLM 式语音模型，可离线备用" else "模型文件缺失（语音控制页可下载，约 684 MB，或 zip 导入）",
                        help = "内置音色 moss:君浩 等；不做克隆，48 kHz 输出；100M 参数，比 Matcha 慢、比 ZipVoice 快",
                        value = if (mossReady) "就绪" else "缺失",
                    )
                    HorizontalDivider(color = LineSubtle)
                    YsRow(
                        title = "云端 CosyVoice2",
 icon = Icons.Rounded.Star,
                        subtitle = if (cloudReady) "8 个预设 + 云端克隆" else "还没填 API Key（AI 设置 · 播讲声音，或语音控制）",
                        help = "填了 Key 才能借云端的声音",
                        value = if (cloudReady) "已配置" else "未配置",
                    )
                }
            }
            item {
                YsPrimaryButton("克隆一个音色", { showClone = true }, icon = Icons.Rounded.MicNone)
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
                            title = "固定音色", icon = Icons.Rounded.RecordVoiceOver,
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
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("停顿倍率：" + prefs.pauseScale + "%", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                        YsHelpTip("控制剧本停顿与段落间静音的时长")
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
                VoiceCard(e, onFavorite = { vm.toggleFavorite(e.profile) }, onPreview = { previewing = e.profile }, onEdit = { editing = e.profile }, onDelete = if (VoiceCatalog.canDeleteVoice(e.profile)) ({ confirmDelete = e.profile }) else null, onCopy = { vm.copy(e.profile) }, onSetMain = { vm.setFixed(e.profile.id) }, onToggleDisabled = { vm.setDisabled(e.profile, true) })
            }
            if (disabledEntries.isNotEmpty()) {
                item { YsSectionLabel("已禁用 · " + disabledEntries.size + " 个", help = "禁用的音色不参与固定音色、随机池、AI 搭配和遥控选音色；不删除，随时点「启用」恢复") }
                items(disabledEntries, key = { it.profile.id }) { e ->
                    VoiceCard(e, onFavorite = { vm.toggleFavorite(e.profile) }, onPreview = { previewing = e.profile }, onEdit = { editing = e.profile }, onDelete = if (VoiceCatalog.canDeleteVoice(e.profile)) ({ confirmDelete = e.profile }) else null, onSetMain = { vm.setFixed(e.profile.id) }, onToggleDisabled = { vm.setDisabled(e.profile, false) })
                }
            }
        }
    }

    confirmDelete?.let { v ->
        val isCloudRow = v.id.startsWith(com.yousheng.live.engine.tts.CloudTtsEngine.VOICE_ID_PREFIX)
        val cloneOriginal = VoiceCatalog.isCloudCloneOriginal(v)
        com.yousheng.live.ui.components.YsConfirmDialog(
            title = "删除音色「" + v.displayName + "」？",
            text = when {
                cloneOriginal -> "这是你在云端服务商上传的克隆音色，删除会连服务商账号里的一起删，之后云端与本地都用不了；要再用得重新上传参考音频。"
                isCloudRow -> "这是本地保存的一份音色副本，只删本地这一份（含它合成的语音缓存），不会改动服务商账号里的音色或原预设。"
                else -> "本地克隆的参考音频与参考文本一起删掉，无法恢复；用它合成过的语音缓存会一并作废。"
            },
            onConfirm = { confirmDelete = null; if (isCloudRow) vm.delete(v) else vm.deleteLocal(v.id) }, onDismiss = { confirmDelete = null },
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
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { choice = i }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = choice == i, onClick = null)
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
                        vm.preview(v, text); previewing = null
                    }, fill = false)
                }
            }
        }
    }

    // 试听回执统一走全局 PlaybackLink.snackbar（YsSnackbarStack 单条轮换，不再叠弹窗/叠本地条）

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

/** 克隆面板用的纯中文例句：正常语速 7–9 秒念完，不含英文（本地 ZipVoice 参考文本含英文会失控） */
private val CLONE_SAMPLES = listOf(
    "晚风吹过窗台，桌上的茶正温着。坐下来歇一歇，听我慢慢读一段好文字。",
    "清晨的阳光落进小院，树上的叶子轻轻晃。搬把椅子坐下来，慢慢喝一杯热茶。",
    "今天去菜市场买了新鲜的青菜和豆腐，晚上炖一锅热汤。家里的味道，总是让人安心。",
    "书翻到一半，窗外下起了小雨。雨点打在瓦片上，声音轻轻的，正适合听一段故事。",
)

private fun formatCloneBytes(size: Long?): String = when {
    size == null || size <= 0L -> ""
    size >= 1024L * 1024L -> "%.1f MB".format(size / 1048576.0)
    size >= 1024L -> "%d KB".format(size / 1024L)
    else -> "$size B"
}

private fun queryCloneFileMeta(context: android.content.Context, uri: Uri): Pair<String, Long?> {
    var display = ""
    var size: Long? = null
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0 && !c.isNull(ni)) display = c.getString(ni).orEmpty()
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
            }
        }
    }
    return display to size
}

/**
 * 克隆声音抽屉（对齐 design/voices.html 的 5 态：开始录音 / 录音中 / 完成结果 / 借云端好声音 / 已选文件）：
 * - 只调用 VM 既有的克隆方法（importVoice / toggleRecord / cloneToCloud / cloneFromCloud），不改克隆链路本身；
 * - 选音频先落「文件卡」，填好参考文本再点主按钮导入，不再一选文件就立刻跑；
 * - 所有失败与本地前置校验都在抽屉内就地给出出路，主按钮不做「灰着不解释」。
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CloneSheet(vm: VoiceProfileViewModel, cloudReady: Boolean, onDismiss: () -> Unit, onConfigureCloud: () -> Unit = {}) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val msg by vm.cloneMsg.collectAsState()
    val rec by vm.recording.collectAsState()
    val cloning by vm.cloning.collectAsState()
    val voices by vm.voices.collectAsState()

    var name by remember { mutableStateOf("") }
    var sampleIdx by remember { mutableStateOf(0) }
    var text by remember { mutableStateOf(CLONE_SAMPLES[0]) }
    var textTouched by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<String?>(null) }   // null = 存本机 ZipVoice；否则云端模型 id
    var tab by remember { mutableStateOf(0) }                  // 0 克隆我的声音 / 1 借云端好声音
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var pendingName by remember { mutableStateOf("") }
    var pendingSize by remember { mutableStateOf<Long?>(null) }
    var micOk by remember { mutableStateOf(com.yousheng.live.feature.overlay.PttController.hasMicPermission(context)) }
    var wantRecord by remember { mutableStateOf(false) }
    var stopRequested by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }              // 本地前置校验提示（不碰 VM 的 msg）
    var actionTick by remember { mutableStateOf(0) }
    var dismissedTick by remember { mutableStateOf(0) }
    var doneId by remember { mutableStateOf<String?>(null) }
    var doneName by remember { mutableStateOf("") }
    var previewNote by remember { mutableStateOf("") }

    val askMic = com.yousheng.live.ui.components.rememberPermissionRequest(android.Manifest.permission.RECORD_AUDIO, "麦克风") { g, _ ->
        micOk = g
        if (!g) {
            wantRecord = false
            if (notice.isBlank()) notice = "没有麦克风权限，暂时录不了音：允许后再点「开始录音」，或改用下方「选音频文件」。"
        }
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        micOk = com.yousheng.live.feature.overlay.PttController.hasMicPermission(context)
        onPauseOrDispose { }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val maxRecMs = ZipVoiceTtsEngine.MAX_REF_SECONDS * 1000L
    var recElapsed by remember { mutableStateOf(0L) }

    // 录音计时：与 VM 的 12 秒上限对齐，单调钟不走系统时间
    LaunchedEffect(rec) {
        if (rec) {
            val t0 = SystemClock.elapsedRealtime()
            recElapsed = 0L
            while (true) { recElapsed = SystemClock.elapsedRealtime() - t0; kotlinx.coroutines.delay(200) }
        } else { recElapsed = 0L; stopRequested = false }
    }

    // 克隆成功（4 条 VM 成功分支发事件）→ 切「完成结果」卡；失败留在原地走 cloneMsg 提示
    LaunchedEffect(Unit) {
        vm.cloneSuccess.collect { id ->
            doneId = id
            doneName = ""
            notice = ""
            pendingUri = null; pendingName = ""; pendingSize = null
            previewNote = ""
        }
    }
    // 成功文案「已导入「X」…」在 tryEmit 后同帧写入，稍等一拍取准确名字
    LaunchedEffect(doneId) {
        val id = doneId ?: return@LaunchedEffect
        var n = ""
        for (i in 0 until 20) {
            val m = vm.cloneMsg.value
            if (m.startsWith("已") && m.contains("「")) { n = m.substringAfter("「", "").substringBefore("」", ""); break }
            kotlinx.coroutines.delay(50)
        }
        if (doneId == id) doneName = n
    }

    val doneVoice = voices.firstOrNull { it.id == doneId }

    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val (fn, fsz) = queryCloneFileMeta(context, uri)
            pendingUri = uri
            pendingName = fn.ifBlank { uri.lastPathSegment ?: "音频文件" }
            pendingSize = fsz
            notice = ""
            dismissedTick = actionTick
            // 没亲手改过文本时，把默认示例句清掉，避免把示例句当文件原文导进去
            if (!textTouched) text = ""
        }
    }

    fun restartClone() {
        doneId = null; doneName = ""; previewNote = ""
        name = ""
        sampleIdx = (sampleIdx + 1) % CLONE_SAMPLES.size
        text = CLONE_SAMPLES[sampleIdx]
        textTouched = false
        target = null
        pendingUri = null; pendingName = ""; pendingSize = null
        notice = ""
        tab = 0
        actionTick = 0; dismissedTick = 0
    }

    val savingAfterStop = !rec && msg.startsWith("录音中")
    val progressBusy = cloning || msg == "导入中…" || savingAfterStop

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        // ModalBottomSheet 在独立 Dialog 窗口渲染：必须在 Sheet 内部取 FocusManager 与 SoftwareKeyboardController，
        // 否则拿到的是外层 Activity 窗口的实例，clearFocus/hide 对抽屉里的输入框与键盘无效
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
        fun hideKeyboard() { keyboard?.hide(); focusManager.clearFocus() }

        fun startRecordingNow() {
            hideKeyboard()
            actionTick++
            notice = ""
            wantRecord = false
            vm.toggleRecord(name.trim().ifBlank { "我的声音" }, text.trim(), target)
        }

        fun startRecording() {
            hideKeyboard()
            val t = text.trim()
            if (target != null && !cloudReady) { notice = "还没填云端 TTS 的 API Key：先点上方「去填 Key」配置，或改回「存本机」。"; return }
            if (t.isBlank()) { notice = "先填参考文本：录音时要照着它念。可以点「参考文本」右边的「换一句示例」。"; return }
            if (t.any { it in 'A'..'Z' || it in 'a'..'z' }) { notice = "参考文本里有英文字母：当前模型对英文参考会失控，换成中文说法再录。"; return }
            if (!micOk) { wantRecord = true; askMic(); return }
            startRecordingNow()
        }

        // 权限弹窗允许后自动接着录（不用用户再点一次）
        LaunchedEffect(micOk, wantRecord, rec, cloning) {
            if (micOk && wantRecord && !rec && !cloning) startRecordingNow()
        }

        fun startFileImport(uri: Uri) {
            hideKeyboard()
            val t = text.trim()
            if (target != null && !cloudReady) { notice = "还没填云端 TTS 的 API Key：先点上方「去填 Key」配置，或改回「存本机」。"; return }
            if (t.isBlank()) { notice = "先填参考文本：把音频里说的那句话一字不差填在上面（只用中文），再点导入。"; return }
            actionTick++
            notice = ""
            if (target == null) vm.importVoice(uri, name.trim().ifBlank { "我的声音" }, t)
            else vm.cloneToCloud(uri, name.trim().ifBlank { "我的声音" }, t, target!!)
        }

        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
                .padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 24.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 顶行：标题内联「?」 + 右上关闭
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                YsHelpTitle(
                    title = "克隆声音",
                    help = "给 3–12 秒清晰的中文单人声音 + 这段声音一字不差的原文，就能克隆出这个音色。存本机离线可用（模型对英文和轻声偏弱）；存云端音质更好，联网按量计费，也可借云端预设的声音。",
                    style = YsCardTitleStyle(),
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                YsIconButton(Icons.Rounded.Close, "关闭", onDismiss)
            }
            Text(
                when {
                    doneId != null -> "先试听一下，满意再设成当前音色"
                    rec -> "照着下面这句念，最多录 12 秒"
                    tab == 1 -> "把云端预设声音借到本机，存好后离线也能播讲"
                    target == null -> "存在手机本地，不耗云端额度；离线也能播讲"
                    else -> "存到云端模型账号，音质更好、不吃手机算力，联网按量计费"
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                color = cs.onSurfaceVariant,
            )

            // 分段页签（完成态隐藏）
            if (doneId == null) {
                Row(
                    Modifier.fillMaxWidth().clip(YsShape.Pill).background(cs.surface).padding(4.dp).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val segs = listOf("克隆我的声音" to Icons.Rounded.MicNone, "借云端好声音" to Icons.Rounded.Cloud)
                    segs.forEachIndexed { i, (label, ic) ->
                        val sel = tab == i
                        Row(
                            Modifier.weight(1f).heightIn(min = 44.dp).clip(YsShape.Pill)
                                .background(if (sel) GoldPrimary else Color.Transparent)
                                .selectable(selected = sel, enabled = !rec && !cloning, role = Role.Tab, onClick = {
                                    if (tab != i) { tab = i; notice = ""; dismissedTick = actionTick; pendingUri = null; pendingName = ""; pendingSize = null }
                                })
                                .padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(ic, contentDescription = null, tint = if (sel) GoldInk else cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium), color = if (sel) GoldInk else cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            // 进度与错误就地反馈（完成态不重复显示旧成功句）
            if (doneId == null) {
                val freshMsg = actionTick > dismissedTick && msg.isNotBlank() && !msg.startsWith("已") && msg != "录音中…照着参考文本念，念完点「停止并导入」（最多 12 秒）"
                if (progressBusy || notice.isNotBlank() || freshMsg) {
                    Row(
                        Modifier.fillMaxWidth().clip(YsShape.Card)
                            .background(if (!progressBusy) Danger.copy(alpha = 0.08f) else cs.surface)
                            .border(1.dp, if (!progressBusy) Danger.copy(alpha = 0.4f) else LineSubtle, YsShape.Card)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (progressBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = GoldPrimary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val t = when {
                                notice.isNotBlank() -> notice
                                savingAfterStop -> "正在把录音保存成本机音色，并做参考音频体检…"
                                cloning -> msg.ifBlank { "正在处理克隆，请稍候…" }
                                msg == "导入中…" -> "正在导入并做参考音频体检（底噪偏高会自动降噪）…"
                                else -> msg
                            }
                            Text(t, style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp), color = if (progressBusy) cs.onSurface else cs.error)
                            val showExampleFix = pendingUri == null && (notice.contains("参考文本") || msg.contains("参考文本里有英文")) && !progressBusy
                            if (showExampleFix) {
                                TextAction("填回示例句", {
                                    text = CLONE_SAMPLES[sampleIdx]
                                    textTouched = false
                                    notice = ""
                                    dismissedTick = actionTick
                                })
                            }
                        }
                        if (!progressBusy) {
                            TextAction("收起", {
                                notice = ""
                                dismissedTick = actionTick
                            })
                        }
                    }
                }
            }

            when {
                // ── 状态 2：录音中 ─────────────────────────────
                rec -> {
                    val pulse by rememberInfiniteTransition(label = "recDot").animateFloat(1f, 0.25f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "recAlpha")
                    Column(
                        Modifier.fillMaxWidth().clip(YsShape.Card).background(cs.surface)
                            .border(1.dp, GoldPrimary.copy(alpha = 0.6f), YsShape.Card).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).alpha(pulse).clip(CircleShape).background(Danger))
                            Spacer(Modifier.width(8.dp))
                            Text("正在录音", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = cs.onSurface, modifier = Modifier.weight(1f))
                            val sec = (recElapsed / 1000L).toInt().coerceIn(0, ZipVoiceTtsEngine.MAX_REF_SECONDS)
                            Text("%d:%02d / %d:%02d".format(sec / 60, sec % 60, ZipVoiceTtsEngine.MAX_REF_SECONDS / 60, ZipVoiceTtsEngine.MAX_REF_SECONDS % 60), style = MaterialTheme.typography.bodyMedium, color = GoldPrimary)
                        }
                        Box(Modifier.fillMaxWidth().height(4.dp).clip(YsShape.Pill).background(LineSubtle)) {
                            Box(Modifier.fillMaxWidth((recElapsed.toFloat() / maxRecMs).coerceIn(0f, 1f)).height(4.dp).clip(YsShape.Pill).background(GoldPrimary))
                        }
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.background).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("照着念这一句：", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                            Text(text.trim(), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), color = cs.onSurface)
                        }
                        Text("念完点「停止并克隆」，不用等满 12 秒。环境安静、离手机一拳远最好。", style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp), color = cs.onSurfaceVariant)
                        YsButtonRow(
                            left = { m -> YsSecondaryButton("取消", { vm.cancelRecord(); notice = ""; dismissedTick = actionTick; wantRecord = false }, modifier = m, fill = true) },
                            right = { m -> YsPrimaryButton(
                                if (stopRequested) "正在保存…" else if (target == null) "停止并克隆" else "停止并上传",
                                {
                                    if (!stopRequested) {
                                        stopRequested = true
                                        actionTick++
                                        vm.toggleRecord(name.trim().ifBlank { "我的声音" }, text.trim(), target)
                                    }
                                },
                                enabled = !stopRequested, icon = Icons.Rounded.Check, modifier = m, fill = true,
                            ) },
                        )
                    }
                }

                // ── 状态 3：完成结果卡 ─────────────────────────
                doneId != null -> {
                    val dn = doneVoice?.displayName?.takeIf { it.isNotBlank() } ?: doneName.ifBlank { "新声音" }
                    Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(48.dp).clip(CircleShape).background(GoldPrimary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(26.dp))
                        }
                        Text("「$dn」已经会你的声音了", style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp), color = cs.onSurface)
                        Text(
                            msg.takeIf { it.startsWith("已") } ?: "已保存好，点「试听效果」听听像不像。",
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp), color = cs.onSurfaceVariant,
                        )
                        YsPrimaryButton(
                            "试听效果",
                            {
                                val v = doneVoice
                                if (v != null) {
                                    vm.preview(v, VoiceProfileViewModel.testSentences().first().second)
                                    previewNote = "已请求用「$dn」念试听句，合成好会自动播出来（本地引擎首次合成需要几秒到几十秒）"
                                }
                            },
                            icon = Icons.Rounded.PlayArrow, enabled = doneVoice != null, modifier = Modifier.fillMaxWidth(), fill = true,
                        )
                        if (previewNote.isNotBlank()) {
                            Text(previewNote, style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp), color = GoldPrimary)
                        }
                        YsButtonRow(
                            left = { m -> YsSecondaryButton("设为当前音色", { doneVoice?.let { v -> vm.setFixed(v.id); onDismiss() } }, enabled = doneVoice != null, modifier = m, fill = true) },
                            right = { m -> YsSecondaryButton("完成", onDismiss, modifier = m, fill = true) },
                        )
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextAction("再克隆一个", { restartClone() })
                        }
                    }
                }

                // ── 状态 4：借云端好声音 ───────────────────────
                tab == 1 -> {
                    Text(
                        "让云端预设声音念一句参考话，自动存成本机克隆音色。只在借的时候用一次云端，存好后本机离线也能播讲。",
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp), color = cs.onSurfaceVariant,
                    )
                    if (!cloudReady) {
                        Column(Modifier.fillMaxWidth().clip(YsShape.Card).background(cs.surface).border(1.dp, LineSubtle, YsShape.Card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("借声音要先用一次云端合成参考句：填好云端 TTS 的 API Key 就能借，借回来存在本机离线用。", style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp), color = cs.onSurfaceVariant)
                            YsSecondaryButton("去填 Key", onConfigureCloud)
                        }
                    } else {
                        val keys = VoiceCatalog.CLOUD_PRESETS.keys.toList()
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            keys.chunked(2).forEach { pair ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    pair.forEach { k ->
                                        ClonePresetCard(
                                            title = VoiceCatalog.cloudPresetName(k) ?: k,
                                            note = VoiceCatalog.cloudPresetNote(k),
                                            enabled = !cloning && !rec,
                                            onClick = {
                                                actionTick++
                                                notice = ""
                                                vm.cloneFromCloud(VoiceCatalog.cloudPresetOriginal(k))
                                            },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // ── 状态 1 / 5：主表单（含已选文件态） ─────────
                else -> {
                    Text("保存位置", style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp), color = cs.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        YsPill("存本机", target == null, { target = null; notice = ""; dismissedTick = actionTick }, enabled = !rec && !cloning, fit = YsPillFit.Keep)
                        vm.cloudCloneModels.forEach { (m, label) ->
                            YsPill("云端 " + label, target == m, { target = m; notice = ""; dismissedTick = actionTick }, enabled = !rec && !cloning, fit = YsPillFit.Keep)
                        }
                    }
                    Text(
                        if (target == null) "存在手机本地，不耗云端额度；离线也能播讲。"
                        else "存到云端" + vm.cloudCloneModels.firstOrNull { it.first == target }?.second.orEmpty() + "：音质更好，合成时联网按量计费。",
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp), color = cs.onSurfaceVariant,
                    )
                    if (target != null && !cloudReady) {
                        Row(Modifier.fillMaxWidth().clip(YsShape.Card).background(cs.surface).border(1.dp, LineSubtle, YsShape.Card).padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("云端 TTS 还没填 API Key", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                            TextAction("去填 Key", onConfigureCloud)
                        }
                    }

                    Spacer(Modifier.height(2.dp))
                    YsField(
                        value = name, onValueChange = { name = it },
                        placeholder = "例如：我的声音、妈妈的声音",
                        label = "声音名字（选填）", modifier = Modifier.fillMaxWidth(),
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("参考文本", style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp), color = cs.onSurfaceVariant)
                            YsHelpTip(if (pendingUri == null) "录音时照着它念；只用中文，别夹英文（本地模型对英文参考会失控）。"
                            else if (target == null) "填音频里说的那句话，一字不差、只用中文；本地模型不认英文参考文本。"
                            else "填音频里说的那句话，一字不差。云端模型也支持英文，但中文参考配英文要留意。")
                            Spacer(Modifier.weight(1f))
                            TextAction("换一句示例", {
                                sampleIdx = (sampleIdx + 1) % CLONE_SAMPLES.size
                                text = CLONE_SAMPLES[sampleIdx]
                                textTouched = false
                                notice = ""
                                dismissedTick = actionTick
                            })
                        }
                        CompositionLocalProvider(LocalYsFieldDesc provides "参考文本") {
                            YsField(
                                value = text, onValueChange = { text = it; textTouched = true; notice = ""; dismissedTick = actionTick },
                                placeholder = if (pendingUri == null) "照着念的一句中文话" else "音频里说的那句话，一字不差（必填）",
                                label = null, singleLine = false, maxLines = 4, modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            when {
                                pendingUri != null -> "一字不差填文件里说的那句话，填好后点下面按钮导入；英文会被本地模型读坏，请只用中文。"
                                target == null -> "照着上面念，正常语速约 7–9 秒，不用念满 12 秒。只用中文，别夹英文。"
                                else -> "照着上面念，正常语速约 7–9 秒，不用念满 12 秒。中文参考最稳。"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp), color = cs.onSurfaceVariant,
                        )
                    }

                    val uri = pendingUri
                    if (uri != null) {
                        Row(
                            Modifier.fillMaxWidth().clip(YsShape.Card).background(cs.surface).border(1.dp, LineSubtle, YsShape.Card)
                                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(26.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(pendingName, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOf(formatCloneBytes(pendingSize), "点 × 可移除重选").filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                            }
                            YsIconButton(Icons.Rounded.Close, "移除所选文件", {
                                pendingUri = null; pendingName = ""; pendingSize = null
                            })
                        }
                        Spacer(Modifier.height(4.dp))
                        YsPrimaryButton(
                            if (target == null) "用这个文件导入本机" else "上传这个文件克隆",
                            { startFileImport(uri) },
                            enabled = !progressBusy && !rec && (target == null || cloudReady),
                            icon = Icons.Rounded.GraphicEq, modifier = Modifier.fillMaxWidth(), fill = true,
                        )
                        if (target != null && !cloudReady) {
                            Text("先点上方「去填 Key」配置云端 TTS，或改回「存本机」，就能导入这个文件。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                    } else {
                        YsButtonRow(
                            left = { m -> YsPrimaryButton("开始录音", { startRecording() }, enabled = !cloning && !progressBusy, icon = Icons.Rounded.MicNone, modifier = m, fill = true) },
                            right = { m -> YsSecondaryButton("选音频文件", { pickAudio.launch(arrayOf("audio/*")) }, enabled = !cloning && !rec, icon = Icons.Rounded.FolderOpen, modifier = m, fill = true) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ClonePresetCard(title: String, note: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier.clip(YsShape.Card).background(cs.background).border(1.dp, LineSubtle, YsShape.Card)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 76.dp)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Rounded.Cloud, contentDescription = null, tint = GoldPrimary.copy(alpha = 0.8f), modifier = Modifier.size(14.dp))
        }
        Text(note, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 2)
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
            YsPill(if (v.favorite) "已收藏" else "收藏", v.favorite, onFavorite, icon = Icons.Rounded.Star)
        }
        // 自动停用的本地克隆：说清是参考文本的问题并指向「编辑」，而不是笼统的「已禁用」
        e.fixHint?.let { Text("需修正 · " + it + " — 点「编辑」改成中文参考文本", style = MaterialTheme.typography.labelSmall.copy(lineHeight = 18.sp), color = cs.error) }
            ?: (if (v.disabled) Text("已禁用 · 不参与选声音，点「启用」恢复", style = MaterialTheme.typography.labelSmall.copy(lineHeight = 18.sp), color = cs.onSurfaceVariant)
            else e.reason?.let { Text("不可用：" + it, style = MaterialTheme.typography.labelSmall.copy(lineHeight = 18.sp), color = cs.error) })
        // 操作行：每行最多 3 颗等宽芯片；不足 3 颗留空位对齐。云端副本有 6 颗（试听/设为主音色/复制/编辑/删除/禁用），
        // 挤一行时「设为主音色」末字被裁（12-25 实测），改两行后列宽与 3 颗时完全一致
        val actions = listOfNotNull(
            "试听" to onPreview,
            "设为主音色" to onSetMain,
            onCopy?.let { "复制" to it },
            onEdit?.let { "编辑" to it },
            onDelete?.let { "删除" to it },
            onToggleDisabled?.let { (if (v.disabled) "启用" else "禁用") to it },
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            actions.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (label, onClick) ->
                        // 启用 / 禁用 / 复制 / 编辑 只改本地设置，音色当前不可用（如云端还没填 Key）也能点；试听 / 设为主音色才要求可用
                        VoiceActionChip(label, onClick, enabled = e.usable || label == "启用" || label == "禁用" || label == "复制" || label == "编辑", modifier = Modifier.weight(1f))
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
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
    val isCloudVoice = VoiceCatalog.familyOf(v.engineId) == VoiceCatalog.FAMILY_CLOUD || v.id.startsWith(com.yousheng.live.engine.tts.CloudTtsEngine.VOICE_ID_PREFIX)
    val context = LocalContext.current
    var name by remember { mutableStateOf(VoiceCatalog.meta(v).name) }
    var ref by remember { mutableStateOf(if (isLocalUser) ZipVoiceTtsEngine.referenceTextOf(context, TtsVoice(v.id, 0, "", "zh")) else "") }
    var refError by remember { mutableStateOf<String?>(null) }
    var tags by remember { mutableStateOf(v.tags) }
    var speed by remember { mutableStateOf(v.speed) }
    var emotion by remember { mutableStateOf(v.param("emotion")) }
    var instruction by remember { mutableStateOf(v.param("instruction")) }
    AlertDialog(
    modifier = Modifier.imePadding(), properties = YsDialogProps,
        onDismissRequest = onDismiss,
        title = {
            val note = when { isLocalUser -> "参考音频本身不能替换；换声音请重新克隆一个。"; isCloudVoice -> "云端的发音人（服务商里的声音）改不了；「复制」可以在本机存一份不同名字 / 语速 / 标签的副本。"; else -> null }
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
                if (!isCloudVoice) {
                    InField("情绪预设（如 温暖、欢快；引擎支持时生效）") { YsField(value = emotion, onValueChange = { emotion = it }, placeholder = "") }
                    InField("朗读指令（如 像聊天一样自然）") { YsField(value = instruction, onValueChange = { instruction = it }, placeholder = "") }
                }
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
                } else if (isCloudVoice) {
                    // 云端 params 存的是 ref，原样保留，只改名字/标签/语速
                    onSave(v.copy(displayName = name.trim(), tags = tags.trim(), speed = speed, params = v.params))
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