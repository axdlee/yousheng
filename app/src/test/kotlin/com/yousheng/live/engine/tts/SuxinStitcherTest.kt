package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Suxin 分句与拼接对照官方 suxin_tts/synthesizer.py 的行为（split_sentences / _force_cut_pos / _trim_silence / _crossfade / synthesize_long） */
class SuxinStitcherTest {
    @Test
    fun 按句末标点切句并保留标点() {
        assertEquals(listOf("你好。", "今天天气怎么样？", "很好！"), SuxinStitcher.splitSentences("你好。今天天气怎么样？很好！"))
        assertEquals(listOf("你好"), SuxinStitcher.splitSentences("你好"))
        assertEquals(listOf("今天花了3.5元。", "明天呢"), SuxinStitcher.splitSentences("今天花了3.5元。明天呢"))
    }

    @Test
    fun 超过八十字的句子按子句标点切() {
        val long = "一二三四五六七八九十，".repeat(10) + "收尾。"
        val parts = SuxinStitcher.splitSentences(long)
        assertEquals(11, parts.size)
        assertEquals("一二三四五六七八九十，", parts[0])
        assertEquals("收尾。", parts.last())
        // 80 字以内（含）整句送，不在逗号处切
        assertEquals(listOf("一二三四五，六七八九十。"), SuxinStitcher.splitSentences("一二三四五，六七八九十。"))
    }

    @Test
    fun 没有标点的长句在一百二十字强切_优先切空格() {
        assertEquals(120, SuxinStitcher.forceCutPos("字".repeat(130)))
        assertEquals(101, SuxinStitcher.forceCutPos("字".repeat(100) + " " + "字".repeat(29)))
        // 空格在前半段不算
        assertEquals(120, SuxinStitcher.forceCutPos("字".repeat(50) + " " + "字".repeat(80)))
        val parts = SuxinStitcher.splitSentences("字".repeat(130))
        assertEquals(listOf(120, 10), parts.map { it.length })
    }

    @Test
    fun 裁掉首尾静音_有声范围前留二百后留七百样本() {
        val sr = 22050
        val audio = FloatArray(sr * 2).also { for (i in sr / 2 until sr / 2 + sr) it[i] = 0.5f }
        val trimmed = SuxinStitcher.trimSilence(audio)
        assertEquals(33900 - 10600, trimmed.size)
        assertEquals(11025 - 10600, trimmed.indexOfFirst { it > 0.25f })
        // 有电平但没有任何一窗过阈值：只留前 100 个样本；纯零与太短的原样返回（官方口径）
        assertEquals(100, SuxinStitcher.trimSilence(FloatArray(5000) { 1e-5f }).size)
        val zeros = FloatArray(5000)
        assertTrue(SuxinStitcher.trimSilence(zeros) === zeros)
        val short = FloatArray(1000) { 0.5f }
        assertTrue(SuxinStitcher.trimSilence(short) === short)
    }

    @Test
    fun 交叉淡化_六十四样本淡出淡入中间补静音() {
        val prev = FloatArray(400) { 1f }
        val curr = FloatArray(400) { 1f }
        val silence = FloatArray(10)
        val out = SuxinStitcher.crossfade(prev, curr, silence)
        assertEquals(810, out.size)
        assertEquals(1f, out[335], 0f)
        assertEquals(1f - 63f / 63f, out[399], 1e-6f)
        assertEquals(0f, out[405], 0f)
        assertEquals(0f, out[410], 1e-6f)
        assertEquals(1f, out[410 + 63], 1e-6f)
        assertEquals(1f, out[474], 0f)
        // 块太短不淡化，直接 prev + 静音 + curr
        assertEquals(412, SuxinStitcher.crossfade(FloatArray(2), curr, silence).size)
    }

    @Test
    fun 长文逐句合成_成对交叉淡化_空块跳过() {
        val level = mapOf("一。" to 1f, "二。" to 2f, "三。" to 3f)
        val synth: (String) -> FloatArray = { s -> FloatArray(400) { level.getValue(s) } }
        val out = SuxinStitcher.synthesizeLong("一。二。三。", 22050, synth = synth)
        // (一 + 静音 1102 + 二) 交叉淡化成一块，二之后再补 1102 才接 三：每个接缝都有停顿（官方成对拼接会让 三 直接硬接）
        assertEquals(400 + 1102 + 400 + 1102 + 400, out.size)
        assertEquals(1f, out[0], 0f)
        assertEquals(0f, out[500], 0f)
        assertEquals(2f, out[1502 + 100], 0f)
        assertEquals(0f, out[1902 + 500], 0f)
        assertEquals(3f, out.last(), 0f)
        val skipped = SuxinStitcher.synthesizeLong("一。二。三。", 22050) { s -> if (s == "二。") FloatArray(0) else synth(s) }
        assertEquals(400 + 1102 + 400, skipped.size)
        assertEquals(3f, skipped.last(), 0f)
    }

    @Test
    fun 句末接缝按句间停顿_逗号处仍是50毫秒_末句不补() {
        val synth: (String) -> FloatArray = { FloatArray(400) }
        // 350 ms × 22050 = 7717 样本；默认 50 ms 仍是 1102
        val a = SuxinStitcher.synthesizeLong("一。二。", 22050, sentenceGapMs = 350, synth = synth)
        assertEquals(400 + 7717 + 400, a.size)
        // 超过 80 字的长句才按子句切（官方口径）：子句接缝仍是 50 ms，与句间停顿设成多少无关
        val long = "一，二，三，四，五，六，七，八，九，十，".repeat(5)
        val clauses = SuxinStitcher.splitSentences(long).size
        assertTrue(clauses > 10)
        val b = SuxinStitcher.synthesizeLong(long, 22050, sentenceGapMs = 350, synth = synth)
        assertEquals(clauses * 400 + (clauses - 1) * 1102, b.size)
        val c = SuxinStitcher.synthesizeLong("一。", 22050, sentenceGapMs = 350, synth = synth)
        assertEquals(400, c.size)
    }
}
