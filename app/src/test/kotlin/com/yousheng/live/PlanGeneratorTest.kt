package com.yousheng.live.engine

import com.yousheng.live.core.model.Category
import com.yousheng.live.engine.ai.LlmConfig
import com.yousheng.live.core.model.SegmentUnit
import com.yousheng.live.engine.ai.HttpTransport
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.PlanGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-11 AI 生成方案：只信任合法栏目，非法段落丢弃，数值夹到范围内。 */
class PlanGeneratorTest {
    private class Fixed(val content: String) : HttpTransport {
        var body = ""
        override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpTransport.Response {
            this.body = body
            val q = "\"" + content.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            return HttpTransport.Response(200, """{"model":"m","choices":[{"message":{"role":"assistant","content":$q}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}""")
        }
    }

    private val cats = listOf(Category("jokes", "笑话"), Category("poetry", "诗词"), Category("warm", "温暖寄语"))
    private val cfg = LlmConfig(baseUrl = "https://api.example.com/v1", model = "main", apiKey = "k")

    @Test fun dropsUnknownCategoriesAndClampsValues() = runBlocking {
        val t = Fixed("""{"name":"午后轻松","description":"轻松一下","segments":[
            {"categoryId":"jokes","unit":"COUNT","value":99,"gapSeconds":5},
            {"categoryId":"nope","unit":"COUNT","value":2},
            {"categoryId":"poetry","unit":"MINUTES","value":200,"orderMode":"RANDOM"},
            {"categoryId":"warm","value":0,"gapSeconds":-4}]}""")
        val d = PlanGenerator(LlmClient(t)).generate(cfg, "午后", "", cats).getOrThrow()
        assertEquals("午后轻松", d.name)
        assertEquals(3, d.segments.size)
        assertEquals(10, d.segments[0].value)
        assertEquals(SegmentUnit.MINUTES, d.segments[1].unit); assertEquals(60, d.segments[1].value)
        assertEquals(0, d.segments[1].gapSeconds)
        assertEquals(1, d.segments[2].value)
        assertTrue(t.body.contains("jokes"))
    }

    @Test fun emptyPlanIsFailure() = runBlocking {
        val t = Fixed("""{"name":"x","segments":[{"categoryId":"nope"}]}""")
        val r = PlanGenerator(LlmClient(t)).generate(cfg, "午后", "", cats)
        assertTrue(r.isFailure)
    }
}

