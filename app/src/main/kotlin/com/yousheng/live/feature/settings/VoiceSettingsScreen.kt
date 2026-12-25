package com.yousheng.live.feature.settings

import com.yousheng.live.engine.model.ModelPackages
import androidx.compose.ui.unit.sp
import com.yousheng.live.engine.model.LocalTtsBootstrap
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
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.MicNone
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.yousheng.live.engine.tts.SuxinLightTtsEngine
import com.yousheng.live.engine.model.DownloadMirrors
import com.yousheng.live.engine.model.ModelDownloadCatalog
import com.yousheng.live.engine.model.ModelDownloadManager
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
import com.yousheng.live.engine.model.ModelStore
import com.yousheng.live.core.diag.ProbeLog
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsScaffold
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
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
    val asrLoading = MutableStateFlow(false)
    val checkingMic = MutableStateFlow(false)
    val check = MutableStateFlow("尚未检查")
    val prefs = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.yousheng.live.core.data.Settings())

    // ---------------------------------------------------------------- 云端 TTS（ADR 0008）

    val cloud = settings.cloudTts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CloudTtsConfig("", ""))
    val cloudMsg = MutableStateFlow("")
    val importing = MutableStateFlow(false)
    val importMsg = MutableStateFlow<String?>(null)
    val downloadMsg = MutableStateFlow<String?>(null)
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
        r.onSuccess {
            if (it == null) cloudMsg.value = "服务商没返回音色表（网络或 Key 问题），已保留现有克隆音色，稍后再拉"
            else { customVoices.value = it; cloudMsg.value = "已拉取 " + it.size + " 个克隆音色" }
        }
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
                "成功：" + cfg.model + " · " + cfg.voice + " · " + res.durationMs + " ms 音频 / " + res.wallMs + " ms 耗时 · 实时率 RTF " + "%.2f".format(res.rtf)
            }.getOrElse { ProbeLog.add("CloudTTS", "试听失败 " + it.message); "失败：" + it.message }
        }
    }

    // ---------------------------------------------------------------- 本地 ZipVoice（ADR 0010）

    fun setTtsEngine(e: String) = viewModelScope.launch { settings.setTtsEngine(e) }
    fun setThermalGuard(v: String) = viewModelScope.launch { settings.setThermalGuard(v) }
    fun setZipThreads(n: Int) = viewModelScope.launch { settings.setZipThreads(n) }
    fun setZipSteps(n: Int) = viewModelScope.launch { settings.setZipSteps(n) }
    fun setVoiceStrict(on: Boolean) = viewModelScope.launch { settings.setVoiceStrict(on) }

    fun setEnabled(on: Boolean) = viewModelScope.launch { settings.setPttEnabled(on) }
    fun setMaxSeconds(n: Int) = viewModelScope.launch { settings.setPttMaxSeconds(n) }
    fun setKeepAsr(on: Boolean) = viewModelScope.launch { settings.setPttKeepAsr(on) }
    fun setTakeoverRemind(n: Int) = viewModelScope.launch { settings.setTakeoverRemindSec(n) }
    fun setDuckAttack(ms: Int) = viewModelScope.launch { settings.setDuckAttackMs(ms) }
    fun setDuckRelease(ms: Int) = viewModelScope.launch { settings.setDuckReleaseMs(ms) }
        /** 真实下载官方归档并安装：跑在 AppGraph.scope，离开页面不中断；进度与结果见 ModelDownloadManager.active。下载源按 Settings.mirrorId / 测速排名 */
    fun download(context: Context, pkg: ModelPackage) = viewModelScope.launch {
        val s = prefs.value
        ModelDownloadManager.start(AppGraph.scope, context, pkg, plan = ModelDownloadManager.MirrorPlan(s.mirrorId, s.mirrorRank, s.mirrorTestedAt)) { rank ->
            AppGraph.scope.launch { settings.saveMirrorRank(rank) } // 测速在 IO 线程回调，保存放到应用级作用域，离开页面也不丢
        }
    }

    // ---------------------------------------------------------------- 下载源（国内镜像，engine/model/DownloadMirrors）
    val testing = MutableStateFlow(false)
    /** 最近一次测速结果（快的在前）；null = 还没测 */
    val probes = MutableStateFlow<List<DownloadMirrors.Probe>?>(null)
    val testMsg = MutableStateFlow<String?>(null)

    fun setMirror(id: String) = viewModelScope.launch { settings.setMirror(id) }
    fun setMirrorCustom(raw: String) = viewModelScope.launch { settings.setMirrorCustom(raw) }
    fun setAsrModel(id: String) = viewModelScope.launch { settings.setAsrModel(id) }

    /** 手动测速：各源并行拉样本文件 512 KiB，结果按快慢排序并保存为排名（自动模式按它选源） */
    fun testMirrors() = viewModelScope.launch {
        testing.value = true; probes.value = null; testMsg.value = null
        val r = withContext(Dispatchers.IO) { runCatching { DownloadMirrors.speedTest(ModelDownloadCatalog.entries.first().let { it.url }, altUrl = ModelDownloadCatalog.entries.first().altUrls.firstOrNull()) } }
        testing.value = false
        r.onSuccess { probes.value = it; settings.saveMirrorRank(it.map { p -> p.mirror.id }) }
            .onFailure { testMsg.value = "测速失败：" + (it.message ?: "未知错误") }
    }

    /** 从 zip 导入模型包（PRD 音色中心「模型下载导入校验」），文件放对位置后由各引擎的 modelStatus 口径校验 */

    fun importModel(context: Context, uri: Uri, pkg: ModelPackage?) = viewModelScope.launch {
        importing.value = true; importMsg.value = null
        try {
            val r = withContext(Dispatchers.IO) { ModelImporter.import(context, uri, pkg) }
            importMsg.value = if (r.ok) "已导入「" + r.pkg.title + "」：" + r.fileCount + " 个文件，" + (r.bytes / 1_048_576) + " MB，校验通过"
            else "已写入 " + r.fileCount + " 个文件，但「" + r.pkg.title + "」还缺：" + r.missing.joinToString("、")
            if (r.ok) {
                // 导入成功立即同步音色表、补默认主音色并通知运行中的服务重查引擎，不用重启（ADR 0030）
                withContext(Dispatchers.IO) {
                    runCatching {
                        if (ZipVoiceTtsEngine.isModelReady(context)) LocalTtsBootstrap.syncAfterZipInstall(context)
                        else {
                            com.yousheng.live.engine.tts.FixedLocalEngines.syncAll(context, AppGraph.db.voiceProfileDao())
                            AppGraph.ensureDefaultVoice()
                        }
                    }
                }
                PlaybackLink.refreshTtsEngines()
            }
        } catch (e: Exception) {
            importMsg.value = "导入失败：" + (e.message ?: e.javaClass.simpleName)
        } finally { importing.value = false; modelTick.value++ }
    }

    fun preload() = viewModelScope.launch {
        if (asrLoading.value) return@launch
        asrLoading.value = true
        try { withContext(Dispatchers.IO) { asrLoaded.value = AppGraph.asr.load() } } finally { asrLoading.value = false }
    }
    fun release() = viewModelScope.launch { withContext(Dispatchers.IO) { AppGraph.asr.release(); asrLoaded.value = false } }

    /** 录音能力检查：录 2 秒，看能否拿到有效声音、是否被系统静音，并用 ASR 回识别。 */
    fun runCheck(context: Context) = viewModelScope.launch {
        if (checkingMic.value) return@launch
        checkingMic.value = true
        try {
        check.value = "正在录音 2 秒，请对着手机说一句话…"
        val r = withContext(Dispatchers.IO) {
            val rec = PttRecorder(context, 2)
            val err = rec.start()
            if (err != null) return@withContext "录音失败：" + err
            Thread.sleep(2300)
            val res = rec.stop() ?: return@withContext "录音失败：无数据"
            val text = if (res.durationMs > 300 && res.rmsDb > -55.0) { AppGraph.asr.load(); AppGraph.asr.recognize(res.samples, res.sampleRate) } else ""
            asrLoaded.value = AppGraph.asrLoaded()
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
        } finally { checkingMic.value = false }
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
        polyMsg.value = ""
        // 接单与成败都走全局 PlaybackLink.snackbar，这里只清掉旧规则提示，不残留「正在准备试听」
        PlaybackLink.send(context, Command(CommandAction.PREVIEW, CommandSource.UI, ApplyMode.NOW, mapOf("voiceId" to voice, "text" to text, "force" to "true")))
    }

    companion object {
        fun factory() = viewModelFactory { initializer { VoiceSettingsViewModel(AppGraph.settings) } }
    }
}

/** 语音控制 / 浮窗设置（F-19 / F-20）：权限、按住说话开关与上限、录音能力检查、ASR 预加载、快捷命令。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsScreen(onBack: () -> Unit, onOpenVoices: () -> Unit = {}, focusMic: Boolean = false, vm: VoiceSettingsViewModel = androidx.lifecycle.viewmodel.compose.viewModel(factory = VoiceSettingsViewModel.factory())) {
    val context = LocalContext.current
    val ptt by vm.ptt.collectAsState()
    val asrLoaded by vm.asrLoaded.collectAsState()
    val check by vm.check.collectAsState()
    val checkingMic by vm.checkingMic.collectAsState()
    val asrLoading by vm.asrLoading.collectAsState()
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
    // 固定拒绝时系统不弹窗：改引到应用信息页（第十九轮）
    val askMic = com.yousheng.live.ui.components.rememberPermissionRequest(Manifest.permission.RECORD_AUDIO, "麦克风") { g, _ -> micOk = g }
    // 从浮窗「需要麦克风权限」直达时，直接滚到麦克风权限那一段并停在页首（页很长，申请入口在下半页；BringIntoView 只会贴到底边，所以自己记标签位置再滚）
    val scroll = rememberScrollState()
    var micLabelY by remember { mutableStateOf(0f) }
    val density = LocalDensity.current
    LaunchedEffect(focusMic) {
        if (focusMic) { kotlinx.coroutines.delay(250); if (micLabelY > 0f) scroll.animateScrollTo((micLabelY - with(density) { 10.dp.toPx() }).toInt().coerceAtLeast(0)) }
    }
    LaunchedEffect(Unit) { vm.asrLoaded.value = AppGraph.asrLoaded() }
    val cs = MaterialTheme.colorScheme
    val cloud by vm.cloud.collectAsState()
    var showCloud by remember { mutableStateOf(false) }
    if (showCloud) CloudTtsSheet(onDismiss = { showCloud = false })

    YsScaffold(
        title = "语音控制",
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val importing by vm.importing.collectAsState()
        val importMsg by vm.importMsg.collectAsState()
        val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importModel(context.applicationContext, it, null) } }
        val modelTick2 by vm.modelTick.collectAsState()
        val bundle2 by com.yousheng.live.engine.model.BundledModels.progress.collectAsState()
        YsScrollColumn(padding, scrollState = scroll) {
            YsSectionLabel("播讲引擎", help = "「自动」跟随所选音色：选了云端音色先云端（音质好、延迟低）、选了本地克隆先本地；没选固定音色时云端优先。没配 Key、云端失败时由本地 ZipVoice / Matcha / MOSS / Suxin 兜底（零样本克隆音色来自导入的参考音频 + 参考文本，离线可用）；全部不可用时底乐垫场。")
            YsCard {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("auto" to "自动", "zipvoice" to "ZipVoice", "suxin-light" to "Suxin-Light", "matcha-baker" to "Matcha-Baker", com.yousheng.live.engine.tts.moss.MossTtsEngine.ID to "MOSS-TTS-Nano", "cloud" to "只用云端").forEach { (k, label) ->
                        YsPill(text = label, selected = settings.ttsEngine == k, onClick = { vm.setTtsEngine(k) })
                    }
                }
                // 一行动态说明：告诉使用者当前引擎意味着什么，替代原来每颗胶囊里的长括号（v0.4.5）
                Text(
                    when (settings.ttsEngine) {
                        "zipvoice" -> "ZipVoice：用你导入的参考音频复刻音色，离线可用，约 1 倍实时；过热时自动让位。"
                        "suxin-light" -> "Suxin-Light：本地备用引擎，中文优先、英文较弱，整句送模型、句间衔接自然。"
                        "matcha-baker" -> "Matcha-Baker：本地备用引擎，固定一个中文女声，合成快、不用克隆。"
                        com.yousheng.live.engine.tts.moss.MossTtsEngine.ID -> "MOSS-TTS-Nano：本地 100M 自回归模型，18 个内置音色（中 / 英 / 日），48 kHz；模型 683 MB 需先下载。"
                        "cloud" -> "只用云端 CosyVoice2：需要 Key 和网络，断网或没 Key 时不出声。"
                        else -> "自动：跟随所选音色——云端音色先云端，本地克隆先本地；没选固定音色时云端优先，失败换本地兜底。"
                    },
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
                Hairline()
                YsRow(
                    title = "云端 TTS 设置",
                    subtitle = if (cloud.isConfigured) "已配置 · 点这里改 Key / 模型 / 音色" else "还没填 API Key：填了才会用云端 CosyVoice2，点这里填写",
                    onClick = { showCloud = true },
                )
                Hairline()
                YsRow(title = "音色管理与克隆", icon = Icons.Rounded.RecordVoiceOver, help = "本地音色 = 3–12 秒参考音频 + 一字不差的参考文本；云端预设只能云端用，可借声音到本地", onClick = onOpenVoices)
            }
            val dlFinished2 by ModelDownloadManager.finished.collectAsState()
            val anyTtsReady by produceState(initialValue = true, modelTick2, bundle2.running, cloud.isConfigured, dlFinished2) {
                value = withContext(Dispatchers.IO) {
                    cloud.isConfigured || runCatching { ZipVoiceTtsEngine.isModelReady(context) }.getOrDefault(false) ||
                        runCatching { SuxinLightTtsEngine.isModelReady(context) }.getOrDefault(false) ||
                        runCatching { com.yousheng.live.engine.tts.MatchaTtsEngine.isModelReady(context) }.getOrDefault(false) ||
                        runCatching { com.yousheng.live.engine.tts.moss.MossTtsEngine.isModelReady(context) }.getOrDefault(false)
                }
            }
            if (!anyTtsReady) {
                LocalTtsSetupCard(onOpenVoiceSettings = null, refreshKey = modelTick2, modifier = Modifier.padding(bottom = 14.dp))
            }
            YsSectionLabel("本地模型", help = "默认安装包不带模型（瘦身包）：点下方「下载」在线装 ZipVoice 本地主引擎，或导入模型 zip；在线 TTS 在上方「云端 TTS 设置」配置。Suxin / Matcha / MOSS 是可选备用引擎，缺了不影响播讲。")
            YsCard {
                // 本地模型状态：导入 zip / 内置模型释放完成后重算（modelTick 与 bundle 进度任一变化都触发）
                val modelTick by vm.modelTick.collectAsState()
                val bundle by com.yousheng.live.engine.model.BundledModels.progress.collectAsState()
                val dlActive by ModelDownloadManager.active.collectAsState()
                val dlFinished by ModelDownloadManager.finished.collectAsState()
                val dlKey = Triple(dlActive?.progress?.state, dlActive?.entry?.id, dlFinished)
                val zstRaw by produceState(initialValue = null as Pair<File, List<String>>?, modelTick, bundle.running, bundle.finished, dlKey) {
                    value = withContext(Dispatchers.IO) { ZipVoiceTtsEngine.modelStatus(context) }
                }
                val sReady by produceState(initialValue = null as Boolean?, modelTick, bundle.running, bundle.finished, dlKey) {
                    value = withContext(Dispatchers.IO) { SuxinLightTtsEngine.isModelReady(context) }
                }
                val mReady by produceState(initialValue = null as Boolean?, modelTick, bundle.running, bundle.finished, dlKey) {
                    value = withContext(Dispatchers.IO) { com.yousheng.live.engine.tts.MatchaTtsEngine.isModelReady(context) }
                }
                val moReady by produceState(initialValue = null as Boolean?, modelTick, bundle.running, bundle.finished, dlKey) {
                    value = withContext(Dispatchers.IO) { com.yousheng.live.engine.tts.moss.MossTtsEngine.isModelReady(context) }
                }
                if (bundle.running) StatusRow("内置模型释放中 " + bundle.percent + "% · " + bundle.current.substringAfterLast('/'), true)
                else if (zstRaw == null) StatusRow("正在检查 ZipVoice 模型…", true, neutral = true)
                else {
                    val zst = zstRaw!!
                    // 瘦身包下 ZipVoice 未安装用中性提示引导下载/配在线 TTS，不画大红故障；缺失文件明细放副文案供排查
                    StatusRow(
                        if (zst.second.isEmpty()) "ZipVoice 本地模型就绪 · " + zst.first.name + (if (bundle.finished) "（安装包内置）" else "")
                        else "ZipVoice 未安装 · 可点下方下载，或在上方配在线 TTS",
                        zst.second.isEmpty(), neutral = zst.second.isNotEmpty(),
                    )
                    if (zst.second.isNotEmpty() && zst.second.size <= 4) {
                        Text("缺文件：" + zst.second.joinToString("、"), fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                }
                // 可选引擎缺失不是故障：中性色 + 「可选」；首次未查完不画假「就绪」
                StatusRow(if (sReady == null) "正在检查 Suxin-Light…" else if (sReady == true) "Suxin-Light 就绪 · 中文优先，英文较弱" else "Suxin-Light 未安装 · 可选备用", sReady != false, neutral = true)
                StatusRow(if (mReady == null) "正在检查 Matcha-Baker…" else if (mReady == true) "Matcha-Baker 就绪 · 固定中文女声，合成快" else "Matcha-Baker 未安装 · 可选备用", mReady != false, neutral = true)
                StatusRow(if (moReady == null) "正在检查 MOSS…" else if (moReady == true) "MOSS-TTS-Nano 就绪 · 18 个内置音色，48 kHz" else "MOSS-TTS-Nano 未安装 · 可选备用", moReady != false, neutral = true)
                Hairline()
                ImportModelRow(vm, importing, importMsg) { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
                Hairline()
                Text("按需下载 · 官方归档或魔搭直链，HTTPS + SHA-256 校验；离开页面不中断，取消后可续传", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                ModelDownloadRows(vm, modelTick, bundle.running to bundle.finished)
                Hairline()
                // 下载源 9 颗胶囊 + 自填镜像平时用不到：收成一行，副标题显示当前策略，点开才展开（v0.4.5）
                var srcOpen by rememberSaveable { mutableStateOf(false) }
                if (!srcOpen) {
                    YsRow(title = "下载源", icon = Icons.Rounded.CloudDownload, subtitle = mirrorSummary(vm), onClick = { srcOpen = true }, help = "默认自动：下载前在手机当前网络测速选最快，失败自动换源；镜像都是 GitHub 加速站，国内不翻墙也能下")
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("下载源", style = com.yousheng.live.ui.components.YsCardTitleStyle(), color = cs.onSurface, modifier = Modifier.weight(1f))
                        TextAction("收起", { srcOpen = false })
                    }
                    MirrorRow(vm)
                }
            }
            // 过热保护 / 线程 / 步数：默认值已是 Ace 3 实测最优，平时不用碰，收成一行（v0.4.5）
            var advOpen by rememberSaveable { mutableStateOf(false) }
            if (!advOpen) {
                YsCard {
                    YsRow(
                        title = "高级合成选项",
                        icon = Icons.Rounded.Tune,
                        subtitle = "过热保护 " + (listOf("relaxed" to "宽松", "standard" to "标准", "off" to "关").firstOrNull { it.first == settings.thermalGuard }?.second ?: "") + " · " + settings.zipThreads + " 线程 · " + settings.zipSteps + " 步（默认已是 Ace 3 实测最优）",
                        onClick = { advOpen = true },
                        help = "只影响本地引擎的合成；直播期间以流畅和稳定为先，不确定就保持默认",
                    )
                }
            } else {
                YsCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("高级合成选项", style = com.yousheng.live.ui.components.YsCardTitleStyle(), color = cs.onSurface, modifier = Modifier.weight(1f))
                        TextAction("收起", { advOpen = false })
                    }
                    Text("本地合成过热保护", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("relaxed" to "宽松 · 系统报严重过热才停", "standard" to "标准", "off" to "关").forEach { (k, label) ->
                            YsPill(text = label, selected = settings.thermalGuard == k, onClick = { vm.setThermalGuard(k) })
                        }
                    }
                    Text("只影响本地引擎的后台补货与前瞻合成，云端合成不受影响；系统过热会自己降频，关掉也不会损坏手机。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Hairline()
                    Text("本地合成线程数", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(2, 3, 4, 5, 6, 8).forEach { n ->
                            YsPill(text = "$n 线程", selected = settings.zipThreads == n, onClick = { vm.setZipThreads(n) })
                        }
                    }
                    Text("Ace 3 实测 4 线程最快（2 线程 1.7 倍实时、6 线程 1.5、8 线程 2.0），不是越多越快，小核会拖后腿；改了下次合成生效。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Hairline()
                    Text("本地合成步数", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(3 to "3 步 · 均衡（默认）", 4 to "4 步 · 更稳").forEach { (n, label) ->
                            YsPill(text = label, selected = settings.zipSteps == n, onClick = { vm.setZipSteps(n) })
                        }
                    }
                    Text("3 步约 1 倍实时，4 步更稳但慢两成；2 步错字多已移除。语速在方案或音色里调（播放器变速），合成固定 1 倍速。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Hairline()
                    YsSwitchRow(
                        "固定音色不换声",
                        help = "默认关：首选引擎失败会按兜底顺序换到其它引擎，实际播出的可能不是当前音色。开启后固定模式只留在当前音色的引擎上，它失败就停播垫底乐，不悄悄换成别人的声音。随机池 / AI 搭配不受影响",
                        subtitle = "只认当前音色；首选引擎失败宁可垫场也不换声",
                        checked = settings.voiceStrict,
                        onChange = { vm.setVoiceStrict(it) },
                    )
                }
            }
            YsSectionLabel("多音字纠正", help = "听到读错的词 → 换成读法唯一的同音字。自己加的规则全局替换、先于内置执行，可覆盖内置规则")
            PolyphoneCard(vm, settings)
            YsSectionLabel("底乐闪避", help = "播讲开始时底乐压低、说完回升的渐变时长；直播想更自然就调长一点，想干脆就调短")
            YsCard {
                Column(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text("压低用时", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(100, 250, 500, 1000).forEach { n -> YsPill(text = n.toString() + " 毫秒", selected = settings.duckAttackMs == n, onClick = { vm.setDuckAttack(n) }) }
                        }
                    }
                    Hairline()
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text("回升用时", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(300, 600, 1200, 2000).forEach { n -> YsPill(text = n.toString() + " 毫秒", selected = settings.duckReleaseMs == n, onClick = { vm.setDuckRelease(n) }) }
                        }
                    }
                }
            }
            YsSectionLabel("浮窗权限", help = "不授权浮窗时，首页与通知栏仍可完整操作")
            YsCard {
                StatusRow(if (overlayOk) "已授权" else "未授权", overlayOk, action = if (!overlayOk) ({ TextAction("去授权", { overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))) }) }) else null)
                YsPrimaryButton(if (floating) "隐藏浮窗" else if (overlayOk) "显示浮窗" else "去授权并显示浮窗", onClick = {
                    if (overlayOk) FloatingWindow.toggle(context) else overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
                })
            }
            YsSectionLabel("麦克风权限", modifier = Modifier.onGloballyPositioned { micLabelY = it.positionInParent().y })
            YsCard {
                StatusRow(if (micOk) "已授权" else "未授权", micOk, action = if (!micOk) ({ TextAction("去授权", { askMic() }) }) else null)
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
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                        Text("接管提醒", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(30, 60, 120, 0).forEach { n -> YsPill(text = if (n <= 0) "关" else n.toString() + " 秒", selected = settings.takeoverRemindSec == n, onClick = { vm.setTakeoverRemind(n) }) }
                        }
                    }
                    Hairline()
                    YsSwitchRow("识别后保留 ASR 常驻", help = "关：松手识别完即释放（省约 230 MB，下次多等 1.5 s）；开：直播期间更快", checked = ptt.keepAsrLoaded, onChange = { vm.setKeepAsr(it) })
                }
            }
            // 快捷命令示例平时不占版面：收成一行，想看再点开（v0.4.5）
            var cmdOpen by rememberSaveable { mutableStateOf(false) }
            if (!cmdOpen) {
                YsCard {
                    YsRow(title = "语音指令示例", icon = Icons.Rounded.MicNone, subtitle = "音乐小一点 · 换一个话题 · 插播一条笑话 · 换成深夜电台 …", onClick = { cmdOpen = true }, help = "按住浮窗说话条或首页说话钮时这样说；文字指令栏也认同一套")
                }
            } else {
                YsCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("语音指令示例", style = com.yousheng.live.ui.components.YsCardTitleStyle(), color = cs.onSurface, modifier = Modifier.weight(1f))
                        TextAction("收起", { cmdOpen = false })
                    }
                    Text(
                        "音乐小一点 / 人声调到六十 / 只放音乐五分钟 / 先安静两分钟\n" +
                        "换一个话题 / 插播一条笑话 / 接下来讲三个冷笑话 / 换成深夜电台\n" +
                        "换个温柔的女声 / 内容换一批 / 原创多一点 / 别再讲这一条 / 把这个收藏",
                        style = MaterialTheme.typography.bodyMedium, color = cs.onSurface,
                    )
                }
            }
            YsSectionLabel("离线 ASR", help = "按住说话用的本地识别模型，默认不预加载、第一次按住说话时加载（约 1.5 秒）；POC-08 实测 Paraformer-Small 中文最准，SenseVoice 兜底，X-ASR 是可选的中英流式模型")
            YsCard {
                // ASR 模型目录同样要读盘（StrictMode 抓到主线程 DiskRead）：放 IO 线程算，首帧按「就绪」显示不闪红，与上方本地模型状态一致
                val asrRaw by produceState(initialValue = null as Triple<ModelStore.ModelStatus, ModelStore.ModelStatus, ModelStore.ModelStatus>?, modelTick2, bundle2.running, bundle2.finished) {
                    value = withContext(Dispatchers.IO) { Triple(ModelStore.paraformerStatus(context), ModelStore.senseVoiceStatus(context), ModelStore.xasrStatus(context)) }
                }
                val none = ModelStore.ModelStatus("", File(""), emptyList(), 0L)
                val para = asrRaw?.first ?: none
                val sense = asrRaw?.second ?: none
                val xasr = asrRaw?.third ?: none
                // POC-08 定稿：Paraformer-Small 为主，SenseVoice 回退，X-ASR 可选；换模型下次按住说话生效（已加载的会先释放）
                Text("识别模型", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    YsPill(text = "自动（Paraformer 优先）", selected = settings.asrModel == "auto", onClick = { vm.setAsrModel("auto") })
                    YsPill(text = "Paraformer", selected = settings.asrModel == "paraformer", onClick = { vm.setAsrModel("paraformer") })
                    YsPill(text = "SenseVoice", selected = settings.asrModel == "sensevoice", onClick = { vm.setAsrModel("sensevoice") })
                    YsPill(text = "X-ASR", selected = settings.asrModel == "x-asr", onClick = { vm.setAsrModel("x-asr") })
                }
                if (settings.asrModel == "x-asr" && !xasr.ready) StatusRow("X-ASR 模型缺失，按住说话先回退到 " + (if (para.ready) "Paraformer" else "SenseVoice") + "；到上方按需下载装 X-ASR", false)
                StatusRow("Paraformer-Small int8（主）：" + (if (para.ready) "模型就绪 " + para.name else "缺失 " + para.missing.joinToString()), para.ready)
                StatusRow("SenseVoiceSmall int8（回退）：" + (if (sense.ready) "模型就绪" else "缺失 " + sense.missing.joinToString()), true)
                StatusRow("X-ASR 流式 int8（可选，中英）：" + (if (xasr.ready) "模型就绪" else "缺失 " + xasr.missing.joinToString()), true)
                // 状态单独一行，三颗按钮才铺得满（v0.4.5 模拟器实测：同行会把按钮挤成「导…」「预…」）
                Text(if (asrLoaded) "已加载 · 按住说话即用" else "未加载 · 按住说话时自动加载", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    YsSecondaryButton("导入 zip", onClick = { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, enabled = !importing, fill = true, modifier = Modifier.weight(1f))
                    YsSecondaryButton(if (asrLoading) "加载中…" else "预加载", onClick = { vm.preload() }, enabled = (para.ready || sense.ready || xasr.ready) && !asrLoading, fill = true, modifier = Modifier.weight(1f))
                    YsSecondaryButton("释放", onClick = { vm.release() }, fill = true, modifier = Modifier.weight(1f))
                }
            }
            YsSectionLabel("录音能力检查")
            YsCard {
                YsPrimaryButton(if (checkingMic) "正在录音检查…" else "录 2 秒并检查", onClick = { if (micOk && !checkingMic) vm.runCheck(context.applicationContext) }, enabled = micOk && !checkingMic)
                Spacer(Modifier.height(10.dp))
                if (!micOk) {
                    com.yousheng.live.ui.components.YsInlineBanner(
                        text = "还没有麦克风权限，没法试录音。去授权后回来再录 2 秒检查。",
                        tone = com.yousheng.live.ui.components.YsBannerTone.Info,
                        actionLabel = "去授权",
                        onAction = { askMic() },
                    )
                } else if (check == "尚未检查") {
                    Text("录 2 秒你说的一句话，检查麦克风有没有被直播 App 占用、能不能听清并识别中文。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                } else {
                    val bad = check.startsWith("录音失败") || check.contains("被系统静音") || check.contains("几乎听不到") || check.contains("录音太短")
                    com.yousheng.live.ui.components.YsInlineBanner(
                        text = check,
                        tone = if (bad) com.yousheng.live.ui.components.YsBannerTone.Error else com.yousheng.live.ui.components.YsBannerTone.Success,
                        actionLabel = if (!checkingMic) "再测一次" else null,
                        onAction = if (!checkingMic) ({ vm.runCheck(context.applicationContext) }) else null,
                    )
                }
            }
        }
    }
}

/** 权限 / 状态行：左侧 已授权 / 未授权，右侧「去授权」。neutral = 可选项缺失：不是故障，用中性色而不是红 */
@Composable
private fun StatusRow(text: String, ok: Boolean, neutral: Boolean = false, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = when { ok -> MaterialTheme.colorScheme.primary; neutral -> MaterialTheme.colorScheme.onSurfaceVariant; else -> MaterialTheme.colorScheme.error })
        if (action != null) action()
    }
}

/** 行间发丝线（设计稿 .sw / .it 的 border-bottom） */
@Composable
private fun Hairline() = HorizontalDivider(color = LineSubtle, thickness = 1.dp)

/** 下载源当前策略的一句话：折叠行的副标题与展开后的说明共用 */
@Composable
private fun mirrorSummary(vm: VoiceSettingsViewModel): String {
    val prefs by vm.prefs.collectAsState()
    val testing by vm.testing.collectAsState()
    val rank = prefs.mirrorRank.mapNotNull { DownloadMirrors.byId(it) }
    return when {
        testing -> "正在测速：各源同时拉 512 KB，最多等 6 秒…"
        prefs.mirrorId != DownloadMirrors.AUTO -> "固定用 " + (DownloadMirrors.byId(prefs.mirrorId)?.title ?: prefs.mirrorId) + "；它失败时仍会自动换源"
        rank.isNotEmpty() -> "自动：优先 " + rank.first().title + "，失败自动换源"
        else -> "自动：下载前测速选最快（约 6 秒），失败自动换源"
    }
}

/** 下载源（v0.4.5 收进「本地模型」卡的折叠区）：默认「自动」= 下载前在手机当前网络测速选最快；也可固定某个源。镜像都是 GitHub 加速站，国内不翻墙也能下。 */
@Composable
private fun MirrorRow(vm: VoiceSettingsViewModel) {
    val cs = MaterialTheme.colorScheme
    val prefs by vm.prefs.collectAsState()
    val testing by vm.testing.collectAsState()
    val probes by vm.probes.collectAsState()
    val testMsg by vm.testMsg.collectAsState()
    val active by ModelDownloadManager.active.collectAsState()
    val busy = active?.progress?.state?.inProgress == true
    Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp)) {
        Text("自动 = 下载前测速选最快；也可固定一个源", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            YsPill(text = "自动（测速选最快）", selected = prefs.mirrorId == DownloadMirrors.AUTO, enabled = !busy, onClick = { vm.setMirror(DownloadMirrors.AUTO) })
            DownloadMirrors.all.forEach { m -> YsPill(text = m.title, selected = prefs.mirrorId == m.id, enabled = !busy, onClick = { vm.setMirror(m.id) }) }
        }
        // 自填镜像前缀：改了立即保存（DataStore 自己合并写入），上面会多一颗「自定义镜像」一起参与测速
        var customEdit by remember { mutableStateOf<String?>(null) }
        val customText = customEdit ?: prefs.mirrorCustom
        val customProblem = DownloadMirrors.customProblem(customText)
        YsField(value = customText, onValueChange = { customEdit = it; vm.setMirrorCustom(it) }, placeholder = "https://gh-proxy.com/", label = "其它加速镜像（前缀 + 原地址）", singleLine = true, modifier = Modifier.padding(top = 8.dp))
        Text(customProblem ?: "填了就多一个源参与测速；留空 = 不用", style = MaterialTheme.typography.bodySmall, color = if (customProblem != null) cs.error else cs.onSurfaceVariant)
        val summary = mirrorSummary(vm)
        Text(summary + (if (prefs.mirrorRank.isNotEmpty() && prefs.mirrorId == DownloadMirrors.AUTO) "（" + ago(prefs.mirrorTestedAt) + "测速，过期会在下次下载前重测）" else ""), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            val detail = probes?.joinToString(" · ") { p -> p.mirror.title + " " + (if (p.ok) speedText(p.bytesPerSec) else "失败（" + p.note + "）") }
            Text(detail ?: testMsg ?: "", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextAction(if (testing) "测速中…" else "测速", onClick = { vm.testMirrors() }, enabled = !testing && !busy)
        }
    }
}

private fun speedText(bytesPerSec: Long): String = when {
    bytesPerSec >= 1_048_576 -> String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSec / 1048576.0)
    bytesPerSec >= 1024 -> "${bytesPerSec / 1024} KB/s"
    else -> "${bytesPerSec} B/s"
}

private fun ago(ts: Long): String {
    if (ts <= 0) return ""
    val m = (System.currentTimeMillis() - ts) / 60_000
    return when {
        m < 1 -> "刚刚"
        m < 60 -> m.toString() + " 分钟前"
        m < 60 * 24 -> (m / 60).toString() + " 小时前"
        else -> (m / 1440).toString() + " 天前"
    }
}

/** 模型包导入入口 + 结果文案（TTS / ASR 共用同一个 launcher，按 zip 内容自动识别是哪个包） */
@Composable
/** 官方归档按需下载：有下载源的模型包各一行（大小 = 包内全部条目之和）；进度来自 ModelDownloadManager.active，页面退出不中断 */
private fun ModelDownloadRows(vm: VoiceSettingsViewModel, modelTick: Int, bundleKey: Pair<Boolean, Boolean>) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val active by ModelDownloadManager.active.collectAsState()
    val inProgress = active?.progress?.state?.inProgress == true
    val terminal = active?.progress?.state?.takeIf { !it.inProgress }
    val finished by ModelDownloadManager.finished.collectAsState()
    // 下载任务进入终态（成功/失败/取消）后让页面上所有就绪状态重算；不能用逐条目 READY 当终态（它早于文件落位，最后一次落位后没有键变化）
    LaunchedEffect(finished) {
        // 下载完成后音色同步与默认音色设置已由 ModelDownloadManager 在发 READY 前统一完成，这里只触发本页状态重查
        vm.modelTick.value++
    }
    val missing by produceState(initialValue = null as Map<String, List<String>>?, modelTick, bundleKey, terminal) {
        value = withContext(Dispatchers.IO) { ModelDownloadCatalog.packagesWithSource.associate { p -> p.id to p.missingIn(p.targetDir(context)) } }
    }
    for (pkg in ModelDownloadCatalog.packagesWithSource) {
        val mb = ModelDownloadCatalog.forPackage(pkg.id).sumOf { it.bytes } / 1_048_576
        val miss = missing?.get(pkg.id)
        val mine = active?.takeIf { it.pkg.id == pkg.id }
        val p = mine?.progress
        val ready = miss?.isEmpty() == true
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(pkg.title + " · " + mb + " MB", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                val status = when {
                    p != null && p.state.inProgress -> p.message + (if (p.source.isNotEmpty() && p.state == ModelDownloadManager.State.DOWNLOADING) "（" + p.source + "）" else "") + when {
                        p.total > 0 -> " " + minOf(100, p.downloaded * 100 / p.total) + "%"
                        p.downloaded > 0 -> " " + (p.downloaded / 1_048_576) + " MB"
                        else -> ""
                    }
                    p != null -> p.message
                    miss == null -> "检查中…"
                    ready -> "已就绪"
                    else -> "未安装 · 缺 " + miss.size + " 个文件"
                }
                // 已就绪时右侧已有「已就绪」，副标题不再重复一遍
                if (!ready || p != null) Text(status, style = MaterialTheme.typography.bodySmall, color = if (ready || p?.state == ModelDownloadManager.State.READY) cs.primary else cs.onSurfaceVariant)
            }
            if (p != null && p.state.inProgress) TextAction("取消", onClick = { ModelDownloadManager.cancel() }, danger = true)
            else if (ready) TextAction("已就绪", onClick = {}, enabled = false)
            else TextAction(if (mine != null) "重试" else "下载", onClick = { vm.download(context, pkg) }, enabled = !inProgress)
        }
    }
}

@Composable
private fun ImportModelRow(vm: VoiceSettingsViewModel, importing: Boolean, importMsg: String?, onImport: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    YsRow(
        title = if (importing) "正在导入模型包…" else "导入模型包（zip）",
        icon = Icons.Rounded.FileDownload,
        help = "只收 zip：电脑上把模型目录（zipvoice-distill-int8 / suxin-light / sherpa-onnx-…）压缩成一个 zip，传到手机后在这里选它，导入后自动校验；TTS 与 ASR 的包都走这里",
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
        Text(if (processed != sentence) "实际朗读：" + processed else "这句话没有需要替换的地方", style = MaterialTheme.typography.bodySmall, color = if (processed != sentence) cs.primary else cs.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        YsSecondaryButton("试听", onClick = { vm.previewPoly(context, sentence) }, enabled = sentence.isNotBlank())
        if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    }
}
