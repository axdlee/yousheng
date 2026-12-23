package com.yousheng.live.engine

import com.yousheng.live.engine.tts.AudioPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** ADR 0018：本地 TTS 后处理——响度一致、抑制「越说越远」、静音不抬、去毛刺、不削波 */
class AudioPostTest {
    private val sr = 24000

    /** 220 Hz 正弦，按分段给定的 dBFS 幅度；amp 为 null 表示数字静音 */
    private fun tone(durSec: Float, vararg parts: Triple<Float, Float, Float?>): FloatArray {
        val n = (durSec * sr).toInt()
        val x = FloatArray(n)
        for (i in 0 until n) {
            val t = i / sr.toFloat()
            val amp = parts.firstOrNull { t >= it.first && t < it.second }?.third
            if (amp != null) x[i] = (amp * sin(2 * PI * 220 * t)).toFloat()
        }
        return x
    }

    private fun db(v: Float): Float = (Math.pow(10.0, (v / 20.0))).toFloat()

    @Test
    fun 段内响度下坠被抬回() {
        // 0.5–1.2 s 正常 -20 dB，1.2–2.0 s 掉到 -33 dB（真机实测的「越来越远」），2.0–3 s 回到 -20 dB
        val x = tone(3f, Triple(0.2f, 1.2f, db(-20f)), Triple(1.2f, 2.0f, db(-33f)), Triple(2.0f, 2.8f, db(-20f)))
        val y = AudioPost.process(x, sr)
        val loud = AudioPost.rmsDb(y, 0.5f, 1.0f, sr)
        val dip = AudioPost.rmsDb(y, 1.4f, 1.9f, sr)
        assertTrue("dip=$dip loud=$loud", loud - dip <= 7f)
        assertTrue("目标响度 -18 dBFS 附近: $loud", abs(loud - -18f) <= 1.5f)
    }

    @Test
    fun 静音不抬升() {
        val x = tone(2f, Triple(0f, 0.6f, db(-20f)), Triple(0.6f, 1.2f, null), Triple(1.2f, 2f, db(-20f)))
        val y = AudioPost.process(x, sr)
        val gap = AudioPost.rmsDb(y, 0.75f, 1.05f, sr)
        assertTrue("gap=$gap", gap <= -60f)
    }

    @Test
    fun 两段不同响度归一到同一目标且不削波() {
        val a = AudioPost.process(tone(1f, Triple(0f, 1f, db(-20f))), sr)
        val b = AudioPost.process(tone(1f, Triple(0f, 1f, db(-31f))), sr)
        val ra = AudioPost.rmsDb(a, 0.1f, 0.9f, sr); val rb = AudioPost.rmsDb(b, 0.1f, 0.9f, sr)
        assertTrue("ra=$ra", abs(ra - -18f) <= 1f)
        assertTrue("rb=$rb", abs(rb - -18f) <= 1f)
        for (arr in listOf(a, b)) for (s in arr) assertTrue(abs(s.toFloat()) <= 0.95f * 32767f)
    }

    @Test
    fun 孤立尖峰被去掉() {
        val x = tone(1f, Triple(0f, 1f, db(-14f)))
        x[5000] = 0.9f; x[5001] = -0.9f
        val y = AudioPost.process(x, sr)
        var peak = 0f
        for (i in 0 until y.size) if (i !in 4990..5012) peak = maxOf(peak, abs(y[i].toFloat()))
        assertTrue("spike=" + abs(y[5000].toFloat()) + " peak=" + peak, abs(y[5000].toFloat()) <= peak * 1.15f)
    }

    @Test
    fun 全静音原样返回() {
        val y = AudioPost.process(FloatArray(sr), sr)
        assertEquals(sr, y.size)
        assertTrue(y.all { it == 0.toShort() })
    }

    private fun shorts(x: FloatArray) = ShortArray(x.size) { (x[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }

    @Test
    fun 云端段响度归一_不同响度的两段拉到同一档() {
        // 正弦的 RMS 比峰值低 3 dB：-30 dBFS 幅度 ≈ -33 dBFS RMS，-12 dBFS 幅度 ≈ -15 dBFS RMS
        val quiet = shorts(tone(1f, Triple(0f, 1f, db(-30f))))
        val loud = shorts(tone(1f, Triple(0f, 1f, db(-12f))))
        val a = AudioPost.rmsDb(AudioPost.matchLoudness(quiet, sr), 0.1f, 0.9f, sr)
        val b = AudioPost.rmsDb(AudioPost.matchLoudness(loud, sr), 0.1f, 0.9f, sr)
        assertTrue("a=$a b=$b", abs(a - b) <= 0.5f && abs(a - -18f) <= 0.5f)
    }

    @Test
    fun 云端段响度归一_停顿不参与统计_静音保持静音_峰值不越限() {
        // 0.5–1.5 s 语音 -24 dBFS 幅度，前后数字静音：目标响度只按有声帧算，静音不被抬成底噪
        val x = shorts(tone(2f, Triple(0f, 0.5f, null), Triple(0.5f, 1.5f, db(-24f)), Triple(1.5f, 2f, null)))
        val y = AudioPost.matchLoudness(x, sr)
        val speech = AudioPost.rmsDb(y, 0.6f, 1.4f, sr)
        assertTrue("speech=$speech", abs(speech - -18f) <= 0.5f)
        assertTrue(AudioPost.rmsDb(y, 0f, 0.4f, sr) < -90f)
        assertTrue(y.all { abs(it.toInt()) <= 32767 * 0.93f })
    }

    @Test
    fun 云端段响度归一_已在目标响度原样返回() {
        val x = shorts(tone(1f, Triple(0f, 1f, db(-15f))))
        assertTrue(AudioPost.matchLoudness(x, sr) === x)
    }
}
