package com.yousheng.live.engine

import com.yousheng.live.core.data.PlanCodec
import com.yousheng.live.core.data.TextNormalizer
import com.yousheng.live.core.model.GenerationRequest
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.core.model.SoundScript
import com.yousheng.live.core.model.SoundScriptSegment
import com.yousheng.live.engine.ai.ContentGenerator
import com.yousheng.live.engine.ai.ContentSpec
import com.yousheng.live.engine.ai.HttpTransport
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.LlmConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-12 结构化原创：提示词含栏目策略与约束；逐条校验（空/长度/禁题/精确与近似去重/批内重复）；剧本与分段映射。 */
class ContentGeneratorTest {
    private val gen = ContentGenerator(LlmClient(object : HttpTransport {
        override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int) = HttpTransport.Response(500, "")
    }), clock = { 1234L })

    private val speechA = "为什么葫芦从来不焦虑？因为它遇到什么事情，都能装得下。这句话听起来简单，却藏着一种从容的生活态度，让人忍不住会心一笑。"
    private val speechB = "手捻葫芦讲究的是耐心，从选料到打磨，每一步都不能急，急了就容易留下痕迹，慢下来反而出效果。说到底，玩的是心态，养的是性情，日子久了自然就有包浆。"

    private fun itemJson(title: String, speech: String, pause: Int = 0) =
        """{"title":"$title","displayText":"","speechText":${Json.encodeToString(String.serializer(), speech)},"tags":["轻松"],"emotion":"俏皮","segments":[{"speaker":"主播","text":${Json.encodeToString(String.serializer(), speech)},"pauseAfterMs":$pause}],"factClaims":[]}"""

    private val req = GenerationRequest(categoryId = "jokes", theme = "葫芦", count = 2, lengthRange = "40-120", forbiddenTopics = listOf("政治"))

    @Test fun buildPromptCarriesDirectionAndConstraints() {
        val (system, user) = gen.buildPrompt(req, listOf("旧标题一"))
        assertTrue(system.contains("一本正经俏皮"))
        assertTrue(system.contains("包袱前停顿、反转重读"))
        assertTrue(system.contains("短、自然、有反转"))
        assertTrue(system.contains("items 必须恰好 2 条"))
        assertTrue(system.contains("禁止：冒名引文"))
        assertTrue(user.contains("旧标题一") && user.contains("政治"))
    }

    @Test fun interpretPromptCarriesStylesSourceAndTime() {
        val r = req.copy(categoryId = "poetry", interpret = true, lengthRange = "", styles = listOf("意境漫步：慢，多留白"), timeOfDay = "深夜", sourceTitle = "鹿柴", sourceText = "空山不见人，但闻人语响")
        val (system, _) = gen.buildPrompt(r)
        assertTrue(system.contains("解读式播讲"))
        assertTrue(system.contains("意境漫步"))
        assertTrue(system.contains("深夜"))
        assertTrue(system.contains("sourceTitle / sourceText"))
        // 篇幅按栏目内容规格：诗词解读 700–1200 字（用户 2026-12-20：解读不能太短）
        assertTrue(system.contains(ContentSpec.rangeOf("poetry")))
        assertTrue(system.contains("不要两三句就收尾"))
        val (plain, _) = gen.buildPrompt(req)
        assertFalse(plain.contains("解读式播讲"))
    }

    @Test fun parseAcceptsItemsAndDerivesScriptAndSegments() {
        val raw = """{"schemaVersion":1,"items":[${itemJson("葫芦不焦虑", speechA, 1500)},${itemJson("手捻葫芦", speechB)}]}"""
        val r = gen.parse(req, raw, emptyList())
        assertEquals(emptyList<Pair<String, String>>(), r.rejected)
        assertEquals(2, r.items.size)
        val m = r.items[0]
        assertEquals(MaterialOrigin.AI, m.origin)
        assertEquals(ReviewStatus.UNREVIEWED, m.reviewStatus)
        assertEquals(1234L, m.createdAt)
        assertEquals("俏皮", m.emotion)
        assertTrue(m.tagList.contains("ai") && m.tagList.contains("轻松"))
        assertEquals(TextNormalizer.sha256(TextNormalizer.normalize(m.title + m.speechText)), m.normalizedHash)
        val segs = PlanCodec.decodeMaterialSegments(m.segmentsJson!!)
        assertEquals(1, segs.size)
        assertEquals(1500L, segs[0].pauseMs)
        val script = Json.decodeFromString(SoundScript.serializer(), m.soundScriptJson!!)
        assertEquals("jokes", script.categoryId)
        assertEquals("一本正经俏皮", script.delivery.emotion)
        assertTrue(script.segments[0] is SoundScriptSegment.Speech)
        val p1 = script.segments[1] as SoundScriptSegment.Pause
        assertEquals(1500, p1.durationMs)
        assertEquals(TextNormalizer.estimateSpeechMs(speechA), m.durationMs)
    }

    @Test fun parseToleratesSegmentContentKeyAndFactClaimObjects() {
        // 真机 glm-5.3-flash 偶发：segments 漏 text 给 content、factClaims 写成对象，严格解析原本整批失败
        val speechJson = Json.encodeToString(String.serializer(), speechA)
        val raw = """{"schemaVersion":1,"items":[{"title":"葫芦不焦虑","speechText":$speechJson,"tags":["轻松"],"emotion":"俏皮","segments":[{"speaker":"主播","content":$speechJson,"pauseAfterMs":800}],"factClaims":[{"claim":"葫芦能装水"}],"sourceRefs":[]}]}"""
        val r = gen.parse(req, raw, emptyList())
        assertEquals(emptyList<Pair<String, String>>(), r.rejected)
        assertEquals(1, r.items.size)
        val segs = r.items[0].segmentsJson?.let { com.yousheng.live.core.data.PlanCodec.decodeMaterialSegments(it) }
        assertEquals(speechA, segs?.firstOrNull()?.text)
        assertEquals(800L, segs?.firstOrNull()?.pauseMs)
        assertEquals("主播", segs?.firstOrNull()?.role)
    }

    @Test fun parseRejectsInvalidAndDuplicates() {
        val existing = Material(id = "e1", title = "已有", displayText = "已有", speechText = speechB, categoryId = "jokes", normalizedHash = TextNormalizer.sha256(TextNormalizer.normalize("已有" + speechB)), similaritySignature = TextNormalizer.simhash(TextNormalizer.normalize(speechB)).toString(), createdAt = 0)
        val nearDup = speechB.dropLast(1) + "呢"
        val items = listOf(
            """{"title":"空","speechText":"   "}""",
            """{"title":"太短","speechText":"很短。"}""",
            itemJson("禁题", "今天聊聊政治和葫芦的那些事儿，顺便说说手捻葫芦的打磨心得，慢慢来才出好活儿，急不得也躁不得，玩的就是个心境。"),
            itemJson("重复", speechB),
            itemJson("近似", nearDup),
            itemJson("批内", speechA),
            itemJson("批内二", speechA),
            itemJson("批内", speechA),
        )
        val r = gen.parse(req, """{"items":[${items.joinToString(",")}]}""", listOf(existing))
        assertEquals(1, r.items.size)
        val reasons = r.rejected.toMap()
        assertTrue(reasons["空"]!!.contains("为空"))
        assertTrue(reasons["太短"]!!.contains("长度"))
        assertTrue(reasons["禁题"]!!.contains("禁题"))
        assertEquals("与已有内容近似", reasons["重复"])
        assertEquals("与已有内容近似", reasons["近似"])
        assertEquals("与已有内容近似", reasons["批内二"])
        assertEquals("与已有内容精确重复", reasons["批内"])
    }

    @Test fun parseReportsInvalidJsonInsteadOfThrowing() {
        val r = gen.parse(req, "not json", emptyList())
        assertTrue(r.items.isEmpty())
        assertTrue(r.rejected.single().second.startsWith("JSON 解析失败"))
    }

    @Test fun parseUsesModelSoundScriptWhenPresent() {
        val raw = """{"items":[{"title":"t","speechText":${Json.encodeToString(String.serializer(), speechA)},"soundScript":{"categoryId":"jokes","voiceProfileId":"v1","delivery":{"emotion":"好奇","intensity":0.8,"style":"俏皮","pace":1.1},"segments":[{"type":"speech","text":"为什么葫芦从来不焦虑？","emotion":"好奇","emphasis":["焦虑"],"paralinguistic":"laughter"},{"type":"pause","durationMs":1500}]}}]}"""
        val m = gen.parse(req, raw, emptyList()).items.single()
        assertNull(m.segmentsJson)
        val script = Json.decodeFromString(SoundScript.serializer(), m.soundScriptJson!!)
        assertEquals("v1", script.voiceProfileId)
        assertEquals(0.8f, script.delivery.intensity)
        val s0 = script.segments[0] as SoundScriptSegment.Speech
        assertEquals(listOf("焦虑"), s0.emphasis)
        assertEquals("laughter", s0.paralinguistic)
    }

    @Test fun generateThrowsWhenTransportFails() = runBlocking {
        try { gen.generate(req, LlmConfig(baseUrl = "https://x", model = "m"), emptyList()); assertFalse(true) } catch (e: Exception) { assertTrue(e.message!!.isNotEmpty()) }
    }
}