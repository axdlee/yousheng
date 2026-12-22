package com.yousheng.live.engine.asr

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.yousheng.live.engine.audio.WavIo
import com.yousheng.live.engine.model.ModelStore

/**
 * X-ASR Zipformer 流式 Transducer int8（480 ms chunk，中英）：正式 ASR 之一，模型由下载页装到 ModelStore.XASR_DIR。
 * 按住说话仍是「松手后整句识别」，所以这里把整段录音按模型的 480 ms 分块喂入：必须等 isReady 再 decode（帧不够时 decode 会在
 * native 层直接 exit(-1) 杀进程，2026-12-19 真机实测），结尾补 1 s 静音并 inputFinished，否则最后一个块不解码、句尾丢字。
 */
class XAsrEngine(context: Context, var numThreads: Int = 2) : AsrEngine {
    private val context = context.applicationContext
    private var recognizer: OnlineRecognizer? = null
    override val isLoaded: Boolean get() = recognizer != null

    @Synchronized
    override fun load(): Boolean {
        if (recognizer != null) return true
        val config = ModelStore.xasrConfig(context, numThreads, null)
            ?: run { Log.i(TAG, "[x-asr] 模型文件缺失，请到语音控制的模型下载里装 X-ASR"); return false }
        return try {
            val t0 = System.nanoTime()
            recognizer = OnlineRecognizer(null, config)
            Log.i(TAG, "[x-asr] 模型加载成功 threads=" + numThreads + " loadMs=" + (System.nanoTime() - t0) / 1_000_000)
            true
        } catch (e: Throwable) {
            Log.e(TAG, "[x-asr] 模型加载失败", e)
            false
        }
    }

    @Synchronized
    override fun recognize(samples: ShortArray, sampleRate: Int): String {
        val rec = recognizer ?: return ""
        val pcm = if (sampleRate == 16000) samples else WavIo.resample(samples, sampleRate, 16000)
        val stream = rec.createStream()
        return try {
            val chunk = 16000 * 480 / 1000
            var i = 0
            while (i < pcm.size) {
                val end = minOf(i + chunk, pcm.size)
                stream.acceptWaveform(WavIo.toFloat(pcm.copyOfRange(i, end)), 16000)
                while (rec.isReady(stream)) rec.decode(stream)
                i = end
            }
            stream.acceptWaveform(FloatArray(16000), 16000)
            stream.inputFinished()
            while (rec.isReady(stream)) rec.decode(stream)
            rec.getResult(stream).text
        } catch (e: Throwable) {
            Log.e(TAG, "[x-asr] 识别失败", e)
            ""
        } finally {
            // 中途抛异常也要还回原生流，否则每次失败漏一个流对象
            runCatching { stream.release() }
        }
    }

    @Synchronized
    override fun release() {
        recognizer?.release()
        recognizer = null
        Log.i(TAG, "[x-asr] 模型已释放")
    }

    companion object { private const val TAG = "YS/ASR" }
}
