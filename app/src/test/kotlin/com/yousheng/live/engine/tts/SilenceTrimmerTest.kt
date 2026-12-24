package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceTrimmerTest {
    // 采样率 1000：20 样本 = 20 ms 一帧；方波 ±0.5 模拟有声
    private fun burst(n: Int) = FloatArray(n) { if (it % 2 == 0) 0.5f else -0.5f }

    @Test
    fun 段内长静音压到keep_短静音不动() {
        val x = burst(200) + FloatArray(1500) + burst(200)   // 750 ms 停顿
        val out = SilenceTrimmer.compress(x, 1000, keepMs = 350, triggerMs = 700)
        // 全长 1900；删 [300, 1450)：保头 100 + 尾 250，接缝 10 ms 交叉淡化 → 1900 − 1150 − 10
        assertEquals(740, out.size)
        assertEquals(0.5f, out[0], 0f)
        assertEquals(0.5f, out[540], 0f)
        assertEquals(0.5f, kotlin.math.abs(out.last()), 0f)
        assertEquals(0f, out[295], 1e-3f)
        assertEquals(0f, out[539], 1e-3f)   // 保留的尾段静音到 540 为止，之后是第二段有声
        val short = burst(200) + FloatArray(500) + burst(200)   // 500 ms < 触发 700 ms
        assertEquals(900, SilenceTrimmer.compress(short, 1000, keepMs = 350, triggerMs = 700).size)
        assertEquals(400, SilenceTrimmer.compress(burst(400), 1000, keepMs = 350, triggerMs = 700).size)
        assertEquals(0, SilenceTrimmer.compress(FloatArray(0), 1000, 350, 700).size)
    }

    @Test
    fun 尾部静音只留keep并淡出_没有尾部静音原样返回() {
        val x = burst(200) + FloatArray(500)
        val out = SilenceTrimmer.trimTail(x, 1000, keepMs = 120)
        assertEquals(200 + 120, out.size)
        assertEquals(0f, out.last(), 0f)
        assertEquals(0.5f, out[150], 0f)
        val y = burst(200)
        assertEquals(200, SilenceTrimmer.trimTail(y, 1000).size)
        val z = FloatArray(300)
        assertEquals(300, SilenceTrimmer.trimTail(z, 1000).size)
        assertTrue(SilenceTrimmer.trimTail(FloatArray(0), 1000).isEmpty())
    }

    @Test
    fun 按静音分句_短碎片并给邻段_全是静音返回整段() {
        val sr = 1000
        // 三句各 300 ms，句间隔 400 ms 静音；第二句前有一个 60 ms 的杂音碎片（离第二句 280 ms，不到 300 ms 断开阈值 → 并进第二句）
        val tone = FloatArray(300) { (if (it % 2 == 0) 0.5f else -0.5f) }
        val gap = FloatArray(400)
        val junk = FloatArray(60) { 0.3f }
        val x = tone + gap + junk + FloatArray(280) + tone + gap + tone + FloatArray(600)
        val segs = SilenceTrimmer.segments(x, sr)
        assertEquals(3, segs.size)
        // 每段都从有声处开始；第二句带着前面的碎片一起切出来
        assertEquals(300, segs[0].size)
        assertEquals(640, segs[1].size)
        assertEquals(0.3f, segs[1][0], 0f)
        assertTrue(segs.all { it[0] != 0f })
        // 全是静音：没法切，整段返回（交给 ASR 听出空串 → 放行）
        assertEquals(1, SilenceTrimmer.segments(FloatArray(5000), sr).size)
        assertTrue(SilenceTrimmer.segments(FloatArray(0), sr).isEmpty())
    }
}
