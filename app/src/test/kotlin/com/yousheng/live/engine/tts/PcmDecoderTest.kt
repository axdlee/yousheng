package com.yousheng.live.engine.tts

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertTrue
import org.junit.Test

/** 带限重采样：降采样不得把高频折进可听频段，升采样不得留镜像（2026-12-19 小雅参考音频「电磁音」事件的回归测试） */
class PcmDecoderTest {

    private fun tone(rate: Int, vararg freqs: Double, seconds: Double = 1.0, amp: Double = 0.4): ShortArray {
        val n = (rate * seconds).toInt()
        return ShortArray(n) { i -> (amp * freqs.sumOf { sin(2 * PI * it * i / rate) }).coerceIn(-1.0, 1.0).let { (it * 32767).toInt().toShort() } }
    }

    /** Goertzel 测某频率分量的幅度（dBFS） */
    private fun levelDb(x: ShortArray, rate: Int, f: Double): Double {
        val w = 2 * PI * f / rate
        val c = 2 * cos(w)
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0
        for (v in x) { s0 = v / 32768.0 + c * s1 - s2; s2 = s1; s1 = s0 }
        val p = s1 * s1 + s2 * s2 - c * s1 * s2
        return 10 * log10(p / (x.size * x.size / 4.0).coerceAtLeast(1e-12)).coerceAtLeast(-120.0)
    }

    @Test
    fun downsampleSuppressesAlias() {
        // 44.1k 源：1 kHz + 15 kHz 等幅；降到 24k 时 15 kHz 会折到 9 kHz
        val src = tone(44100, 1000.0, 15000.0)
        val out = PcmDecoder.resample(src, 44100, 24000)
        assertTrue(out.size in 23900..24000)
        val keep = levelDb(out, 24000, 1000.0)
        val alias = levelDb(out, 24000, 9000.0)
        assertTrue("1 kHz 应保留: " + keep, keep > -12.0)
        assertTrue("9 kHz 混叠应压掉 35 dB 以上: keep=" + keep + " alias=" + alias, keep - alias > 35.0)
    }

    @Test
    fun upsampleSuppressesImage() {
        // 16k 源：5 kHz；升到 24k 时线性插值会在 11 kHz（16k−5k）留镜像
        val src = tone(16000, 5000.0)
        val out = PcmDecoder.resample(src, 16000, 24000)
        assertTrue(out.size in 23900..24000)
        val keep = levelDb(out, 24000, 5000.0)
        val image = levelDb(out, 24000, 11000.0)
        assertTrue("5 kHz 应保留: " + keep, keep > -10.0)
        assertTrue("11 kHz 镜像应压掉 30 dB 以上: keep=" + keep + " image=" + image, keep - image > 30.0)
    }

    @Test
    fun sameRateReturnsInput() {
        val src = tone(24000, 1000.0, seconds = 0.1)
        assertTrue(PcmDecoder.resample(src, 24000, 24000) === src)
    }
}
