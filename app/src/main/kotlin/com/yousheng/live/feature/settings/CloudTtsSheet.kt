package com.yousheng.live.feature.settings

import android.media.MediaPlayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.CloudTtsEngine
import com.yousheng.live.engine.tts.TtsParams
import com.yousheng.live.engine.tts.TtsVoice
import com.yousheng.live.engine.tts.VoiceCatalog
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.probe.report.ProbeLog
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsSecondaryButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 云端 TTS 配置（ADR 0008）：首启盘查发现 App 里没有任何地方能填硅基流动 Key（只有 debug 包的 adb intent），
 * 所以把配置做成一个面板，AI 设置 / 语音控制 / 音色管理 / 首次引导都打开同一个 [CloudTtsSheet]。
 */
class CloudTtsViewModel : ViewModel() {
    private val settings = AppGraph.settings
    val cloud = settings.cloudTts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CloudTtsConfig("", ""))
    val msg = MutableStateFlow("")
    val busy = MutableStateFlow(false)
    /** 服务商 voice/list 返回的克隆音色（硅基流动：speech:xxx:...） */
    val customVoices = MutableStateFlow<List<TtsVoice>>(emptyList())

    fun setModel(m: String) = viewModelScope.launch { settings.saveCloudTts(cloud.value.copy(model = m, voice = "")) }
    fun setVoice(v: String) = viewModelScope.launch { settings.saveCloudTts(cloud.value.copy(voice = v)) }

    fun saveKey(k: String) = viewModelScope.launch {
        val key = k.trim()
        if (key.isEmpty()) { msg.value = "Key 不能为空"; return@launch }
        settings.saveCloudTts(cloud.value.copy(apiKey = key))
        msg.value = "API Key 已保存（Keystore 加密，只存在这台手机上）；点「试听一句」确认能通"
    }

    fun clearKey() = viewModelScope.launch { settings.clearCloudTtsKey(); msg.value = "已清除 API Key，播讲改用本地引擎" }

    fun fetchVoices() = viewModelScope.launch {
        val cfg = cloud.value
        if (!cfg.isConfigured) { msg.value = "请先填写 API Key"; return@launch }
        msg.value = "拉取克隆音色…"
        val r = withContext(Dispatchers.IO) { runCatching { CloudTtsEngine.fetchCustomVoices(cfg) } }
        r.onSuccess {
            if (it == null) msg.value = "服务商没返回音色表（网络或 Key 问题），已保留现有克隆音色，稍后再拉"
            else { customVoices.value = it; msg.value = "已拉取 " + it.size + " 个克隆音色（在服务商控制台创建的）" }
        }
            .onFailure { msg.value = "拉取失败：" + it.message }
    }

    /** 云端试听：按当前模型/音色合成一句并播放，同时验证 Key 可用 */
    fun test(context: android.content.Context) = viewModelScope.launch {
        val cfg = cloud.value
        if (!cfg.isConfigured) { msg.value = "请先填写 API Key"; return@launch }
        busy.value = true; msg.value = "合成中…"
        msg.value = withContext(Dispatchers.IO) {
            runCatching {
                val eng = CloudTtsEngine(cfg)
                eng.prepare()
                val f = File(context.cacheDir, "cloud-preview.wav")
                val res = eng.synthesize("晚上好，欢迎来到直播间，今晚我们一起慢慢聊。", TtsParams(0), f)
                val mp = MediaPlayer()
                mp.setDataSource(f.absolutePath); mp.prepare()
                mp.setOnCompletionListener { it.release() }
                mp.start()
                "成功：" + cfg.model.substringAfterLast('/') + " · " + (cfg.voice.ifBlank { "服务默认音色" }) + " · " + res.durationMs + " ms 音频 / " + res.wallMs + " ms 耗时"
            }.getOrElse { ProbeLog.add("CloudTTS", "试听失败 " + it.message); "失败：" + it.message }
        }
        busy.value = false
    }

    companion object { fun factory() = viewModelFactory { initializer { CloudTtsViewModel() } } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudTtsSheet(onDismiss: () -> Unit, vm: CloudTtsViewModel = viewModel(factory = CloudTtsViewModel.factory())) {
    val context = LocalContext.current
    val cfg by vm.cloud.collectAsState()
    val msg by vm.msg.collectAsState()
    val busy by vm.busy.collectAsState()
    val custom by vm.customVoices.collectAsState()
    var key by remember { mutableStateOf("") }
    val cs = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("云端 TTS", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
                YsHelpTip("云端 CosyVoice2 音质好、延迟低，是默认播讲引擎；没填 Key 时自动改用随安装包内置的本地 ZipVoice。Key 只存在这台手机（Keystore 加密），去 siliconflow.cn 注册获取。")
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                YsField(value = key, onValueChange = { key = it }, placeholder = if (cfg.apiKey.isNotBlank()) "已保存，输入新 Key 可替换" else "sk-…", label = "硅基流动 API Key", password = true, modifier = Modifier.weight(1f))
                YsSecondaryButton("保存", { vm.saveKey(key); key = "" }, enabled = key.isNotBlank())
            }
            if (cfg.apiKey.isNotBlank()) TextAction("清除已保存的 Key", { vm.clearKey() }, danger = true)
            Text("模型", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(CloudTtsConfig.MODEL_COSYVOICE2 to "CosyVoice2 · 8 个预设音色", CloudTtsConfig.MODEL_MOSS_TTSD to "MOSS-TTSD · 只能用克隆音色").forEach { (m, label) ->
                    YsPill(label, selected = cfg.model == m, onClick = { vm.setModel(m) })
                }
            }
            if (cfg.model == CloudTtsConfig.MODEL_COSYVOICE2) {
                Text("预设音色 · 不选就用服务默认", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VoiceCatalog.CLOUD_PRESETS.forEach { (k, pair) ->
                        val ref = CloudTtsConfig.MODEL_COSYVOICE2 + ":" + k
                        YsPill(pair.first + " · " + pair.second.substringAfter("· ").trim(), selected = cfg.voice == ref, onClick = { vm.setVoice(ref) })
                    }
                }
            }
            if (custom.isNotEmpty()) {
                Text("服务商控制台创建的克隆音色", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    custom.forEach { v -> YsPill(v.displayName, selected = cfg.voice == v.ref, onClick = { vm.setVoice(v.ref ?: "") }) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                YsSecondaryButton("拉取克隆音色", { vm.fetchVoices() }, enabled = cfg.isConfigured && !busy, modifier = Modifier.weight(1f))
                YsSecondaryButton(if (busy) "合成中…" else "试听一句", { vm.test(context) }, enabled = cfg.isConfigured && !busy, modifier = Modifier.weight(1f))
            }
            if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = if (msg.startsWith("成功") || msg.startsWith("API Key") || msg.startsWith("已")) cs.primary else cs.onSurfaceVariant)
        }
    }
}
