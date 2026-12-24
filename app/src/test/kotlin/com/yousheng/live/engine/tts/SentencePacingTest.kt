package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SentencePacingTest {
    @Test
    fun 句末与分号各算一句_连写标点与收尾引号跟句走() {
        val ps = SentencePacing.split("夜深了。「真的吗？！」他说；稍等。")
        assertEquals(listOf("夜深了。", "「真的吗？！」", "他说；", "稍等。"), ps.map { it.text })
        assertEquals(listOf(350L, 350L, 150L, 350L), ps.map { it.pauseMs })
    }

    @Test
    fun 无标点尾巴不留停顿_没有可读字的片段丢弃() {
        assertEquals(listOf(350L, 0L), SentencePacing.split("好。—— 下一首").map { it.pauseMs })
        assertEquals(listOf("好。", "—— 下一首"), SentencePacing.split("好。—— 下一首").map { it.text })
        assertTrue(SentencePacing.split("。！").isEmpty())
        assertTrue(SentencePacing.split("   ").isEmpty())
    }

    @Test
    fun 句末判定跳过收尾引号与空白() {
        assertTrue(SentencePacing.endsSentence("“好。”"))
        assertTrue(SentencePacing.endsSentence("稍等… "))
        assertFalse(SentencePacing.endsSentence("“好”"))
        assertFalse(SentencePacing.endsSentence("稍等；"))
        assertFalse(SentencePacing.endsSentence(""))
    }

    @Test
    fun 拼接_零停顿的块成组crossfade_带停顿的接缝补静音并淡入淡出() {
        val a = FloatArray(1000) { 0.5f }; val b = FloatArray(1000) { 0.5f }; val c = FloatArray(1000) { 0.5f }
        // 采样率 1000：a、b 同一句的两块（20 ms crossfade → 1980 样本），之后补 350 样本静音，再接 c
        val out = SentencePacing.stitch(listOf(a, b, c), intArrayOf(0, 350, 0), 1000)
        assertEquals(1980 + 350 + 1000, out.size)
        assertEquals(0.5f, out[1900], 1e-6f)
        assertEquals(0.5f, out[1969], 0f)
        assertEquals(0.45f, out[1970], 1e-6f)   // 停顿前 10 ms 线性淡出：0.9 → 0
        assertEquals(0f, out[1979], 0f)
        assertEquals(0f, out[1980], 0f)
        assertEquals(0f, out[2329], 0f)
        assertEquals(0f, out[2330], 0f)          // c 淡入起点
        assertEquals(0.5f, out[2400], 1e-6f)
        assertEquals(0.5f, out.last(), 0f)       // 末组不做尾部淡出（交给各引擎自己的收尾处理）
        assertEquals(1000, SentencePacing.stitch(listOf(a), intArrayOf(350), 1000).size)
        assertEquals(0, SentencePacing.stitch(emptyList(), IntArray(0), 1000).size)
    }
}
