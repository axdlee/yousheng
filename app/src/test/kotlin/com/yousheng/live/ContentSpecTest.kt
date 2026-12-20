package com.yousheng.live.engine

import com.yousheng.live.core.model.GenerationRequest
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.engine.ai.ContentGenerator
import com.yousheng.live.engine.ai.ContentSpec
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 讲解篇幅规格与「简注不播」（用户 2026-12-20）：种子诗词「原文 + 一句话」是简注；过短条目触发扩写而不是直接丢。 */
class ContentSpecTest {
    private fun mat(cat: String, len: Int, origin: MaterialOrigin = MaterialOrigin.CURATED, pinned: Boolean = false): Material {
        val text = "月".repeat(len)
        return Material(id = "m-$cat-$len", title = "t", displayText = text, speechText = text, categoryId = cat, origin = origin, normalizedHash = "h", createdAt = 0, pinned = pinned)
    }

    @Test fun seedPoemIsSketchButFullTalkIsNot() {
        // 种子库里的诗词 50–70 字（原文 + 一句话）：视为简注，不进播讲池
        assertTrue(ContentSpec.isSketch(mat("poetry", 65)))
        assertFalse(ContentSpec.isSketch(mat("poetry", ContentSpec.of("poetry").playableMinChars)))
        assertFalse(ContentSpec.isSketch(mat("history", 800)))
    }

    @Test fun shortFormsLikeJokesAndRiddlesAreNotSketch() {
        // 笑话 57 字、谜语 47 字是完整作品，不能被「简注」规则误伤
        assertFalse(ContentSpec.isSketch(mat("jokes", 57)))
        assertFalse(ContentSpec.isSketch(mat("riddles", 47)))
        assertFalse(ContentSpec.isSketch(mat("dialogue", 61)))
    }

    @Test fun rangeFollowsCategoryDepth() {
        assertEquals("700–1200", ContentSpec.rangeOf("poetry"))
        assertEquals("500–900", ContentSpec.rangeOf("thoughts"))
        assertEquals("150–350", ContentSpec.rangeOf("jokes"))
        assertEquals(ContentSpec.fallback.range, ContentSpec.rangeOf("custom-category"))
    }

    @Test fun parseHandsShortButValidItemToExpansion() {
        val gen = ContentGenerator(com.yousheng.live.engine.ai.LlmClient(object : com.yousheng.live.engine.ai.HttpTransport {
            override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int) = com.yousheng.live.engine.ai.HttpTransport.Response(500, "")
        }))
        val speech = "床前明月光，疑是地上霜。这首诗写的是夜里的思乡。".repeat(3)
        val raw = """{"schemaVersion":1,"items":[{"title":"静夜思","displayText":"","speechText":${Json.encodeToString(String.serializer(), speech)},"tags":["唐诗"],"segments":[],"factClaims":[]}]}"""
        val req = GenerationRequest(categoryId = "poetry", count = 1, interpret = true, sourceTitle = "静夜思", sourceText = speech)
        val short = ArrayList<com.yousheng.live.core.model.GeneratedItem>()
        val r = gen.parse(req, raw, emptyList()) { short += it }
        // 低于 700 字下限：被拒，但交给扩写
        assertTrue(r.items.isEmpty())
        assertEquals(1, short.size)
        assertEquals("静夜思", short[0].title)
        // 没有回调时行为不变：只是拒绝
        assertEquals(1, gen.parse(req, raw, emptyList()).rejected.size)
    }

    @Test fun expandPromptKeepsItemAndTargetRange() {
        val gen = ContentGenerator(com.yousheng.live.engine.ai.LlmClient(object : com.yousheng.live.engine.ai.HttpTransport {
            override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int) = com.yousheng.live.engine.ai.HttpTransport.Response(500, "")
        }))
        val (system, user) = gen.expandPrompt(GenerationRequest(categoryId = "history"), """{"title":"x"}""", ContentSpec.of("history"))
        assertTrue(system.contains("700–1200 字"))
        assertTrue(system.contains("沿用原标题、立意与语气"))
        assertTrue(user.contains("""item"""))
    }
}
