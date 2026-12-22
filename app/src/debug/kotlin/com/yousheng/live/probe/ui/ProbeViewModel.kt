package com.yousheng.live.probe.ui

import android.content.Context

import android.app.Application
import android.content.ComponentName
import android.os.Bundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.engine.command.LocalCommandParser
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.probe.asr.ParaformerAsrEngine
import com.yousheng.live.probe.asr.SenseVoiceAsrEngine
import com.yousheng.live.probe.asr.XAsrEngine
import com.yousheng.live.probe.audio.FocusAndRoutingObserver
import com.yousheng.live.probe.audio.FocusPolicy
import com.yousheng.live.probe.audio.ProbeCommands
import com.yousheng.live.probe.audio.ProbePlaybackService
import com.yousheng.live.probe.audio.ProbeSamples
import com.yousheng.live.probe.audio.RecordingProbe
import com.yousheng.live.engine.audio.WavIo
import com.yousheng.live.core.diag.DeviceInfo
import com.yousheng.live.core.diag.SystemMonitor
import com.yousheng.live.engine.model.ModelStore
import com.yousheng.live.core.diag.ProbeEvent
import com.yousheng.live.probe.report.TextMetrics
import com.yousheng.live.core.diag.ProbeLog
import com.yousheng.live.probe.tts.Poc09TtsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@UnstableApi
class ProbeViewModel(app: Application) : AndroidViewModel(app) {
    val monitor = SystemMonitor(app)
    val device: Map<String, String> = DeviceInfo.snapshot(app)
    val tts = Poc09TtsEngine(app)
    val asr = SenseVoiceAsrEngine(app)
    val recState = MutableStateFlow(RecordingProbe.State())
    val observer = FocusAndRoutingObserver(app)
    val poc09Status = ModelStore.Poc09Model.entries.map { ModelStore.poc09Status(app, it) }
    val senseVoiceStatus = ModelStore.senseVoiceStatus(app)

    private var controller: MediaController? = null
    val playerState = MutableStateFlow(PlayerState())
    val busy = MutableStateFlow<String?>(null)
    val notice = MutableStateFlow("")

    data class PlayerState(
        val connected: Boolean = false,
        val playing: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val musicPlaying: Boolean = false,
        val musicVolume: Float = 1f,
        val policy: FocusPolicy = FocusPolicy.OBEY,
        val duckVolume: Float = 0.25f,
        val repeat: Boolean = false,
    )

    val ttsLoad = MutableStateFlow<Poc09TtsEngine.LoadResult?>(null)
    val ttsResult = MutableStateFlow<Poc09TtsEngine.TtsResult?>(null)
    val asrLoad = MutableStateFlow<SenseVoiceAsrEngine.LoadResult?>(null)
    val asrResult = MutableStateFlow<SenseVoiceAsrEngine.AsrResult?>(null)
    val asrBatch = MutableStateFlow<List<AsrBatchItem>?>(null)

    data class AsrBatchItem(val asset: String, val expected: String, val hypothesis: String, val cer: Double, val rtf: Float, val wallMs: Long)

    val metrics = MutableStateFlow<SystemMonitor.Metrics?>(null)
    val events: StateFlow<List<ProbeEvent>> = ProbeLog.events
    val logFilter = MutableStateFlow<String?>(null)
    val lastExport = MutableStateFlow<List<String>>(emptyList())

    init {
        ProbeLog.add("MODEL", "roots=" + ModelStore.modelRoots(app).joinToString(" | ") { it.absolutePath + " exists=" + it.exists() } + poc09Status.joinToString("") { " " + it.name + "=" + it.dir.absolutePath + " ready=" + it.ready + " missing=" + it.missing })
        observer.start()
        connectController()
        viewModelScope.launch {
            while (isActive) {
                runCatching { metrics.value = monitor.sample() }
                refreshServiceState()
                delay(if (playerState.value.playing) 500L else 2000L)
            }
        }
    }

    private fun connectController() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ctx = getApplication<Application>()
                val token = SessionToken(ctx, ComponentName(ctx, ProbePlaybackService::class.java))
                val c = MediaController.Builder(ctx, token).buildAsync().get()
                withContext(Dispatchers.Main) {
                    c.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            playerState.value = playerState.value.copy(playing = isPlaying)
                        }
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            playerState.value = playerState.value.copy(
                                durationMs = c.duration.takeIf { it > 0 } ?: playerState.value.durationMs,
                            )
                        }
                    })
                    controller = c
                    playerState.value = playerState.value.copy(connected = true)
                    ProbeLog.add("UI", "MediaController 已连接")
                }
            } catch (e: Throwable) {
                ProbeLog.add("UI", "MediaController 连接失败", mapOf("error" to e.message))
                delay(1500)
                connectController()
            }
        }
    }

    private fun refreshServiceState() {
        val c = controller ?: return
        if (!c.isConnected) { playerState.value = playerState.value.copy(connected = false); return }
        val st = runCatching { c.sendCustomCommand(SessionCommand(ProbeCommands.STATE, Bundle.EMPTY), Bundle.EMPTY).get() }.getOrNull()?.extras
        playerState.value = playerState.value.copy(
            connected = true,
            playing = c.isPlaying,
            positionMs = c.currentPosition,
            durationMs = c.duration.takeIf { it > 0 } ?: 0L,
            musicPlaying = st?.getBoolean("musicPlaying") ?: playerState.value.musicPlaying,
            musicVolume = st?.getFloat("musicVolume") ?: playerState.value.musicVolume,
            policy = runCatching { FocusPolicy.valueOf(st?.getString("policy") ?: "") }.getOrDefault(playerState.value.policy),
            duckVolume = st?.getFloat("duckVolume") ?: playerState.value.duckVolume,
            repeat = st?.getBoolean("repeat") ?: playerState.value.repeat,
        )
        if (st != null) {
            val cur = recState.value
            recState.value = RecordingProbe.State(
                running = st.getBoolean("recRunning", false),
                source = runCatching { RecordingProbe.Source.valueOf(st.getString("recSource") ?: "") }.getOrDefault(cur.source),
                rmsDb = st.getDouble("recRmsDb", -120.0),
                peak = st.getInt("recPeak", 0),
                silenced = st.getBoolean("recSilenced", false),
                elapsedMs = st.getLong("recElapsedMs", 0L),
                error = st.getString("recError"),
                lastFile = st.getString("recLastFile")?.let { File(it) } ?: cur.lastFile,
                lastDurationSec = st.getFloat("recLastDurationSec", 0f),
            )
        }
    }

    private fun send(action: String, args: Bundle = Bundle.EMPTY) {
        val c = controller
        if (c == null || !c.isConnected) { notice.value = "播放服务未连接"; return }
        runCatching { c.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args) }
            .onFailure { notice.value = "命令失败: " + it.message }
    }

    fun playSample(index: Int) = send(ProbeCommands.PLAY_SAMPLE, Bundle().apply { putInt("index", index) })
    fun next() = send(ProbeCommands.NEXT)
    fun stopPlayback() = send(ProbeCommands.STOP)
    fun togglePlayPause() { val c = controller ?: return; if (c.isPlaying) c.pause() else playSample(playerState.value.let { 0 }) }
    fun musicStart() = send(ProbeCommands.MUSIC_START)
    fun musicStop() = send(ProbeCommands.MUSIC_STOP)
    fun setPolicy(p: FocusPolicy) = send(ProbeCommands.SET_FOCUS_POLICY, Bundle().apply { putString("policy", p.name) })
    fun setDuckVolume(v: Float) = send(ProbeCommands.SET_DUCK_VOLUME, Bundle().apply { putFloat("volume", v) })
    fun setRepeat(on: Boolean) = send(ProbeCommands.SET_REPEAT, Bundle().apply { putBoolean("repeat", on) })
    fun playFile(path: String) = send(ProbeCommands.PLAY_FILE, Bundle().apply { putString("path", path) })

    fun loadTts(threads: Int, model: ModelStore.Poc09Model) = runBusy("加载 TTS") {
        tts.release(); tts.numThreads = threads; tts.model = model; ttsLoad.value = tts.load(monitor)
    }
    fun releaseTts() { tts.release(); ttsLoad.value = null }
    /** 最近一次合成用的原文，供 TTS→ASR 回环计算 CER。 */
    val lastTtsText = MutableStateFlow<String?>(null)

    fun synthesize(text: String, sid: Int, speed: Float) = runBusy("合成") {
        if (!tts.isLoaded) tts.load(monitor)
        ttsResult.value = tts.synthesize(text, sid, speed, monitor)
        lastTtsText.value = text
    }

    /** TTS→ASR 回环：把合成语音识别回文字并与原文比对，得到客观可懂度（CER）。 */
    fun recognizeTtsOutput() = runBusy("回识别合成语音") {
        if (!asr.isLoaded) asr.load(monitor)
        val f = ttsResult.value?.file ?: run { notice.value = "还没有合成结果"; return@runBusy null }
        val r = asr.recognizeFile(f, monitor)
        val expected = lastTtsText.value ?: ""
        val cer = TextMetrics.cer(expected, r.text)
        ttsRoundTrip.value = TtsRoundTrip(expected, r.text, cer, r.rtf)
        ProbeLog.add("TTS", "回识别合成语音", mapOf("cer" to "%.3f".format(cer), "rtf" to "%.3f".format(r.rtf), "expected" to expected, "hypothesis" to r.text))
        null
    }

    data class TtsRoundTrip(val expected: String, val hypothesis: String, val cer: Double, val asrRtf: Float)
    val ttsRoundTrip = MutableStateFlow<TtsRoundTrip?>(null)
    fun playTtsResult() { ttsResult.value?.file?.let { playFile(it.absolutePath) } }

    fun loadAsr(threads: Int) = runBusy("加载 ASR") { asr.numThreads = threads; asrLoad.value = asr.load(monitor) }
    fun releaseAsr() { asr.release(); asrLoad.value = null }

    fun recognizeLastRecording() = runBusy("识别录音") {
        if (!asr.isLoaded) asr.load(monitor)
        val f = recState.value.lastFile ?: run { notice.value = "还没有录音"; return@runBusy null }
        val wav = WavIo.read(f)
        asrResult.value = asr.recognize(wav.samples, wav.sampleRate, monitor)
        ProbeLog.add("ASR", "识别最近录音", mapOf("file" to f.name, "text" to asrResult.value?.text))
    }

    fun recognizeFile(file: File) = runBusy("识别文件") {
        if (!asr.isLoaded) asr.load(monitor)
        asrResult.value = asr.recognizeFile(file, monitor)
    }

    /** 内置样本集批量识别：计算字错率 CER 与整句准确率。 */
    fun runAsrBatch() = runBusy("ASR 样本集") {
        if (!asr.isLoaded) asr.load(monitor)
        val ctx = getApplication<Application>()
        val items = ASR_SAMPLES.map { (asset, expected) ->
            val f = File(ctx.cacheDir, "probe/asr/$asset.wav").apply { parentFile?.mkdirs() }
            if (!f.exists()) ctx.assets.open("probe/$asset.wav").use { ins -> f.outputStream().use { ins.copyTo(it) } }
            val wav = WavIo.read(f)
            val r = asr.recognize(wav.samples, wav.sampleRate, monitor)
            AsrBatchItem(asset, expected, r.text, TextMetrics.cer(expected, r.text), r.rtf, r.wallMs)
        }
        asrBatch.value = items
        val avg = items.map { it.cer }.average()
        val acc = items.count { TextMetrics.normalize(it.expected) == TextMetrics.normalize(it.hypothesis) }.toDouble() / items.size
        ProbeLog.add("ASR", "样本集汇总", mapOf("n" to items.size, "avgCER" to "%.3f".format(avg), "accuracy" to "%.2f".format(acc), "avgRtf" to "%.3f".format(items.map { it.rtf }.average())))
        null
    }

    fun startRecording(source: RecordingProbe.Source) {
        asrResult.value = null
        send(ProbeCommands.RECORD_START, Bundle().apply { putString("source", source.name) })
    }
    fun stopRecording() = send(ProbeCommands.RECORD_STOP)

    // —— F-20 本地指令引擎：文本/ASR 结果 → LocalCommandParser → 主 App 播放服务（POC-08 验收口径：指令执行成功率） ——
    private val parser = LocalCommandParser()
    val commandOutcome = MutableStateFlow<LocalCommandParser.Outcome?>(null)
    val commandResults = MutableStateFlow<List<CommandResult>>(emptyList())
    val commandBatch = MutableStateFlow<List<CommandBatchItem>?>(null)

    data class CommandBatchItem(val expected: String, val text: String, val expectedAction: String, val action: String?, val ok: Boolean, val parseMs: Long, val message: String)

    /** 解析并分发；主 App 播放服务未运行时只解析不分发（结果为空列表）。 */
    fun runCommand(text: String) = runBusy("解析指令") { parseAndDispatch(text); null }

    /** 录音页录的最近一段 → ASR → 解析 → 分发。 */
    fun recognizeThenCommand() = runBusy("识别并执行指令") {
        if (!asr.isLoaded) asr.load(monitor)
        val f = recState.value.lastFile ?: run { notice.value = "还没有录音"; return@runBusy null }
        val wav = WavIo.read(f)
        val r = asr.recognize(wav.samples, wav.sampleRate, monitor)
        asrResult.value = r
        parseAndDispatch(r.text)
        null
    }

    private suspend fun parseAndDispatch(text: String) {
        val t0 = System.nanoTime()
        val o = parser.parse(text, CommandSource.VOICE)
        val parseMs = (System.nanoTime() - t0) / 1_000_000
        commandOutcome.value = o
        val results = o.commands.map { PlaybackLink.dispatch(it) }
        commandResults.value = results.mapNotNull { it }
        ProbeLog.add("CMD", "解析指令", mapOf(
            "text" to text, "parseMs" to parseMs, "n" to o.commands.size, "confirm" to o.needsConfirm, "message" to o.message,
            "actions" to o.commands.joinToString(",") { it.action.name },
            "results" to results.map { it?.status?.name ?: "NO_SERVICE" }.joinToString(","),
        ))
    }

    /** 样本集端到端：识别 → 解析 → 与预期动作比对，统计指令执行成功率与解析耗时。 */
    fun runCommandBatch() = runBusy("指令样本集") {
        if (!asr.isLoaded) asr.load(monitor)
        val ctx = getApplication<Application>()
        val items = ASR_SAMPLES.map { (asset, expected) ->
            val f = File(ctx.cacheDir, "probe/asr/$asset.wav").apply { parentFile?.mkdirs() }
            if (!f.exists()) ctx.assets.open("probe/$asset.wav").use { ins -> f.outputStream().use { ins.copyTo(it) } }
            val wav = WavIo.read(f)
            val text = asr.recognize(wav.samples, wav.sampleRate, monitor).text
            val t0 = System.nanoTime()
            val o = parser.parse(text, CommandSource.VOICE)
            val parseMs = (System.nanoTime() - t0) / 1_000_000
            val want = EXPECTED_ACTIONS[asset] ?: ""
            val got = o.commands.singleOrNull()?.action?.name
            CommandBatchItem(expected, text, want, got, got == want && !o.needsConfirm, parseMs, o.message)
        }
        commandBatch.value = items
        val rate = items.count { it.ok }.toDouble() / items.size
        ProbeLog.add("CMD", "指令样本集汇总", mapOf("n" to items.size, "successRate" to "%.2f".format(rate), "avgParseMs" to items.map { it.parseMs }.average().toLong()))
        null
    }

    fun clearCommand() { commandOutcome.value = null; commandResults.value = emptyList() }

    // —— POC-08：SenseVoice / Paraformer / X-ASR 三模型对比（逐个加载，一次只驻留一个模型）——
    val paraformer = ParaformerAsrEngine(app)
    val xasr = XAsrEngine(app)
    val asrCompare = MutableStateFlow<List<AsrCompareRow>?>(null)

    data class AsrCompareRow(
        val engine: String, val loaded: Boolean, val loadMs: Long, val pssKb: Long,
        val ok: Int, val total: Int, val avgWallMs: Long, val avgRtf: Float, val avgParseMs: Long,
        val pssAfterKb: Long, val headroom: Float?, val detail: List<String>,
    )

    private data class CmdSample(val id: String, val expectedAction: String, val expectedText: String, val file: File)

    /** 样本 = 内置 6 条口令 + 模型目录下 poc08/ 里 commands.json 列出的真人录音（scripts/poc08-make-wavs.sh（末尾有推送命令） 推送）。 */
    private fun collectSamples(ctx: Context): List<CmdSample> {
        val out = ArrayList<CmdSample>()
        ASR_SAMPLES.forEach { (asset, expected) ->
            val f = File(ctx.cacheDir, "probe/asr/" + asset + ".wav").apply { parentFile?.mkdirs() }
            if (!f.exists()) ctx.assets.open("probe/" + asset + ".wav").use { ins -> f.outputStream().use { ins.copyTo(it) } }
            out += CmdSample(asset, EXPECTED_ACTIONS[asset].orEmpty(), expected, f)
        }
        val roots = ModelStore.modelRoots(ctx)
        val dir = roots.mapNotNull { r -> File(r, "poc08").takeIf { it.isDirectory } }.firstOrNull()
        ProbeLog.add("ASR", "poc08 样本目录", mapOf("roots" to roots.joinToString(" | "), "dir" to (dir?.absolutePath ?: "null"), "exists" to (dir?.exists()), "listable" to (dir?.listFiles()?.size ?: -1)))
        val idx = dir?.let { File(it, "commands.json") }
        if (idx != null && idx.exists()) runCatching {
            val arr = kotlinx.serialization.json.Json.parseToJsonElement(idx.readText()) as kotlinx.serialization.json.JsonArray
            arr.forEach { e ->
                val o = e as kotlinx.serialization.json.JsonObject
                fun s(k: String) = o[k]?.toString()?.trim('"').orEmpty()
                val f = File(dir, s("id") + ".wav")
                if (f.exists()) out += CmdSample(s("id"), s("expected"), s("text"), f)
            }
        }.onFailure { ProbeLog.add("ASR", "poc08/commands.json 解析失败", mapOf("error" to it.message)) }
        return out
    }

    fun runAsrComparison(threads: Int, hotwords: Boolean) = runBusy("POC-08 三模型对比") {
        val ctx = getApplication<Application>()
        val samples = collectSamples(ctx)
        asr.release(); paraformer.release(); xasr.release()
        if (hotwords) xasr.hotwords = xasr.writeHotwords(com.yousheng.live.core.data.SeedData.categories.map { it.name } + com.yousheng.live.core.data.SeedData.plans.map { it.name })
        xasr.useHotwords = hotwords
        val rows = ArrayList<AsrCompareRow>()
        for (name in listOf("sensevoice", "paraformer", "x-asr")) {
            val load = when (name) {
                "sensevoice" -> { asr.numThreads = threads; asr.load(monitor) }
                "paraformer" -> { paraformer.numThreads = threads; paraformer.load(monitor) }
                else -> { xasr.numThreads = threads; xasr.load(monitor) }
            }
            if (!load.ok) { rows += AsrCompareRow(name, false, load.loadMs, 0, 0, samples.size, 0, 0f, 0, 0, null, listOf(load.error ?: "加载失败")); continue }
            var ok = 0
            val walls = ArrayList<Long>(); val rtfs = ArrayList<Float>(); val parses = ArrayList<Long>(); val detail = ArrayList<String>()
            var lastPss = 0L; var lastHeadroom: Float? = null
            for (s in samples) {
                val r = when (name) { "sensevoice" -> asr.recognizeFile(s.file, monitor); "paraformer" -> paraformer.recognizeFile(s.file, monitor); else -> xasr.recognizeFile(s.file, monitor) }
                val t0 = System.nanoTime()
                val o = parser.parse(r.text, CommandSource.VOICE)
                val pms = (System.nanoTime() - t0) / 1_000_000
                val got = o.commands.joinToString("+") { it.action.name }
                // 期望值含元期望：CONFIRM=应请求确认、NONE=闲聊应拒答不执行、MULTI=应解析出多条；其余按动作名精确匹配
                val good = !when (s.expectedAction) {
                    "CONFIRM" -> !o.needsConfirm
                    "NONE" -> o.commands.isNotEmpty() || o.needsConfirm
                    "MULTI" -> o.commands.size < 2
                    else -> got != s.expectedAction || o.needsConfirm
                }
                if (good) ok++
                walls += r.wallMs; rtfs += r.rtf; parses += pms; lastPss = r.pssAfterKb; lastHeadroom = r.headroomAfter
                detail += (if (good) "✓ " else "✗ ") + s.id + " → " + r.text + "  [" + got + "]" + (o.message?.let { " (" + it + ")" } ?: "")
            }
            when (name) { "sensevoice" -> asr.release(); "paraformer" -> paraformer.release(); else -> xasr.release() }
            rows += AsrCompareRow(name, true, load.loadMs, load.pssKb, ok, samples.size, walls.average().toLong(), rtfs.average().toFloat(), parses.average().toLong(), lastPss, lastHeadroom, detail)
        }
        asrCompare.value = rows
        ProbeLog.add("ASR", "POC-08 三模型对比汇总", mapOf("samples" to samples.size, "hotwords" to hotwords, "threads" to threads) +
            rows.associate { it.engine to (it.ok.toString() + "/" + it.total + " wall" + it.avgWallMs + "ms rtf" + "%.3f".format(it.avgRtf) + " pss" + it.pssAfterKb + "KB") })
        null
    }

    fun exportLog(context: android.content.Context) {
        lastExport.value = ProbeLog.export(context).map { it.absolutePath }
    }
    fun clearLog() = ProbeLog.clear()

    /** 耗时的加载/合成/识别都是同步 native 调用，必须离开主线程：真机上在 Main 调度时合成直接触发 ANR 被杀。 */
    private fun <T> runBusy(label: String, block: suspend () -> T) {
        viewModelScope.launch(Dispatchers.IO) {
            busy.value = label
            try { block() } catch (e: Throwable) { notice.value = label + " 失败: " + e.message } finally { busy.value = null }
        }
    }

    override fun onCleared() {
        controller?.release()
        super.onCleared()
    }

    companion object {
        /** ASR 内置指令样本（assets/probe/asr_cmd_N.wav，由 macOS say 合成）。 */
        val ASR_SAMPLES = listOf(
            "asr_cmd_1" to "下一首",
            "asr_cmd_2" to "声音小一点",
            "asr_cmd_3" to "暂停一下",
            "asr_cmd_4" to "换一个话题",
            "asr_cmd_5" to "今天的葫芦知识",
            "asr_cmd_6" to "继续播放",
        )

        /** 每条样本预期触发的 CommandAction（指令执行成功 = 解析出的动作与此一致且无需确认）。 */
        val EXPECTED_ACTIONS = mapOf(
            "asr_cmd_1" to "SKIP_ITEM",
            "asr_cmd_2" to "SET_VOLUME",
            "asr_cmd_3" to "PAUSE",
            "asr_cmd_4" to "SKIP_ITEM",
            "asr_cmd_5" to "INSERT_SEGMENT",
            "asr_cmd_6" to "RESUME",
        )
    }
}