package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** 参考音频导入体检：干净参考原样放行、底噪偏高触发降噪、削顶爆裂拒绝、偏短只提醒；指标口径与 Mac 端实验一致 */
class RefAudioCheckTest {
    private val sr = 24000

    /** 说话样的信号：三个谐波 × 音节包络（300 ms 出声、150 ms 停顿），停顿处是数字静音；包络沿恰好在正弦过零点，没有切换毛刺 */
    private fun speech(seconds: Double, amp: Double = 0.3, seed: Int? = null, noiseRms: Double = 0.0): ShortArray {
        val n = (seconds * sr).toInt()
        val rnd = seed?.let { Random(it) }
        return ShortArray(n) { i ->
            val t = i.toDouble() / sr
            val env = if ((t / 0.45) % 1.0 < 0.3 / 0.45) 1.0 else 0.0
            val s = sin(2 * PI * 150 * t) + 0.5 * sin(2 * PI * 300 * t) + 0.25 * sin(2 * PI * 450 * t)
            val noise = if (rnd != null && noiseRms > 0) boxMuller(rnd) * noiseRms else 0.0
            ((s * env * amp / 1.75 + noise) * 32767).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    /** 标准正态：Box–Muller（kotlin.random 没有 nextGaussian） */
    private fun boxMuller(rnd: Random): Double =
        sqrt(-2.0 * ln(rnd.nextDouble().coerceAtLeast(1e-12))) * cos(2 * PI * rnd.nextDouble())

    @Test fun `干净参考_通过且不降噪`() {
        val v = RefAudioCheck.judge(RefAudioCheck.measure(speech(6.0), sr))
        assertNull(v.rejectReason)
        assertFalse(v.shouldDenoise)
        assertTrue(v.warnings.isEmpty())
        assertEquals(6.0, v.metrics.seconds, 0.01)
        assertEquals(0.0, v.metrics.jumpsPerSec, 0.01)
        assertTrue("停顿是数字静音，底噪应远低于阈值：" + v.metrics.pauseDb, v.metrics.pauseDb < -100)
    }

    @Test fun `停顿底噪偏高_触发降噪但不拒绝`() {
        val v = RefAudioCheck.judge(RefAudioCheck.measure(speech(6.0, noiseRms = 0.005, seed = 7), sr))
        assertNull(v.rejectReason)
        assertTrue(v.shouldDenoise)
        assertTrue("停顿底噪应接近噪声电平 −46 dB：" + v.metrics.pauseDb, v.metrics.pauseDb in -50.0..-42.0)
    }

    @Test fun `削顶爆裂_拒绝并说明原因`() {
        val pcm = speech(6.0)
        var i = 200
        while (i + 1 < pcm.size) { pcm[i] = 31100; pcm[i + 1] = -31100; i += sr / 60 } // 每秒 60 下宽频毛刺
        val v = RefAudioCheck.judge(RefAudioCheck.measure(pcm, sr))
        assertNotNull(v.rejectReason)
        assertTrue(v.rejectReason!!.contains("削顶"))
        assertTrue(v.rejectReason!!.contains("重录"))
        assertFalse(v.shouldDenoise)
    }

    @Test fun `偏短_只提醒不拒绝`() {
        val v = RefAudioCheck.judge(RefAudioCheck.measure(speech(1.2), sr))
        assertNull(v.rejectReason)
        assertEquals(1, v.warnings.size)
        assertTrue(v.warnings.single().contains("偏短"))
    }

    @Test fun `指标口径_与实验脚本一致`() {
        // ±0.9 交替的方波：相邻样本差 1.8，每个间隔一次大跳变；峰值 20·log10(0.9) = −0.9 dBFS
        val pcm = ShortArray(sr) { if (it % 2 == 0) 29491 else -29491 }
        val m = RefAudioCheck.measure(pcm, sr)
        assertEquals(23999.0, m.jumpsPerSec, 0.01)
        assertEquals(-0.9, m.peakDb, 0.001)
        assertEquals(1.0, m.seconds, 0.0001)
    }

    @Test fun `降噪触发线_停在负五十五分贝`() {
        val base = RefAudioCheck.measure(speech(6.0), sr)
        fun at(pause: Double) = RefAudioCheck.judge(base.copy(pauseDb = pause)).shouldDenoise
        assertFalse(at(-55.0))
        assertTrue(at(-54.9))
        // 被拒绝时不再谈降噪
        assertFalse(RefAudioCheck.judge(base.copy(pauseDb = -40.0, jumpsPerSec = 60.0)).shouldDenoise)
    }

    @Test fun `明亮高频辅音_不误判为削顶爆裂`() {
        // 3 kHz 共振峰幅度 0.45 + 4.2 kHz 0.2：单步差分峰值约 0.52，旧 0.3 阈值会误判，0.6 阈值应放行
        val pcm = ShortArray(sr * 6) { i ->
            val t = i.toDouble() / sr
            ((0.45 * sin(2 * PI * 3000 * t) + 0.2 * sin(2 * PI * 4200 * t)) * 32767).toInt().toShort()
        }
        val v = RefAudioCheck.judge(RefAudioCheck.measure(pcm, sr))
        assertEquals(0.0, v.metrics.jumpsPerSec, 0.01)
        assertEquals(0.0, v.metrics.flatTopPerSec, 0.01)
        assertNull(v.rejectReason)
    }

    @Test fun `过载削顶平顶_按平顶密度拒绝而低幅平台不误判`() {
        val pcm = speech(6.0)
        var i = 50
        while (i + 20 < pcm.size) {
            // 每秒约 80 段幅度 0.915 的削顶平顶（20 个样本恒定值）
            for (k in 0 until 20) pcm[i + k] = 30000
            i += sr / 80
        }
        val m = RefAudioCheck.measure(pcm, sr)
        assertTrue("平顶段应超过阈值：" + m.flatTopPerSec, m.flatTopPerSec > RefAudioCheck.FLAT_TOP_PER_SEC)
        val v = RefAudioCheck.judge(m)
        assertNotNull(v.rejectReason)
        assertTrue(v.rejectReason!!.contains("削顶"))
        assertFalse(v.shouldDenoise)
        // 低幅静音平台（数字静音或小声停顿）不算削顶
        assertEquals(0.0, RefAudioCheck.measure(speech(6.0), sr).flatTopPerSec, 0.01)
    }
}
