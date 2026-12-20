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

    @Test fun todayTheme_parsesAndRejectsEmpty() = runBlocking {
        val ok = CreativeAssistant(LlmClient(Fixed("""{"theme":"年末收尾：把今年没做完的那件事聊开","reason":"临近年末","goal":"让观众放下一点焦虑"}""")))
            .todayTheme(cfg, "12月20日 星期六，冬季", listOf("旧标题")).getOrThrow()
        assertEquals("年末收尾：把今年没做完的那件事聊开", ok.theme)
        assertEquals("临近年末", ok.reason)
        val bad = CreativeAssistant(LlmClient(Fixed("""{"theme":"  ","reason":"r","goal":"g"}"""))).todayTheme(cfg, "今天", emptyList())
        assertTrue(bad.isFailure)
    }

    @Test fun categoryRule_parsesTenFields() = runBlocking {
        val r = CreativeAssistant(LlmClient(Fixed("""{"purpose":"让观众学会一个打磨小常识","defaultLength":"500-900","tone":"像老朋友聊天","pace":"中速","voiceHint":"偏暖的中音","musicHint":"轻音乐","originalRatio":"八成原创","factRule":"讲不清的不讲","forbidden":"医疗建议","example":"今天这个事…","extra":1}""")))
            .categoryRule(cfg, "手作知识", "小常识").getOrThrow()
        assertEquals("500-900", r.defaultLength)
        assertEquals("中速", r.pace)
        assertEquals("轻音乐", r.musicHint)
        assertEquals("医疗建议", r.forbidden)
        assertEquals("今天这个事…", r.example)
    }
}


