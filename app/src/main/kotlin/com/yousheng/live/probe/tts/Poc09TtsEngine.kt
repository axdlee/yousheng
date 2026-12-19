package com.yousheng.live.probe.tts

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.yousheng.live.probe.audio.WavIo
import com.yousheng.live.probe.device.SystemMonitor
import com.yousheng.live.probe.model.ModelStore
import com.yousheng.live.probe.report.ProbeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * POC-09 轻量本地 TTS 候选（sherpa-onnx 2.0.4，ONNX Runtime CPU）：Matcha-Baker（固定中文女声）与
 * ZipVoice distill int8（零样本克隆，需参考音频）。所有调用都是阻塞的 native 推理，必须在 IO 线程调用。
 * 每次合成记录 wall / RTF / PSS / 温控余量，作为 POC-09 真机复评的证据。
 */
class Poc09TtsEngine(private val context: Context) {
    data class LoadResult(val ok: Boolean, val loadMs: Long, val pssKb: Long, val sampleRate: Int, val numSpeakers: Int, val lang: String, val error: String?)
    data class TtsResult(
        val ok: Boolean,
        val file: File?,
        val sampleRate: Int,
        val sampleCount: Int,
        val durationSec: Float,
        val wallMs: Long,
        val rtf: Float,
        val pssBeforeKb: Long,
        val pssAfterKb: Long,
        val headroomBefore: Float?,
        val headroomAfter: Float?,
        val error: String?,
    )

    private var tts: OfflineTts? = null
    /** sherpa-onnx 2.0.4 的 OfflineTts 没有 stop()，只能让 generate 的回调返回 1 来中断。 */
    @Volatile private var cancelRequested = false
    val isLoaded: Boolean get() = tts != null
    var numThreads = 2
    var model: ModelStore.Poc09Model = ModelStore.Poc09Model.MATCHA
    /** ZipVoice 的 num_steps（流匹配步数）：越少越快，默认 4。 */
    var numSteps = 4

    /** ZipVoice 参考音色（来自模型包 test_wavs/prompt.txt，一行 "wav 文件名 文本"）；sid 即列表下标。 */
    fun references(): List<Pair<String, String>> {
        val f = File(ModelStore.poc09Dir(context, ModelStore.Poc09Model.ZIPVOICE), "test_wavs/prompt.txt")
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { line ->
            val idx = line.indexOf(' ')
            if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }
    }

    @Synchronized
    fun load(monitor: SystemMonitor): LoadResult {
        if (tts != null) return LoadResult(true, 0, monitor.sample().pssTotalKb, tts!!.sampleRate(), tts!!.numSpeakers(), tts!!.lang(), null)
        val config = ModelStore.poc09Config(context, model, numThreads)
            ?: return LoadResult(false, 0, 0, 0, 0, "", "模型文件缺失: " + model.label + " " + ModelStore.poc09Status(context, model).missing)
        val before = monitor.sample()
        val t0 = System.nanoTime()
        return try {
            val obj = OfflineTts(null, config)
            tts = obj
            val loadMs = (System.nanoTime() - t0) / 1_000_000
            val r = LoadResult(true, loadMs, monitor.sample().pssTotalKb, obj.sampleRate(), obj.numSpeakers(), obj.lang(), null)
            ProbeLog.add("TTS", "模型加载成功", mapOf("model" to model.label, "loadMs" to loadMs, "pssKb" to r.pssKb, "sampleRate" to r.sampleRate, "numSpeakers" to r.numSpeakers, "lang" to r.lang, "threads" to numThreads, "pssBeforeKb" to before.pssTotalKb))
            r
        } catch (e: Throwable) {
            Log.e("YS/TTS", "模型加载失败", e)
            ProbeLog.add("TTS", "模型加载失败", mapOf("model" to model.label, "error" to e.message))
            LoadResult(false, (System.nanoTime() - t0) / 1_000_000, 0, 0, 0, "", e.message ?: e.toString())
        }
    }

    /** 合成并保存 WAV 到 cacheDir/probe/tts；返回测量结果。sid 对 Matcha 为说话人（仅 0），对 ZipVoice 为参考音色下标。 */
    @Synchronized
    fun synthesize(text: String, sid: Int, speed: Float, monitor: SystemMonitor): TtsResult {
        val obj = tts ?: return TtsResult(false, null, 0, 0, 0f, 0, 0f, 0, 0, null, null, "模型未加载")
        cancelRequested = false
        val before = monitor.sample()
        val t0 = System.nanoTime()
        return try {
            val audio = if (model == ModelStore.Poc09Model.ZIPVOICE) {
                val refs = references()
                val ref = refs.getOrNull(sid) ?: refs.firstOrNull() ?: return TtsResult(false, null, 0, 0, 0f, 0, 0f, before.pssTotalKb, 0, before.headroomC, null, "缺少参考音频 test_wavs/prompt.txt")
                val wavFile = File(ModelStore.poc09Dir(context, model), "test_wavs/" + ref.first)
                val wav = WavIo.read(wavFile)
                val refSamples = FloatArray(wav.samples.size / wav.channels) { wav.samples[it * wav.channels] / 32768f }
                val gc = GenerationConfig().apply {
                    referenceAudio = refSamples
                    referenceSampleRate = wav.sampleRate
                    referenceText = ref.second
                    this.numSteps = this@Poc09TtsEngine.numSteps
                    this.speed = speed
                }
                obj.generateWithConfigAndCallback(text, gc) { _ -> if (cancelRequested) 0 else 1 }
            } else {
                obj.generateWithCallback(text, sid.coerceAtLeast(0), speed) { _ -> if (cancelRequested) 0 else 1 } 
            }
            if (cancelRequested) return TtsResult(false, null, 0, 0, 0f, (System.nanoTime() - t0) / 1_000_000, 0f, before.pssTotalKb, before.pssTotalKb, before.headroomC, null, "已取消")
            val wallMs = (System.nanoTime() - t0) / 1_000_000
            val samples = ShortArray(audio.samples.size) { (audio.samples[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
            val durationSec = samples.size.toFloat() / audio.sampleRate
            val dir = File(context.cacheDir, "probe/tts").apply { mkdirs() }
            val file = File(dir, "tts_" + model.key + "_sid" + sid + "_" + System.currentTimeMillis() + ".wav")
            WavIo.write(file, samples, audio.sampleRate)
            val after = monitor.sample()
            val rtf = if (durationSec > 0) wallMs / 1000f / durationSec else Float.MAX_VALUE
            val r = TtsResult(true, file, audio.sampleRate, samples.size, durationSec, wallMs, rtf, before.pssTotalKb, after.pssTotalKb, before.headroomC, after.headroomC, null)
            ProbeLog.add("TTS", "合成完成", mapOf("model" to model.label, "sid" to sid, "speed" to speed, "numSteps" to numSteps, "chars" to text.length, "audioSec" to "%.2f".format(durationSec), "wallMs" to wallMs, "rtf" to "%.3f".format(rtf), "pssBeforeKb" to before.pssTotalKb, "pssAfterKb" to after.pssTotalKb, "headroomBefore" to before.headroomC, "headroomAfter" to after.headroomC, "cpu" to after.cpuText, "file" to file.name))
            r
        } catch (e: Throwable) {
            Log.e("YS/TTS", "合成失败", e)
            ProbeLog.add("TTS", "合成失败", mapOf("model" to model.label, "error" to e.message))
            TtsResult(false, null, 0, 0, 0f, (System.nanoTime() - t0) / 1_000_000, 0f, before.pssTotalKb, 0, before.headroomC, null, e.message ?: e.toString())
        }
    }

    /** 请求中断当前合成：回调在下一段句子边界检查，立即生效于下一句。 */
    fun stop() { cancelRequested = true }

    @Synchronized
    fun release() {
        tts?.free()
        tts = null
        ProbeLog.add("TTS", "模型已释放")
    }

    suspend fun synthesizeAsync(text: String, sid: Int, speed: Float, monitor: SystemMonitor): TtsResult =
        withContext(Dispatchers.IO) { synthesize(text, sid, speed, monitor) }

    suspend fun loadAsync(monitor: SystemMonitor): LoadResult = withContext(Dispatchers.IO) { load(monitor) }
}
