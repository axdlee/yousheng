package com.yousheng.live.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.CloudTtsEngine
import com.yousheng.live.engine.tts.CloudTtsErrorText
import com.yousheng.live.engine.tts.TtsVoice
import com.yousheng.live.engine.tts.VoiceCatalog
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.feature.playback.CloudPreviewState
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.ui.components.YsBannerTone
import com.yousheng.live.ui.components.YsButtonRow
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsConfirmDialog
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.YsInlineBanner
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsSecondaryButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 云端好声音（原「云端 TTS」）配置面板：Key、模型、好声音选择、拉取账号克隆音色与内联试听状态。
 * 体验标准对齐克隆面板：先本地校验、错误红卡写清原因和出路、试听进度就地可见（秒数计时 + 一键取消）、
 * 关闭弹层自动停掉试听并恢复直播、保存后立即使直播引擎换用新配置。
 */
class CloudTtsViewModel : ViewModel() {
    private val settings = AppGraph.settings
    val cloud = settings.cloudTts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CloudTtsConfig("", ""))
    val customVoices = MutableStateFlow<List<TtsVoice>>(emptyList())
    val fetching = MutableStateFlow(false)
    val fetchError = MutableStateFlow<String?>(null)
    val fetchedOnce = MutableStateFlow(false)
    private var autoFetchedForKey = ""

    fun save(baseUrl: String, key: String, model: String, voice: String, speed: Float) = viewModelScope.launch {
        val cleanKey = key.trim()
        val cleanUrl = baseUrl.trim().ifBlank { CloudTtsConfig.SILICONFLOW_URL }.trimEnd('/')
        val cfg = CloudTtsConfig(cleanUrl, cleanKey, model.trim(), voice.trim(), speed)
        settings.saveCloudTts(cfg)
        // 补云端音色行进 voice_profiles；未选主音色或原音色失效时切到该云端音色（已有有效音色不覆盖）；所选固定引擎不可用则切回 auto（ADR 0030）
        if (cfg.isConfigured) {
            runCatching { com.yousheng.live.engine.model.LocalTtsBootstrap.applyCloudSaveBootstrap(cfg.model, cfg.voice, cfg.speed) }
        }
        PlaybackLink.invalidateCloudVoices()
        PlaybackLink.refreshTtsEngines()
    }

    fun clearKey() = viewModelScope.launch {
        settings.clearCloudTtsKey()
        customVoices.value = emptyList()
        fetchedOnce.value = false
        fetchError.value = null
        autoFetchedForKey = ""
        PlaybackLink.invalidateCloudVoices()
        PlaybackLink.refreshTtsEngines()
    }

    /** 拉取账号下的云端克隆音色；cfg 可以是弹层里还没保存的新 Key，先拉来验证与挑选 */
    fun fetchVoices(cfg: CloudTtsConfig, auto: Boolean = false) = viewModelScope.launch {
        if (fetching.value) return@launch
        if (auto) {
            val sig = cfg.baseUrl + "|" + cfg.apiKey
            if (autoFetchedForKey == sig) return@launch
            autoFetchedForKey = sig
        }
        if (cfg.apiKey.isBlank()) {
            fetchError.value = CloudTtsErrorText.humanize("还没填 Key")
            return@launch
        }
        fetching.value = true
        fetchError.value = null
        val r = withContext(Dispatchers.IO) { runCatching { CloudTtsEngine.fetchCustomVoices(cfg) }.getOrNull() }
        fetching.value = false
        if (r == null) {
            fetchError.value = CloudTtsErrorText.fetchVoicesFailedHint()
        } else {
            customVoices.value = r
            fetchedOnce.value = true
            PlaybackLink.invalidateCloudVoices()
        }
    }

    companion object {
        fun factory() = viewModelFactory { initializer { CloudTtsViewModel() } }
    }
}

private val CLOUD_SAMPLE_TEXTS = listOf(
    "晚上好，欢迎来到直播间。今晚月色正好，我们泡一壶热茶，慢慢聊。",
    "腹有诗书气自华。那些读过的书、走过的路，终会变成你眼里的光。",
    "别着急，日子是一天天过出来的。先喝口水，听我把这段故事讲完。",
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CloudTtsSheet(onDismiss: () -> Unit, vm: CloudTtsViewModel = viewModel(factory = CloudTtsViewModel.factory())) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val savedCfg by vm.cloud.collectAsState()
    val custom by vm.customVoices.collectAsState()
    val fetching by vm.fetching.collectAsState()
    val fetchError by vm.fetchError.collectAsState()
    val fetchedOnce by vm.fetchedOnce.collectAsState()
    val preview by PlaybackLink.cloudPreview.collectAsState()

    val cs = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var keyInput by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }
    // 以已保存配置为初值，并在配置从 DataStore 到达/保存后跟着回填：
    // 若只写 remember { }，首帧 savedCfg 还是占位空值，重开面板后直接把值当成默认，
    // 点保存会把手动填过的接口地址（以及模型、音色）悄悄覆盖回默认。
    var baseUrlInput by remember(savedCfg.baseUrl) {
        mutableStateOf(savedCfg.baseUrl.ifBlank { CloudTtsConfig.SILICONFLOW_URL })
    }
    var model by remember(savedCfg.model) { mutableStateOf(savedCfg.model.ifBlank { CloudTtsConfig.MODEL_COSYVOICE2 }) }
    var selectedVoice by remember(savedCfg.voice) {
        mutableStateOf(savedCfg.voice.ifBlank { CloudTtsConfig.MODEL_COSYVOICE2 + ":anna" })
    }
    var sampleIdx by remember { mutableIntStateOf(0) }
    var sampleText by remember { mutableStateOf(CLOUD_SAMPLE_TEXTS[0]) }
    var localError by remember { mutableStateOf<String?>(null) }
    var savedOk by remember { mutableStateOf(false) }
    var confirmClearKey by remember { mutableStateOf(false) }
    var bannerHiddenFor by remember { mutableStateOf<CloudPreviewState?>(null) }
    var secTick by remember { mutableIntStateOf(0) }

    val effKey = keyInput.trim().ifBlank { savedCfg.apiKey }
    val effUrl = baseUrlInput.trim().ifBlank { CloudTtsConfig.SILICONFLOW_URL }
    val baseModel = savedCfg.model.ifBlank { CloudTtsConfig.MODEL_COSYVOICE2 }

    val selectedClone: TtsVoice? = custom.firstOrNull { it.ref != null && it.ref == selectedVoice }
    val selectedLabel: String = when {
        selectedVoice.startsWith(CloudTtsConfig.MODEL_COSYVOICE2 + ":") -> {
            val k = selectedVoice.substringAfterLast(':')
            VoiceCatalog.CLOUD_PRESETS[k]?.first ?: "好声音"
        }
        selectedClone != null -> selectedClone.displayName
        selectedVoice.isBlank() -> "所选克隆音色"
        else -> "我的克隆音色"
    }

    val closeAll: () -> Unit = {
        PlaybackLink.stopCloudPreview()
        onDismiss()
    }

    fun currentPreviewCfg(): CloudTtsConfig = CloudTtsConfig(
        baseUrl = effUrl, apiKey = effKey,
        model = if (selectedVoice.startsWith(CloudTtsConfig.MODEL_COSYVOICE2 + ":")) CloudTtsConfig.MODEL_COSYVOICE2 else model,
        voice = selectedVoice, speed = savedCfg.speed.coerceIn(0.5f, 2f),
    )

    // 本地拦截：先校验再联网/权限（CloneSheet 铁律）
    fun validate(): Boolean {
        savedOk = false
        if (effKey.isBlank()) {
            localError = CloudTtsErrorText.humanize("还没填 Key")
            return false
        }
        if (model == CloudTtsConfig.MODEL_MOSS_TTSD && selectedVoice.isBlank()) {
            localError = "MOSS-TTSD 需要搭配一个克隆音色。先点下方「拉取克隆音色」选一个，或切回 CosyVoice2 用预设好声音。"
            return false
        }
        localError = null
        return true
    }

    fun launchPreview() {
        if (!validate()) return
        bannerHiddenFor = null
        val vc = currentPreviewCfg()
        val vmForVoice = selectedClone?.model ?: vc.model
        scope.launch {
            PlaybackLink.startCloudPreview(context, vc, selectedVoice, vmForVoice, selectedLabel, sampleText)
        }
    }

    LaunchedEffect(preview) {
        bannerHiddenFor = null
        if (preview is CloudPreviewState.Failed) savedOk = false
    }
    LaunchedEffect(preview is CloudPreviewState.Synthesizing || preview is CloudPreviewState.Playing) {
        secTick = 0
        while (preview is CloudPreviewState.Synthesizing || preview is CloudPreviewState.Playing) {
            delay(1000)
            secTick++
        }
    }

    // 有已保存 Key 时进来自动静默拉一次克隆音色
    LaunchedEffect(savedCfg.apiKey, savedCfg.baseUrl, keyInput.isBlank()) {
        if (keyInput.isBlank() && savedCfg.apiKey.isNotBlank() && savedCfg.model.isNotBlank()) {
            vm.fetchVoices(savedCfg, auto = true)
        }
    }

    ModalBottomSheet(onDismissRequest = { closeAll() }, sheetState = sheet) {
        // 键盘与焦点必须在 ModalBottomSheet 内容 lambda 内取（否则拿到 Activity 窗口的，hide 无效）
        val keyboard = LocalSoftwareKeyboardController.current
        val focusManager = LocalFocusManager.current
        fun hideIme() { keyboard?.hide(); focusManager.clearFocus() }

        Column(
            Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("云端好声音", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                YsHelpTip("云端好声音（硅基流动 CosyVoice2 / MOSS-TTSD）音质自然、延迟低。Key 只加密存在这台手机上；不配 Key 时可改用本地离线声音（未安装本地模型时可去「语音控制」下载 ZipVoice）。直播开着时试听会先出声、再自动暂停播讲，停后自动继续。")
                Spacer(Modifier.width(4.dp))
                YsIconButton(Icons.Rounded.Close, "关闭", { hideIme(); closeAll() })
            }

            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // 1. Key 状态与输入
                if (savedCfg.apiKey.isNotBlank() && keyInput.isBlank()) {
                    YsInlineBanner(
                        text = "API Key 已保存（Keystore 加密）· 当前模型 " + baseModel.substringAfterLast('/') + " · 好声音「" + selectedLabel + "」",
                        tone = YsBannerTone.Success,
                    )
                }

                YsCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("硅基流动 API Key", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), color = cs.onSurface, modifier = Modifier.weight(1f))
                        TextAction("注册并获取 Key", {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://cloud.siliconflow.cn/account/ak"))) }
                        })
                    }
                    Spacer(Modifier.height(8.dp))
                    YsField(
                        value = keyInput, onValueChange = { keyInput = it; localError = null; savedOk = false },
                        placeholder = if (savedCfg.apiKey.isNotBlank()) "已保存；粘贴新 Key 可直接替换" else "粘贴 sk- 开头的 API Key",
                        label = "硅基流动 API Key", password = true, singleLine = true,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        TextAction("接口地址 / 高级设置", { showAdvanced = !showAdvanced }, color = cs.onSurfaceVariant)
                        if (savedCfg.apiKey.isNotBlank()) TextAction("清除已保存 Key", { confirmClearKey = true }, danger = true)
                    }
                    if (showAdvanced) {
                        Spacer(Modifier.height(8.dp))
                        YsField(
                            value = baseUrlInput, onValueChange = { baseUrlInput = it; savedOk = false },
                            placeholder = CloudTtsConfig.SILICONFLOW_URL, label = "接口地址（默认硅基流动，一般不用改）", singleLine = true,
                        )
                    }
                }

                // 2. 模型选择
                Text("播讲模型", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    YsPill("CosyVoice2 · 预设好声音", selected = model == CloudTtsConfig.MODEL_COSYVOICE2, onClick = {
                        hideIme()
                        model = CloudTtsConfig.MODEL_COSYVOICE2
                        savedOk = false; localError = null
                        if (selectedVoice.isBlank()) selectedVoice = CloudTtsConfig.MODEL_COSYVOICE2 + ":anna"
                        val m = selectedClone?.model
                        if (selectedClone != null && m != null && m != CloudTtsConfig.MODEL_COSYVOICE2) selectedVoice = CloudTtsConfig.MODEL_COSYVOICE2 + ":anna"
                    })
                    YsPill("MOSS-TTSD · 克隆音色", selected = model == CloudTtsConfig.MODEL_MOSS_TTSD, onClick = {
                        hideIme()
                        model = CloudTtsConfig.MODEL_MOSS_TTSD
                        savedOk = false; localError = null
                        if (selectedVoice.startsWith(CloudTtsConfig.MODEL_COSYVOICE2 + ":")) selectedVoice = ""
                        val firstMoss = custom.firstOrNull { (it.model == CloudTtsConfig.MODEL_MOSS_TTSD || it.model.isNullOrBlank()) && it.ref != null }
                        if (firstMoss?.ref != null) selectedVoice = firstMoss.ref
                    })
                }

                // 3. 好声音选择
                if (model == CloudTtsConfig.MODEL_COSYVOICE2) {
                    Text("选一个声音风格（雅名是我们在 App 里起的称呼）", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VoiceCatalog.CLOUD_PRESETS.forEach { (k, pair) ->
                            val ref = CloudTtsConfig.MODEL_COSYVOICE2 + ":" + k
                            YsPill(
                                text = pair.first + " · " + pair.second.substringAfter("· ").trim(),
                                selected = selectedVoice == ref,
                                onClick = { hideIme(); selectedVoice = ref; localError = null; savedOk = false },
                            )
                        }
                    }
                }

                // 克隆好声音区块（按当前模型过滤；跨模型克隆提示数量）
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("我的云端克隆音色", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
                    TextAction(if (fetching) "拉取中…" else if (fetchError != null) "重试拉取" else "拉取克隆音色", {
                        hideIme()
                        vm.fetchVoices(currentPreviewCfg())
                    }, enabled = !fetching && effKey.isNotBlank())
                }
                fetchError?.let { fe ->
                    YsInlineBanner(
                        text = fe, tone = YsBannerTone.Error,
                        actionLabel = "重试", onAction = { hideIme(); vm.fetchVoices(currentPreviewCfg()) },
                        onDismiss = { vm.fetchError.value = null },
                    )
                }
                val myClones = custom.filter { (it.model == model || it.model.isNullOrBlank()) && it.ref != null }
                val otherModelCount = custom.size - myClones.size
                when {
                    fetching && custom.isEmpty() -> Text("正在从云端账号拉取你的克隆音色…", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    myClones.isNotEmpty() -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            myClones.forEach { v ->
                                val ref = v.ref ?: return@forEach
                                YsPill(
                                    text = v.displayName, selected = selectedVoice == ref,
                                    onClick = {
                                        hideIme(); selectedVoice = ref; localError = null; savedOk = false
                                        if (v.model == CloudTtsConfig.MODEL_COSYVOICE2) model = CloudTtsConfig.MODEL_COSYVOICE2
                                        else if (v.model == CloudTtsConfig.MODEL_MOSS_TTSD) model = CloudTtsConfig.MODEL_MOSS_TTSD
                                    },
                                )
                            }
                        }
                    }
                    fetchedOnce -> Text(
                        "你的硅基流动账号下还没有" + (if (model == CloudTtsConfig.MODEL_MOSS_TTSD) " MOSS-TTSD 的" else "当前模型的") + "云端克隆音色。可在音色管理里点「克隆一个音色」，再选「借云端好声音」创建。",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    )
                }
                if (otherModelCount > 0 && custom.isNotEmpty()) {
                    Text("另有 " + otherModelCount + " 个克隆音色属于另一个模型，切换上方「播讲模型」即可看到并使用。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }

                // 4. 试听区
                YsCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("先试听一下效果", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
                        TextAction("换一句", {
                            hideIme()
                            sampleIdx = (sampleIdx + 1) % CLOUD_SAMPLE_TEXTS.size
                            sampleText = CLOUD_SAMPLE_TEXTS[sampleIdx]
                        })
                    }
                    Spacer(Modifier.height(8.dp))
                    YsField(
                        value = sampleText, onValueChange = { sampleText = it },
                        placeholder = "输入想听的句子", label = "试听文本", singleLine = false, maxLines = 3,
                    )
                    Spacer(Modifier.height(10.dp))

                    val visiblePreview = if (preview == bannerHiddenFor) CloudPreviewState.Idle else preview
                    when (val st = visiblePreview) {
                        is CloudPreviewState.Synthesizing -> YsInlineBanner(
                            text = "正在用「" + st.label + "」合成 " + st.chars + " 字，已等 " + (secTick + 1) + " 秒（合成好才会暂停播讲）…",
                            tone = YsBannerTone.Progress,
                            actionLabel = "取消", onAction = { PlaybackLink.stopCloudPreview() },
                        )
                        is CloudPreviewState.Playing -> YsInlineBanner(
                            text = "正在用「" + st.label + "」播讲这句试听（已播 " + (secTick + 1) + " 秒）" + (if (st.resumeAfter) "，原播讲已自动暂停，听完自动继续" else ""),
                            tone = YsBannerTone.Success,
                            actionLabel = "停止", onAction = { PlaybackLink.stopCloudPreview() },
                        )
                        is CloudPreviewState.Done -> YsInlineBanner(
                            text = "「" + st.label + "」这句试听完了，满意就点下方「保存并使用」",
                            tone = YsBannerTone.Success,
                            onDismiss = { bannerHiddenFor = st },
                        )
                        is CloudPreviewState.Failed -> YsInlineBanner(
                            text = st.message, tone = YsBannerTone.Error,
                            actionLabel = "重试", onAction = { hideIme(); launchPreview() },
                            onDismiss = { bannerHiddenFor = st },
                        )
                        CloudPreviewState.Idle -> {}
                    }
                    localError?.let {
                        Spacer(Modifier.height(8.dp))
                        YsInlineBanner(text = it, tone = YsBannerTone.Error, onDismiss = { localError = null })
                    }
                    if (savedOk && localError == null) {
                        Spacer(Modifier.height(8.dp))
                        YsInlineBanner(text = "已保存并立即生效！后续云端播讲就会用「" + selectedLabel + "」。", tone = YsBannerTone.Success, onDismiss = { savedOk = false })
                    }

                    Spacer(Modifier.height(10.dp))
                    when (visiblePreview) {
                        is CloudPreviewState.Synthesizing -> YsPrimaryButton(
                            text = "正在合成…点我取消", onClick = { PlaybackLink.stopCloudPreview() }, icon = Icons.Rounded.Close,
                        )
                        is CloudPreviewState.Playing -> YsPrimaryButton(
                            text = "停止试听", onClick = { PlaybackLink.stopCloudPreview() }, icon = Icons.Rounded.Close,
                        )
                        else -> YsPrimaryButton(
                            text = if (visiblePreview is CloudPreviewState.Done) "再试听一遍" else "试听「" + selectedLabel + "」",
                            onClick = { hideIme(); launchPreview() }, icon = Icons.Rounded.PlayArrow,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }

            // 底部固定操作条（键盘弹出或长列表滚动都不挡）
            Text("不保存也能先试听；「保存并使用」只改云端好声音配置，不覆盖音色管理里已选的主音色。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            YsButtonRow(
                { m -> YsSecondaryButton("取消", { hideIme(); closeAll() }, modifier = m, fill = true) },
                { m -> YsPrimaryButton("保存并使用", {
                    hideIme()
                    if (validate()) {
                        vm.save(effUrl, effKey, model, selectedVoice, savedCfg.speed)
                        keyInput = ""
                        baseUrlInput = effUrl.trimEnd('/')
                        localError = null
                        savedOk = true
                    }
                }, modifier = m, fill = true) },
            )
        }
    }
    if (confirmClearKey) {
        YsConfirmDialog(
            title = "清除云端 API Key？",
            text = "清除后这台手机上的云端好声音会停用：若已安装本地离线模型会自动改用本地声音（无需联网）；若本机还没有可用声音，会先底乐垫场并引导你下载本地声音或重新配置。Key 只存在本机，不影响你在硅基流动账号后台的 Key。",
            confirmLabel = "清除 Key", danger = true,
            onConfirm = {
                confirmClearKey = false
                keyInput = ""
                PlaybackLink.stopCloudPreview()
                vm.clearKey()
                savedOk = false
                localError = null
            },
            onDismiss = { confirmClearKey = false },
        )
    }
}
