package com.yousheng.live.engine.tts

import com.yousheng.live.engine.audio.WavIo
import java.io.File

/** 两种本地驱动共用后处理与计时口径，推理耗时不含写盘。 */
internal fun writeLocalSpeech(target: File, samples: FloatArray, rate: Int, wallMs: Long): SynthesisResult {
    require(samples.isNotEmpty() && samples.all { it.isFinite() }) { "无效的合成波形" }
    val pcm = AudioPost.process(samples, rate)
    WavIo.write(target, pcm, rate)
    val duration = pcm.size * 1000L / rate
    return SynthesisResult(target, duration, rate, wallMs, wallMs.toFloat() / duration.coerceAtLeast(1))
}
