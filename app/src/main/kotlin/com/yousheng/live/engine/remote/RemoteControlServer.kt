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
            val deadline = System.currentTimeMillis() + HEAD_DEADLINE_MS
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
                client.soTimeout = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(1)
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
            client.soTimeout = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(1)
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
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>有声小筑遥控</title>
<style>
body{font-family:system-ui,sans-serif;margin:0;padding:12px;background:#f7f5ef;color:#30473a}
h1{font-size:18px;margin:8px 0}.grid{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;margin:8px 0}
button{padding:14px 6px;font-size:15px;border:0;border-radius:10px;background:#42664f;color:#fff}
button.sec{background:#e3e8df;color:#30473a}button.red{background:#a3452f}
input{font-size:16px;padding:10px;border-radius:8px;border:1px solid #c9c5b8;box-sizing:border-box;width:100%}
.row{display:flex;gap:8px;margin:8px 0}.row input{flex:1}
#msg{padding:8px;border-radius:8px;background:#e9ecdf;min-height:1.4em;font-size:14px;word-break:break-all}
.small{font-size:12px;color:#6b7a6e}
.busy button,.busy select,.busy input{opacity:.55;pointer-events:none}
</style></head><body>
<h1>有声小筑遥控</h1>
<div id="pair"><div class="small">输入主机「遥控配对」页显示的 6 位配对码（5 分钟内有效）</div>
<div class="row"><input id="code" inputmode="numeric" maxlength="6" placeholder="配对码"><button onclick="pair()">配对</button></div></div>
<div id="main" style="display:none">
<div class="grid">
<button onclick="cmd('PAUSE')">暂停</button><button onclick="cmd('RESUME')">继续</button><button onclick="cmd('SKIP_ITEM')">下一条</button>
<button onclick="cmd('HUMAN_TAKEOVER')">我来说</button><button class="sec" onclick="cmd('MUSIC_ONLY',{minutes:'5'})">只听音乐</button><button class="sec" onclick="cmd('SILENCE',{minutes:'2'})">安静 2 分</button>
<button class="sec" onclick="cmd('SET_VOLUME',{channel:'music',delta:'-10'})">音乐小</button><button class="sec" onclick="cmd('SET_VOLUME',{channel:'music',delta:'+10'})">音乐大</button><button class="sec" onclick="cmd('SET_VOLUME',{channel:'voice',delta:'+10'})">人声大</button>
<button class="sec" onclick="cmd('SET_VOLUME',{channel:'voice',delta:'-10'})">人声小</button><button class="sec" onclick="cmd('FAVORITE_CURRENT',{value:'true'})">收藏</button><button class="sec" onclick="cmd('FAVORITE_CURRENT',{value:'false'})">取消收藏</button>
<button onclick="cmd('REFRESH',{mode:'light'})">焕新</button><button class="sec" onclick="cmd('CANCEL_REFRESH')">取消焕新</button><button class="red" onclick="cmd('BLOCK_CURRENT')">不再播放</button>
<button class="sec" onclick="cmd('SET_AUTOGEN',{value:'true'})">自动补货开</button><button class="sec" onclick="cmd('SET_AUTOGEN',{value:'false'})">自动补货关</button><button class="red" onclick="cmd('STOP')">停止</button>
</div>
<div class="row"><button class="sec" onclick="undoCmd()" id="undoBtn" style="display:none">撤销上一步</button></div>
<div class="row" id="optRows" style="display:none">
<select id="selStage" style="flex:1" onchange="pick('SET_STAGE',{stage:this.value},this)"><option value="">直播阶段…</option></select>
<select id="selPlan" style="flex:1" onchange="pick('SET_PRESET',{id:this.value},this)"><option value="">切方案…</option></select>
<select id="selVoice" style="flex:1" onchange="pick('SET_VOICE',{id:this.value},this)"><option value="">换音色…</option></select>
</div>
<div class="row"><input id="text" placeholder="指令：音乐小一点 / 来两条冷笑话 / 换成开心茶馆"><button onclick="sendText()">执行</button></div>
<div class="row"><button class="sec" onclick="speak()" id="mic">🎤 说话（浏览器识别）</button><button class="sec" onclick="forget()">解除配对</button></div>
<div id="msg"></div>
</div>
<script>
var tok=localStorage.getItem('ys_token')||'';
function show(m,isErr){var e=document.getElementById('msg');e.textContent=m;e.style.background=isErr?'#f3ddd6':'#e9ecdf'}
function offline(){show('连不上主机：请确认两台手机在同一 Wi-Fi，且主机「遥控配对」开关是打开的',true)}
function busy(b){document.body.classList.toggle('busy',!!b)}
function pair(){var c=document.getElementById('code').value.trim();fetch('/api/pair',{method:'POST',body:JSON.stringify({code:c,device:navigator.userAgent.slice(0,40)})}).then(function(r){return r.json()}).then(function(j){if(j.token){tok=j.token;localStorage.setItem('ys_token',tok);enter();show('配对成功')}else show(j.error||'配对失败',true)}).catch(offline)}
function enter(){document.getElementById('pair').style.display=tok?'none':'block';document.getElementById('main').style.display=tok?'block':'none';if(tok)loadOptions()}
var lastUndo='';function refreshUndo(){var b=document.getElementById('undoBtn');b.style.display=lastUndo?'block':'none'}
function post(path,obj){obj.token=tok;busy(true);return fetch(path,{method:'POST',body:JSON.stringify(obj)}).then(function(r){return r.json()}).then(function(j){if(j.error==='未配对或令牌已失效'){tok='';localStorage.removeItem('ys_token');enter()}if(j.undoToken){lastUndo=j.undoToken;refreshUndo()}show(j.message||j.error||(j.status?''+j.status:''),j.status==='FAILED'||!!j.error&&!!j.error.match&&j.error.match(/未配对|频繁|白名单|未知/));return j}).catch(function(){offline();return null}).then(function(j){busy(false);return j})}
function cmd(action,args){post('/api/command',{commandId:String(Date.now())+Math.random().toString(36).slice(2,6),action:action,args:args||{}})}
function undoCmd(){if(!lastUndo)return;var t=lastUndo;lastUndo='';refreshUndo();post('/api/undo',{undoToken:t})}
function pick(a,args,sel){cmd(a,args);if(sel)sel.selectedIndex=0}
function loadOptions(){fetch('/api/options',{method:'POST',body:JSON.stringify({token:tok})}).then(function(r){return r.json()}).then(function(j){if(!j.stages)return;document.getElementById('optRows').style.display='flex';fill('selStage',j.stages);fill('selPlan',j.plans);fill('selVoice',j.voices)}).catch(function(){show('选项加载失败，下拉暂不可用；点一下任意按钮重试',true)})}
function fill(id,list){var s=document.getElementById(id);(list||[]).forEach(function(o){var e=document.createElement('option');e.value=o.key;e.textContent=o.name;s.appendChild(e)})}
function sendText(){var t=document.getElementById('text').value.trim();if(!t)return;post('/api/text',{text:t}).then(function(j){if(j&&j.status!=='FAILED'&&j.status!=='NEED_CONFIRM')document.getElementById('text').value=''})}
function speak(){var SR=window.webkitSpeechRecognition||window.SpeechRecognition;if(!SR){show('此浏览器不支持语音识别，请用 Chrome 或直接输入文字',true);return}var r=new SR();r.lang='zh-CN';r.interimResults=false;show('正在听…');r.onresult=function(e){var t=e.results[0][0].transcript;document.getElementById('text').value=t;post('/api/text',{text:t})};r.onerror=function(e){show('识别失败：'+e.error,true)};r.start()}
function forget(){var t=tok;tok='';localStorage.removeItem('ys_token');enter();if(t)fetch('/api/unpair',{method:'POST',body:JSON.stringify({token:t})}).catch(function(){})}
enter()
</script></body></html>"""