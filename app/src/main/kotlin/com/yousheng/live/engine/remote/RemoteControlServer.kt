package com.yousheng.live.engine.remote

import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.engine.command.LocalCommandParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** 副机遥控（需求 F-19/PRD 80-81）：同一可信 Wi-Fi 内，主机展示短时配对码，副机浏览器打开页面即可遥控；只接受已配对令牌与白名单命令，限速并防重复 commandId。 */
class RemoteControlServer(
    private val tokens: TokenStore,
    private val dispatch: suspend (Command) -> CommandResult?,
    private val parseText: (String, CommandSource) -> LocalCommandParser.Outcome,
    /** 撤销上一条可撤销命令；不传则网页不显示「撤销」 */
    private val undo: (suspend (String) -> CommandResult?)? = null,
    /** 网页下拉选项（直播阶段 / 方案 / 音色）；不传则网页不显示这三行 */
    private val options: (suspend () -> Options)? = null,
    private val port: Int = DEFAULT_PORT,
    // 限速窗口与配对码有效期用单调钟：系统时间被回拨后，墙钟会让「操作太频繁」永远解不开（第六轮审计）。单测注入固定时钟
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    /** 网页下拉选项：key/ID → 显示名 */
    data class Options(val stages: List<Pair<String, String>> = emptyList(), val plans: List<Pair<String, String>> = emptyList(), val voices: List<Pair<String, String>> = emptyList())

    interface TokenStore {
        suspend fun contains(sha: String): Boolean
        suspend fun add(sha: String)
        suspend fun count(): Int
        suspend fun clear()
        /** 副机「解除配对」：只删这一个令牌摘要 */
        suspend fun remove(sha: String)
    }

    data class Pairing(val code: String, val expiresAt: Long)

    data class Response(val code: Int, val body: String, val contentType: String = "application/json; charset=utf-8")

    private val executor = Executors.newCachedThreadPool { r -> Thread(r, "ys-remote").apply { isDaemon = true } }
    private val running = AtomicBoolean(false)
    private var server: ServerSocket? = null
    private val lastCommandAt = AtomicLong(0)
    private val seenCommandIds = object : LinkedHashMap<String, Boolean>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > MAX_SEEN
    }
    @Volatile private var wrongAttempts = 0

    val pairing = MutableStateFlow<Pairing?>(null)
    val lastError = MutableStateFlow<String?>(null)

    fun isRunning() = running.get()

    /** 绑定 Wi-Fi 地址（没有则回退任意地址）；返回实际端口。 */
    fun start(): Int {
        if (!running.compareAndSet(false, true)) return port
        lastError.value = null
        val s = ServerSocket()
        s.reuseAddress = true
        // 没有局域网地址就不启动：InetSocketAddress(null, port) 会绑到 0.0.0.0 对所有网络开放（第九轮审计）
        val addrText = localAddress() ?: run {
            running.set(false); lastError.value = "没有可用的局域网地址：请先连上 Wi-Fi 或打开热点再开遥控"; return 0
        }
        s.bind(java.net.InetSocketAddress(Inet4Address.getByName(addrText), port), 8)
        server = s
        executor.execute {
            while (running.get()) {
                val client = try { s.accept() } catch (e: IOException) { if (running.get()) lastError.value = e.message; break }
                executor.execute { runBlocking { serve(client) } }
            }
        }
        return s.localPort
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try { server?.close() } catch (_: IOException) {}
        server = null
    }

    /** 新配对码：6 位数字，5 分钟内有效；每次生成旧码作废。 */
    fun newPairingCode(): Pairing {
        val code = "%06d".format(100000 + SECURE_RANDOM.nextInt(900000))
        val p = Pairing(code, clock() + PAIRING_TTL_MS)
        pairing.value = p
        wrongAttempts = 0
        return p
    }

    fun currentPairing(): Pairing? = pairing.value?.takeIf { clock() < it.expiresAt }

    suspend fun revokeAll() = tokens.clear()

    /** 核心 HTTP 语义，与套接字无关，便于单测。 */
    suspend fun handle(method: String, path: String, body: String): Response {
        if (method == "GET" && path == "/") return Response(200, PAGE, "text/html; charset=utf-8")
        if (method == "GET" && path == "/api/status") { val n = tokens.count(); return json(200) { put("ok", true); put("paired", n) } }
        if (method != "POST") return json(405) { put("error", "method not allowed") }
        val root = try { Json.parseToJsonElement(body.ifBlank { "{}" }).jsonObject } catch (e: Exception) { return json(400) { put("error", "bad json") } }
        return when (path) {
            "/api/pair" -> pair(root)
            "/api/command" -> command(root)
            "/api/text" -> text(root)
            "/api/undo" -> undoCommand(root)
            "/api/unpair" -> unpair(root)
            "/api/options" -> optionsCommand(root)
            else -> json(404) { put("error", "not found") }
        }
    }

    private suspend fun pair(root: JsonObject): Response {
        val code = root.str("code")
        val p = currentPairing() ?: return json(403) { put("error", "配对码已过期，请在主机上重新生成") }
        if (code != p.code) {
            wrongAttempts++
            com.yousheng.live.core.data.RunLog.add("REMOTE", "配对码错误", mapOf("ip" to lastClientIp, "attempts" to wrongAttempts))
            if (wrongAttempts >= 3) { pairing.value = null; wrongAttempts = 0 }
            return json(403) { put("error", "配对码错误") }
        }
        val token = ByteArray(18).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { b -> "%02x".format(b) }
        tokens.add(sha256(token))
        pairing.value = null
        return json(200) { put("token", token); put("device", root.str("device")) }
    }

    private suspend fun command(root: JsonObject): Response {
        if (!authorize(root)) return json(401) { put("error", "未配对或令牌已失效") }
        val commandId = root.str("commandId")
        if (commandId.isEmpty()) return json(400) { put("error", "缺少 commandId") }
        synchronized(seenCommandIds) {
            if (seenCommandIds.put(commandId, true) != null) return json(200) {
                put("commandId", commandId); put("status", CommandStatus.FAILED.name); put("message", "重复的 commandId，已忽略")
            }
        }
        if (!admit()) return json(429) { put("error", "操作太频繁") }
        val action = runCatching { CommandAction.valueOf(root.str("action")) }.getOrNull()
            ?: return json(400) { put("error", "未知命令") }
        if (action !in WHITELIST) return json(403) { put("error", "命令不在白名单") }
        val args = (root["args"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
        val result = dispatch(Command(action = action, source = CommandSource.REMOTE, args = args))
            ?: return json(200) { put("commandId", commandId); put("status", CommandStatus.FAILED.name); put("message", "播放服务未运行") }
        return json(200) {
            put("commandId", commandId); put("status", result.status.name); put("message", result.message)
            result.undoToken?.let { put("undoToken", it) }
        }
    }

    /** 撤销网页上最近一条可撤销命令（首页 snackbar「撤销」同一入口）。 */
    private suspend fun optionsCommand(root: JsonObject): Response {
        if (!authorize(root)) return json(401) { put("error", "未配对") }
        val o = options?.invoke() ?: return json(404) { put("error", "not found") }
        return json(200) {
            put("stages", buildJsonArray { o.stages.forEach { add(buildJsonObject { put("key", it.first); put("name", it.second) }) } })
            put("plans", buildJsonArray { o.plans.forEach { add(buildJsonObject { put("key", it.first); put("name", it.second) }) } })
            put("voices", buildJsonArray { o.voices.forEach { add(buildJsonObject { put("key", it.first); put("name", it.second) }) } })
        }
    }

    private suspend fun undoCommand(root: JsonObject): Response {
        if (!authorize(root)) return json(401) { put("error", "未配对或令牌已失效") }
        val token = root.str("undoToken")
        if (token.isEmpty()) return json(400) { put("error", "缺少 undoToken") }
        val u = undo ?: return json(404) { put("error", "此主机不支持撤销") }
        if (!admit()) return json(429) { put("error", "操作太频繁") }
        val result = u(token)
            ?: return json(200) { put("status", CommandStatus.FAILED.name); put("message", "这条命令已经不能撤销了（过期或已撤销）") }
        return json(200) { put("status", result.status.name); put("message", result.message) }
    }

    /** 副机「解除配对」：把自己的令牌从主机删掉（只删这一个，别的副机不受影响）。 */
    private suspend fun unpair(root: JsonObject): Response {
        if (!authorize(root)) return json(401) { put("error", "未配对或令牌已失效") }
        tokens.remove(sha256(root.str("token")))
        return json(200) { put("ok", true) }
    }

    /** 文本指令：副机本地转写后只发意图文本，主机用同一解析器执行。 */
    private suspend fun text(root: JsonObject): Response {
        if (!authorize(root)) return json(401) { put("error", "未配对或令牌已失效") }
        val t = root.str("text").trim()
        if (t.isEmpty()) return json(400) { put("error", "缺少 text") }
        val o = parseText(t, CommandSource.REMOTE)
        if (o.needsConfirm || o.commands.isEmpty()) return json(200) { put("status", CommandStatus.NEED_CONFIRM.name); put("message", o.message) }
        // 文本指令派发前同样过白名单（与 /api/command 一致）：解析器将来新增动作也不会绕过（12-22 第五轮审计）
        val allowed = o.commands.filter { it.action in WHITELIST }
        if (allowed.isEmpty()) return json(403) { put("error", "命令不在白名单") }
        if (!admit()) return json(429) { put("error", "操作太频繁") }
        val results = allowed.map { dispatch(it) }
        if (results.all { it == null }) return json(200) { put("status", CommandStatus.FAILED.name); put("message", "播放服务未运行") }
        val last = results.lastOrNull { it != null }
        return json(200) { put("status", last!!.status.name); put("message", last.message); put("count", results.size) }
    }

    /** 三条会派发命令的 POST 接口（command / text / undo）共用一把限速：CAS 自旋，并发请求也只有一个能挤进 300 ms 窗口。 */
    private fun admit(): Boolean {
        while (true) {
            val now = clock()
            val last = lastCommandAt.get()
            if (now - last < MIN_COMMAND_INTERVAL_MS) return false
            if (lastCommandAt.compareAndSet(last, now)) return true
        }
    }

    /** 最近一次请求的来源 IP：鉴权/配对失败只记 IP 与次数，不记令牌与配对码（第九轮审计） */
    @Volatile private var lastClientIp: String = ""

    private suspend fun authorize(root: JsonObject): Boolean {
        val token = root.str("token")
        val ok = token.isNotEmpty() && tokens.contains(sha256(token))
        if (!ok) com.yousheng.live.core.data.RunLog.add("REMOTE", "鉴权失败：令牌无效", mapOf("ip" to lastClientIp))
        return ok
    }

    private fun json(code: Int, block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = Response(code, buildJsonObject(block).toString())

    // —— 套接字层：最小 HTTP/1.1 解析（只读请求行、头、Content-Length 正文） ——
    private suspend fun serve(client: Socket) {
        lastClientIp = try { client.inetAddress?.hostAddress.orEmpty() } catch (_: Exception) { "" }
        try {
            val raw = java.io.BufferedInputStream(client.getInputStream(), 8 * 1024)
            val out = client.getOutputStream()
            // 整个请求（头 + 正文）必须在 HEAD_DEADLINE_MS 内读完：半截请求（慢速连接）不能长期占着线程
            val deadline = clock() + HEAD_DEADLINE_MS
            val requestLine = readHttpLine(raw, client, deadline) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            var contentLength = 0
            var headBytes = requestLine.length
            var lines = 0
            while (true) {
                val line = readHttpLine(raw, client, deadline) ?: break
                headBytes += line.length
                if (++lines > MAX_HEADER_LINES || headBytes > MAX_HEAD_BYTES) { write(out, json(431) { put("error", "请求头过大") }); return }
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0 && line.substring(0, idx).equals("Content-Length", true)) contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
            }
            if (contentLength > MAX_BODY) { write(out, json(413) { put("error", "请求体过大") }); return }
            // 正文按字节读满再按 UTF-8 解码：中文一个字 3 字节，按字符数去读会少算、再读一次就阻塞到超时（12-22 第五轮审计：网页文字指令全没反应）
            val bodyBytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                client.soTimeout = (deadline - clock()).toInt().coerceAtLeast(1)
                val n = raw.read(bodyBytes, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            val body = String(bodyBytes, 0, read, Charsets.UTF_8)
            val path = parts[1].substringBefore('?')
            write(out, handle(parts[0], path, body))
        } catch (e: Exception) {
            lastError.value = e.message
        } finally {
            try { client.close() } catch (_: IOException) {}
        }
    }

    /** 读一行（以 \n 结束，去掉 \r）；连接关闭返回 null；单行超过 MAX_LINE_BYTES 抛错。 */
    private fun readHttpLine(input: java.io.InputStream, client: Socket, deadline: Long): String? {
        val buf = java.io.ByteArrayOutputStream(256)
        while (buf.size() <= MAX_LINE_BYTES) {
            client.soTimeout = (deadline - clock()).toInt().coerceAtLeast(1)
            val c = input.read()
            if (c < 0) return if (buf.size() == 0) null else String(buf.toByteArray(), Charsets.UTF_8)
            if (c == '\n'.code) return String(buf.toByteArray(), Charsets.UTF_8).removeSuffix("\r")
            buf.write(c)
        }
        throw IOException("请求行过长")
    }

    private fun write(out: java.io.OutputStream, resp: Response) {
        val bytes = resp.body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 " + resp.code + " " + reason(resp.code) + "\r\nContent-Type: " + resp.contentType + "\r\nContent-Length: " + bytes.size +
            "\r\nCache-Control: no-store\r\nX-Frame-Options: DENY\r\nContent-Security-Policy: frame-ancestors 'none'\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8)); out.write(bytes); out.flush()
    }

    private fun reason(code: Int) = when (code) { 200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 429 -> "Too Many Requests"; 413 -> "Payload Too Large"; 431 -> "Request Header Fields Too Large"; else -> "Error" }

    companion object {
        const val DEFAULT_PORT = 8765
        const val PAIRING_TTL_MS = 5 * 60_000L
        const val MIN_COMMAND_INTERVAL_MS = 300L
        const val MAX_SEEN = 200
        const val MAX_BODY = 16 * 1024
        const val MAX_HEAD_BYTES = 8 * 1024
        const val MAX_HEADER_LINES = 100
        const val MAX_LINE_BYTES = 4 * 1024
        const val HEAD_DEADLINE_MS = 10_000L
        private val SECURE_RANDOM = java.security.SecureRandom()
        /** 白名单：F-20 全部对外动作；分发器内部撤销动作不对副机开放。 */
        val WHITELIST = CommandAction.entries - setOf(CommandAction.SET_FAVORITE, CommandAction.UNBLOCK)

        fun sha256(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        /** 本机局域网 IPv4（site-local，排除回环；192.168.43.x 是本机开热点时的主机地址，作兜底）；取不到返回 null。 */
        fun localAddress(): String? = try {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.asSequence() }
                .filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
                .sortedBy { val a = it.hostAddress.orEmpty(); if (a.startsWith("192.168.43.")) 2 else if (a.startsWith("192.168.")) 0 else 1 }
                .firstOrNull()?.hostAddress
        } catch (_: Exception) { null }

        private fun JsonObject.str(key: String) = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
    }
}

/** 副机页面：配对码换令牌（存 localStorage），按钮/文本指令走 /api/command 与 /api/text；可选浏览器语音识别只上传转写文本。 */
private const val PAGE = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#0E0E10"><meta name="color-scheme" content="dark"><title>有声小筑遥控</title>
<style>
:root{--bg:#0E0E10;--surface:#19191C;--surface2:#242428;--text:#F2EFE9;--muted:#A19C93;--line:rgba(255,255,255,.08);--gold:#C9A86A;--gold2:#E8B86B;--ink:#17140E;--red:#D9635B;--r:14px}
*{box-sizing:border-box}
html,body{margin:0;background:var(--bg);color:var(--text);font-family:system-ui,-apple-system,"PingFang SC","Noto Sans CJK SC",sans-serif;font-size:16px;line-height:1.45;-webkit-text-size-adjust:100%}
body{padding:14px 16px calc(16px + env(safe-area-inset-bottom));padding-top:calc(14px + env(safe-area-inset-top))}
h1{font-family:"Songti SC","Noto Serif CJK SC","Source Han Serif SC",serif;font-size:22px;font-weight:600;letter-spacing:.04em;margin:0 0 4px}
.sub{color:var(--muted);font-size:13px;margin-bottom:14px}
h2{font-size:12px;font-weight:600;letter-spacing:.14em;color:var(--muted);margin:18px 0 8px}
h2::before{content:"";display:inline-block;width:3px;height:12px;background:var(--gold);border-radius:2px;margin-right:8px;vertical-align:-1px}
.grid{display:grid;gap:8px}
.g2{grid-template-columns:1fr 1fr}.g3{grid-template-columns:repeat(3,1fr)}
button{font:inherit;font-size:16px;color:var(--text);background:var(--surface2);border:1px solid var(--line);border-radius:var(--r);min-height:48px;padding:10px 8px;display:inline-flex;align-items:center;justify-content:center;gap:6px;cursor:pointer;-webkit-tap-highlight-color:transparent;user-select:none}
button:active{filter:brightness(1.18)}
button.primary{background:var(--gold);color:var(--ink);border-color:transparent;font-weight:600}
button.ghost{background:transparent}
button.red{color:#fff;background:var(--red);border-color:transparent}
button.ghost.red{background:transparent;border-color:rgba(217,99,91,.55);color:#F3B9B4}
button.ghost.red svg{stroke:#F3B9B4}
button.loud{min-height:58px;font-size:17px}
button svg{width:18px;height:18px;flex:none}
button span small{display:block;font-size:11px;color:var(--muted);font-weight:400;line-height:1.2}
button.primary svg{stroke:var(--ink)}
button.red svg{stroke:#fff}
.wrap{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
input,select{font:inherit;font-size:16px;color:var(--text);background:var(--surface);border:1px solid var(--line);border-radius:var(--r);min-height:48px;padding:10px 14px;width:100%;min-width:0;outline:none}
input:focus,select:focus{border-color:var(--gold)}
input::placeholder{color:var(--muted);opacity:.9}
.card input::placeholder{letter-spacing:normal;text-indent:0}
#msg:empty{display:none}
select{appearance:none;-webkit-appearance:none;padding-right:36px;background-image:url("data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='%23A19C93' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'><polyline points='6 9 12 15 18 9'/></svg>");background-repeat:no-repeat;background-position:right 12px center;background-size:18px}
.row{display:flex;gap:8px;align-items:stretch}
.row input{flex:1}
.row .btn-exec{flex:none;min-width:72px;background:var(--gold);color:var(--ink);border-color:transparent;font-weight:600}
.stack{display:grid;gap:8px}
#msg{margin-top:12px;padding:10px 12px;border-radius:var(--r);background:var(--surface);border:1px solid var(--line);min-height:44px;font-size:14px;color:var(--text);display:flex;gap:10px;align-items:center;justify-content:space-between;word-break:break-word}
#msg span{flex:1;min-width:0}
#msg.err{border-color:rgba(217,99,91,.5);color:#F3B9B4}
#msg .undo{flex:none;background:transparent;border-color:var(--gold);color:var(--gold);min-height:36px;padding:4px 12px;font-size:14px}
.foot{display:flex;gap:8px;margin-top:14px}
.foot button{flex:1}
.foot button.muted{color:var(--muted)}
.card{background:var(--surface);border:1px solid var(--line);border-radius:18px;padding:22px 20px;margin-top:24px}
.card input{font-size:26px;letter-spacing:.5em;text-align:center;text-indent:.5em;height:60px;margin:12px 0 10px;font-variant-numeric:tabular-nums}
.card .hint{color:var(--muted);font-size:13px}
.card #msg{margin-top:10px}
.busy button,.busy select,.busy input{opacity:.55;pointer-events:none}
</style></head><body>
<div id="pair"><h1>有声小筑遥控</h1><div class="sub">副机遥控 · 直播时从另一台手机发指令</div>
<div class="card"><div class="hint">输入主机「遥控配对」页显示的 6 位配对码（5 分钟内有效）</div>
<input id="code" inputmode="numeric" pattern="[0-9]*" maxlength="6" placeholder="配对码" autocomplete="one-time-code">
<div class="row"><button class="primary loud" style="flex:1" onclick="pair()">配对</button></div>
<div id="msg" style="display:none"><span id="msgText"></span></div></div></div>
<div id="main" style="display:none">
<h1>有声小筑遥控</h1><div class="sub" id="status">已配对 · 指令经主机「遥控配对」开关转发</div>
<h2>播讲</h2>
<div class="grid g3">
<button class="primary" onclick="cmd('PAUSE')"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><line x1="8" y1="5" x2="8" y2="19"/><line x1="16" y1="5" x2="16" y2="19"/></svg>暂停</button>
<button class="primary" onclick="cmd('RESUME')"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round"><polygon points="7 4 20 12 7 20 7 4"/></svg>继续</button>
<button class="primary" onclick="cmd('SKIP_ITEM')"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round"><polygon points="4 4 14 12 4 20 4 4"/><line x1="18" y1="5" x2="18" y2="19" stroke-linecap="round"/></svg>下一条</button>
</div>
<div class="grid" style="margin-top:8px"><button class="primary loud" onclick="cmd('HUMAN_TAKEOVER')"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0"/><line x1="12" y1="18" x2="12" y2="21"/></svg>我要说话（接管）</button></div>
<h2>底乐与人声</h2>
<div class="grid g2">
<button onclick="cmd('SET_VOLUME',{channel:'music',delta:'-10'})"><span class="wrap">音乐小一点</span></button>
<button onclick="cmd('SET_VOLUME',{channel:'music',delta:'+10'})"><span class="wrap">音乐大一点</span></button>
<button onclick="cmd('SET_VOLUME',{channel:'voice',delta:'-10'})"><span class="wrap">人声小一点</span></button>
<button onclick="cmd('SET_VOLUME',{channel:'voice',delta:'+10'})"><span class="wrap">人声大一点</span></button>
</div>
<h2>临场</h2>
<div class="grid g2">
<button onclick="cmd('MUSIC_ONLY',{minutes:'5'})"><span class="wrap">只听音乐 5 分钟</span></button>
<button onclick="cmd('SILENCE',{minutes:'2'})"><span class="wrap">安静 2 分钟</span></button>
<button onclick="cmd('FAVORITE_CURRENT',{value:'true'})">收藏这条</button>
<button onclick="cmd('FAVORITE_CURRENT',{value:'false'})">取消收藏</button>
</div>
<div class="grid g2" style="margin-top:8px">
<button class="ghost red" onclick="cmd('BLOCK_CURRENT')">不再播放这条</button>
<button class="red" onclick="cmd('STOP')">停止播讲</button>
</div>
<h2>内容</h2>
<div class="grid g2">
<button onclick="cmd('REFRESH',{mode:'light'})">焕新</button>
<button onclick="cmd('CANCEL_REFRESH')">取消焕新</button>
<button onclick="cmd('SET_AUTOGEN',{value:'true'})">自动补货 开</button>
<button onclick="cmd('SET_AUTOGEN',{value:'false'})">自动补货 关</button>
</div>
<h2>切换</h2>
<div class="stack" id="optRows" style="display:none">
<select id="selStage" onchange="pick('SET_STAGE',{stage:this.value},this)"><option value="">直播阶段…</option></select>
<select id="selPlan" onchange="pick('SET_PRESET',{id:this.value},this)"><option value="">切方案…</option></select>
<select id="selVoice" onchange="pick('SET_VOICE',{id:this.value},this)"><option value="">换音色…</option></select>
</div>
<h2>文字指令</h2>
<div class="row"><input id="text" placeholder="如：音乐小一点、来两条冷笑话、换成开心茶馆" enterkeyhint="send"><button class="btn-exec" onclick="sendText()">执行</button></div>
<div id="msg" style="display:none"><span id="msgText"></span><button id="undoBtn" class="undo" style="display:none" onclick="undoCmd()">撤销上一步</button></div>
<div class="foot">
<button class="muted" onclick="speak()" id="mic"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0"/><line x1="12" y1="18" x2="12" y2="21"/></svg><span>说话<small>浏览器识别</small></span></button>
<button class="muted" onclick="forget()">解除配对</button>
</div>
</div>
<script>
var tok=localStorage.getItem('ys_token')||'';
function show(m,isErr){var e=document.getElementById('msg');var s=document.getElementById('msgText');if(s)s.textContent=m;else e.textContent=m;e.classList.toggle('err',!!isErr);e.style.display=m?'flex':'none'}
function offline(){show('连不上主机：请确认两台手机在同一 Wi-Fi，且主机「遥控配对」开关是打开的',true)}
function busy(b){document.body.classList.toggle('busy',!!b)}
function pair(){var c=document.getElementById('code').value.trim();fetch('/api/pair',{method:'POST',body:JSON.stringify({code:c,device:navigator.userAgent.slice(0,40)})}).then(function(r){return r.json()}).then(function(j){if(j.token){tok=j.token;localStorage.setItem('ys_token',tok);enter();show('配对成功')}else show(j.error||'配对失败',true)}).catch(offline)}
function enter(){document.getElementById('pair').style.display=tok?'none':'block';document.getElementById('main').style.display=tok?'block':'none';if(tok)loadOptions()}
var lastUndo='';
function refreshUndo(){var b=document.getElementById('undoBtn');if(b)b.style.display=lastUndo?'inline-flex':'none'}

function post(path,obj){obj.token=tok;busy(true);return fetch(path,{method:'POST',body:JSON.stringify(obj)}).then(function(r){return r.json()}).then(function(j){if(j.error==='未配对或令牌已失效'){tok='';localStorage.removeItem('ys_token');enter()}if(j.undoToken){lastUndo=j.undoToken}else if(j.status==='APPLIED'){lastUndo=''}refreshUndo();show(j.message||j.error||(j.status?''+j.status:''),j.status==='FAILED'||!!j.error&&!!j.error.match&&j.error.match(/未配对|频繁|白名单|未知/));return j}).catch(function(){offline();return null}).then(function(j){busy(false);return j})}
function cmd(action,args){post('/api/command',{commandId:String(Date.now())+Math.random().toString(36).slice(2,6),action:action,args:args||{}})}
function undoCmd(){if(!lastUndo)return;var t=lastUndo;lastUndo='';refreshUndo();post('/api/undo',{undoToken:t})}
function pick(a,args,sel){cmd(a,args);if(sel)sel.selectedIndex=0}
function loadOptions(){fetch('/api/options',{method:'POST',body:JSON.stringify({token:tok})}).then(function(r){return r.json()}).then(function(j){if(!j.stages)return;document.getElementById('optRows').style.display='grid';fill('selStage',j.stages);fill('selPlan',j.plans);fill('selVoice',j.voices)}).catch(function(){show('选项加载失败，下拉暂不可用；点一下任意按钮重试',true)})}
function fill(id,list){var s=document.getElementById(id);(list||[]).forEach(function(o){var e=document.createElement('option');e.value=o.key;e.textContent=o.name;s.appendChild(e)})}
function sendText(){var t=document.getElementById('text').value.trim();if(!t)return;post('/api/text',{text:t}).then(function(j){if(j&&j.status!=='FAILED'&&j.status!=='NEED_CONFIRM')document.getElementById('text').value='';document.getElementById('text').blur()})}
function speak(){var SR=window.webkitSpeechRecognition||window.SpeechRecognition;if(!SR){show('此浏览器不支持语音识别，请用 Chrome 或直接输入文字',true);return}var r=new SR();r.lang='zh-CN';r.interimResults=false;show('正在听…');r.onresult=function(e){var t=e.results[0][0].transcript;document.getElementById('text').value=t;post('/api/text',{text:t})};r.onerror=function(e){show('识别失败：'+e.error,true)};r.start()}
function forget(){var t=tok;tok='';localStorage.removeItem('ys_token');enter();if(t)fetch('/api/unpair',{method:'POST',body:JSON.stringify({token:t})}).catch(function(){})}
document.getElementById('text').addEventListener('keydown',function(e){if(e.key==='Enter'){e.preventDefault();sendText()}});
document.getElementById('code').addEventListener('keydown',function(e){if(e.key==='Enter'){e.preventDefault();pair()}});
enter()
</script></body></html>
"""