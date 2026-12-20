package com.yousheng.live.feature.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.RecordVoiceOver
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.PttSettings
import com.yousheng.live.core.data.SettingsRepository
import com.yousheng.live.engine.asr.PttRecorder
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.CloudTtsEngine
import com.yousheng.live.engine.tts.TtsParams
import com.yousheng.live.engine.tts.PcmDecoder
import com.yousheng.live.engine.tts.PolyphoneFixer
import com.yousheng.live.engine.tts.TtsVoice
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import com.yousheng.live.engine.model.ModelImporter
import com.yousheng.live.engine.model.ModelPackage
import com.yousheng.live.engine.command.Command
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.feature.playback.PlaybackLink
import android.media.MediaPlayer
import java.io.File
import com.yousheng.live.feature.overlay.FloatingWindow
import com.yousheng.live.feature.overlay.PttController
import com.yousheng.live.probe.model.ModelStore
import com.yousheng.live.probe.report.ProbeLog
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.components.YsSwitchRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class VoiceSettingsViewModel(private val settings: SettingsRepository) : ViewModel() {
    val ptt = settings.pttSettings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PttSettings())
    val asrLoaded = MutableStateFlow(false)
    val check = MutableStateFlow("尚未检查")
    val prefs = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.yousheng.live.core.data.Settings())

    // ---------------------------------------------------------------- 云端 TTS（ADR 0008）

    val cloud = settings.cloudTts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CloudTtsConfig("", ""))
    val cloudMsg = MutableStateFlow("")
    val importing = MutableStateFlow(false)
    val importMsg = MutableStateFlow<String?>(null)
    /** 模型文件变化后让页面重新计算就绪状态 */
    val modelTick = MutableStateFlow(0)
    /** 服务商 voice/list 返回的克隆音色（硅基流动：speech:xxx:...） */
    val customVoices = MutableStateFlow<List<TtsVoice>>(emptyList())

    fun setCloudModel(m: String) = viewModelScope.launch { settings.saveCloudTts(cloud.value.copy(model = m, voice = "")) }
    fun setCloudVoice(v: String) = viewModelScope.launch { settings.saveCloudTts(cloud.value.copy(voice = v)) }
    /** 空 Key 不覆盖已保存的 Key */
    fun saveCloudKey(k: String) = viewModelScope.launch { settings.saveCloudTts(cloud.value.copy(apiKey = k.trim())); cloudMsg.value = "API Key 已保存" }
    fun clearCloudKey() = viewModelScope.launch { settings.clearCloudTtsKey(); cloudMsg.value = "已清除 API Key" }

    fun fetchCustomVoices() = viewModelScope.launch {
        val cfg = cloud.value
        if (!cfg.isConfigured) { cloudMsg.value = "请先填写 API Key"; return@launch }
        cloudMsg.value = "拉取克隆音色…"
        val r = withContext(Dispatchers.IO) { runCatching { CloudTtsEngine.fetchCustomVoices(cfg) } }
        r.onSuccess { customVoices.value = it; cloudMsg.value = "已拉取 " + it.size + " 个克隆音色" }
            .onFailure { cloudMsg.value = "拉取失败：" + it.message }
    }

    /** 云端试听：按当前模型/音色合成一句并播放，同时验证 Key 可用。 */
    fun testCloud(context: Context, apiKey: String) = viewModelScope.launch {
        val cfg = cloud.value.let { if (it.isConfigured) it else it.copy(apiKey = apiKey.trim()) }
        if (!cfg.isConfigured) { cloudMsg.value = "请先填写 API Key"; return@launch }
        cloudMsg.value = "合成中…"
        cloudMsg.value = withContext(Dispatchers.IO) {
            runCatching {
                val eng = CloudTtsEngine(cfg)
                eng.prepare()
                val f = File(context.cacheDir, "cloud-preview.wav")
                val res = eng.synthesize("晚上好，欢迎来到直播间，今晚我们一起慢慢聊。", TtsParams(0), f)
                val mp = MediaPlayer()
                mp.setDataSource(f.absolutePath); mp.prepare()
                mp.setOnCompletionListener { it.release() }
                mp.start()
                "成功：" + cfg.model + " · " + cfg.voice + " · " + res.durationMs + " ms 音频 / " + res.wallMs + " ms 耗时 · RTF " + "%.2f".format(res.rtf)
            }.getOrElse { ProbeLog.add("CloudTTS", "试听失败 " + it.message); "失败：" + it.message }
        }
    }

    // ---------------------------------------------------------------- 本地 ZipVoice（ADR 0010）

    fun setTtsEngine(e: String) = viewModelScope.launch { settings.setTtsEngine(e) }
    fun setThermalGuard(v: String) = viewModelScope.launch { settings.setThermalGuard(v) }

    fun setEnabled(on: Boolean) = viewModelScope.launch { settings.setPttEnabled(on) }
    fun setMaxSeconds(n: Int) = viewModelScope.launch { settings.setPttMaxSeconds(n) }
    fun setKeepAsr(on: Boolean) = viewModelScope.launch { settings.setPttKeepAsr(on) }
    /** 从 zip 导入模型包（PRD 音色中心「模型下载导入校验」），文件放对位置后由各引擎的 modelStatus 口径校验 */
    fun importModel(context: Context, uri: Uri, pkg: ModelPackage?) = viewModelScope.launch {
        importing.value = true; importMsg.value = null
        try {
            val r = withContext(Dispatchers.IO) { ModelImporter.import(context, uri, pkg) }
            importMsg.value = if (r.ok) "已导入「" + r.pkg.title + "」：" + r.fileCount + " 个文件，" + (r.bytes / 1_048_576) + " MB，校验通过"
            else "已写入 " + r.fileCount + " 个文件，但「" + r.pkg.title + "」还缺：" + r.missing.joinToString("、")
        } catch (e: Exception) {
            importMsg.value = "导入失败：" + (e.message ?: e.javaClass.simpleName)
        } finally { importing.value = false; modelTick.value++ }
    }

    fun preload() = viewModelScope.launch { withContext(Dispatchers.IO) { asrLoaded.value = AppGraph.asr.load() } }
    fun release() = viewModelScope.launch { withContext(Dispatchers.IO) { AppGraph.asr.release(); asrLoaded.value = false } }

    /** 录音能力检查：录 2 秒，看能否拿到有效声音、是否被系统静音，并用 ASR 回识别。 */
    fun runCheck(context: Context) = viewModelScope.launch {
        check.value = "录音 2 秒…"
        val r = withContext(Dispatchers.IO) {
            val rec = PttRecorder(context, 2)
            val err = rec.start()
            if (err != null) return@withContext "录音失败：" + err
            Thread.sleep(2300)
            val res = rec.stop() ?: return@withContext "录音失败：无数据"
            val text = if (res.durationMs > 300 && res.rmsDb > -55.0) { AppGraph.asr.load(); AppGraph.asr.recognize(res.samples, res.sampleRate) } else ""
            asrLoaded.value = AppGraph.asr.isLoaded
            val head = "时长 " + res.durationMs + " ms · 电平 " + "%.1f".format(res.rmsDb) + " dBFS · 峰值 " + res.peak
            when {
                res.silenced -> head + "\n被系统静音：有其他 App（如直播软件）正占着麦克风，Android 只允许一个 App 收音；直播时请用触屏 / 通知 / 浮窗文字指令"
                res.durationMs <= 300 -> head + "\n录音太短：没有拿到足够数据，请再试一次；仍不行就看「运行诊断」里的麦克风权限"
                res.rmsDb <= -55.0 -> head + "\n几乎听不到声音：请对着手机麦克风说一句话再试；仍无声就检查麦克风是否被遮挡或被其他 App 占用"
                text.isBlank() -> head + "\n有声音但没识别出文字：环境太吵或说的不是中文，靠近一点再说"
                else -> head + "\n识别：" + text
            }
        }
        check.value = r
    }

    // ---------------------------------------------------------------- 多音字消歧（ADR 0015）
    val polyRules = MutableStateFlow<List<PolyphoneFixer.Rule>>(emptyList())
    val polyMsg = MutableStateFlow("")

    init { viewModelScope.launch { settings.settings.collect { polyRules.value = PolyphoneFixer.decode(it.polyphoneRules) } } }

    fun setPolyphoneFix(on: Boolean) = viewModelScope.launch { settings.setPolyphoneFix(on) }

    fun addPolyRule(from: String, to: String) {
        val f = from.trim(); val t = to.trim()
        polyMsg.value = when {
            f.isEmpty() || t.isEmpty() -> "原文和替换都要填"
            f == t -> "原文和替换一样，没有意义"
            else -> { savePolyRules(polyRules.value.filterNot { it.from == f } + PolyphoneFixer.Rule(f, t)); "已添加「$f」→「$t」，下次合成立刻生效" }
        }
    }

    fun removePolyRule(from: String) { savePolyRules(polyRules.value.filterNot { it.from == from }); polyMsg.value = "已删除「$from」" }

    private fun savePolyRules(rules: List<PolyphoneFixer.Rule>) = viewModelScope.launch {
        settings.setPolyphoneRules(PolyphoneFixer.encode(rules)); polyRules.value = rules
    }

    /** 用主音色（没设就第一个可用音色）试听一句：走播放服务的正式合成链路，听到的就是多音字处理后的效果 */
    fun previewPoly(context: Context, text: String) = viewModelScope.launch {
        val fixed = prefs.value.voiceId
        val voice = if (fixed.isNotBlank()) fixed else withContext(Dispatchers.IO) { AppGraph.db.voiceProfileDao().allActive().firstOrNull()?.id } ?: ""
        if (voice.isBlank()) { polyMsg.value = "还没有可用音色：先到「音色管理」设一个主音色"; return@launch }
        polyMsg.value = "合成中…"
        val r = PlaybackLink.send(context, Command(CommandAction.PREVIEW, CommandSource.UI, ApplyMode.NOW, mapOf("voiceId" to voice, "text" to text, "force" to "true")))
        polyMsg.value = r.message
    }

    companion object {
        fun factory() = viewModelFactory { initializer { VoiceSettingsViewModel(AppGraph.settings) } }
    }
}

/** 语音控制 / 浮窗设置（F-19 / F-20）：权限、按住说话开关与上限、录音能力检查、ASR 预加载、快捷命令。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsScreen(onBack: () -> Unit, onOpenVoices: () -> Unit = {}, vm: VoiceSettingsViewModel = androidx.lifecycle.viewmodel.compose.viewModel(factory = VoiceSettingsViewModel.factory())) {
    val context = LocalContext.current
    val ptt by vm.ptt.collectAsState()
    val asrLoaded by vm.asrLoaded.collectAsState()
    val check by vm.check.collectAsState()
    val settings by vm.prefs.collectAsState()
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var micOk by remember { mutableStateOf(PttController.hasMicPermission(context)) }
    // 从系统设置页返回时刷新权限状态（用户可能在系统页里直接改了开关）
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        overlayOk = Settings.canDrawOverlays(context); micOk = PttController.hasMicPermission(context)
        onPauseOrDispose { }
    }
    val floating by FloatingWindow.shown.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val overlayLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        overlayOk = Settings.canDrawOverlays(context)
        // 授权回来直接把浮窗亮出来，省得再点一次
        if (overlayOk && !FloatingWindow.shown.value) FloatingWindow.show(context)
    }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { micOk = it }
    LaunchedEffect(Unit) { vm.asrLoaded.value = AppGraph.asr.isLoaded }
    val cs = MaterialTheme.colorScheme

    YsScaffold(
        title = "语音控制",
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val importing by vm.importing.collectAsState()
        val importMsg by vm.importMsg.collectAsState()
        val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importModel(context.applicationContext, it, null) } }
        YsScrollColumn(padding) {
            YsSectionLabel("播讲引擎", help = "云端 CosyVoice2 优先（音质好、延迟低）；没配 Key、云端失败或选「只用本地」时由本地 ZipVoice-Distill INT8 兜底（零样本克隆，音色来自导入的参考音频 + 参考文本，离线可用）；两者都不可用时底乐垫场。")
            YsCard {
                Text("引擎选择", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("auto" to "自动（云端优先）", "zipvoice" to "只用本地 ZipVoice", "cloud" to "只用云端").forEach { (k, label) ->
                        YsPill(text = label, selected = settings.ttsEngine == k, onClick = { vm.setTtsEngine(k) })
                    }
                }
                Hairline()
                Text("本地合成过热保护", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("relaxed" to "宽松 · 系统报严重过热才停", "standard" to "标准", "off" to "关").forEach { (k, label) ->
                        YsPill(text = label, selected = settings.thermalGuard == k, onClick = { vm.setThermalGuard(k) })
                    }
                }
                Text("只影响本地 ZipVoice 的后台补货与前瞻合成，云端合成不受影响；系统过热会自己降频，关掉也不会损坏手机。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                val modelTick by vm.modelTick.collectAsState()  // 直接读 .value 不会触发重组，状态行会停在导入前的旧文案
                // 正式包内置模型首启在后台释放：释放中显示进度，释放完（running 翻转）重算就绪状态
                val bundle by com.yousheng.live.engine.model.BundledModels.progress.collectAsState()
                val (zdir, zmissing) = remember(modelTick, bundle.running, bundle.finished) { ZipVoiceTtsEngine.modelStatus(context) }
                Hairline()
                if (bundle.running) StatusRow("内置模型释放中 " + bundle.percent + "% · " + bundle.current.substringAfterLast('/'), true)
                else StatusRow(if (zmissing.isEmpty()) "本地模型就绪 · " + zdir.name + (if (bundle.finished) "（安装包内置）" else "") else "本地模型缺失 · " + zmissing.joinToString("、"), zmissing.isEmpty())
                Text(zdir.absolutePath, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                Hairline()
                ImportModelRow(vm, importing, importMsg) { importLauncher.launch(arrayOf("*/*")) }
                Hairline()
                YsRow(title = "音色管理与克隆", icon = Icons.Outlined.RecordVoiceOver, help = "本地音色 = 3–12 秒参考音频 + 一字不差的参考文本；云端预设只能云端用，可借声音到本地", onClick = onOpenVoices)
            }
            YsSectionLabel("云端 TTS", help = "兜底 / 可选。OpenAI 兼容 /audio/speech 接口，默认硅基流动 CosyVoice2（8 个预设音色，支持克隆）；「自动」时云端优先（本地克隆音色先本地），「只用云端」未配置或失败时底乐垫场。MOSS-TTSD 只能用克隆音色：先在服务商控制台用参考音频创建，再「拉取克隆音色」。")
            YsCard {
                val cloud by vm.cloud.collectAsState()
                val custom by vm.customVoices.collectAsState()
                val msg by vm.cloudMsg.collectAsState()
                var keyText by remember { mutableStateOf("") }
                if (!cloud.isConfigured) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("还没有账号？", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    TextAction("注册硅基流动（邀请码 kIXS1Gw6）", { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://cloud.siliconflow.cn/i/kIXS1Gw6"))) })
                }
                Text(if (cloud.isConfigured) "API Key 已保存（末 4 位 " + cloud.apiKey.takeLast(4) + "），粘贴新 Key 可覆盖" else "API Key", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    YsField(value = keyText, onValueChange = { keyText = it.trim() }, placeholder = "sk-…", modifier = Modifier.weight(1f))
                    YsSecondaryButton("保存", onClick = { vm.saveCloudKey(keyText); keyText = "" }, enabled = keyText.isNotBlank())
                    if (cloud.isConfigured) YsSecondaryButton("清除", onClick = { vm.clearCloudKey() })
                }
                Text("模型", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(CloudTtsConfig.MODEL_COSYVOICE2 to "CosyVoice2 0.5B", CloudTtsConfig.MODEL_MOSS_TTSD to "MOSS-TTSD").forEach { (m, label) ->
                        YsPill(text = label, selected = cloud.model == m, onClick = { vm.setCloudModel(m) })
                    }
                }
                Text("音色（预设 + 克隆）", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CloudTtsEngine.presetVoices(cloud.model).forEach { v -> YsPill(text = v.displayName, selected = cloud.voice == v.ref, onClick = { vm.setCloudVoice(v.ref!!) }) }
                    custom.forEach { v -> YsPill(text = v.displayName, selected = cloud.voice == v.ref, onClick = { vm.setCloudVoice(v.ref!!) }, icon = Icons.Outlined.RecordVoiceOver) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    YsSecondaryButton("拉取克隆音色", onClick = { vm.fetchCustomVoices() }, enabled = cloud.isConfigured)
                    YsPrimaryButton("试听", onClick = { vm.testCloud(context, keyText) }, enabled = cloud.isConfigured || keyText.isNotBlank(), fill = false)
                }
                if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodyMedium, color = if (msg.startsWith("成功") || msg.startsWith("已") || msg.startsWith("API")) cs.primary else cs.onSurfaceVariant)
            }
            YsSectionLabel("多音字纠正", help = "TTS 遇到多音字（干燥的干、慢慢地走的地、跑得快的得）可能读错音。开启后把这类字换成只有一种读法的同音字再送 TTS（「干燥→甘燥」「慢慢地→慢慢的」），只改朗读文本，不动素材原文、不改模型、不拖慢生成；内置常见规则可整体关闭，自己加的规则始终生效，换了更强的 TTS 也留着。")
            PolyphoneCard(vm, settings)
            YsSectionLabel("浮窗权限", help = "不授权浮窗时，首页与通知栏仍可完整操作")
            YsCard {
                StatusRow(if (overlayOk) "已授权" else "未授权", overlayOk, action = if (!overlayOk) ({ TextAction("去授权", { overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))) }) }) else null)
                YsPrimaryButton(if (floating) "隐藏浮窗" else if (overlayOk) "显示浮窗" else "去授权并显示浮窗", onClick = {
                    if (overlayOk) FloatingWindow.toggle(context) else overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
                })
            }
            YsSectionLabel("麦克风权限")
            YsCard {
                StatusRow(if (micOk) "已授权" else "未授权", micOk, action = if (!micOk) ({ TextAction("去授权", { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) }) else null)
                Column(Modifier.fillMaxWidth()) {
                    YsSwitchRow("按住说话", help = "不会抢直播 App 的麦克风；直播 App 占麦时系统会静音本应用的录音，浮窗会提示「直播占麦中」，此时用按钮 / 通知操作。关闭后浮窗不显示说话条", checked = ptt.enabled, onChange = { vm.setEnabled(it) })
                    Hairline()
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text("单次最长", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(15, 30, 45, 60).forEach { n -> YsPill(text = n.toString() + " 秒", selected = ptt.maxSeconds == n, onClick = { vm.setMaxSeconds(n) }) }
                        }
                    }
                    Hairline()
                    YsSwitchRow("识别后保留 ASR 常驻", help = "关：松手识别完即释放（省约 230 MB，下次多等 1.5 s）；开：直播期间更快", checked = ptt.keepAsrLoaded, onChange = { vm.setKeepAsr(it) })
                }
            }
            YsSectionLabel("离线 ASR")
            YsCard {
                val modelTick by vm.modelTick.collectAsState()
                val bundle by com.yousheng.live.engine.model.BundledModels.progress.collectAsState()
                val para = remember(modelTick, bundle.running, bundle.finished) { ModelStore.paraformerStatus(context) }
                val sense = remember(modelTick, bundle.running, bundle.finished) { ModelStore.senseVoiceStatus(context) }
                // POC-08 定稿：Paraformer-Small 为主，SenseVoice 只作回退；两行各报各的模型状态
                Text("Paraformer-Small int8（主）：" + (if (para.ready) "模型就绪 " + para.name else "缺失 " + para.missing.joinToString()), style = MaterialTheme.typography.bodyMedium, color = if (para.ready) cs.primary else cs.error)
                Text("SenseVoiceSmall int8（回退）：" + (if (sense.ready) "模型就绪" else "缺失 " + sense.missing.joinToString()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (asrLoaded) "已加载" else "未加载", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
                    YsSecondaryButton("导入 zip", onClick = { importLauncher.launch(arrayOf("*/*")) }, enabled = !importing)
                    YsSecondaryButton("预加载", onClick = { vm.preload() }, enabled = para.ready || sense.ready)
                    YsSecondaryButton("释放", onClick = { vm.release() })
                }
            }
            YsSectionLabel("录音能力检查")
            YsCard {
                YsPrimaryButton("录 2 秒并检查", onClick = { if (micOk) vm.runCheck(context.applicationContext) }, enabled = micOk)
                Text(check, style = MaterialTheme.typography.bodyMedium, color = if (check.startsWith("录音失败")) cs.error else cs.onSurfaceVariant)
            }
            YsSectionLabel("快捷命令", help = "本地解析，离线可用；按住说话时说出这些话即可控制播放")
            YsCard {
                Text(
                    "暂停 / 继续 / 下一条 / 我来说两句 / 停止陪伴\n" +
                        "音乐小一点 / 人声调到六十 / 只放音乐五分钟 / 先安静两分钟\n" +
                        "换一个话题 / 插播一条笑话 / 接下来讲三个冷笑话 / 换成深夜电台\n" +
                        "换个温柔的女声 / 内容换一批 / 原创多一点 / 别再讲这一条 / 把这个收藏",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurface,
                )
            }
        }
    }
}

/** 权限状态行：左侧 已授权 / 未授权，右侧「去授权」 */
@Composable
private fun StatusRow(text: String, ok: Boolean, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        if (action != null) action()
    }
}

/** 行间发丝线（设计稿 .sw / .it 的 border-bottom） */
@Composable
private fun Hairline() = HorizontalDivider(color = LineSubtle, thickness = 1.dp)

/** 模型包导入入口 + 结果文案（TTS / ASR 共用同一个 launcher，按 zip 内容自动识别是哪个包） */
@Composable
private fun ImportModelRow(vm: VoiceSettingsViewModel, importing: Boolean, importMsg: String?, onImport: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    YsRow(
        title = if (importing) "正在导入模型包…" else "导入模型包（zip）",
        icon = Icons.Outlined.FileDownload,
        help = "电脑上把模型目录压缩成 zip，传到手机后在这里选它；zip 顶层目录名需为 zipvoice-distill-int8 或 sherpa-onnx-… 的模型目录名，导入后自动校验",
        onClick = onImport, enabled = !importing,
    )
    importMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("已导入")) cs.primary else cs.error) }
}
/** 多音字纠正卡：内置开关 + 用户规则 + 试听一句（显示实际送 TTS 的文本） */
@Composable
private fun PolyphoneCard(vm: VoiceSettingsViewModel, settings: com.yousheng.live.core.data.Settings) {
    val rules by vm.polyRules.collectAsState()
    val msg by vm.polyMsg.collectAsState()
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    var sentence by remember { mutableStateOf("房间很干燥，他慢慢地走着，觉得轻松多了。") }
    val processed = PolyphoneFixer.apply(sentence, settings.polyphoneFix, rules)
    YsCard {
        YsSwitchRow("内置规则", subtitle = "干燥→甘燥、角色→爵色、慢慢地→慢慢的…共 " + PolyphoneFixer.builtinCount + " 条", checked = settings.polyphoneFix, onChange = { vm.setPolyphoneFix(it) })
        Hairline()
        Text("自己加规则", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
        Text("听到读错的词 → 换成读法唯一的同音字。全局替换、先于内置执行，可覆盖内置规则。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        for (r in rules) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("「" + r.from + "」→「" + r.to + "」", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
                TextAction("删除", onClick = { vm.removePolyRule(r.from) }, danger = true)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            YsField(from, onValueChange = { from = it }, placeholder = "原文，如：干燥", modifier = Modifier.weight(1f))
            YsField(to, onValueChange = { to = it }, placeholder = "同音字，如：甘燥", modifier = Modifier.weight(1f))
            YsSecondaryButton("添加", onClick = { vm.addPolyRule(from, to); from = ""; to = "" }, enabled = from.isNotBlank() && to.isNotBlank(), fill = false)
        }
        Hairline()
        Text("试听一句（主音色，走正式合成链路）", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
        YsField(sentence, onValueChange = { sentence = it }, placeholder = "输入一句话", modifier = Modifier.fillMaxWidth(), singleLine = false, maxLines = 3)
        Text(if (processed != sentence) "送 TTS：" + processed else "这句话没有需要替换的地方", style = MaterialTheme.typography.bodySmall, color = if (processed != sentence) cs.primary else cs.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        YsSecondaryButton("试听", onClick = { vm.previewPoly(context, sentence) }, enabled = sentence.isNotBlank())
        if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    }
}
