package com.yousheng.live.probe.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import com.yousheng.live.core.model.ApplyMode
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yousheng.live.probe.audio.ProbeMicService
import com.yousheng.live.probe.audio.FocusPolicy
import com.yousheng.live.probe.audio.ProbeCommands
import com.yousheng.live.probe.audio.ProbeSamples
import com.yousheng.live.probe.audio.RecordingProbe
import com.yousheng.live.probe.model.ModelStore
import com.yousheng.live.probe.report.ProbeEvent
import com.yousheng.live.probe.report.TextMetrics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TABS = listOf("设备", "播放", "闪避", "录音", "TTS", "ASR", "日志")

@Composable
fun ProbeScreen(vm: ProbeViewModel) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(0) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    LaunchedEffect(Unit) {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(wanted.toTypedArray())
    }

    Scaffold(
        topBar = {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("有声小筑 · 阶段 00 探针", style = MaterialTheme.typography.titleLarge)
                val ps by vm.playerState.collectAsStateWithLifecycle()
                val rec by vm.recState.collectAsStateWithLifecycle()
                Text(
                    buildString {
                        append(if (ps.connected) "服务已连接" else "服务连接中…")
                        append(" · 播讲" + if (ps.playing) "播放中" else "空闲")
                        append(" · 音乐" + if (ps.musicPlaying) "播放中" else "关闭")
                        if (rec.running) append(" · 录音中")
                        append(" · 焦点:" + ps.policy.name)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (busy != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(busy ?: "", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                TABS.forEachIndexed { i, title ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) })
                }
            }
            when (tab) {
                0 -> DeviceTab(vm)
                1 -> PlaybackTab(vm)
                2 -> DuckingTab(vm)
                3 -> RecordTab(vm)
                4 -> TtsTab(vm)
                5 -> AsrTab(vm)
                else -> LogTab(vm)
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun Kv(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(150.dp))
        Text(v, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun StatusLine(label: String, value: String, ok: Boolean) {
    Column(Modifier.padding(vertical = 3.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun DeviceTab(vm: ProbeViewModel) {
    val metrics by vm.metrics.collectAsStateWithLifecycle()
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Section("设备信息") {
            vm.device.forEach { (k, v) -> Kv(k, v) }
        }
        Section("模型文件（files/models，由 adb 推送）") {
            val ctx = LocalContext.current
            val k = remember { ModelStore.Poc09Model.entries.map { ModelStore.poc09Status(ctx, it) } }
            val s = remember { ModelStore.senseVoiceStatus(ctx) }
            k.forEach { st -> StatusLine("POC-09 " + st.name, if (st.ready) "就绪 " + mb(st.totalBytes) + " MB" else "缺失: " + st.missing.joinToString(), st.ready) }
            StatusLine("SenseVoice int8", if (s.ready) "就绪 " + mb(s.totalBytes) + " MB" else "缺失: " + s.missing.joinToString(), s.ready)
            k.forEach { st -> Kv("POC-09 " + st.name + " 路径", st.dir.absolutePath) }
            Kv("SenseVoice 路径", s.dir.absolutePath)
        }
        Section("实时资源（2 秒采样）") {
            val m = metrics
            if (m == null) Text("采样中…") else {
                Kv("温控余量", m.headroomText + "  status=" + m.thermalStatus)
                Kv("电池温度", m.batteryText)
                Kv("内存", m.pssText)
                Kv("CPU 当前频率 MHz", m.cpuText)
                Kv("CPU 最大频率 MHz", m.cpuMaxFreqKHz.joinToString("/") { (it / 1000).toString() })
            }
        }
    }
}

private fun mb(bytes: Long) = "%.0f".format(bytes / 1048576.0)

@Composable
private fun PlaybackTab(vm: ProbeViewModel) {
    val ps by vm.playerState.collectAsStateWithLifecycle()
    val recs by vm.observer.recordings.collectAsStateWithLifecycle()
    val outs by vm.observer.outputDevices.collectAsStateWithLifecycle()
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Section("播讲样本（Media3 MediaSessionService 后台播放）") {
            ProbeSamples.ALL.forEachIndexed { i, s ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.title, style = MaterialTheme.typography.bodyLarge)
                        Text(s.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (ps.playing) LinearProgressIndicator(
                        progress = { if (ps.durationMs > 0) (ps.positionMs.toFloat() / ps.durationMs).coerceIn(0f, 1f) else 0f },
                        modifier = Modifier.width(80.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { vm.playSample(i) }) { Text("播放") }
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.togglePlayPause() }) { Text(if (ps.playing) "暂停" else "继续") }
                OutlinedButton(onClick = { vm.next() }) { Text("下一首") }
                OutlinedButton(onClick = { vm.stopPlayback() }) { Text("停止") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("列表循环（POC-06 长跑）", Modifier.weight(1f))
                Switch(checked = ps.repeat, onCheckedChange = { vm.setRepeat(it) })
            }
            Text(
                "进度 " + (ps.positionMs / 1000) + "s / " + (ps.durationMs / 1000) + "s。列表自动连播；锁屏/切后台后应继续播放并在通知栏出现控制。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Section("焦点策略（POC-01 核心变量）") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("实验模式：忽略焦点丢失", Modifier.weight(1f))
                Switch(checked = ps.policy == FocusPolicy.KEEP_PLAYING, onCheckedChange = { vm.setPolicy(if (it) FocusPolicy.KEEP_PLAYING else FocusPolicy.OBEY) })
            }
            Text(
                "遵循模式：被直播/短视频 App 抢焦点时暂停。实验模式：不暂停，用于验证直播间麦克风能否拾到播讲声以及系统是否会把我们静音。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Section("系统音频状态（AudioManager 观察）") {
            Kv("当前输出设备", outs.joinToString(" | ").ifEmpty { "-" })
            Kv("活跃录音配置数", recs.size.toString())
            recs.forEachIndexed { i, r ->
                Kv("  录音#" + i, com.yousheng.live.probe.audio.FocusAndRoutingObserver.sourceName(r.source) + "  silenced=" + r.silenced + "  " + r.sampleRate + "Hz/" + r.channels + "ch  sid=" + r.sessionId)
            }
        }
    }
}

@Composable
private fun DuckingTab(vm: ProbeViewModel) {
    val ps by vm.playerState.collectAsStateWithLifecycle()
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Section("POC-05 音乐闪避") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.musicStart() }, enabled = !ps.musicPlaying) { Text("开始背景音乐") }
                OutlinedButton(onClick = { vm.musicStop() }, enabled = ps.musicPlaying) { Text("停止音乐") }
            }
            Spacer(Modifier.height(8.dp))
            Text("闪避目标音量：" + (ps.duckVolume * 100).toInt() + "%  (攻击 250ms / 释放 600ms)", style = MaterialTheme.typography.bodyMedium)
            Slider(value = ps.duckVolume, onValueChange = { vm.setDuckVolume(it) }, valueRange = 0f..1f)
            Spacer(Modifier.height(4.dp))
            Button(onClick = { vm.playSample(0) }, enabled = ps.musicPlaying) { Text("音乐播放中插入播讲") }
            Spacer(Modifier.height(8.dp))
            Text("当前音乐音量：" + (ps.musicVolume * 100).toInt() + "%", style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { ps.musicVolume }, modifier = Modifier.fillMaxWidth())
            Text(
                "观察点：播讲开始 250ms 内音乐应降到目标音量；播讲结束后 600ms 内恢复 100%。日志页过滤 DUCK 可看到每次变化。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RecordTab(vm: ProbeViewModel) {
    val context = LocalContext.current
    val rec by vm.recState.collectAsStateWithLifecycle()
    var source by remember { mutableStateOf(RecordingProbe.Source.VOICE_RECOGNITION) }
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Section("麦克风前台服务（POC-02：后台持麦资格）") {
            val micRunning by ProbeMicService.running.collectAsStateWithLifecycle()
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (micRunning) {
                    OutlinedButton(onClick = { ProbeMicService.stop(context) }) { Text("停止麦克风前台服务") }
                } else {
                    Button(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            ProbeMicService.start(context)
                        } else vm.notice.value = "缺少录音权限"
                    }) { Text("开启麦克风前台服务") }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (micRunning) "运行中：切到后台后仍可录音" else "未运行：后台录音会被系统拒绝（read 返回 -3）",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Section("麦克风探针（AudioRecord 16 kHz PCM16，最长 " + RecordingProbe.MAX_SECONDS + "s）") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("音源", Modifier.width(60.dp))
                OutlinedButton(onClick = { expanded = true }) { Text(source.label) }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    RecordingProbe.Source.entries.forEach { s ->
                        DropdownMenuItem(text = { Text(s.label) }, onClick = { source = s; expanded = false })
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (!rec.running) {
                    Button(onClick = {
                        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (granted) vm.startRecording(source) else vm.notice.value = "缺少录音权限"
                    }) { Text("开始录音") }
                } else {
                    Button(onClick = { vm.stopRecording() }) { Text("停止") }
                }
            }
            Spacer(Modifier.height(8.dp))
            val db = rec.rmsDb
            LinearProgressIndicator(progress = { (((db + 60.0) / 60.0).coerceIn(0.0, 1.0)).toFloat() }, modifier = Modifier.fillMaxWidth())
            Text(
                "RMS " + "%.1f".format(db) + " dBFS   峰值 " + rec.peak + "   " + (rec.elapsedMs / 1000) + "s",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("系统静音 isClientSilenced: ", style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (rec.silenced) "是（已被静音，录不到真实声音）" else "否",
                    color = if (rec.silenced) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            rec.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            rec.lastFile?.let {
                Spacer(Modifier.height(4.dp))
                Text("最近录音：" + it.name + "  " + "%.1f".format(rec.lastDurationSec) + "s", style = MaterialTheme.typography.bodySmall)
                Text("路径 " + it.absolutePath, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
            }
            Text(
                "测试步骤：先在直播 App 开始直播/录像，再点开始录音。若 silenced=是 且 RMS 接近 -120，说明系统并发采集策略把我们静音了；换音源再试。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Section("POC-02 语音指令链路") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.recognizeLastRecording() }, enabled = !rec.running && rec.lastFile != null) { Text("识别最近录音") }
            }
            val r = vm.asrResult.collectAsStateWithLifecycle().value
            if (r != null) {
                Spacer(Modifier.height(6.dp))
                Text("识别结果：" + r.text, style = MaterialTheme.typography.bodyLarge)
                Text(
                    "lang=" + r.lang + " emotion=" + r.emotion + " event=" + r.event + "  音频 " + "%.2f".format(r.audioSec) + "s  耗时 " + r.wallMs + "ms  RTF=" + "%.3f".format(r.rtf),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                r.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

private const val TTS_DEFAULT_TEXT = ProbeCommands.SOAK_TEXT

@Composable
private fun TtsTab(vm: ProbeViewModel) {
    val load by vm.ttsLoad.collectAsStateWithLifecycle()
    val result by vm.ttsResult.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf(TTS_DEFAULT_TEXT) }
    var sid by rememberSaveable { mutableStateOf(0) }
    var speed by rememberSaveable { mutableStateOf(1.0f) }
    var threads by rememberSaveable { mutableStateOf(2) }
    var steps by rememberSaveable { mutableStateOf(4) }
    var modelName by rememberSaveable { mutableStateOf(ModelStore.Poc09Model.MATCHA.key) }
    var expanded by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val model = ModelStore.Poc09Model.entries.first { it.key == modelName }
    // ZipVoice 的参考音色来自模型包 test_wavs/prompt.txt；sid 即下标
    val refs = remember(model) { vm.tts.references().mapIndexed { i, (_, t) -> i to t.take(18) } }
    val speakers = if (model == ModelStore.Poc09Model.ZIPVOICE) refs else listOf(0 to " baker 女声")
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Section("POC-09 轻量本地 TTS 候选（真机 RTF / 温度）") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { expanded = true }) { Text("音色 sid=" + sid + " " + speakers.firstOrNull { it.first == sid }?.second) }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    speakers.forEach { (id, name) ->
                        DropdownMenuItem(text = { Text(id.toString() + "  " + name) }, onClick = { sid = id; expanded = false })
                    }
                }
            }
            // 线程选择单独一行：与音色下拉同行时 4 线程芯片被挤出屏幕，真机上无法点选
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("线程", style = MaterialTheme.typography.bodySmall)
                listOf(1, 2, 4, 6, 8).forEach { n ->
                    FilterChip(selected = threads == n, onClick = { threads = n }, label = { Text(n.toString()) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("模型", style = MaterialTheme.typography.bodySmall)
                ModelStore.Poc09Model.entries.forEach { m ->
                    FilterChip(selected = model == m, onClick = { modelName = m.key }, label = { Text(m.label) })
                }
            }
            if (model == ModelStore.Poc09Model.ZIPVOICE) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("步数", style = MaterialTheme.typography.bodySmall)
                    listOf(2, 3, 4, 8).forEach { n ->
                        FilterChip(selected = steps == n, onClick = { steps = n; vm.tts.numSteps = n }, label = { Text(n.toString()) })
                    }
                }
            }
            val st = remember(model) { ModelStore.poc09Status(ctx, model) }
            if (!st.ready) Text("缺失: " + st.missing.joinToString() + "（推模型：scripts/push-models.sh）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.loadTts(threads, model) }, enabled = !(load?.ok == true && vm.tts.model == model)) { Text(if (load?.ok == true && vm.tts.model == model) "已加载" else "加载模型") }
                OutlinedButton(onClick = { vm.releaseTts() }, enabled = load?.ok == true) { Text("释放") }
            }
            load?.let {
                if (it.ok) Kv("加载 " + vm.tts.model.label, it.loadMs.toString() + " ms  PSS " + mb(it.pssKb * 1024) + " MB  采样率 " + it.sampleRate + "  音色数 " + it.numSpeakers + "  lang=" + it.lang)
                else Text("加载失败：" + it.error, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("合成文本") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
            Text("语速 " + "%.2f".format(speed), style = MaterialTheme.typography.bodySmall)
            Slider(value = speed, onValueChange = { speed = it }, valueRange = 0.6f..1.6f)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.synthesize(text, sid, speed) }, enabled = load?.ok == true) { Text("合成") }
                OutlinedButton(onClick = { vm.playTtsResult() }, enabled = result?.file != null) { Text("播放合成结果") }
            }
            result?.let {
                Spacer(Modifier.height(6.dp))
                if (it.ok) {
                    Text(
                        "音频 " + "%.2f".format(it.durationSec) + "s  耗时 " + it.wallMs + " ms  RTF=" + "%.3f".format(it.rtf) + "\n" +
                            "PSS " + mb(it.pssBeforeKb * 1024) + " → " + mb(it.pssAfterKb * 1024) + " MB  温控余量 " + (it.headroomBefore ?: "n/a") + " → " + (it.headroomAfter ?: "n/a"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(it.file?.name ?: "", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                } else Text("合成失败：" + it.error, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun AsrTab(vm: ProbeViewModel) {
    val load by vm.asrLoad.collectAsStateWithLifecycle()
    val batch by vm.asrBatch.collectAsStateWithLifecycle()
    val ttsRes by vm.ttsResult.collectAsStateWithLifecycle()
    var threads by rememberSaveable { mutableStateOf(2) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Section("SenseVoice 离线 ASR（POC-04）") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("线程", style = MaterialTheme.typography.bodySmall)
                listOf(1, 2, 4).forEach { n -> FilterChip(selected = threads == n, onClick = { threads = n }, label = { Text(n.toString()) }, modifier = Modifier.padding(start = 4.dp)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.loadAsr(threads) }, enabled = load?.ok != true) { Text("加载模型") }
                OutlinedButton(onClick = { vm.releaseAsr() }, enabled = load?.ok == true) { Text("释放") }
            }
            load?.let {
                if (it.ok) Kv("加载", it.loadMs.toString() + " ms  PSS " + mb(it.pssKb * 1024) + " MB")
                else Text("加载失败：" + it.error, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { vm.runAsrBatch() }, enabled = load?.ok == true) { Text("运行内置指令样本集") }
            OutlinedButton(onClick = { vm.recognizeTtsOutput() }, enabled = load?.ok == true && ttsRes?.file != null) { Text("回识别最近合成语音（TTS→ASR CER）") }
            vm.ttsRoundTrip.collectAsStateWithLifecycle().value?.let { rt ->
                Spacer(Modifier.height(6.dp))
                Text("TTS→ASR 回环 CER " + "%.3f".format(rt.cer) + "   ASR RTF " + "%.3f".format(rt.asrRtf), style = MaterialTheme.typography.bodyMedium,
                    color = if (rt.cer < 0.05) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                Text("原文: " + rt.expected, style = MaterialTheme.typography.bodySmall)
                Text("识别: " + rt.hypothesis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "样本为 macOS say 合成的中文口令（非真人），仅作基线；真人口令请用录音页录 3 秒后识别。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            batch?.let { items ->
                Spacer(Modifier.height(8.dp))
                val avgCer = items.map { it.cer }.average()
                val acc = items.count { TextMetrics.normalize(it.expected) == TextMetrics.normalize(it.hypothesis) }.toDouble() / items.size
                Text(
                    "平均 CER " + "%.3f".format(avgCer) + "   整句准确率 " + "%.0f".format(acc * 100) + "%   平均 RTF " + "%.3f".format(items.map { it.rtf }.average()),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                )
                items.forEach { it ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(
                            (if (it.cer == 0.0) "✓" else "✗"),
                            color = if (it.cer == 0.0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.width(20.dp),
                        )
                        Text(it.expected, modifier = Modifier.width(110.dp), style = MaterialTheme.typography.bodySmall)
                        Text(it.hypothesis.ifEmpty { "(空)" }, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Text("CER " + "%.2f".format(it.cer) + "  " + it.wallMs + "ms", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        Section("POC-08 三模型对比（SenseVoice / Paraformer / X-ASR）") {
            val cmp by vm.asrCompare.collectAsStateWithLifecycle()
            var hw by rememberSaveable { mutableStateOf(false) }
            FilterChip(selected = hw, onClick = { hw = !hw }, label = { Text("X-ASR 热词（栏目/方案名）") })
            Spacer(Modifier.height(6.dp))
            Button(onClick = { vm.runAsrComparison(threads, hw) }) { Text("逐个加载并跑全部样本") }
            Text(
                "样本 = 内置 6 条口令 + 模型目录 poc08/ 的真人录音（commands.json）；每次只驻留一个模型，释放后再加载下一个。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            cmp?.let { rows ->
                Spacer(Modifier.height(8.dp))
                rows.forEach { r ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        if (r.loaded) {
                            Text(
                                r.engine + "：成功率 " + r.ok + "/" + r.total + "   加载 " + r.loadMs + " ms  PSS " + mb(r.pssAfterKb * 1024) + " MB   平均 " + r.avgWallMs + " ms  RTF " + "%.3f".format(r.avgRtf) + "  解析 " + r.avgParseMs + " ms",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (r.ok == r.total) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            )
                        } else Text(r.engine + "：加载失败 " + r.detail.firstOrNull(), color = MaterialTheme.colorScheme.error)
                        r.detail.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
        Section("本地指令引擎（F-20 · POC-08）") {
            var cmdText by rememberSaveable { mutableStateOf("音乐小一点，来两条冷笑话") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = cmdText, onValueChange = { cmdText = it }, modifier = Modifier.weight(1f), label = { Text("文字指令") }, singleLine = true)
                Button(onClick = { vm.runCommand(cmdText) }, enabled = vm.busy.collectAsStateWithLifecycle().value == null) { Text("解析并执行") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.recognizeThenCommand() }, enabled = load?.ok == true) { Text("识别最近录音并执行") }
                OutlinedButton(onClick = { vm.runCommandBatch() }, enabled = load?.ok == true) { Text("指令样本集执行成功率") }
            }
            Text("分发需要主 App 播放服务在运行；未运行时只显示解析结果。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            vm.commandOutcome.collectAsStateWithLifecycle().value?.let { o ->
                Spacer(Modifier.height(6.dp))
                Text(
                    (if (o.needsConfirm) "需确认：" else "") + o.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (o.needsConfirm || o.commands.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                o.commands.forEach { c ->
                    Text("→ " + c.action.name + " " + c.args + (if (c.applyMode != ApplyMode.NOW) "（当前条结束后）" else ""), style = MaterialTheme.typography.bodySmall)
                }
                val rs = vm.commandResults.collectAsStateWithLifecycle().value
                if (rs.isEmpty() && o.commands.isNotEmpty()) Text("播放服务未运行，未分发", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                rs.forEach { Text("结果: " + it.status + " " + it.message, style = MaterialTheme.typography.bodySmall) }
            }
            vm.commandBatch.collectAsStateWithLifecycle().value?.let { items ->
                Spacer(Modifier.height(6.dp))
                val rate = items.count { it.ok }.toDouble() / items.size
                Text(
                    "指令执行成功率 " + "%.0f".format(rate * 100) + "%   平均解析 " + items.map { it.parseMs }.average().toLong() + " ms",
                    style = MaterialTheme.typography.bodyMedium, color = if (rate >= 0.97) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                items.forEach {
                    Text(
                        (if (it.ok) "✓ " else "✗ ") + it.expected + " → " + it.text + "   " + (it.action ?: "∅") + " / " + it.expectedAction + "  " + it.parseMs + "ms" + (if (it.ok) "" else "  " + it.message),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (it.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun LogTab(vm: ProbeViewModel) {
    val events by vm.events.collectAsStateWithLifecycle()
    val filter by vm.logFilter.collectAsStateWithLifecycle()
    val export by vm.lastExport.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val tags = remember(events.size) { events.map { it.tag }.distinct() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = filter == null, onClick = { vm.logFilter.value = null }, label = { Text("全部") })
            tags.take(8).forEach { t -> FilterChip(selected = filter == t, onClick = { vm.logFilter.value = if (filter == t) null else t }, label = { Text(t) }) }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.exportLog(context) }) { Text("导出 JSON") }
            TextButton(onClick = { vm.clearLog() }) { Text("清空") }
        }
        export.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 12.dp)) }
        val fmt = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
        val shown = remember(events, filter) { events.filter { filter == null || it.tag == filter }.takeLast(600).reversed() }
        LazyColumn(Modifier.fillMaxSize()) {
            // 同一毫秒可能产生多条同 tag 事件，不能用 t+tag+msg 当 key（会崩溃）
            items(shown) { e ->
                Text(
                    fmt.format(Date(e.wall)) + " [" + e.tag + "] " + e.msg + (if (e.data.isEmpty()) "" else "  " + e.data.entries.joinToString(" ") { it.key + "=" + it.value }),
                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontSize = 10.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Suppress("unused")
private fun fmtEvent(e: ProbeEvent): String = e.msg