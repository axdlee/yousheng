package com.yousheng.live.engine

import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.engine.ai.HttpTransport
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.LlmConfig
import com.yousheng.live.engine.ai.LlmException
import com.yousheng.live.engine.ai.LlmProtocol
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** F-12 客户端：退避重试、4xx 不重试、备用模型切换、JSON 修复、脱敏与调用记录。 */
class LlmClientTest {
    private class Scripted(val responses: MutableList<() -> HttpTransport.Response>) : HttpTransport {
        val calls = ArrayList<Pair<String, String>>()
        val sentHeaders = ArrayList<Map<String, String>>()
        val gets = ArrayList<Pair<String, Map<String, String>>>()
        override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpTransport.Response {
            calls += url to body; sentHeaders += headers
            return responses.removeAt(0)()
        }
        override fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpTransport.Response {
            gets += url to headers
            return HttpTransport.Response(200, """{"object":"list","data":[{"id":"b-model"},{"id":"a-model"},{"id":"a-model"}]}""")
        }
    }

    private fun ok(content: String) = { HttpTransport.Response(200, """{"model":"m","choices":[{"message":{"role":"assistant","content":${quote(content)}}}],"usage":{"prompt_tokens":10,"completion_tokens":5}}""") }
    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    private val cfg = LlmConfig(baseUrl = "https://api.example.com/v1/", model = "main", fallbackModel = "backup", apiKey = "sk-abcd1234")

    @Test fun retriesOn5xxThenSucceeds() = runBlocking {
        val t = Scripted(mutableListOf({ HttpTransport.Response(503, "busy") }, ok("好")))
        val logs = ArrayList<AiCallLog>()
        val r = LlmClient(t, 1).chat(cfg, listOf("user" to "hi"), "test") { logs += it }
        assertEquals("好", r.content)
        assertEquals(2, t.calls.size)
        assertEquals(15, r.promptTokens + r.completionTokens)
        assertEquals(listOf(false, true), logs.map { it.ok })
        assertEquals("HTTP 503 busy", logs[0].error)
    }

    @Test fun fourHundredAndOneDoesNotRetry() = runBlocking {
        val t = Scripted(mutableListOf({ HttpTransport.Response(401, "bad key sk-abcd1234") }))
        try { LlmClient(t, 1).chat(cfg, listOf("user" to "hi"), "test"); fail("should throw") } catch (e: LlmException) {
            assertEquals(401, e.httpCode); assertFalse(e.retryable); assertEquals("HTTP 401 bad key sk-***", e.message)
        }
        assertEquals(1, t.calls.size)
    }

    @Test fun switchesToFallbackModelAfterThreeFailures() = runBlocking {
        val t = Scripted(mutableListOf({ HttpTransport.Response(429, "slow") }, { HttpTransport.Response(429, "slow") }, { HttpTransport.Response(429, "slow") }, ok("ok")))
        val r = LlmClient(t, 1).chat(cfg, listOf("user" to "hi"), "test")
        assertEquals("ok", r.content)
        assertEquals(4, t.calls.size)
        assertTrue(t.calls[0].second.contains("\"model\":\"main\""))
        assertTrue(t.calls[3].second.contains("\"model\":\"backup\""))
        assertTrue(t.calls[0].first.endsWith("/v1/chat/completions"))
    }

    @Test fun chatJsonRepairsFencedOutput() = runBlocking {
        val t = Scripted(mutableListOf(ok("```json\n{\"items\":[{\"title\":\"a\"}]}\n```"), ok("前言 {\"a\":1} 后记"), ok("not json at all")))
        val c = LlmClient(t, 1)
        assertEquals("a", c.chatJson(cfg, "s", "u", "p").jsonObject["items"]!!.jsonArray[0].jsonObject["title"]!!.jsonPrimitive.content)
        assertEquals("1", c.chatJson(cfg, "s", "u", "p").jsonObject["a"]!!.jsonPrimitive.content)
        try { c.chatJson(cfg, "s", "u", "p"); fail("should throw") } catch (e: LlmException) { assertFalse(e.retryable) }
        assertEquals(3, t.calls.size)
    }

    @Test fun anthropicProtocol_sendsMessagesRequestAndParsesTextBlocks() {
        val t = Scripted(mutableListOf({ HttpTransport.Response(200, """{"id":"msg_1","type":"message","role":"assistant","model":"claude-x","content":[{"type":"text","text":"你好"},{"type":"tool_use","id":"x"}],"stop_reason":"end_turn","usage":{"input_tokens":7,"output_tokens":2}}""") }))
        val client = LlmClient(t, backoffBaseMs = 1)
        val c = cfg.copy(protocol = LlmProtocol.ANTHROPIC, baseUrl = "https://api.anthropic.com", path = "/v1/messages")
        val r = runBlocking { client.chat(c, listOf("system" to "S", "user" to "U1", "user" to "U2", "assistant" to "A"), purpose = "t") }
        assertEquals("你好", r.content)
        assertEquals(7, r.promptTokens)
        assertEquals(2, r.completionTokens)
        assertEquals("claude-x", r.model)
        val (url, body) = t.calls.first()
        assertEquals("https://api.anthropic.com/v1/messages", url)
        assertTrue(body.contains("\"system\":\"S\""))
        assertTrue(body.contains("\"max_tokens\""))
        assertFalse(body.contains("\"role\":\"system\""))
        // 连续两条 user 合成一条
        assertTrue(body.contains("\"content\":\"U1\\n\\nU2\""))
        assertEquals("sk-abcd1234", t.sentHeaders.first()["x-api-key"])
        assertEquals("2023-06-01", t.sentHeaders.first()["anthropic-version"])
        assertFalse(t.sentHeaders.first().containsKey("Authorization"))
    }

    @Test fun listModels_readsOpenAiModelsEndpointAndSorts() {
        val t = Scripted(mutableListOf())
        val r = runBlocking { LlmClient(t, 1).listModels(cfg) }
        assertEquals(listOf("a-model", "b-model"), r)
        assertEquals("https://api.example.com/v1/models", t.gets.first().first)
        assertEquals("Bearer sk-abcd1234", t.gets.first().second["Authorization"])
    }

    @Test fun listModels_anthropicUsesApiKeyHeaderAndVersionedPath() {
        val t = Scripted(mutableListOf())
        runBlocking { LlmClient(t, 1).listModels(cfg.copy(protocol = LlmProtocol.ANTHROPIC, baseUrl = "https://api.deepseek.com/anthropic", path = "/v1/messages")) }
        assertEquals("https://api.deepseek.com/anthropic/v1/models?limit=1000", t.gets.first().first)
        assertEquals("sk-abcd1234", t.gets.first().second["x-api-key"])
    }
}
