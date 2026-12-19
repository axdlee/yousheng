package com.yousheng.live.probe.asr

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.yousheng.live.probe.audio.WavIo
import com.yousheng.live.probe.device.SystemMonitor
import com.yousheng.live.probe.model.ModelStore
import com.yousheng.live.probe.report.ProbeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** SenseVoice 小语种多语种 ASR（sherpa-onnx int8），POC-04 用；输入任意采样率，内部重采样到 16 kHz。 */
open class SenseVoiceAsrEngine(
    private val context: Context,
    /** 配置工厂：默认 SenseVoice；Paraformer 复用本类逻辑只换模型（POC-08 同一代码路径对比）。 */
    private val configFactory: (Int) -> OfflineRecognizerConfig? = { t -> ModelStore.senseVoiceConfig(context, t) },
    val name: String = "sensevoice",
) {
    data class LoadResult(val ok: Boolean, val loadMs: Long, val pssKb: Long, val error: String?)
    data class AsrResult(
        val ok: Boolean,
        val text: String,
        val lang: String,
        val emotion: String,
        val event: String,
        val audioSec: Float,
        val wallMs: Long,
        val rtf: Float,
        val pssAfterKb: Long,
        val headroomAfter: Float?,
        val error: String?,
    )

    private var recognizer: OfflineRecognizer? = null
    val isLoaded: Boolean get() = recognizer != null
    var numThreads = 2

    @Synchronized
    fun load(monitor: SystemMonitor): LoadResult {
        if (recognizer != null) return LoadResult(true, 0, monitor.sample().pssTotalKb, null)
        val config = configFactory(numThreads) ?: return LoadResult(false, 0, 0, "模型文件缺失")
        val t0 = System.nanoTime()
        return try {
            recognizer = OfflineRecognizer(null, config)
            val loadMs = (System.nanoTime() - t0) / 1_000_000
            val pss = monitor.sample().pssTotalKb
            ProbeLog.add("ASR", "[$name] 模型加载成功", mapOf("loadMs" to loadMs, "pssKb" to pss, "threads" to numThreads))
            LoadResult(true, loadMs, pss, null)
        } catch (e: Throwable) {
            Log.e("YS/ASR", "模型加载失败", e)
            ProbeLog.add("ASR", "模型加载失败", mapOf("error" to e.message))
            LoadResult(false, (System.nanoTime() - t0) / 1_000_000, 0, e.message ?: e.toString())
        }
    }

    /** 识别一段完整语音（离线整句解码）。 */
    @Synchronized
    fun recognize(samples: ShortArray, sampleRate: Int, monitor: SystemMonitor): AsrResult {
        val rec = recognizer ?: return AsrResult(false, "", "", "", "", 0f, 0, 0f, 0, null, "模型未加载")
        val pcm = if (sampleRate == 16000) samples else WavIo.resample(samples, sampleRate, 16000)
        val audioSec = pcm.size / 16000f
        val t0 = System.nanoTime()
        return try {
            val stream = rec.createStream()
            stream.acceptWaveform(WavIo.toFloat(pcm), 16000)
            rec.decode(stream)
            val res = rec.getResult(stream)
            stream.release()
            val wallMs = (System.nanoTime() - t0) / 1_000_000
            val after = monitor.sample()
            val rtf = if (audioSec > 0) wallMs / 1000f / audioSec else 0f
            ProbeLog.add("ASR", "[$name] 识别完成", mapOf("audioSec" to "%.2f".format(audioSec), "wallMs" to wallMs, "rtf" to "%.3f".format(rtf), "lang" to res.lang, "emotion" to res.emotion, "event" to res.event, "pssKb" to after.pssTotalKb, "headroom" to after.headroomC, "text" to res.text))
            AsrResult(true, res.text, res.lang, res.emotion, res.event, audioSec, wallMs, rtf, after.pssTotalKb, after.headroomC, null)
        } catch (e: Throwable) {
            Log.e("YS/ASR", "识别失败", e)
            ProbeLog.add("ASR", "识别失败", mapOf("error" to e.message))
            AsrResult(false, "", "", "", "", audioSec, (System.nanoTime() - t0) / 1_000_000, 0f, 0, null, e.message ?: e.toString())
        }
    }

    fun recognizeFile(file: File, monitor: SystemMonitor): AsrResult {
        val wav = WavIo.read(file)
        return recognize(wav.samples, wav.sampleRate, monitor)
    }

    @Synchronized
    fun release() {
        recognizer?.release()
        recognizer = null
        ProbeLog.add("ASR", "[$name] 模型已释放")
    }

    suspend fun recognizeAsync(samples: ShortArray, sampleRate: Int, monitor: SystemMonitor): AsrResult =
        withContext(Dispatchers.IO) { recognize(samples, sampleRate, monitor) }

    suspend fun loadAsync(monitor: SystemMonitor): LoadResult = withContext(Dispatchers.IO) { load(monitor) }
}