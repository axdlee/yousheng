package com.yousheng.live.engine

import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.engine.ai.HttpTransport
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.LlmConfig
import com.yousheng.live.engine.ai.LlmException
import com.yousheng.live.engine.ai.LlmProtocol
import com.yousheng.live.engine.ai.JsonSalvage
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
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
            assertEquals(401, e.httpCode); assertFalse(e.retryable); assertEquals("HTTP 401 bad key ***", e.message)   // 第九轮：本次配置的 Key 字面值整段抹掉（比 sk-*** 更严），再走 sk-/字段正则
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

    // 第八轮审计：429 带 Retry-After 时按服务端说的等，而不是死板的指数退避（这里 base 故意设 5 s，Retry-After 0 → 1 s 内就该重试成功）
    @Test fun honorsRetryAfterHeaderInsteadOfExponentialBackoff() = runBlocking {
        val t = Scripted(mutableListOf({ HttpTransport.Response(429, "slow", mapOf("Retry-After" to "0")) }, ok("ok")))
        val t0 = System.currentTimeMillis()
        val r = LlmClient(t, backoffBaseMs = 5000).chat(cfg, listOf("user" to "hi"), "test")
        assertEquals("ok", r.content)
        assertEquals(2, t.calls.size)
        assertTrue("should not wait for the 5 s backoff", System.currentTimeMillis() - t0 < 4000)
    }

    @Test fun retryAfterHeaderParsing() {
        assertEquals(120_000L, LlmClient.retryAfterMs(HttpTransport.Response(429, "", mapOf("retry-after" to "120"))))
        assertEquals(3000L, LlmClient.retryAfterMs(HttpTransport.Response(429, "", mapOf("Retry-After" to " 3 "))))
        val httpDate = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(90).format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        val parsed = LlmClient.retryAfterMs(HttpTransport.Response(429, "", mapOf("retry-after" to httpDate)))!!
        assertTrue(parsed in 80_000L..90_000L)
        assertNull(LlmClient.retryAfterMs(HttpTransport.Response(429, "", mapOf("retry-after" to "soon"))))
        assertNull(LlmClient.retryAfterMs(HttpTransport.Response(429, "")))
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

    /** 流式（SSE）传输：逐行回传，整段文本不完整也无所谓，内容从 delta 累加；用量取最后一个 chunk。 */
    private class Sse(val lines: List<String>, val code: Int = 200) : HttpTransport {
        var streamCalls = 0
        override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpTransport.Response = error("应走流式")
        override fun postStream(url: String, headers: Map<String, String>, body: String, connectMs: Int, stallMs: Int, onLine: (String) -> Unit): HttpTransport.Response {
            streamCalls++; assertTrue(body.contains("\"stream\":true"))
            lines.forEach(onLine)
            return HttpTransport.Response(code, "")
        }
    }

    @Test fun streaming_openAiDeltasAreAssembledWithUsageFromLastChunk() = runBlocking {
        val t = Sse(listOf(
            "data: {\"model\":\"m\",\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":null}}]}",
            "data: {\"choices\":[{\"delta\":{\"content\":\"晚上好\"}}]}",
            "data: {\"choices\":[{\"delta\":{\"content\":\"，直播间\"},\"finish_reason\":\"stop\"}]}",
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":7}}",
            "data: [DONE]",
        ))
        val r = LlmClient(t, 1).chat(cfg, listOf("user" to "hi"), "test")
        assertEquals("晚上好，直播间", r.content)
        assertEquals(12, r.promptTokens); assertEquals(7, r.completionTokens); assertEquals("m", r.model)
    }

    @Test fun streaming_anthropicDeltasAndTruncation() = runBlocking {
        val acfg = cfg.copy(protocol = LlmProtocol.ANTHROPIC, baseUrl = "https://api.deepseek.com/anthropic", path = "/v1/messages")
        val ok = Sse(listOf(
            "event: message_start", "data: {\"type\":\"message_start\",\"message\":{\"model\":\"claude-x\",\"usage\":{\"input_tokens\":30}}}",
            "event: content_block_delta", "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"你好\"}}",
            "event: message_delta", "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":4}}",
        ))
        val r = LlmClient(ok, 1).chat(acfg, listOf("user" to "hi"), "test")
        assertEquals("你好", r.content); assertEquals(30, r.promptTokens); assertEquals(4, r.completionTokens); assertEquals("claude-x", r.model)
        val cut = Sse(listOf(
            "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":3}}}",
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"max_tokens\"},\"usage\":{\"output_tokens\":99}}",
        ))
        try { LlmClient(cut, 1).chat(acfg, listOf("user" to "hi"), "test"); fail("should throw") } catch (e: LlmException) { assertTrue(e.truncated); assertTrue(e.retryable) }
    }

    @Test fun streaming_serverErrorEventIsRetryableAndFallsBack() = runBlocking {
        val t = object : HttpTransport {
            var n = 0
            override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpTransport.Response = error("no")
            override fun postStream(url: String, headers: Map<String, String>, body: String, connectMs: Int, stallMs: Int, onLine: (String) -> Unit): HttpTransport.Response {
                n++; if (n == 1) { onLine("data: {\"error\":{\"message\":\"overloaded sk-abcd1234\"}}"); return HttpTransport.Response(200, "") }
                onLine("data: {\"choices\":[{\"delta\":{\"content\":\"好了\"}}]}"); return HttpTransport.Response(200, "")
            }
        }
        val logs = ArrayList<AiCallLog>()
        val r = LlmClient(t, 1).chat(cfg, listOf("user" to "hi"), "test") { logs += it }
        assertEquals("好了", r.content); assertEquals(2, t.n)
        assertEquals("服务端错误：overloaded sk-***", logs[0].error)
    }


    // ---- 2026-12-20 真机：glm-5.3-flash 3 条讲解稿 7630 token 回了没闭合的 JSON，原先直接判失败 ----

    @Test fun jsonSalvage_keepsWholeItemsAndClosesDanglingStrings() {
        val items = JsonSalvage.salvage("""前言 {"schemaVersion":1,"items":[{"title":"a","text":"甲"},{"title":"b","text":"乙"},{"title":"c","tex""")!!
        assertEquals(2, JsonSalvage.countItems(Json.parseToJsonElement(items)))
        assertEquals("""{"theme":"雨"}""", JsonSalvage.salvage("""{"theme":"雨","reason":"今晚有雨"""))
        assertEquals(null, JsonSalvage.salvage("""{"a":1}"""))
        assertTrue(JsonSalvage.looksTruncated("""{"a":["x"}"""))
        assertFalse(JsonSalvage.looksTruncated("""{"a":["x"]}"""))
    }

    private fun cutResp(c: String) = finished(c, "length")
    private fun finished(c: String, reason: String) = { HttpTransport.Response(200, """{"model":"m","choices":[{"message":{"role":"assistant","content":${quote(c)}},"finish_reason":"$reason"}]}""") }

    @Test fun chatJson_salvagesTruncatedItemsWithoutRetry() = runBlocking {
        val t = Scripted(mutableListOf(cutResp("""{"schemaVersion":1,"items":[{"title":"a","text":"甲"},{"title":"b","text":"乙"},{"title":"c","tex""")))
        val root = LlmClient(t, 1).chatJson(cfg, "s", "u", "p")
        assertEquals(2, JsonSalvage.countItems(root))
        assertEquals(1, t.calls.size)
    }

    @Test fun chatJson_unsalvageableTruncationDoublesMaxTokensAndRetries() = runBlocking {
        val t = Scripted(mutableListOf(cutResp("""{"schemaVersion":1,"items":[{"title":"a","text"""), ok("""{"items":[{"title":"ok","text":"好"}]}""")))
        val root = LlmClient(t, 1).chatJson(cfg, "s", "u", "p", maxOutputTokens = 4000)
        assertEquals("ok", root.jsonObject["items"]!!.jsonArray[0].jsonObject["title"]!!.jsonPrimitive.content)
        assertEquals(2, t.calls.size)
        assertTrue(t.calls[0].second.contains("\"max_tokens\":4000"))
        assertTrue(t.calls[1].second.contains("\"max_tokens\":8000"))
    }

    // finish=stop 却没闭合：一条完整的都没有 → 不重试直接失败；有完整的 → 只留完整的，不重试
    @Test fun chatJson_normalFinishWithNothingCompleteFailsFast() = runBlocking {
        val t = Scripted(mutableListOf(finished("""{"items":[{"title":"a","text"""", "stop")))
        try { LlmClient(t, 1).chatJson(cfg, "s", "u", "p"); fail("should throw") } catch (e: LlmException) { assertFalse(e.retryable) }
        assertEquals(1, t.calls.size)
    }

    @Test fun chatJson_normalFinishKeepsCompleteItemsOnly() = runBlocking {
        val t = Scripted(mutableListOf(finished("""{"items":[{"title":"a","text":"甲"},{"title":"b"""", "stop")))
        assertEquals(1, JsonSalvage.countItems(LlmClient(t, 1).chatJson(cfg, "s", "u", "p")))
        assertEquals(1, t.calls.size)
    }

    // 每日 token 上限（PRD F-12 / T06）：达到上限不再发起请求；连接测试传 Long.MAX_VALUE 跳过
    @Test fun dailyTokenLimit_blocksWhenExhausted() = runBlocking {
        val t = Scripted(mutableListOf(ok("不该被调用")))
        val c = LlmClient(t, 1)
        c.usedToday = { 500L }
        try { c.chat(cfg.copy(dailyTokenLimit = 400), listOf("user" to "hi"), "generate:cat"); fail("should throw") } catch (e: LlmException) {
            assertTrue(e.message!!.contains("今日 AI 用量已达上限"))
            assertFalse(e.retryable)
        }
        assertEquals(0, t.calls.size)
    }

    @Test fun dailyTokenLimit_allowsUnderLimitAndSkipsForConnectionTest() = runBlocking {
        val t = Scripted(mutableListOf(ok("好"), ok("收到")))
        val c = LlmClient(t, 1)
        c.usedToday = { 100L }
        c.chat(cfg.copy(dailyTokenLimit = 400), listOf("user" to "hi"), "generate:cat")
        c.usedToday = { 9_999_999L }
        c.chat(cfg.copy(dailyTokenLimit = Long.MAX_VALUE), listOf("user" to "hi"), "connection_test")
        assertEquals(2, t.calls.size)
    }

    // 并发（PRD F-12）：concurrency=2 时 4 个并发请求最多同时 2 个
    @Test fun concurrencyLimit_capsInFlightRequests() = runBlocking {
        val active = java.util.concurrent.atomic.AtomicInteger(0)
        val peak = java.util.concurrent.atomic.AtomicInteger(0)
        val transport = object : HttpTransport {
            override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpTransport.Response {
                val n = active.incrementAndGet()
                peak.accumulateAndGet(n) { a, b -> maxOf(a, b) }
                Thread.sleep(120)
                active.decrementAndGet()
                return HttpTransport.Response(200, """{"model":"main","choices":[{"message":{"role":"assistant","content":"好"}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}""")
            }
        }
        val c = LlmClient(transport, 1)
        val one = cfg.copy(concurrency = 2)
        coroutineScope {
            val jobs = (1..4).map { async(kotlinx.coroutines.Dispatchers.IO) { c.chat(one, listOf("user" to "hi"), "generate:cat") } }
            jobs.forEach { it.await() }
        }
        assertTrue("peak=" + peak.get(), peak.get() <= 2)
        assertEquals(2, peak.get())
    }

    // 轻量模型：短任务走 lightModel，节目稿生成仍用主模型
    @Test fun lightModel_usedForLightPurposesOnly() = runBlocking {
        val t = Scripted(mutableListOf(ok("{}"), ok("{}")))
        val c = LlmClient(t, 1)
        val c2 = cfg.copy(lightModel = "flash-lite")
        c.chat(c2, listOf("user" to "hi"), "today_theme")
        c.chat(c2, listOf("user" to "hi"), "generate:cat-1")
        assertTrue(t.calls[0].second.contains("\"model\":\"flash-lite\""))
        assertTrue(t.calls[1].second.contains("\"model\":\"main\""))
    }

    // 第九轮审计：错误体先脱敏再截断；本次配置的 Key 字面值、key/token 字段、URL query 都要抹掉
    @Test fun redactMasksConfiguredKeyAndTokenFields() {
        val body = """{"error":{"message":"Invalid API key provided: sk-abcd1234efgh","type":"authentication_error","code":"invalid_api_key"},"api_key":"sk-abcd1234efgh","access_token":"tok-99887766","request":"https://api.x.com/v1/chat?key=abc123&model=m"}}"""
        val out = LlmClient.redact(body, "sk-abcd1234efgh")
        assertFalse(out.contains("sk-abcd1234efgh"))
        assertFalse(out.contains("tok-99887766"))
        assertFalse(out.contains("abc123&"))
        assertTrue(out.contains("Bearer") || out.contains("authentication_error"))
        assertTrue(out.contains("***"))
    }

    @Test fun redactMasksKeyLiteralEvenInsideShortFragment() {
        // 先截断再脱敏会把 Key 切成认不出的半截：现在是整段脱敏后再 take(200)
        val body = "x".repeat(190) + " key=my-secret-token-value-12345 " + "y".repeat(100)
        val out = LlmClient.redact(body, "my-secret-token-value-12345")
        assertFalse(out.contains("my-secret"))
        assertTrue(out.length <= 200)
    }
}
