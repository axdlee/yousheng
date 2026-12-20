package com.yousheng.live.probe.asr

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.yousheng.live.probe.audio.WavIo
import com.yousheng.live.probe.device.SystemMonitor
import com.yousheng.live.probe.model.ModelStore
import com.yousheng.live.probe.report.ProbeLog
import java.io.File

/**
 * POC-08 候选 3：X-ASR Zipformer 流式 Transducer int8（480 ms chunk）。
 * 按 480 ms 分块喂入并逐块 decode，模拟真实按住说话的流式开销；记录「最终文本首次完整出现」的块序号，
 * 用来估算松手前的可识别进度（不是端到端时延）。
 */
class XAsrEngine(private val context: Context) {
    private var recognizer: OnlineRecognizer? = null
    var hotwords: File? = null
    val isLoaded: Boolean get() = recognizer != null
    var numThreads = 2
    var useHotwords = false

    /** 热词表：栏目名/别名、方案名、音色名（+2.0），Transducer 解码才生效。 */
    fun writeHotwords(words: Collection<String>): File =
        File(context.filesDir, "xasr_hotwords.txt").apply {
            parentFile?.mkdirs()
            writeText(words.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n") { "$it :2.0" })
        }

    @Synchronized
    fun load(monitor: SystemMonitor): SenseVoiceAsrEngine.LoadResult {
        if (recognizer != null) return SenseVoiceAsrEngine.LoadResult(true, 0, monitor.sample().pssTotalKb, null)
        val hw = if (useHotwords) hotwords ?: writeHotwords(emptyList()).also { hotwords = it } else null
        val config = ModelStore.xasrConfig(context, numThreads, hw) ?: return SenseVoiceAsrEngine.LoadResult(false, 0, 0, "模型文件缺失")
        val t0 = System.nanoTime()
        return try {
            recognizer = OnlineRecognizer(null, config)
            val loadMs = (System.nanoTime() - t0) / 1_000_000
            val pss = monitor.sample().pssTotalKb
            ProbeLog.add("ASR", "[x-asr] 模型加载成功", mapOf("loadMs" to loadMs, "pssKb" to pss, "threads" to numThreads, "hotwords" to (hw != null)))
            SenseVoiceAsrEngine.LoadResult(true, loadMs, pss, null)
        } catch (e: Throwable) {
            Log.e("YS/ASR", "x-asr 加载失败", e)
            ProbeLog.add("ASR", "[x-asr] 模型加载失败", mapOf("error" to e.message))
            SenseVoiceAsrEngine.LoadResult(false, (System.nanoTime() - t0) / 1_000_000, 0, e.message ?: e.toString())
        }
    }

    @Synchronized
    fun recognize(samples: ShortArray, sampleRate: Int, monitor: SystemMonitor, onPartial: ((chunk: Int, text: String) -> Unit)? = null): SenseVoiceAsrEngine.AsrResult {
        val rec = recognizer ?: return SenseVoiceAsrEngine.AsrResult(false, "", "", "", "", 0f, 0, 0f, 0, null, "模型未加载")
        val pcm = if (sampleRate == 16000) samples else WavIo.resample(samples, sampleRate, 16000)
        val audioSec = pcm.size / 16000f
        val chunk = 16000 * 480 / 1000 // 480 ms
        val t0 = System.nanoTime()
        return try {
            val stream = rec.createStream()
            var i = 0
            while (i < pcm.size) {
                val end = minOf(i + chunk, pcm.size)
                val piece = pcm.copyOfRange(i, end)
                stream.acceptWaveform(WavIo.toFloat(piece), 16000)
                // 必须等 isReady 再 decode：流式 Transducer 按模型 chunk 取帧，帧不够时 decode 会在 native 层
                // 打印「0 + 61 > 47」后直接 exit(-1) 杀掉整个进程（2026-12-19 真机 POC-08 首跑实测）
                while (rec.isReady(stream)) rec.decode(stream)
                onPartial?.invoke(i / chunk, rec.getResult(stream).text)
                i = end
            }
            // 结尾补 1 秒静音：该模型按 480 ms chunk 出字，不补的话最后一个 chunk 不会被解码，
            // 「声音小一点」只剩「声音小」（Mac 上同一模型实测：补 0.5 s 仍少一字，补 1 s 六条全对）
            stream.acceptWaveform(FloatArray(16000), 16000)
            stream.inputFinished()
            while (rec.isReady(stream)) rec.decode(stream)
            val text = rec.getResult(stream).text
            stream.release()
            val wallMs = (System.nanoTime() - t0) / 1_000_000
            val after = monitor.sample()
            val rtf = if (audioSec > 0) wallMs / 1000f / audioSec else 0f
            ProbeLog.add("ASR", "[x-asr] 识别完成", mapOf("audioSec" to "%.2f".format(audioSec), "wallMs" to wallMs, "rtf" to "%.3f".format(rtf), "pssKb" to after.pssTotalKb, "headroom" to after.headroomC, "text" to text))
            SenseVoiceAsrEngine.AsrResult(true, text, "", "", "", audioSec, wallMs, rtf, after.pssTotalKb, after.headroomC, null)
        } catch (e: Throwable) {
            Log.e("YS/ASR", "x-asr 识别失败", e)
            ProbeLog.add("ASR", "[x-asr] 识别失败", mapOf("error" to e.message))
            SenseVoiceAsrEngine.AsrResult(false, "", "", "", "", audioSec, (System.nanoTime() - t0) / 1_000_000, 0f, 0, null, e.message ?: e.toString())
        }
    }

    fun recognizeFile(file: File, monitor: SystemMonitor, onPartial: ((Int, String) -> Unit)? = null): SenseVoiceAsrEngine.AsrResult {
        val wav = WavIo.read(file)
        return recognize(wav.samples, wav.sampleRate, monitor, onPartial)
    }

    @Synchronized
    fun release() {
        recognizer?.release()
        recognizer = null
        ProbeLog.add("ASR", "[x-asr] 模型已释放")
    }
}
