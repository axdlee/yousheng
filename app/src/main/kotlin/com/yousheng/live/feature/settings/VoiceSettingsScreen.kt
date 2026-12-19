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
import com.yousheng.live.engine.tts.TtsVoice
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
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

    fun setEnabled(on: Boolean) = viewModelScope.launch { settings.setPttEnabled(on) }
    fun setMaxSeconds(n: Int) = viewModelScope.launch { settings.setPttMaxSeconds(n) }
    fun setKeepAsr(on: Boolean) = viewModelScope.launch { settings.setPttKeepAsr(on) }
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
        YsScrollColumn(padding) {
            YsSectionLabel("播讲引擎")
            YsCard {
                Text(
                    "本地 ZipVoice-Distill INT8 是主引擎：零样本克隆，音色来自你导入的参考音频 + 一字不差的参考文本，不依赖网络。云端 CosyVoice2 作兜底：本地失败、模型缺失或机身较热时自动接管；两者都不可用时底乐垫场。",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                )
                Text("引擎选择", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("auto" to "自动（本地优先）", "zipvoice" to "只用本地 ZipVoice", "cloud" to "只用云端").forEach { (k, label) ->
                        YsPill(text = label, selected = settings.ttsEngine == k, onClick = { vm.setTtsEngine(k) })
                    }
                }
                val (zdir, zmissing) = remember { ZipVoiceTtsEngine.modelStatus(context) }
                Hairline()
                StatusRow(if (zmissing.isEmpty()) "本地模型就绪 · " + zdir.name else "本地模型缺失 · " + zmissing.joinToString("、"), zmissing.isEmpty())
                Text(zdir.absolutePath, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                Hairline()
                YsRow(title = "音色管理与克隆", icon = Icons.Outlined.RecordVoiceOver, subtitle = "本地音色 = 3–12 秒参考音频 + 一字不差的参考文本；云端预设只能云端用，可借声音到本地", onClick = onOpenVoices)
            }
            YsSectionLabel("云端 TTS（兜底 / 可选）")
            YsCard {
                val cloud by vm.cloud.collectAsState()
                val custom by vm.customVoices.collectAsState()
                val msg by vm.cloudMsg.collectAsState()
                var keyText by remember { mutableStateOf("") }
                Text(
                    "OpenAI 兼容 /audio/speech 接口，默认硅基流动 CosyVoice2（8 个预设音色，支持克隆音色）。引擎选「自动」时本地失败 / 机身较热才走云端；选「只用云端」则全部由云端出声，未配置或请求失败时底乐垫场。",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                )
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
                if (cloud.model == CloudTtsConfig.MODEL_MOSS_TTSD) Text("CosyVoice2 有 8 个预设音色（Anna、Bella、David…）；MOSS-TTSD 只用克隆音色（quanjie / dong1 / leijun 已验证可用），它的预设音色名尚未核实，别选。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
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
            YsSectionLabel("浮窗权限")
            YsCard {
                StatusRow(if (overlayOk) "已授权" else "未授权", overlayOk, action = if (!overlayOk) ({ TextAction("去授权", { overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))) }) }) else null)
                YsPrimaryButton(if (floating) "隐藏浮窗" else if (overlayOk) "显示浮窗" else "去授权并显示浮窗", onClick = {
                    if (overlayOk) FloatingWindow.toggle(context) else overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
                })
                Text("不授权浮窗时，首页与通知栏仍可完整操作", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            }
            YsSectionLabel("麦克风权限")
            YsCard {
                StatusRow(if (micOk) "已授权" else "未授权", micOk, action = if (!micOk) ({ TextAction("去授权", { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) }) else null)
                Column(Modifier.fillMaxWidth()) {
                    YsSwitchRow("按住说话", "默认关闭：需 POC-02 真机确认与直播麦克风不冲突后再开；直播时优先触屏 / 通知操作", checked = ptt.enabled, onChange = { vm.setEnabled(it) })
                    Hairline()
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text("单次最长", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(15, 30, 45, 60).forEach { n -> YsPill(text = n.toString() + " 秒", selected = ptt.maxSeconds == n, onClick = { vm.setMaxSeconds(n) }) }
                        }
                    }
                    Hairline()
                    YsSwitchRow("识别后保留 ASR 常驻", "关：松手识别完即释放（省约 230 MB，下次多等 1.5 s）；开：直播期间更快", checked = ptt.keepAsrLoaded, onChange = { vm.setKeepAsr(it) })
                }
            }
            YsSectionLabel("离线 ASR")
            YsCard {
                val sense = remember { ModelStore.senseVoiceStatus(context) }
                Text("SenseVoiceSmall int8：" + (if (sense.ready) "模型就绪 " + sense.name else "缺失 " + sense.missing.joinToString()), style = MaterialTheme.typography.bodyMedium, color = if (sense.ready) cs.primary else cs.error)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (asrLoaded) "已加载" else "未加载", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
                    YsSecondaryButton("预加载", onClick = { vm.preload() }, enabled = sense.ready)
                    YsSecondaryButton("释放", onClick = { vm.release() })
                }
            }
            YsSectionLabel("录音能力检查")
            YsCard {
                YsPrimaryButton("录 2 秒并检查", onClick = { if (micOk) vm.runCheck(context.applicationContext) }, enabled = micOk)
                Text(check, style = MaterialTheme.typography.bodyMedium, color = if (check.startsWith("录音失败")) cs.error else cs.onSurfaceVariant)
            }
            YsSectionLabel("快捷命令（本地解析，离线可用）")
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
