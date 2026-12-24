package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class ZipVoicePrepTest {
    @Test fun `参考文本补标点与官方规则一致`() {
        assertEquals("各位村民，大家新年好.", ZipVoicePrep.addPromptPunctuation("各位村民，大家新年好"))
        assertEquals("各位村民，大家新年好！", ZipVoicePrep.addPromptPunctuation("各位村民，大家新年好！"))
        assertEquals("Hello world.", ZipVoicePrep.addPromptPunctuation("  Hello world  "))
        assertEquals("Test,", ZipVoicePrep.addPromptPunctuation("Test,"))
        assertEquals("", ZipVoicePrep.addPromptPunctuation("   "))
    }

    @Test fun `单句末尾标点统一句末语气`() {
        assertEquals("大家好。", ZipVoicePrep.addSentencePunctuation("大家好"))
        assertEquals("大家好。", ZipVoicePrep.addSentencePunctuation("大家好，"))
        assertEquals("大家好。", ZipVoicePrep.addSentencePunctuation("大家好、"))
        assertEquals("大家好？", ZipVoicePrep.addSentencePunctuation("大家好？"))
        assertEquals("大家好!", ZipVoicePrep.addSentencePunctuation("大家好!"))
        assertEquals("", ZipVoicePrep.addSentencePunctuation("   "))
    }

    @Test fun `分句结果与Python原型oracle逐字一致`() {
        val cases = listOf(
            "各位朋友晚上好，欢迎来到今晚的节目。" to listOf("各位朋友晚上好，欢迎来到今晚的节目。"),
            "嗯，好。行，那就这么定了。哎，你等一下。我们再把刚才那段活儿干完，明天就能休息了。" to listOf(
                "嗯，好。行，那就这么定了。",
                "哎，你等一下。我们再把刚才那段活儿干完，明天就能休息了。"
            ),
            "那条老街藏在城市最不起眼的角落里，青石板路被岁月磨得发亮，两旁的梧桐树把阳光剪成细碎的斑点，书屋的主人姓陈今年六十出头年轻时是中学语文老师他从不给书包书皮也不贴价签" to listOf(
                "那条老街藏在城市最不起眼的角落里，青石板路被岁月磨得发亮。",
                "两旁的梧桐树把阳光剪成细碎的斑点。",
                "书屋的主人姓陈今年六十出头年轻时是中学语文老师他从不给书。",
                "包书皮也不贴价签。"
            ),
            "这是一款iPhone16Pro手机，支持5G网络和FaceID解锁，价格是8999元，你觉得性价比怎么样我们今晚好好聊聊它的真实使用感受吧" to listOf(
                "这是一款iPhone16Pro手机。",
                "支持5G网络和FaceID解锁，价格是8999元。",
                "你觉得性价比怎么样我们今晚好好聊聊它的真实使用感受吧。"
            ),
            "好。嗯。啊。今天天气真不错我们出去走走吧，顺便买点菜回来做晚饭吃，你想吃什么菜呢？" to listOf(
                "好。嗯。啊。今天天气真不错我们出去走走吧，顺便买点菜回来做晚饭吃。",
                "你想吃什么菜呢？"
            ),
            "。！？，、" to emptyList(),
            "" to emptyList(),
            "第一句话没有标点就随便写上二十几个字看看它怎么断句会不会切断完整的英文单词HelloWorld" to listOf(
                "第一句话没有标点就随便写上二十几个字看看它怎么断句会不会。",
                "切断完整的英文单词HelloWorld。"
            ),
        )
        for ((input, expected) in cases) {
            assertEquals(input, expected, ZipVoicePrep.splitSentences(input, 28))
        }
    }

    @Test fun `分句不产出纯标点块且末尾都有句末标点`() {
        val text = "。，、！！大家好，。。。今天来讲一个故事，这个故事很长" + "啊".repeat(90)
        val out = ZipVoicePrep.splitSentences(text)
        assertTrue(out.isNotEmpty())
        for (s in out) {
            assertTrue(ZipVoicePrep.readableCount(s) > 0)
            assertTrue(s.last() in setOf('。', '！', '？', '.', '!', '?'))
            assertTrue(ZipVoicePrep.readableCount(s) <= 34)
        }
    }

    @Test fun `参考去静音首尾各留100ms且尾补200ms`() {
        val sr = 24000
        val headSil = FloatArray(sr) { 0.0001f }         // 1 s 静音（低于 -50 dBFS）
        val voice = FloatArray(sr * 2) { (0.2 * sin(2 * Math.PI * 220.0 * it / sr)).toFloat() } // 2 s 有声 -14 dB
        val tailSil = FloatArray(sr) { 0f }
        val input = headSil + voice + tailSil
        val out = ZipVoicePrep.preparePromptAudio(input, sr)
        // 期望：约 100 ms 头静音 + 2 s 有声 + 100 ms 尾静音 + 200 ms 尾补静音 ≈ 2.4 s
        assertTrue("len=${out.size}", kotlin.math.abs(out.size - sr * 2.4) <= sr * 0.05)
        // 末尾 200 ms 必须全为 0（防参考词泄漏）
        for (i in out.size - sr / 5 until out.size) assertEquals(0f, out[i], 1e-7f)
        // 开头 90 ms 应仍是静音
        for (i in 0 until sr * 9 / 100) assertTrue(kotlin.math.abs(out[i]) < 0.001f)
        // 中间有声段没被削掉
        val midPeak = out.slice(sr * 2 / 10 until sr * 2).maxOf { kotlin.math.abs(it) }
        assertTrue(midPeak > 0.15f)
    }

    @Test fun `参考中间长静音压到约1秒`() {
        val sr = 24000
        val v1 = FloatArray(sr) { (0.2 * sin(2 * Math.PI * 200.0 * it / sr)).toFloat() }
        val longSil = FloatArray(sr * 3) { 0.00001f }     // 3 s 静音
        val v2 = FloatArray(sr) { (0.2 * sin(2 * Math.PI * 200.0 * it / sr)).toFloat() }
        val out = ZipVoicePrep.preparePromptAudio(v1 + longSil + v2, sr)
        // 期望：1 s + 1 s + 1 s + 200 ms ≈ 3.2 s（允许边缘判定 0.2s 误差）
        val sec = out.size.toDouble() / sr
        assertTrue("sec=$sec", sec > 2.9 && sec < 3.5)
    }

    @Test fun `拼接先做clamp再crossfade不超满幅`() {
        val sr = 24000
        val a = FloatArray(sr) { 1.5f }                   // 超满幅常数 1.5
        val b = FloatArray(sr) { -1.5f }                  // 超满幅常数 -1.5
        val out = ZipVoicePrep.crossfadeConcat(listOf(ZipVoicePrep.clampInPlace(a), ZipVoicePrep.clampInPlace(b)), sr, 15)
        for (v in out) assertTrue("v=$v", v in -1.0f..1.0f)
        // 重叠融合区应平滑过渡：从接近 1 单调降到接近 -1（总时长约 2 s - 15 ms）
        assertTrue(kotlin.math.abs(out.size - (2 * sr - sr * 15 / 1000)) <= 1)
        val mid = out[out.size / 2]
        assertTrue(kotlin.math.abs(mid) < 0.05f)
    }

    @Test fun `分句首尾静音归一不砍有声段`() {
        val sr = 24000
        val sil = FloatArray(sr) // 1 s 全零静音
        val voice = FloatArray(sr) { (0.2 * sin(2 * Math.PI * 220.0 * it / sr)).toFloat() }
        val out = ZipVoicePrep.trimChunkEdges(sil + voice + sil, sr, headKeepMs = 40, tailKeepMs = 80)
        val sec = out.size.toDouble() / sr
        // 40 ms + 1 s + 80 ms ≈ 1.12 s
        assertTrue("sec=$sec", kotlin.math.abs(sec - 1.12) < 0.03)
        val pk = out.maxOf { kotlin.math.abs(it) }
        assertTrue("pk=$pk", pk > 0.15f)
        // 有声段一个采样都没被削掉：原 1 s 有声波形完整包含在结果里
        assertTrue(out.size >= voice.size)
    }

    @Test fun `轻参考响度回缩与官方一致且静音参考不除零`() {
        val sr = 24000
        val loud = FloatArray(sr) { (0.2 * sin(2 * Math.PI * 200.0 * it / sr)).toFloat() } // rms = 0.2/sqrt(2) > 0.1
        val quiet = FloatArray(sr) { (0.05 * sin(2 * Math.PI * 200.0 * it / sr)).toFloat() } // rms = 0.05/sqrt(2)
        assertEquals(1.0f, ZipVoicePrep.promptScaleFor(loud), 1e-4f)
        val ps = ZipVoicePrep.promptScaleFor(quiet)
        assertTrue("ps=$ps", kotlin.math.abs(ps - (0.05 / Math.sqrt(2.0) / 0.1).toFloat()) < 0.01f)
        assertEquals(1.0f, ZipVoicePrep.promptScaleFor(FloatArray(0)), 1e-6f)
        assertEquals(1.0f, ZipVoicePrep.promptScaleFor(FloatArray(sr)), 1e-6f)
    }

    @Test fun `峰值封顶等比缩放不削平顶且正常响度不动`() {
        val sr = 24000
        val loud = FloatArray(sr) { (1.25 * sin(2 * Math.PI * 300.0 * it / sr)).toFloat() }
        val out = ZipVoicePrep.prepareChunkLinearInPlace(loud.copyOf(), 1.0f)
        val pk = out.maxOf { kotlin.math.abs(it) }
        assertTrue("pk=$pk", pk <= 0.9201f && pk > 0.919f)
        // 等比缩放不改变波形形状：相邻采样不应出现平台式重复值
        var flat = 0
        for (i in 1 until out.size) if (out[i] == out[i - 1]) flat++
        assertTrue("flat=$flat", flat < 30)

        // 轻参考回缩 0.5：0.8 峰值先乘 0.5 得 0.4，无需再压峰
        val mid = FloatArray(sr) { (0.8 * sin(2 * Math.PI * 300.0 * it / sr)).toFloat() }
        val out2 = ZipVoicePrep.prepareChunkLinearInPlace(mid.copyOf(), 0.5f)
        assertEquals(0.4f, out2.maxOf { kotlin.math.abs(it) }, 0.005f)

        // 正常响度保持原样
        val norm = floatArrayOf(0.1f, -0.3f, 0.5f, -0.5f)
        val out3 = ZipVoicePrep.prepareChunkLinearInPlace(norm.copyOf(), 1.0f)
        assertEquals(listOf(0.1f, -0.3f, 0.5f, -0.5f), out3.toList())
    }

    @Test fun `crossfade跳过空块且保留首尾`() {
        val out = ZipVoicePrep.crossfadeConcat(listOf(floatArrayOf(0.2f, 0.2f), FloatArray(0), floatArrayOf(0.4f, 0.4f)), 24000, 15)
        assertEquals(4, out.size)
        assertEquals(0.2f, out[0], 1e-6f)
        assertEquals(0.4f, out[3], 1e-6f)
        assertFalse(ZipVoicePrep.splitSentences("，。！").any { it.isEmpty() })
    }
}