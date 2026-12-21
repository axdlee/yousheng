package com.yousheng.live.engine.tts

import android.content.Context
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.yousheng.live.probe.audio.WavIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Suxin-Light 的 sherpa VITS 适配器。生命周期/输出协议与其他本地引擎一致，前端通过模型词典复用。 */
class SuxinLightTtsEngine(private val context: Context, private val numThreads: Int = DEFAULT_THREADS) : TtsEngine, FaultReportingTtsEngine {
    override val id = ID
    override val modelVersion = MODEL_VERSION
    private var tts: OfflineTts? = null
    override val isPrepared get() = tts != null
    @Volatile private var cancelRequested = false
    @Volatile override var lastFaultAt = 0L
        private set
    @Volatile override var lastFault: String? = null
        private set

    override suspend fun prepare() = withContext(Dispatchers.IO) {
        if (tts != null) return@withContext
        val (dir, missing) = modelStatus(context)
        if (missing.isNotEmpty()) throw TtsException("Suxin-Light 模型缺失: " + missing.joinToString(", "))
        tts = OfflineTts(null, config(dir, numThreads))
    }

    override fun listVoices(): List<TtsVoice> = listOf(TtsVoice(VOICE_ID, 0, "苏心·轻量", "zh/en"))

    override fun capabilities() = TtsCapabilities(id, modelVersion, SAMPLE_RATE, 1, supportsSpeed = true)

    override suspend fun synthesize(text: String, params: TtsParams, target: File): SynthesisResult = withContext(Dispatchers.IO) {
        val obj = tts ?: throw TtsException("Suxin-Light 未加载")
        val clean = text.trim()
        if (clean.isEmpty()) throw TtsException("空文本")
        cancelRequested = false
        val started = System.nanoTime()
        try {
            val audio = obj.generateWithCallback(clean, 0, params.speed.coerceIn(0.5f, 2f)) { if (cancelRequested) 0 else 1 }
            if (cancelRequested) throw TtsException("已取消")
            if (audio.samples.isEmpty()) throw TtsException("合成结果为空")
            val pcm = AudioPost.process(audio.samples, audio.sampleRate)
            WavIo.write(target, pcm, audio.sampleRate)
            val wall = (System.nanoTime() - started) / 1_000_000
            val duration = (pcm.size * 1000L / audio.sampleRate).coerceAtLeast(1)
            SynthesisResult(target, duration, audio.sampleRate, wall, wall.toFloat() / duration)
        } catch (e: TtsException) { throw e } catch (e: Throwable) {
            lastFaultAt = System.currentTimeMillis()
            lastFault = e.message?.take(200) ?: e.javaClass.simpleName
            throw TtsException("Suxin-Light 合成失败: " + lastFault, e)
        }
    }

    override fun cancel() { cancelRequested = true }
    override fun release() { tts?.release(); tts = null }

    companion object {
        const val ID = "suxin-light"
        const val MODEL_VERSION = "suxin-light-int8-1"
        const val MODEL_DIR = "suxin-light"
        const val VOICE_ID = "sx:light"
        const val SAMPLE_RATE = 22050
        const val DEFAULT_THREADS = 4
        private val REQUIRED = listOf("model.int8.onnx", "tokens.txt", "lexicon.txt")
        fun modelStatus(context: Context): Pair<File, List<String>> {
            val d = File(context.filesDir, "models/$MODEL_DIR")
            return d to REQUIRED.filter { !File(d, it).isFile || File(d, it).length() == 0L }
        }
        fun isModelReady(context: Context) = modelStatus(context).second.isEmpty()
        private fun config(dir: File, threads: Int): OfflineTtsConfig = OfflineTtsConfig(
            model = OfflineTtsModelConfig(vits = OfflineTtsVitsModelConfig(
                model = File(dir, "model.int8.onnx").absolutePath,
                lexicon = File(dir, "lexicon.txt").absolutePath,
                tokens = File(dir, "tokens.txt").absolutePath,
                dataDir = "", dictDir = "", noiseScale = 0.667f, noiseScaleW = 0.8f, lengthScale = 1f
            ), numThreads = threads, provider = "cpu"),
            ruleFsts = "", ruleFars = "", maxNumSentences = 1, silenceScale = 1f
        )
    }
}