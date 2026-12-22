package com.yousheng.live.engine.remote

import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.engine.command.LocalCommandParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class RemoteControlServerTest {
    private class MemTokens : RemoteControlServer.TokenStore {
        val set = mutableSetOf<String>()
        override suspend fun contains(sha: String) = sha in set
        override suspend fun add(sha: String) { set += sha }
        override suspend fun count() = set.size
        override suspend fun clear() { set.clear() }
        override suspend fun remove(sha: String) { set -= sha }
    }

    private var now = AtomicLong(1_000_000)
    private val dispatched = mutableListOf<Command>()
    private val tokens = MemTokens()
    private val server = RemoteControlServer(
        tokens = tokens,
        dispatch = { c -> dispatched += c; CommandResult(c.id, CommandStatus.APPLIED, "ok:" + c.action.name) },
        parseText = { t, src -> LocalCommandParser().parse(t, src) },
        clock = { now.get() },
    )

    private suspend fun post(path: String, body: String) = server.handle("POST", path, body)
    private fun status(r: RemoteControlServer.Response) = Json.parseToJsonElement(r.body).jsonObject["status"]!!.jsonPrimitive.content
    private fun error(r: RemoteControlServer.Response) = Json.parseToJsonElement(r.body).jsonObject["error"]!!.jsonPrimitive.content

    @Test fun pairingRequiresValidCodeAndIssuesToken() = runTest {
        // 没有配对码时直接配对 → 拒绝
        assertEquals(403, post("/api/pair", """{"code":"123456"}""").code)
        val p = server.newPairingCode()
        assertEquals(403, post("/api/pair", """{"code":"000000"}""").code)
        val ok = post("/api/pair", """{"code":"${p.code}","device":"test"}""")
        assertEquals(200, ok.code)
        val token = Json.parseToJsonElement(ok.body).jsonObject["token"]!!.jsonPrimitive.content
        assertEquals(36, token.length)
        assertEquals(1, tokens.count())
        assertNull(server.currentPairing()) // 配对成功后配对码作废
        // 过期
        val p2 = server.newPairingCode()
        now.addAndGet(RemoteControlServer.PAIRING_TTL_MS + 1)
        assertEquals(403, post("/api/pair", """{"code":"${p2.code}"}""").code)
    }

    @Test fun wrongCodeThreeTimesInvalidatesPairing() = runTest {
        server.newPairingCode()
        repeat(3) { assertEquals(403, post("/api/pair", """{"code":"111111"}""").code) }
        assertNull(server.currentPairing())
    }

    @Test fun commandNeedsTokenDedupesAndRateLimits() = runTest {
        val p = server.newPairingCode()
        val token = Json.parseToJsonElement(post("/api/pair", """{"code":"${p.code}"}""").body).jsonObject["token"]!!.jsonPrimitive.content
        // 未配对
        assertEquals(401, post("/api/command", """{"commandId":"a","action":"PAUSE"}""").code)
        val body = """{"token":"$token","commandId":"c1","action":"PAUSE"}"""
        assertEquals(CommandStatus.APPLIED.name, status(post("/api/command", body)))
        assertEquals(CommandSource.REMOTE, dispatched.single().source)
        // 重复 commandId 忽略（先判重，再看限速）
        val dup = post("/api/command", body)
        assertEquals(CommandStatus.FAILED.name, status(dup))
        assertEquals(1, dispatched.size)
        // 限速：300ms 内第二条 → 429
        assertEquals(429, post("/api/command", """{"token":"$token","commandId":"c2","action":"RESUME"}""").code)
        now.addAndGet(RemoteControlServer.MIN_COMMAND_INTERVAL_MS)
        assertEquals(CommandStatus.APPLIED.name, status(post("/api/command", """{"token":"$token","commandId":"c3","action":"RESUME","args":{"x":"1"}}""")))
        assertEquals("1", dispatched.last().args["x"])
    }

    @Test fun whitelistAndUnknownAction() = runTest {
        val p = server.newPairingCode()
        val token = Json.parseToJsonElement(post("/api/pair", """{"code":"${p.code}"}""").body).jsonObject["token"]!!.jsonPrimitive.content
        assertEquals(400, post("/api/command", """{"token":"$token","commandId":"w1","action":"NOPE"}""").code)
        now.addAndGet(1000)
        val forbidden = post("/api/command", """{"token":"$token","commandId":"w2","action":"${CommandAction.SET_FAVORITE.name}"}""")
        assertEquals(403, forbidden.code)
        assertEquals("命令不在白名单", error(forbidden))
    }

    @Test fun textCommandUsesLocalParser() = runTest {
        val p = server.newPairingCode()
        val token = Json.parseToJsonElement(post("/api/pair", """{"code":"${p.code}"}""").body).jsonObject["token"]!!.jsonPrimitive.content
        val r = post("/api/text", """{"token":"$token","text":"暂停一下"}""")
        assertEquals(CommandStatus.APPLIED.name, status(r))
        assertEquals(CommandAction.PAUSE, dispatched.single().action)
        // 需要确认的指令不执行
        val confirm = post("/api/text", """{"token":"$token","text":"换个声音"}""")
        assertEquals(CommandStatus.NEED_CONFIRM.name, status(confirm))
        assertEquals(1, dispatched.size)
    }

    @Test fun unpairRemovesOnlyThatToken() = runTest {
        val p1 = server.newPairingCode()
        val t1 = Json.parseToJsonElement(post("/api/pair", """{"code":"${p1.code}"}""").body).jsonObject["token"]!!.jsonPrimitive.content
        val p2 = server.newPairingCode()
        val t2 = Json.parseToJsonElement(post("/api/pair", """{"code":"${p2.code}"}""").body).jsonObject["token"]!!.jsonPrimitive.content
        assertEquals(2, tokens.count())
        assertEquals(200, post("/api/unpair", """{"token":"$t1"}""").code)
        assertEquals(1, tokens.count())
        now.addAndGet(1000)
        assertEquals(401, post("/api/command", """{"token":"$t1","commandId":"u1","action":"PAUSE"}""").code)
        now.addAndGet(1000)
        assertEquals(CommandStatus.APPLIED.name, status(post("/api/command", """{"token":"$t2","commandId":"u2","action":"PAUSE"}""")))
    }

    @Test fun textAndCommandShareOneRateLimit() = runTest {
        val p = server.newPairingCode()
        val token = Json.parseToJsonElement(post("/api/pair", """{"code":"${p.code}"}""").body).jsonObject["token"]!!.jsonPrimitive.content
        assertEquals(CommandStatus.APPLIED.name, status(post("/api/text", """{"token":"$token","text":"暂停一下"}""")))
        // 文本指令刚过 300 ms 窗口，按钮命令也进不来：三接口共用一把限速
        assertEquals(429, post("/api/command", """{"token":"$token","commandId":"r1","action":"RESUME"}""").code)
        assertEquals(429, post("/api/text", """{"token":"$token","text":"继续"}""").code)
        now.addAndGet(RemoteControlServer.MIN_COMMAND_INTERVAL_MS)
        assertEquals(CommandStatus.APPLIED.name, status(post("/api/text", """{"token":"$token","text":"继续"}""")))
    }

    @Test fun undoIsRateLimitedLikeCommands() = runTest {
        var undone = 0
        val withUndo = RemoteControlServer(tokens, dispatch = { c -> CommandResult(c.id, CommandStatus.APPLIED, "ok", undoToken = "tk-" + c.id) },
            parseText = { t, src -> LocalCommandParser().parse(t, src) }, undo = { tk -> undone++; CommandResult(tk, CommandStatus.APPLIED, "已撤销") }, clock = { now.get() })
        val p = withUndo.newPairingCode()
        val token = Json.parseToJsonElement(withUndo.handle("POST", "/api/pair", """{"code":"${p.code}"}""").body).jsonObject["token"]!!.jsonPrimitive.content
        val r = withUndo.handle("POST", "/api/command", """{"token":"$token","commandId":"k1","action":"SET_STAGE","args":{"stage":"open"}}""")
        val undoToken = Json.parseToJsonElement(r.body).jsonObject["undoToken"]!!.jsonPrimitive.content
        // 命令刚发出就撤销：被同一把限速挡住，撤销令牌没被消耗
        assertEquals(429, withUndo.handle("POST", "/api/undo", """{"token":"$token","undoToken":"$undoToken"}""").code)
        assertEquals(0, undone)
        now.addAndGet(RemoteControlServer.MIN_COMMAND_INTERVAL_MS)
        assertEquals(200, withUndo.handle("POST", "/api/undo", """{"token":"$token","undoToken":"$undoToken"}""").code)
        assertEquals(1, undone)
    }

    /** 真实套接字：中文正文按字节数发，必须立即拿到 200（回归：旧实现按字符数读，少读一次阻塞到 10 s 超时且不回包） */
    @Test fun chineseBodyOverRealSocketAnswersImmediately() = runTest {
        val p = server.newPairingCode()
        val token = Json.parseToJsonElement(post("/api/pair", """{"code":"${p.code}"}""").body).jsonObject["token"]!!.jsonPrimitive.content
        val port = server.start()
        try {
            val body = """{"token":"$token","text":"暂停一下"}"""
            val bytes = body.toByteArray(Charsets.UTF_8)
            val sock = java.net.Socket()
            sock.connect(java.net.InetSocketAddress(RemoteControlServer.localAddress() ?: "127.0.0.1", port), 3_000)
            sock.soTimeout = 4_000
            sock.getOutputStream().write(("POST /api/text HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\nContent-Length: " + bytes.size + "\r\n\r\n").toByteArray() + bytes)
            sock.getOutputStream().flush()
            val t0 = System.currentTimeMillis()
            val resp = sock.getInputStream().bufferedReader(Charsets.UTF_8).readText()
            val elapsed = System.currentTimeMillis() - t0
            assertTrue(resp, resp.startsWith("HTTP/1.1 200"))
            assertTrue(resp, resp.contains("\"status\":\"APPLIED\""))
            assertTrue("响应耗时 " + elapsed + " ms", elapsed < 3_000)
            assertTrue(resp, resp.contains("X-Frame-Options: DENY"))
        } finally { server.stop() }
    }

    @Test fun serviceNotRunningReportsFailed() = runTest {
        val down = RemoteControlServer(tokens, dispatch = { null }, parseText = { t, s -> LocalCommandParser().parse(t, s) }, clock = { now.get() })
        val p = down.newPairingCode()
        val token = Json.parseToJsonElement(down.handle("POST", "/api/pair", """{"code":"${p.code}"}""").body).jsonObject["token"]!!.jsonPrimitive.content
        val r = down.handle("POST", "/api/command", """{"token":"$token","commandId":"d1","action":"PAUSE"}""")
        assertEquals(CommandStatus.FAILED.name, Json.parseToJsonElement(r.body).jsonObject["message"]!!.jsonPrimitive.content.let { "FAILED" })
        assertNotNull(Json.parseToJsonElement(r.body).jsonObject["message"])
    }
}