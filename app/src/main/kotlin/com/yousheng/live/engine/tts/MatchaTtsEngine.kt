package com.yousheng.live.engine.tts

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.yousheng.live.engine.model.ModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Matcha-Baker（sherpa-onnx，flow matching 3 步 + Vocos 22 kHz）：固定中文女声，不克隆、不吃参考音频。
 * Mac 端 model-audit 实测 RTF 0.03（约为 ZipVoice 的 15 倍快），适合当「Ace 3 跑不动 ZipVoice」时的本地兜底；
 * 弱点：只有一个音色、训练数据 Baker 为非商用数据集（见模型包 README）。
 */
class MatchaTtsEngine(private val context: Context, private val numThreads: Int = DEFAULT_THREADS) : TtsEngine, FaultReportingTtsEngine {
    override val id = ID
    override val modelVersion = MODEL_VERSION
    private var tts: OfflineTts? = null
    override val isPrepared: Boolean get() = tts != null
    /** sherpa-onnx 2.0.4 的 OfflineTts 没有 stop()：generate 回调返回 0 表示停止、1 表示继续。取消用代次：cancel() 让代次 +1，各处比对入口取到的代次（与 ZipVoice 同理） */
    private val cancelGen = AtomicLong(0)
    private val inflight = InflightGuard()
    /** 同一个 OfflineTts 对象上不能两路 generate 重叠：后到的排队等前一路退出 */
    private val synthLock = Any()
    @Volatile override var lastFaultAt = 0L
        private set
    @Volatile override var lastFault: String? = null
        private set

    override suspend fun prepare() = withContext(Dispatchers.IO) {
        if (tts != null) return@withContext
        val st = modelStatus(context)
        if (!st.ready) throw TtsException("Matcha-Baker 模型缺失：" + st.missing.joinToString(",") + "（" + st.dir.absolutePath + "）")
        val cfg = ModelStore.poc09Config(context, ModelStore.Poc09Model.MATCHA, numThreads.coerceIn(1, 8))
            ?: throw TtsException("Matcha-Baker 模型缺失（声码器 vocos-22khz-univ.onnx 没装）")
        val t0 = System.currentTimeMillis()
        tts = OfflineTts(null, cfg)
        Log.i(TAG, "Matcha-Baker 就绪 loadMs=" + (System.currentTimeMillis() - t0) + " threads=" + numThreads + " rate=" + tts!!.sampleRate())
    }

    override fun listVoices() = listOf(TtsVoice(VOICE_ID, 0, VOICE_NAME, "zh"))
    override fun capabilities() = TtsCapabilities(id, modelVersion, SAMPLE_RATE, 1, supportsSpeed = true)

    override suspend fun synthesize(text: String, params: TtsParams, target: File): SynthesisResult = withContext(Dispatchers.IO) {
        // 与 ZipVoice 同理：取实例与登记在途在同一个守卫里，release() 不会 free 到正在生成的对象
        inflight.enter {
            val obj = tts ?: throw TtsException("Matcha-Baker 未加载")
            // 与 ZipVoice 同理：词典里没有数字字母，OOV 会被静默吞掉
            val clean = SpokenText.localize(text).trim()
            if (clean.isEmpty()) throw TtsException("空文本")
            val myGen = cancelGen.get()
            val t0 = System.nanoTime()
            synchronized(synthLock) {
                // 排队期间被抢占（cancel() 已让代次变化）就直接退出，不再进原生（与 ZipVoice 同理）
                if (cancelGen.get() != myGen) throw TtsException("已取消")
                try {
                    val audio = obj.generateWithCallback(clean, 0, params.speed.coerceIn(0.6f, 1.5f)) { if (cancelGen.get() != myGen) 0 else 1 }
                    if (cancelGen.get() != myGen) throw TtsException("已取消")
                    if (audio.samples.isEmpty()) throw TtsException("合成结果为空")
                    writeLocalSpeech(target, audio.samples, audio.sampleRate, (System.nanoTime() - t0) / 1_000_000)
                } catch (e: TtsException) {
                    throw e
                } catch (e: Throwable) {
                    lastFaultAt = android.os.SystemClock.elapsedRealtime(); lastFault = e.message?.take(200) ?: e.javaClass.simpleName
                    throw TtsException("Matcha-Baker 合成失败: " + lastFault, e)
                }
            }
        }
    }

    override fun cancel() { cancelGen.incrementAndGet() }
    override fun release() {
        // 先摘实例、置取消、等在途合成退出原生调用再 free，最多等 3 s（与 ZipVoice 相同）
        val old = inflight.quiesce(RELEASE_WAIT_MS, cancel = { cancelGen.incrementAndGet() }) { val t = tts; tts = null; t }
        old?.free()
    }

    companion object {
        const val ID = "matcha-baker"
        const val MODEL_VERSION = "matcha-zh-baker-3step-vocos-22k"
        const val VOICE_ID = "mt:baker"
        const val VOICE_NAME = "抹茶·女声"
        const val SAMPLE_RATE = 22050
        const val DEFAULT_THREADS = 4
        const val RELEASE_WAIT_MS = 3_000L
        private const val TAG = "YS/TTS"

        fun modelStatus(context: Context) = ModelStore.poc09Status(context, ModelStore.Poc09Model.MATCHA)
        fun isModelReady(context: Context) = modelStatus(context).ready
    }
}
