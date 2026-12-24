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
                    val speed = params.speed.coerceIn(0.6f, 1.5f)
                    // A2 节奏统一：按句末 / 分号切句逐句合成，句间补 350 / 150 ms × 倍率的静音（此前整段送模型，句末停顿实测只有 120 ms，听着赶）
                    val pieces = SentencePacing.split(clean)
                    val rate = obj.sampleRate()
                    val samples = if (pieces.size <= 1) {
                        obj.generateWithCallback(clean, 0, speed) { if (cancelGen.get() != myGen) 0 else 1 }.samples
                    } else {
                        val chunks = ArrayList<FloatArray>()
                        val pauses = ArrayList<Int>()
                        for (piece in pieces) {
                            if (cancelGen.get() != myGen) throw TtsException("已取消")
                            val s = obj.generateWithCallback(piece.text, 0, speed) { if (cancelGen.get() != myGen) 0 else 1 }.samples
                            if (cancelGen.get() != myGen) throw TtsException("已取消")
                            // 每句自带的首尾静音先裁到 40 / 80 ms，补的停顿才是准的
                            if (s.isNotEmpty()) { chunks += ZipVoicePrep.trimChunkEdges(s, rate); pauses += (piece.pauseMs * params.pauseScale).toInt() }
                        }
                        if (chunks.isEmpty()) throw TtsException("合成结果为空")
                        SentencePacing.stitch(chunks, pauses.toIntArray(), rate)
                    }
                    if (samples.isEmpty()) throw TtsException("合成结果为空")
                    writeLocalSpeech(target, samples, rate, (System.nanoTime() - t0) / 1_000_000)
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
        // 到点仍在途不能 free（对正在生成的对象 free 是 use-after-free）：交给后台线程等它退出再 free，最多再等 10 分钟（复审 M14）
        val old = inflight.quiesce(RELEASE_WAIT_MS, cancel = { cancelGen.incrementAndGet() }, onStuck = { t ->
            Log.w(TAG, "释放时合成仍在途，等它退出再释放模型")
            kotlin.concurrent.thread(name = "tts-release", isDaemon = true) {
                if (inflight.awaitIdle(STUCK_RELEASE_WAIT_MS)) t.free() else Log.e(TAG, "合成 10 分钟仍未退出，放弃释放这份模型内存")
            }
        }) { val t = tts; tts = null; t }
        old?.free()
    }

    companion object {
        const val ID = "matcha-baker"
        // ns667：noise_scale 对齐官方 0.667（此前 sherpa 默认 1.0，ADR 0027）；s2：分句合成 + 句间停顿（A2）——旧缓存按版本作废重合成
        const val MODEL_VERSION = "matcha-zh-baker-3step-vocos-22k-ns667-s2"
        const val VOICE_ID = "mt:baker"
        const val VOICE_NAME = "抹茶·女声"
        const val SAMPLE_RATE = 22050
        const val DEFAULT_THREADS = 4
        const val RELEASE_WAIT_MS = 3_000L
        // 释放到点仍在途：后台线程最多再等这么久，还不退出就放弃（这份模型内存留给进程回收）
        private const val STUCK_RELEASE_WAIT_MS = 10 * 60_000L
        private const val TAG = "YS/TTS"

        fun modelStatus(context: Context) = ModelStore.poc09Status(context, ModelStore.Poc09Model.MATCHA)
        fun isModelReady(context: Context) = modelStatus(context).ready
    }
}
