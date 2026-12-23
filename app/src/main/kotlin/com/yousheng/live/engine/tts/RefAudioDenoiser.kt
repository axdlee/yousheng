package com.yousheng.live.engine.tts

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserDpdfNetModelConfig
import com.yousheng.live.engine.model.ModelStore
import kotlin.math.roundToInt

/**
 * 参考音频降噪（ADR 0024）：sherpa-onnx 自带的 DPDFNet2 48 kHz（Apache-2.0，10.6 MB）。
 * 只在导入克隆参考、且 [RefAudioCheck] 判定停顿底噪偏高时跑一次；干净参考不经过模型。
 * 合成输出不做降噪（2026-12-23 调研 E2：会把轻声语音当噪声吃掉，CER 0.048 → 0.357）。
 * 模型缺失或推理失败返回 null，调用方按原样导入——降噪是锦上添花，不能挡住导入。
 */
object RefAudioDenoiser {
    private const val TAG = "YS/RefDenoise"
    private const val DPDFNET_THREADS = 2

    fun denoise(context: Context, pcm: ShortArray, sampleRate: Int): ShortArray? {
        val model = ModelStore.dpdfnetModel(context) ?: run { Log.w(TAG, "降噪模型未安装，跳过"); return null }
        var denoiser: OfflineSpeechDenoiser? = null
        return try {
            val t0 = System.nanoTime()
            // 任意采样率都能进（sherpa-onnx 内部重采样），输出固定 48 kHz，再带限重采样回参考采样率
            val cfg = OfflineSpeechDenoiserConfig(
                model = OfflineSpeechDenoiserModelConfig(
                    dpdfnet = OfflineSpeechDenoiserDpdfNetModelConfig(model = model.absolutePath, attenuationLimitDb = 0f),
                    numThreads = DPDFNET_THREADS,
                    debug = false,
                    provider = "cpu",
                ),
            )
            denoiser = OfflineSpeechDenoiser(null, cfg)
            val out = denoiser.run(FloatArray(pcm.size) { pcm[it] / 32768f }, sampleRate)
            val raw = ShortArray(out.samples.size) { (out.samples[it].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort() }
            val res = if (out.sampleRate == sampleRate) raw else PcmDecoder.resample(raw, out.sampleRate, sampleRate)
            Log.i(TAG, "参考降噪完成 in=" + pcm.size + "@" + sampleRate + " out=" + res.size + " 耗时 " + (System.nanoTime() - t0) / 1_000_000 + " ms")
            res
        } catch (e: Throwable) {
            Log.w(TAG, "参考降噪失败，按原样导入：" + e.message, e)
            null
        } finally {
            runCatching { denoiser?.release() }
        }
    }
}
