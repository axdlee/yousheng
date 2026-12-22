package com.yousheng.live.engine.asr

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.yousheng.live.engine.audio.WavIo
import com.yousheng.live.engine.model.ModelStore

/** 离线 ASR 抽象：按住说话是「松手后整句识别」，不需要流式；换模型只换配置工厂（POC-08 定稿 Paraformer-Small）。 */
interface AsrEngine {
    val isLoaded: Boolean
    fun load(): Boolean
    fun recognize(samples: ShortArray, sampleRate: Int): String
    fun release()
}

/** sherpa-onnx 离线识别器封装：SenseVoice / Paraformer 共用，只差模型目录与配置。 */
open class OfflineAsrEngine(
    private val context: Context,
    private val label: String,
    private val config: (Context, Int) -> OfflineRecognizerConfig?,
    var numThreads: Int = 2,
) : AsrEngine {
    private var recognizer: OfflineRecognizer? = null
    override val isLoaded: Boolean get() = recognizer != null

    @Synchronized
    override fun load(): Boolean {
        if (recognizer != null) return true
        val cfg = config(context, numThreads)
            ?: run { Log.i(TAG, "[$label] 模型文件缺失，请先 scripts/push-models.sh"); return false }
        return try {
            val t0 = System.nanoTime()
            recognizer = OfflineRecognizer(null, cfg)
            Log.i(TAG, "[$label] 模型加载成功 threads=" + numThreads + " loadMs=" + (System.nanoTime() - t0) / 1_000_000)
            true
        } catch (e: Throwable) {
            Log.e(TAG, "[$label] 模型加载失败", e)
            false
        }
    }

    @Synchronized
    override fun recognize(samples: ShortArray, sampleRate: Int): String {
        val rec = recognizer ?: return ""
        val pcm = if (sampleRate == 16000) samples else WavIo.resample(samples, sampleRate, 16000)
        return try {
            val stream = rec.createStream()
            stream.acceptWaveform(WavIo.toFloat(pcm), 16000)
            rec.decode(stream)
            val text = rec.getResult(stream).text
            stream.release()
            text
        } catch (e: Throwable) {
            Log.e(TAG, "[$label] 识别失败", e)
            ""
        }
    }

    @Synchronized
    override fun release() {
        recognizer?.release()
        recognizer = null
        Log.i(TAG, "[$label] 模型已释放")
    }

    companion object { private const val TAG = "YS/ASR" }
}

/** Paraformer-Small int8（POC-08 真机定稿，一加 Ace 3，2 线程，135 条指令）：行为正确 114/135、文本精确 112/135、CER 0.037、单句 40 ms、RTF 0.03、常驻约 370 MB。 */
class ParaformerAsrEngine(context: Context, numThreads: Int = 2) :
    OfflineAsrEngine(context, "paraformer", { c, t -> ModelStore.paraformerConfig(c, t) }, numThreads)

/** SenseVoice-Small int8（ADR 0005 原选型）：行为正确 114/135 但文本精确 104/135、CER 0.066、常驻约 540 MB，且每句带「。」；保留为缺 Paraformer 模型时的回退。 */
class SenseVoiceAsrEngine(context: Context, numThreads: Int = 2) :
    OfflineAsrEngine(context, "sensevoice", { c, t -> ModelStore.senseVoiceConfig(c, t) }, numThreads)
