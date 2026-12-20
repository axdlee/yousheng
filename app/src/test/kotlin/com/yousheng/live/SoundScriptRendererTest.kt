package com.yousheng.live.engine

import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.SoundDelivery
import com.yousheng.live.core.model.SoundScript
import com.yousheng.live.core.model.SoundScriptSegment
import com.yousheng.live.engine.tts.SoundScriptRenderer
import com.yousheng.live.engine.tts.TtsCapabilities
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 声音剧本渲染：合并/停顿/指令；无能力引擎（如云端 TTS）只保留干净正文与 pace；无剧本退回分段或整段。 */
class SoundScriptRendererTest {
    private val kokoro = TtsCapabilities("kokoro-fp32", "v1_1", 24000, 103, supportsSpeed = true)
    private val full = TtsCapabilities("ming", "0.5b", 24000, 93, supportsSpeed = true, supportsInstruction = true, supportsEmotion = true, supportsParalinguistic = true, supportsEmphasis = true, supportsPace = true)

    private val script = SoundScript("jokes", "v1", SoundDelivery("俏皮", 0.6f, "一本正经", 0.9f), listOf(
        SoundScriptSegment.Speech("为什么葫芦从来不焦虑？", emotion = "好奇", emphasis = listOf("焦虑"), paralinguistic = "laughter"),
        SoundScriptSegment.Pause(1500),
        SoundScriptSegment.Speech("因为它遇到什么事情，", emotion = "好奇"),
        SoundScriptSegment.Speech("都能装得下。", emotion = "好奇"),
        SoundScriptSegment.Expression("轻笑收尾", 0.4f),
        SoundScriptSegment.Speech("你说是不是？", emotion = "俏皮"),
    ))

    @Test fun kokoroKeepsOnlyCleanTextAndPace() {
        val parts = SoundScriptRenderer.render(script, kokoro)
        // 不支持 expression，所以最后一句并入前一段：只剩两段干净正文
        assertEquals(2, parts.size)
        assertEquals("为什么葫芦从来不焦虑？", parts[0].text)
        assertEquals(1500L, parts[0].pauseAfterMs)
        assertNull(parts[0].paralinguistic); assertNull(parts[0].emotion); assertNull(parts[0].instruction); assertTrue(parts[0].emphasis.isEmpty())
        assertEquals("因为它遇到什么事情，都能装得下。你说是不是？", parts[1].text)
        assertEquals(0.9f, parts[0].speedScale, 0.001f)
    }

    @Test fun capableEngineGetsHintsAndExpressionInstruction() {
        val parts = SoundScriptRenderer.render(script, full)
        assertEquals(3, parts.size)
        assertEquals("laughter", parts[0].paralinguistic)
        assertEquals(listOf("焦虑"), parts[0].emphasis)
        assertEquals("好奇", parts[0].emotion)
        assertEquals("一本正经，好奇", parts[0].instruction)
        assertEquals("轻笑收尾", parts[2].instruction)
        assertEquals("俏皮", parts[2].emotion)
    }

    @Test fun materialFallsBackToSegmentsThenWholeText() {
        val m = Material(id = "m", title = "t", displayText = "d", speechText = "正文一。正文二。", categoryId = "jokes", normalizedHash = "h", createdAt = 0, segmentsJson = """[{"role":"主播","text":"正文一。","pauseMs":300},{"role":"主播","text":"正文二。"}]""")
        val segs = SoundScriptRenderer.partsOf(m, kokoro)
        assertEquals(2, segs.size); assertEquals(300L, segs[0].pauseAfterMs)
        val plain = SoundScriptRenderer.partsOf(m.copy(segmentsJson = null), kokoro)
        assertEquals(listOf("正文一。正文二。"), plain.map { it.text })
        val withScript = m.copy(soundScriptJson = Json.encodeToString(SoundScript.serializer(), script))
        assertEquals(2, SoundScriptRenderer.partsOf(withScript, kokoro).size)
        assertEquals(3, SoundScriptRenderer.partsOf(withScript, full).size)
        // 坏剧本退回分段，再退回整段
        assertEquals(listOf("正文一。", "正文二。"), SoundScriptRenderer.partsOf(m.copy(soundScriptJson = "{broken"), kokoro).map { it.text })
        assertEquals(listOf("正文一。正文二。"), SoundScriptRenderer.partsOf(m.copy(soundScriptJson = "{broken", segmentsJson = null), kokoro).map { it.text })
    }


    @Test
    fun `换角色至少留600ms_同角色沿用段落停顿`() {
        val a = com.yousheng.live.engine.tts.SpeechPart("你好", role = "主播")
        val b = com.yousheng.live.engine.tts.SpeechPart("诶", role = "搭档")
        val n = com.yousheng.live.engine.tts.SpeechPart("旁白")
        org.junit.Assert.assertEquals(600L, SoundScriptRenderer.turnGapMs(a, b, duoOn = true, scale = 1f))
        org.junit.Assert.assertEquals(600L, SoundScriptRenderer.turnGapMs(n, b, duoOn = true, scale = 1f))
        org.junit.Assert.assertEquals(1200L, SoundScriptRenderer.turnGapMs(a, b, duoOn = true, scale = 2f))
        org.junit.Assert.assertEquals(0L, SoundScriptRenderer.turnGapMs(b, b.copy(text = "继续"), duoOn = true, scale = 1f))
        org.junit.Assert.assertEquals(900L, SoundScriptRenderer.turnGapMs(com.yousheng.live.engine.tts.SpeechPart("x", pauseAfterMs = 900), b, duoOn = true, scale = 1f))
        org.junit.Assert.assertEquals(0L, SoundScriptRenderer.turnGapMs(a, b, duoOn = false, scale = 1f))
        org.junit.Assert.assertEquals(0L, SoundScriptRenderer.turnGapMs(a, null, duoOn = true, scale = 1f))
        // 剧本没给停顿时按标点补基础停顿：句末 350、句中 150，再乘倍率
        org.junit.Assert.assertEquals(350L, SoundScriptRenderer.turnGapMs(com.yousheng.live.engine.tts.SpeechPart("一句。"), b.copy(role = null), duoOn = false, scale = 1f))
        org.junit.Assert.assertEquals(525L, SoundScriptRenderer.turnGapMs(com.yousheng.live.engine.tts.SpeechPart("一句。"), b.copy(role = null), duoOn = false, scale = 1.5f))
        org.junit.Assert.assertEquals(150L, SoundScriptRenderer.turnGapMs(com.yousheng.live.engine.tts.SpeechPart("半句，"), b.copy(role = null), duoOn = false, scale = 1f))
        // 含角色判定：分段带角色或叙事稿切得出引号对白都算
        val mm = Material(id = "m", title = "t", displayText = "d", speechText = "今天天气不错。", categoryId = "jokes", normalizedHash = "h", createdAt = 0)
        val seg = mm.copy(segmentsJson = "[{\"role\":\"主播\",\"text\":\"你来了。\"},{\"role\":\"搭档\",\"text\":\"来了。\"}]", soundScriptJson = null)
        assertTrue(SoundScriptRenderer.hasRoles(seg))
        assertTrue(SoundScriptRenderer.hasRoles(mm.copy(soundScriptJson = null, segmentsJson = null, speechText = "我妈说：“你这记性。”我笑了。")))
        assertTrue(!SoundScriptRenderer.hasRoles(mm.copy(soundScriptJson = null, segmentsJson = null, speechText = "今天天气不错。")))
    }
}
