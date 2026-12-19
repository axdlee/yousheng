package com.yousheng.live.engine.asr

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.yousheng.live.probe.audio.WavIo
import com.yousheng.live.probe.model.ModelStore

/** 离线 ASR 抽象：按住说话是「松手后整句识别」，不需要流式；换模型只换实现类（POC-08 定稿）。 */
interface AsrEngine {
    val isLoaded: Boolean
    fun load(): Boolean
    fun recognize(samples: ShortArray, sampleRate: Int): String
    fun release()
}

/** SenseVoiceSmall int8（sherpa-onnx）。POC-04 实测：6 条口令 CER 0、平均 RTF 0.062、加载 1.5 s、常驻约 230 MB（一加 Ace 3，2 线程）。 */
class SenseVoiceAsrEngine(private val context: Context, var numThreads: Int = 2) : AsrEngine {
    private var recognizer: OfflineRecognizer? = null
    override val isLoaded: Boolean get() = recognizer != null

    @Synchronized
    override fun load(): Boolean {
        if (recognizer != null) return true
        val config = ModelStore.senseVoiceConfig(context, numThreads)
            ?: run { Log.i(TAG, "模型文件缺失，请先 scripts/push-models.sh"); return false }
        return try {
            val t0 = System.nanoTime()
            recognizer = OfflineRecognizer(null, config)
            Log.i(TAG, "模型加载成功 threads=" + numThreads + " loadMs=" + (System.nanoTime() - t0) / 1_000_000)
            true
        } catch (e: Throwable) {
            Log.e(TAG, "模型加载失败", e)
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
            Log.e(TAG, "识别失败", e)
            ""
        }
    }

    @Synchronized
    override fun release() {
        recognizer?.release()
        recognizer = null
        Log.i(TAG, "模型已释放")
    }

    companion object { private const val TAG = "YS/ASR" }
}
