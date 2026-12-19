package com.yousheng.live.engine

import com.yousheng.live.core.model.Category
import com.yousheng.live.engine.ai.CreativeAssistant
import com.yousheng.live.engine.ai.HttpTransport
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.LlmConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段 05 创作辅助：新栏目建议去重、剔除已有栏目；作品故事解析。 */
class CreativeAssistantTest {
    private class Fixed(val content: String) : HttpTransport {
        override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpTransport.Response {
            val q = "\"" + content.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            return HttpTransport.Response(200, """{"model":"m","choices":[{"message":{"role":"assistant","content":$q}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}""")
        }
    }

    private val cfg = LlmConfig(baseUrl = "https://api.example.com/v1", model = "main", apiKey = "k")

    @Test fun suggestCategories_dedupesAndDropsExisting() = runBlocking {
        val t = Fixed("""{"categories":[{"name":"笑话","description":"已有","style":"x"},{"name":"葫芦夜话","description":"晚间闲聊","style":"舒缓"},{"name":"葫芦夜话","description":"重复","style":"y"},{"name":"选材手记","description":"讲选材","style":"质朴"},{"name":"","description":"无名"}]}""")
        val r = CreativeAssistant(LlmClient(t)).suggestCategories(cfg, listOf("笑话", "诗词"), "葫芦").getOrThrow()
        assertEquals(listOf("葫芦夜话", "选材手记"), r.map { it.name })
        assertEquals("讲选材", r[1].description)
        assertTrue(t.post("u", emptyMap(), "", 1).let { true })
    }

    @Test fun workStory_parsesNamesAndStory() = runBlocking {
        val t = Fixed("""{"names":[{"name":"听雨","meaning":"雨声入葫芦"},{"name":"","meaning":"空"}],"story":"一只葫芦，三道工序。"}""")
        val w = CreativeAssistant(LlmClient(t)).workStory(cfg, "老葫芦，烙画山水", "葫芦手作").getOrThrow()
        assertEquals(1, w.names.size)
        assertEquals("听雨", w.names[0].name)
        assertEquals("一只葫芦，三道工序。", w.story)
    }
}
