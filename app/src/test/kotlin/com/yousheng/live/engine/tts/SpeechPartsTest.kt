package com.yousheng.live.engine.tts

import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.SoundDelivery
import com.yousheng.live.core.model.SoundScript
import com.yousheng.live.core.model.SoundScriptSegment
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.moss.MossTtsEngine
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 缓存签名的文本部分（PRD F-13 cacheKey）：改一条读法规则只让被改写到的素材变签名；分段、合并、角色归并、pace 与合成一致 */
class SpeechPartsTest {
    private val zip = VoiceProfile(id = "zv:a", engineId = ZipVoiceTtsEngine.ID, modelVersion = "m", speakerId = 1, displayName = "甲", tags = "zh", builtin = false)
    private val cloud = zip.copy(id = "cloud-x", engineId = CloudTtsEngine.ID)
    private val plain = TtsCapabilities("x", "", 0, 0, supportsSpeed = true)

    private fun mat(id: String, text: String) = Material(id = id, title = id, displayText = text, speechText = text, categoryId = "c", normalizedHash = "h", createdAt = 0)

    private fun fp(m: Material, v: VoiceProfile = zip, spoken: (String) -> String = { it }) = SpeechParts.fingerprint(m, v, null, 1.5f, spoken)

    @Test fun 第二音色段用独立的送引擎文本() {
        val m = mat("m7", "开场。你好。").copy(segmentsJson = """[{"role":"主播","text":"开场。"},{"role":"对话","text":"你好。"}]""")
        val parts = SpeechParts.render(m, plain, 1.5f)
        val sig = SpeechParts.fingerprint(parts, duo = true, spoken = { it.replace("开场", "开场甲") }, spokenDuo = { it.replace("你好", "你好乙") })
        assertTrue(sig.contains("m|1.000|开场甲。"))
        assertTrue(sig.contains("d|1.000|你好乙。"))
        // 主音色的读法（多音字同音替换只给 ZipVoice，ADR 0029）不会改到第二音色段
        val sig2 = SpeechParts.fingerprint(parts, duo = true, spoken = { it.replace("你好", "主改") }, spokenDuo = { it })
        assertTrue(sig2.contains("d|1.000|你好。"))
        assertFalse(sig2.contains("主改"))
    }

    @Test fun 改一条读法规则只让被改写到的素材变签名() {
        val dry = mat("m1", "房间很干燥，他慢慢地走着。")
        val bank = mat("m2", "他在银行工作。")
        val rewritten = { t: String -> t.replace("干燥", "甘燥") }
        assertNotEquals(fp(dry, spoken = { it }), fp(dry, spoken = rewritten))
        assertEquals(fp(bank, spoken = { it }), fp(bank, spoken = rewritten))
    }

    @Test fun 换行段落拆成多段且都进指纹() {
        val m = mat("m3", "第一段。\n\n第二段。\n第三段。")
        val parts = SpeechParts.render(m, plain, 1.5f)
        assertEquals(listOf("第一段。", "第二段。", "第三段。"), parts.map { it.text })
        assertEquals(900L, parts[0].pauseAfterMs)
        assertEquals(3, fp(m, v = cloud).split('\u0002').size)
        // ZipVoice 家族同角色相邻段合成前会合并成一段，指纹也一样
        assertEquals(1, fp(m).split('\u0002').size)
    }

    @Test fun ZipVoice家族合并相邻段_全云端不合并() {
        val m = mat("m4", "正文一。正文二。").copy(segmentsJson = """[{"role":"主播","text":"正文一。","pauseMs":300},{"role":"主播","text":"正文二。"}]""")
        assertEquals(1, SpeechParts.fingerprint(m, zip, null, 1.5f, spoken = { it }).split('\u0002').size)
        assertEquals(2, SpeechParts.fingerprint(m, cloud, null, 1.5f, spoken = { it }).split('\u0002').size)
        assertEquals(2, SpeechParts.fingerprint(m, cloud, cloud, 1.5f, spoken = { it }).split('\u0002').size)
        // 与合成一致：主音色或第二音色有一个是 ZipVoice 就合并
        assertEquals(1, SpeechParts.fingerprint(m, cloud, zip, 1.5f, spoken = { it }).split('\u0002').size)
    }

    @Test fun 角色归并与合成一致_对白与搭档用第二音色() {
        val m = mat("m5", "甲说：你好。乙说：再见。").copy(segmentsJson = """[{"role":"主播","text":"开场。"},{"role":"对话","text":"你好。"},{"role":"搭档","text":"再见。"},{"role":"嘉宾","text":"第一句。"},{"role":"嘉宾","text":"第二句。"},{"role":"乙","text":"第三句。"}]""")
        val parts = SpeechParts.render(m, plain, 1.5f)
        // 「主播」算主音色；「对话」「搭档」走第二音色；其余角色里第一个出现的（嘉宾）算主播，之后的其它角色（乙）走第二音色
        assertEquals("m|1.000|开场。\u0002d|1.000|你好。\u0002d|1.000|再见。\u0002m|1.000|第一句。\u0002m|1.000|第二句。\u0002d|1.000|第三句。", SpeechParts.fingerprint(parts, duo = true, spoken = { it }))
        // 没设第二音色：全部主音色
        assertTrue(SpeechParts.fingerprint(parts, duo = false, spoken = { it }).split('\u0002').all { it.startsWith("m|") })
    }

    @Test fun 只有不吃pace的引擎把语速归一() {
        val script = SoundScript("c", "", SoundDelivery("自然", 0.6f, "聊天感", pace = 1.3f), listOf(SoundScriptSegment.Speech("慢一点说。")))
        val m = mat("m6", "慢一点说。").copy(soundScriptJson = Json.encodeToString(SoundScript.serializer(), script))
        assertEquals(1.3f, SpeechParts.render(m, plain, 1.5f).single().speedScale, 0.001f)
        val moss = zip.copy(id = "moss:Junhao", engineId = MossTtsEngine.ID)
        assertEquals(1f, SpeechParts.render(m, TtsCapabilities(MossTtsEngine.ID, "", 0, 0, supportsSpeed = false), 1.5f).single().speedScale, 0.001f)
        // ZipVoice 固定 1× 合成（ADR 0026）：剧本 pace 不再进模型，指纹也不随 pace 变（与 ZipVoiceTtsEngine.capabilities 一致）
        val scriptSlow = script.copy(delivery = script.delivery.copy(pace = 0.8f))
        val mSlow = m.copy(soundScriptJson = Json.encodeToString(SoundScript.serializer(), scriptSlow))
        assertEquals(1f, SpeechParts.render(m, TtsCapabilities(ZipVoiceTtsEngine.ID, "", 0, 0, supportsSpeed = false), 1.5f).single().speedScale, 0.001f)
        assertEquals(fp(m), fp(mSlow))
        assertEquals(1.3f, SpeechParts.render(m, plain, 1.5f).single().speedScale, 0.001f)
    }
}