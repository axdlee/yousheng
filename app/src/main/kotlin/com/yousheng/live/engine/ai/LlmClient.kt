package com.yousheng.live.engine.ai

import com.yousheng.live.core.model.AiCallLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** F-12 Provider 配置。baseUrl/model 为空视为未配置；apiKey 由 SettingsRepository 加密保存，这里只持明文内存副本。 */
/** 诊断日志出口：App 启动时接到 logcat YS/AI；JVM 单测不设置则静默 */
object AiLog {
    @Volatile var sink: ((String) -> Unit)? = null
    fun log(msg: String) { sink?.invoke(msg) }
}

data class LlmConfig(
    val baseUrl: String = "",
    val path: String = "/v1/chat/completions",
    /** 接口格式：决定请求体与响应解析；预设只是帮用户填地址与模型名 */
    val protocol: LlmProtocol = LlmProtocol.OPENAI,
    /** 匹配到的服务商预设 id（LlmProviders.CUSTOM = 自定义），只用于 UI 回显 */
    val providerId: String = "",
    val headers: Map<String, String> = emptyMap(),
    val model: String = "",
    val lightModel: String = "",
    val fallbackModel: String = "",
    val apiKey: String = "",
    val temperature: Float = 0.7f,
    /** 2026-12-20 用户要求：默认 ≥20480（长稿/多条批量不被 max_tokens 截断） */
    val maxOutputTokens: Int = 20480,
    /** 2026-12-20 用户要求：默认 ≥120 s（云端长稿生成常超 60 s） */
    val timeoutSec: Int = 120,
    val concurrency: Int = 1,
    /** 每日 token 上限：2026-12-22 用户要求默认 2000 万；≤0 不限 */
    val dailyTokenLimit: Long = 20_000_000,
) {
    val isConfigured: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank()
    fun endpoint(): String = baseUrl.trimEnd('/') + (if (path.startsWith("/")) path else "/" + path)
}

data class LlmReply(val content: String, val model: String, val promptTokens: Int, val completionTokens: Int, val latencyMs: Long, /** finish_reason / stop_reason：length|max_tokens = 被 max_tokens 截断；stop|end_turn|空 = 正常结束 */ val finish: String = "")

/** httpCode 非空表示服务端返回了状态码；retryable=false（4xx 配置类错误）时调用方不得重试。 */
class LlmException(message: String, val httpCode: Int? = null, val retryable: Boolean = false, /** 输出被 max_tokens 截断：重试时应放大上限 */ val truncated: Boolean = false, /** 429 时服务端要求的等待（Retry-After，毫秒）；有就按它等，没有才走指数退避 */ val retryAfterMs: Long? = null) : Exception(message)

/** 可替换的 HTTP 层，便于单测用假服务端验证退避与备用模型切换。 */
interface HttpTransport {
    data class Response(val code: Int, val body: String, /** 响应头（键小写）：429 的 Retry-After 从这里读；假实现可不填 */ val headers: Map<String, String> = emptyMap())
    fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): Response
    /**
     * 流式 POST（SSE）：连接最多等 connectMs，两段数据之间最多等 stallMs（服务端卡住不发字就按超时失败，而不是把整段时间当一次读超时）；
     * 每读到一行回传 onLine。不支持的实现退回一次性 post，调用方按普通 JSON 解析。
     */
    fun postStream(url: String, headers: Map<String, String>, body: String, connectMs: Int, stallMs: Int, onLine: (String) -> Unit): Response = post(url, headers, body, connectMs + stallMs)
    /** 拉模型列表用；不需要的假实现可不覆写 */
    fun get(url: String, headers: Map<String, String>, timeoutMs: Int): Response = throw UnsupportedOperationException("GET not supported")
}

class UrlHttpTransport : HttpTransport {
    override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpTransport.Response = send("POST", url, headers, body, timeoutMs, timeoutMs, null)
    override fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpTransport.Response = send("GET", url, headers, null, timeoutMs, timeoutMs, null)
    override fun postStream(url: String, headers: Map<String, String>, body: String, connectMs: Int, stallMs: Int, onLine: (String) -> Unit): HttpTransport.Response = send("POST", url, headers, body, connectMs, stallMs, onLine)

    private fun send(method: String, url: String, headers: Map<String, String>, body: String?, connectMs: Int, readMs: Int, onLine: ((String) -> Unit)?): HttpTransport.Response {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectMs
            readTimeout = readMs
            doOutput = body != null
            if (body != null) setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { r ->
                if (onLine == null) r.readText() else { val sb = StringBuilder(); while (true) { val line = r.readLine() ?: break; sb.append(line).append('\n'); onLine(line) }; sb.toString() }
            } ?: ""
            val headers = HashMap<String, String>()
            conn.headerFields?.forEach { (k, v) -> if (k != null) headers[k.lowercase()] = v.firstOrNull() ?: "" }
            return HttpTransport.Response(code, text, headers)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * OpenAI-compatible Chat Completions 最小客户端（HttpURLConnection，不引新依赖）。
 * - 4xx 配置错误立即失败；408/429/5xx/网络错误指数退避重试，仍失败切备用模型一次。
 * - 每次调用回传 AiCallLog（只含 tokens 与脱敏错误），由调用方落库做每日预算。
 */
class LlmClient(private val transport: HttpTransport = UrlHttpTransport(), private val backoffBaseMs: Long = 1000L) {
    /** 还在飞的请求放这里：不随调用方协程取消而等待，调用方可以先收尾（第十九轮） */
    private val orphanScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    /** 今日已用 token 查询：AppGraph 启动时接到 AiCallLogDao.tokensSince；JVM 单测不设置 = 不设预算闸门。 */
    @Volatile var usedToday: (suspend () -> Long)? = null

    /** 并发闸门：按 LlmConfig.concurrency（1–8）限制同时进行的云端请求数，改了并发数下一次调用立即生效。 */
    private val gateLock = Mutex()
    private var gate = Semaphore(1)
    private var gatePermits = 1

    private suspend fun <T> gated(config: LlmConfig, block: suspend () -> T): T {
        val n = config.concurrency.coerceIn(1, 8)
        val sem = gateLock.withLock {
            if (n != gatePermits) { gatePermits = n; gate = Semaphore(n) }
            gate
        }
        return sem.withPermit { block() }
    }

    /** 每日 token 上限（PRD F-12 / T06）：达到上限后不再发起新的生成请求；连接测试传 Long.MAX_VALUE 跳过。 */
    private suspend fun checkBudget(config: LlmConfig, purpose: String) {
        val limit = config.dailyTokenLimit
        val query = usedToday ?: return
        if (limit <= 0L || limit == Long.MAX_VALUE) return
        val used = runCatching { query() }.getOrNull() ?: return
        if (used >= limit) {
            AiLog.log("$purpose blocked: daily token limit reached used=$used limit=$limit")
            throw LlmException("今日 AI 用量已达上限（" + used + " / " + limit + " tokens）。到「AI 设置」调高每日 token 上限，或明天再用。", retryable = false)
        }
    }

    suspend fun chat(
        config: LlmConfig,
        messages: List<Pair<String, String>>,
        purpose: String,
        model: String? = null,
        maxOutputTokens: Int? = null,
        onCall: (AiCallLog) -> Unit = {},
    ): LlmReply {
        // 统一等待态：每次云端调用登记到 AiActivity，UI 据此显示「AI 正在工作」
        val op = AiActivity.begin(purpose)
        try {
            checkBudget(config, purpose)
            return gated(config) { chatRaw(config, messages, purpose, model, maxOutputTokens, onCall) }
        } finally { AiActivity.end(op) }
    }

    private suspend fun chatRaw(
        config: LlmConfig,
        messages: List<Pair<String, String>>,
        purpose: String,
        model: String? = null,
        maxOutputTokens: Int? = null,
        onCall: (AiCallLog) -> Unit = {},
    ): LlmReply = withContext(Dispatchers.IO) {
        // 调用方被取消（通知栏「全部取消」）时 await 立刻返回，还在飞的请求在后台等它自己结束、结果丢弃
        val caller = coroutineContext[Job]
        // 轻量模型（AI 设置可选）：只接短任务（选题/栏目规则/档案整理等）；节目稿生成、改写等重任务始终用主模型
        var useModel = model?.takeIf { it.isNotBlank() }
            ?: if (purpose in LIGHT_PURPOSES && config.lightModel.isNotBlank()) config.lightModel else config.model
        var maxTokens = maxOutputTokens ?: config.maxOutputTokens
        var attempt = 0
        var reply: LlmReply? = null
        var failure: LlmException? = null
        while (reply == null && failure == null) {
            attempt++
            ensureActive()
            val t0 = System.currentTimeMillis()
            try {
                val r = requestAwait(config, messages, useModel, t0, maxTokens, caller)
                onCall(AiCallLog(at = System.currentTimeMillis(), model = useModel, purpose = purpose, promptTokens = r.promptTokens, completionTokens = r.completionTokens, latencyMs = r.latencyMs, ok = true))
                AiLog.log("$purpose ok model=$useModel ${r.latencyMs}ms in=${r.promptTokens} out=${r.completionTokens} attempt=$attempt")
                reply = r
            } catch (e: LlmException) {
                onCall(AiCallLog(at = System.currentTimeMillis(), model = useModel, purpose = purpose, promptTokens = 0, completionTokens = 0, latencyMs = System.currentTimeMillis() - t0, ok = false, error = redact(e.message)))
                AiLog.log("$purpose fail model=$useModel ${redact(e.message)} attempt=$attempt retryable=${e.retryable}")
                ensureActive() // 取消造成的中断不是网络故障，不要再退避重试
                if (!e.retryable) { failure = e; break }
                // 被 max_tokens 截断（GLM 思考把额度用完、正文为空）：放大上限再试，而不是原样重跑三次
                if (e.truncated && maxTokens < 32_000) maxTokens = (maxTokens * 2).coerceAtMost(32_000)
                val canFallback = config.fallbackModel.isNotBlank() && useModel != config.fallbackModel
                if (attempt >= 3) {
                    if (canFallback) { useModel = config.fallbackModel; attempt = 0 } else { failure = e; break }
                } else delay(e.retryAfterMs?.coerceIn(0L, RETRY_AFTER_CAP_MS) ?: (backoffBaseMs shl (attempt - 1))) // 服务端说了等多久就按它等（封顶 60 s）
            }
        }
        failure?.let { throw it }
        reply!!
    }

    /**
     * 严格 JSON 提示 + 本地解析。真机 2026-12-20（glm-5.3-flash，3 条讲解稿 7630 token）偶发返回没闭合的 JSON，原先直接判失败。
     * 现在：先做截断修复（丢掉最后一个没写完的条目、闭合括号）；仍不行且是输出额度截断就翻倍额度重试，最多 3 次；全文落盘便于排查。
     */
    suspend fun chatJson(
        config: LlmConfig,
        system: String,
        user: String,
        purpose: String,
        model: String? = null,
        maxOutputTokens: Int? = null,
        onCall: (AiCallLog) -> Unit = {},
    ): JsonElement {
        val messages = listOf("system" to (system + "\n\n只输出一个完整的 JSON 对象（括号必须闭合），不要 Markdown 代码块，不要任何解释文字。篇幅不够时宁可少写几条，也要把 JSON 写完整。"), "user" to user)
        var tokens = maxOutputTokens
        var attempt = 0
        while (true) {
            attempt++
            val reply = chat(config, messages, purpose, model, tokens, onCall)
            parseJson(reply.content)?.let { return it }
            val salvaged = JsonSalvage.salvage(reply.content)
            // 流被掐断（无 finish_reason 且看着没写完）时 salvage 会丢掉最后一个字段却装成功：先按截断加 token 重试，到最后一次才接受修复
            val streamCut = reply.finish.isEmpty() && JsonSalvage.looksTruncated(reply.content)
            if (salvaged != null && (!streamCut || attempt >= 3)) {
                parseJson(salvaged)?.let {
                    AiLog.log(purpose + " JSON 未闭合，已截断修复：丢弃没写完的部分，保留 " + JsonSalvage.countItems(it) + " 条（原 " + reply.content.length + " 字，finish=" + reply.finish.ifBlank { "-" } + "）")
                    return it
                }
            }
            AiLog.log(purpose + " 非法JSON len=" + reply.content.length + " finish=" + reply.finish.ifBlank { "-" } + " head=" + redact(reply.content, config.apiKey).take(120) + " tail=" + redact(reply.content, config.apiKey).takeLast(160))
            LlmFailureSink.record(purpose, reply)
        // 只有模型明说写满了（length / max_tokens）或没给结束原因时才加 token 重试；说了 stop 却没闭合，重试也没用
        val cut = reply.finish == "length" || reply.finish == "max_tokens" || (reply.finish.isEmpty() && JsonSalvage.looksTruncated(reply.content))
            val cap = tokens ?: config.maxOutputTokens
            if (cut && attempt < 3 && cap < 32_000) {
                tokens = (cap * 2).coerceAtMost(32_000)
                AiLog.log(purpose + " 输出被截断，max_tokens 翻倍到 " + tokens + " 后重试 attempt=" + (attempt + 1))
                continue
            }
            throw LlmException("模型返回的不是有效 JSON（" + reply.content.length + " 字，finish=" + reply.finish.ifBlank { "-" } + "）：" + redact(reply.content, config.apiKey).take(120), retryable = false)
        }
    }

    /** 两种格式的鉴权头：OpenAI 用 Bearer，Anthropic 用 x-api-key + 版本号 */
    private fun authHeaders(config: LlmConfig): LinkedHashMap<String, String> {
        val h = LinkedHashMap<String, String>()
        when (config.protocol) {
            LlmProtocol.OPENAI -> if (config.apiKey.isNotBlank()) h["Authorization"] = "Bearer " + config.apiKey
            LlmProtocol.ANTHROPIC -> {
                if (config.apiKey.isNotBlank()) h["x-api-key"] = config.apiKey
                h["anthropic-version"] = "2023-06-01"
            }
        }
        return h
    }

    /** 阻塞请求放进无结构作用的协程：调用方被取消时这里立刻抛 CancellationException，请求线程自己跑完就退出 */
    private suspend fun requestAwait(config: LlmConfig, messages: List<Pair<String, String>>, model: String, t0: Long, maxTokens: Int, caller: Job?): LlmReply {
        val orphan = orphanScope.async { runCatching { request(config, messages, model, t0, maxTokens) { caller?.isCancelled == true } } }
        return try { orphan.await().getOrThrow() } catch (e: CancellationException) { orphan.cancel(); throw e }
    }

    private fun request(config: LlmConfig, messages: List<Pair<String, String>>, model: String, t0: Long, maxTokens: Int, cancelled: () -> Boolean = { false }): LlmReply {
        val headers = authHeaders(config)
        headers.putAll(config.headers)
        val body = when (config.protocol) {
            LlmProtocol.OPENAI -> openAiBody(config, messages, model, maxTokens)
            LlmProtocol.ANTHROPIC -> anthropicBody(config, messages, model, maxTokens)
        }
        headers["Accept"] = "text/event-stream"
        // 流式读取：服务端卡住不发字就按「两段数据之间超时」失败重试，不把整次调用押在一次读超时上
        // （真机 12-20 14:00：非流式 245 s 才报 timeout，重试 94 s 就成功——白等了 2 分半）
        val acc = StreamAccumulator(config.protocol, model, t0, maxTokens)
        val resp = try {
            // 第八轮审计：AI 设置的「超时」现在是两段数据之间的最长等待（30–300 s）；连接超时取它和 20 s 的较小值
            transport.postStream(config.endpoint(), headers, body, minOf(CONNECT_TIMEOUT_MS, config.timeoutSec * 1000), stallMsFor(config)) { line ->
                // 流式读到一半调用方取消了：主动断开，不用等服务端把剩下的字发完
                if (cancelled()) throw IOException("已取消")
                acc.onLine(line)
            }
        } catch (e: IOException) {
            if (isCleartextBlocked(e)) throw LlmException(CLEARTEXT_HINT, retryable = false)
            throw LlmException("网络错误：" + redact(e.message) + (if (acc.started) "（已收到 " + acc.chars + " 字后中断）" else ""), retryable = true)
        }
        if (resp.code !in 200..299) {
            val retryable = resp.code == 408 || resp.code == 429 || resp.code >= 500
            throw LlmException("HTTP " + resp.code + " " + redact(resp.body, config.apiKey) + retryAfterNote(resp), resp.code, retryable, retryAfterMs = retryAfterMs(resp))
        }
        // 服务端按 SSE 流式回了：用累加结果；否则（不支持 stream 的假服务端/网关）退回整段 JSON 解析
        acc.finish(resp.code)?.let { return it }
        val root = try { json.parseToJsonElement(resp.body).jsonObject } catch (e: Exception) {
            throw LlmException("响应不是 JSON", resp.code, retryable = true)
        }
        return when (config.protocol) {
            LlmProtocol.OPENAI -> parseOpenAi(root, resp.code, model, t0, maxTokens)
            LlmProtocol.ANTHROPIC -> parseAnthropic(root, resp.code, model, t0, maxTokens)
        }
    }

    private fun openAiBody(config: LlmConfig, messages: List<Pair<String, String>>, model: String, maxTokens: Int): String = buildJsonObject {
        put("model", model)
        put("temperature", config.temperature.toDouble())
        put("max_tokens", maxTokens)
        put("stream", true)
        // 用量统计随最后一个 chunk 回来（支持的服务商）；不支持就按字数估算，预算口径不至于记 0
        put("stream_options", buildJsonObject { put("include_usage", true) })
        // 智谱 GLM 默认带思考：长生成时 reasoning 会把 max_tokens 用光导致 content 为空（2026-12-19 模拟器复现 out=5400 正文空）；只对智谱域名关闭
        if (config.endpoint().contains("bigmodel.cn") || config.endpoint().contains("z.ai")) put("thinking", buildJsonObject { put("type", "disabled") })
        put("messages", buildJsonArray {
            messages.forEach { (role, content) -> add(buildJsonObject { put("role", role); put("content", content) }) }
        })
    }.toString()

    /** Anthropic Messages：system 提到顶层；只认 user/assistant，其他角色按 user，连续同角色合并成一条。 */
    private fun anthropicBody(config: LlmConfig, messages: List<Pair<String, String>>, model: String, maxTokens: Int): String = buildJsonObject {
        put("model", model)
        put("max_tokens", maxTokens)
        put("temperature", config.temperature.toDouble())
        put("stream", true)
        val system = messages.filter { it.first == "system" }.joinToString("\n\n") { it.second }
        if (system.isNotBlank()) put("system", system)
        val merged = ArrayList<Pair<String, StringBuilder>>()
        messages.filter { it.first != "system" }.forEach { (role, content) ->
            val r = if (role == "assistant") "assistant" else "user"
            val last = merged.lastOrNull()
            if (last != null && last.first == r) last.second.append("\n\n").append(content) else merged += r to StringBuilder(content)
        }
        put("messages", buildJsonArray { merged.forEach { (r, sb) -> add(buildJsonObject { put("role", r); put("content", sb.toString()) }) } })
    }.toString()

    /** 拉取服务商模型列表（用户 2026-12-20：能拉就别让用户手填模型名）。OpenAI 兼容：GET <base>/models；Anthropic：GET <base>/v1/models。 */
    suspend fun listModels(config: LlmConfig): List<String> = withContext(Dispatchers.IO) {
        val headers = authHeaders(config)
        headers.putAll(config.headers)
        val base = config.baseUrl.trim().trimEnd('/')
        val url = when (config.protocol) {
            LlmProtocol.OPENAI -> base + "/models"
            LlmProtocol.ANTHROPIC -> base + "/v1/models?limit=1000"
        }
        val resp = try {
            transport.get(url, headers, config.timeoutSec.coerceAtLeast(10) * 1000)
        } catch (e: IOException) {
            if (isCleartextBlocked(e)) throw LlmException(CLEARTEXT_HINT, retryable = false)
            throw LlmException("网络错误：" + redact(e.message), retryable = true)
        }
        if (resp.code !in 200..299) {
            throw LlmException("HTTP " + resp.code + " " + redact(resp.body, config.apiKey), resp.code, resp.code == 408 || resp.code == 429 || resp.code >= 500, retryAfterMs = retryAfterMs(resp))
        }
        // OpenAI / Anthropic 都是 {"data":[{"id":...}]}；个别服务商直接回数组
        val root = try { json.parseToJsonElement(resp.body) } catch (e: Exception) {
            throw LlmException("响应不是 JSON", resp.code, retryable = true)
        }
        val arr = (root as? JsonObject)?.get("data") as? JsonArray ?: root as? JsonArray
        val ids = arr.orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.get("id")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }?.takeIf { it.isNotBlank() }
        }.distinct().sorted()
        if (ids.isEmpty()) throw LlmException("服务商没有返回模型列表（可能不支持拉取，请手填模型名）", resp.code, retryable = false)
        ids
    }

    private fun parseOpenAi(root: JsonObject, code: Int, model: String, t0: Long, maxTokens: Int): LlmReply {
        val choice = root["choices"]?.jsonArray?.getOrNull(0)?.let { runCatching { it.jsonObject }.getOrNull() }
        val content = choice?.get("message")?.let { runCatching { it.jsonObject }.getOrNull() }?.get("content")
            ?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            ?: throw LlmException("响应缺少 choices[0].message.content", code, retryable = false)
        val finish = choice?.get("finish_reason")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: ""
        if (content.isBlank() && finish == "length") throw LlmException("输出被 max_tokens=$maxTokens 截断，模型没有写出正文（finish_reason=length）", code, retryable = true, truncated = true)
        val usage = runCatching { root["usage"]?.jsonObject }.getOrNull()
        fun tok(k: String) = usage?.get(k)?.let { runCatching { it.jsonPrimitive.content.toIntOrNull() }.getOrNull() } ?: 0
        val got = root["model"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: model
        return LlmReply(content, got, tok("prompt_tokens"), tok("completion_tokens"), System.currentTimeMillis() - t0, finish)
    }

    /** Anthropic Messages 响应：content[] 里的 text 块拼起来；stop_reason=max_tokens 且无正文 = 截断。 */
    private fun parseAnthropic(root: JsonObject, code: Int, model: String, t0: Long, maxTokens: Int): LlmReply {
        fun str(el: JsonElement?): String? = el?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
        val content = root["content"]?.let { runCatching { it.jsonArray }.getOrNull() }.orEmpty()
            .filter { (it as? JsonObject)?.get("type")?.let { t -> str(t) } == "text" }
            .joinToString("") { (it as? JsonObject)?.get("text")?.let { t -> str(t) } ?: "" }
        val stop = str(root["stop_reason"]) ?: ""
        if (content.isBlank() && stop == "max_tokens") throw LlmException("输出被 max_tokens=$maxTokens 截断，模型没有写出正文（stop_reason=max_tokens）", code, retryable = true, truncated = true)
        if (content.isBlank()) throw LlmException("响应缺少 content[].text", code, retryable = false)
        val usage = runCatching { root["usage"]?.jsonObject }.getOrNull()
        fun tok(k: String) = usage?.get(k)?.let { runCatching { it.jsonPrimitive.content.toIntOrNull() }.getOrNull() } ?: 0
        val got = str(root["model"]) ?: model
        return LlmReply(content, got, tok("input_tokens"), tok("output_tokens"), System.currentTimeMillis() - t0, stop)
    }

    private fun parseJson(text: String): JsonElement? {
        var s = text.trim()
        if (s.startsWith("`" + "`" + "`")) s = s.removePrefix("`" + "`" + "`json").removePrefix("`" + "`" + "`").removeSuffix("`" + "`" + "`").trim()
        runCatching { return json.parseToJsonElement(s) }
        val a = s.indexOf('{'); val b = s.lastIndexOf('}')
        if (a >= 0 && b > a) runCatching { return json.parseToJsonElement(s.substring(a, b + 1)) }
        return null
    }

    companion object {
        /** 连接超时；两段流式数据之间的最长等待（服务端卡住就失败重试，而不是等满整次调用的 timeout） */
        const val CONNECT_TIMEOUT_MS = 20_000
        const val STALL_TIMEOUT_MS = 90_000
        /** Retry-After 封顶：服务商要求等更久就不再死等，直接走备用模型 */
        const val RETRY_AFTER_CAP_MS = 60_000L

        /** AI 设置的「超时」→ 两段数据之间的最长等待（30–300 s）；连接超时另取较小值 */
        fun stallMsFor(config: LlmConfig): Int = config.timeoutSec.coerceIn(30, 300) * 1000

        /** Retry-After：秒数或 HTTP 日期（RFC 1123）；没有或解析不了返回 null */
        fun retryAfterMs(resp: HttpTransport.Response): Long? {
            // 键不区分大小写：真传输层已小写化，假实现可能原样给
            val v = resp.headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
            v.toLongOrNull()?.let { return (it * 1000).coerceAtLeast(0L) }
            return runCatching {
                val at = java.time.ZonedDateTime.parse(v, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                java.time.Duration.between(java.time.ZonedDateTime.now(at.zone), at).toMillis().coerceAtLeast(0L)
            }.getOrNull()
        }

        private fun retryAfterNote(resp: HttpTransport.Response): String {
            val ms = retryAfterMs(resp) ?: return ""
            return "（服务商要求 " + (ms / 1000) + " s 后再试）"
        }

        /** 适用「轻量模型」的短任务 purpose（见 LlmClient.chatRaw） */
        val LIGHT_PURPOSES = setOf("today_theme", "category_rule", "suggest_categories", "work_story", "profile_draft", "profile_styles", "profile_knowledge")

        /** 错误信息脱敏：去掉可能的 Bearer 令牌与 sk- 开头的 Key。 */
        /** 脱敏后再截断（第九轮审计：先截断会把 Key 切成认不出的半截）。先抹本次配置的 Key 字面值，再抹 Bearer / sk-、key/token 字段与 URL query。 */
        fun redact(s: String?, apiKey: String? = null): String {
            var t = s ?: ""
            if (!apiKey.isNullOrBlank()) t = t.replace(apiKey, "***")
            t = t.replace(Regex("Bearer [A-Za-z0-9._-]+"), "Bearer ***")
                .replace(Regex("sk-[A-Za-z0-9_-]{4,}"), "sk-***")
                .replace(Regex("(?i)([\"']?(?:api[_-]?key|key|token|access_token|authorization)[\"']?\\s*[:=]\\s*[\"']?)[^\"',\\s}]+"), "${'$'}1******")
                .replace(Regex("(?i)([?&](?:key|api_key|access_token|token)=)[^&\\s]+"), "${'$'}1******")
            return t.take(200)
        }

        /** 把 HTTP / 网络错误翻成用户看得懂、知道下一步做什么的一句话（文案里带「AI 设置」的，页面会顺手给「去 AI 设置」按钮）；认不出的原样脱敏返回。 */
        fun friendly(e: Throwable): String {
            val m = e.message ?: ""
            if (m.contains("CLEARTEXT")) return m
            if (e is LlmException && e.httpCode == null && m.startsWith("网络错误")) {
                // 流式中断时保留「（已收到 N 字后中断）」这句，用户知道不是一上来就断的
                val cut = m.indexOf("（已收到")
                val tail = if (cut > 0) m.substring(cut) else ""
                val why = m.substringAfter("：").substringBefore("（已收到")
                return when {
                    why.contains("connect", true) || why.contains("resolve host", true) || why.contains("refused", true) -> "连不上服务商：检查网络，或到 AI 设置检查 Base URL" + tail
                    why.contains("timeout", true) || why.contains("timed out", true) -> "服务商响应超时：稍后重试，或换个更快的模型" + tail
                    else -> "网络中断，请检查网络后重试" + tail
                }
            }
            if (e is LlmException && e.httpCode != null) {
                val c = e.httpCode
                return when {
                    c == 401 || c == 403 -> "API Key 不对或没有权限（HTTP " + c + "）：到 AI 设置检查 Key 与服务商"
                    c == 404 -> "接口地址不对（404）：到 AI 设置检查 Base URL，或重新拉取模型列表确认模型名"
                    c == 429 -> "服务商限流或余额不足（429）：等一会儿再试，或换个模型"
                    c == 408 -> "服务商响应超时（408）：稍后重试"
                    c >= 500 -> "服务商暂时不可用（HTTP " + c + "）：稍后点「重试」"
                    else -> "请求被服务商拒绝（HTTP " + c + "）：" + redact(m.removePrefix("HTTP " + c + " ").take(160))
                }
            }
            return when (e) {
                is java.net.ConnectException, is java.net.UnknownHostException -> "连不上服务商：检查网络，或到 AI 设置检查 Base URL"
                is java.net.SocketTimeoutException -> "服务商响应超时：稍后重试，或换个更快的模型"
                is javax.net.ssl.SSLException -> "安全连接失败（证书或 HTTPS 地址不对）：到 AI 设置检查 Base URL"
                else -> redact(m.ifBlank { e.javaClass.simpleName })
            }
        }

        /** Android 9+ 默认禁明文 HTTP：填了局域网 http:// 地址时给可懂的提示（本机 127.0.0.1 / localhost 在白名单里不受影响）。 */
        const val CLEARTEXT_HINT = "系统禁止明文 HTTP 连接（CLEARTEXT）：请把 Base URL 改成 https:// 地址；仅本机 127.0.0.1 / localhost 允许 http://"
        fun isCleartextBlocked(e: Throwable): Boolean = (e.message ?: "").contains("CLEARTEXT", ignoreCase = true)
    }
}

/**
 * SSE 流式响应累加器：OpenAI 兼容取 choices[0].delta.content（最后一个 chunk 带 usage），Anthropic 取 content_block_delta；
 * 只累加不解析 JSON 正文，截断/空正文的错误口径与整段解析一致。
 */
private class StreamAccumulator(private val protocol: LlmProtocol, private val model: String, private val t0: Long, private val maxTokens: Int) {
    private val json = Json { ignoreUnknownKeys = true }
    private val sb = StringBuilder()
    var started = false; private set
    var chars = 0; private set
    private var finish = ""
    private var stop = ""
    private var promptTokens = 0
    private var completionTokens = 0
    private var got = ""
    private var error: String? = null

    fun onLine(line: String) {
        if (!line.startsWith("data:")) return
        val data = line.removePrefix("data:").trim()
        if (data.isEmpty() || data == "[DONE]") return
        started = true
        val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
        obj["error"]?.let { e -> error = ((e as? JsonObject)?.str("message")?.ifBlank { e.toString() } ?: e.toString()).take(200); return }
        fun usage(u: JsonElement?, vararg keys: String) { (u as? JsonObject)?.let { o -> keys.forEach { k -> o.str(k).toIntOrNull()?.let { v -> when (k) { "prompt_tokens", "input_tokens" -> promptTokens = v; else -> completionTokens = v } } } } }
        when (protocol) {
            LlmProtocol.OPENAI -> {
                (obj["choices"] as? JsonArray)?.firstOrNull()?.let { it as? JsonObject }?.let { ch ->
                    // 首个 chunk 的 content 常为 null（只带 role）：JsonNull.content 是字面量 "null"，要跳过
                    (ch["delta"] as? JsonObject)?.get("content")?.takeUnless { it is JsonNull }?.let { c -> runCatching { c.jsonPrimitive.content }.getOrNull()?.let { sb.append(it) } }
                    ch.str("finish_reason").takeIf { it.isNotBlank() }?.let { finish = it }
                }
                usage(obj["usage"], "prompt_tokens", "completion_tokens")
                obj.str("model").takeIf { it.isNotBlank() }?.let { got = it }
            }
            LlmProtocol.ANTHROPIC -> when (obj.str("type")) {
                "message_start" -> (obj["message"] as? JsonObject)?.let { m -> got = m.str("model").ifBlank { model }; usage(m["usage"], "input_tokens") }
                "content_block_delta" -> (obj["delta"] as? JsonObject)?.let { d -> if (d.str("type") == "text_delta") sb.append(d.str("text")) }
                // stop_reason 在 message_delta 的 delta 里（spec），兼容放在顶层的实现
                "message_delta" -> { stop = ((obj["delta"] as? JsonObject)?.str("stop_reason") ?: "").ifBlank { obj.str("stop_reason") }.ifBlank { stop }; usage(obj["usage"], "output_tokens") }
            }
        }
        chars = sb.length
    }

    /** 流式拿到过事件才接管；返回 null 表示服务端没用 SSE，交给整段解析。 */
    fun finish(code: Int): LlmReply? {
        if (!started) return null
        error?.let { throw LlmException("服务端错误：" + LlmClient.redact(it), code, retryable = true) }
        val content = sb.toString()
        if (content.isBlank() && (finish == "length" || stop == "max_tokens")) throw LlmException("输出被 max_tokens=$maxTokens 截断，模型没有写出正文（" + (if (finish.isNotEmpty()) "finish_reason=length" else "stop_reason=max_tokens") + "）", code, retryable = true, truncated = true)
        if (content.isBlank()) throw LlmException("响应没有正文", code, retryable = false)
        // 服务端没给 usage：中文约 1 字 ≈ 1.3 token，按字数估算，预算不记 0
        val out = if (completionTokens > 0) completionTokens else (content.length * 1.3f).toInt()
        return LlmReply(content, got.ifBlank { model }, promptTokens, out, System.currentTimeMillis() - t0, finish.ifBlank { stop })
    }
}
/** 读取 JSON 对象里的字符串字段（缺失或类型不符返回空串）。 */
fun JsonObject.str(key: String): String = this[key]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: ""


/** 非法 JSON 全文落盘（App 启动时指定目录；JVM 单测不设置则丢弃），日志只留头尾，排查要靠全文。 */
object LlmFailureSink {
    @Volatile var dump: ((purpose: String, content: String, finish: String) -> Unit)? = null
    fun record(purpose: String, reply: LlmReply) { dump?.let { runCatching { it(purpose, reply.content, reply.finish) } } }
}

/** 模型输出没闭合时的修复：只保留写完整的部分，不猜没写完的内容。 */
object JsonSalvage {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val itemsArray = Regex("\"items\"\\s*:\\s*\\[")

    /** 括号不平衡或最后一个字符串没闭合 → 视为被截断 */
    fun looksTruncated(s: String): Boolean {
        var depth = 0; var inStr = false; var esc = false
        for (c in s) {
            if (inStr) { if (esc) esc = false; else if (c == '\\') esc = true; else if (c == '"') inStr = false; continue }
            when (c) { '\\' -> esc = true; '"' -> inStr = true; '{', '[' -> depth++; '}', ']' -> depth-- }
        }
        return inStr || depth != 0
    }

    /** 生成结构里的条目数；不是这个结构返回 -1 */
    fun countItems(root: JsonElement): Int = (root as? JsonObject)?.get("items")?.let { (it as? JsonArray)?.size } ?: -1

    /**
     * 返回修复后的 JSON 文本；输入本身合法或修不了返回 null。
     * 有 items 数组的生成结构：只保留写完整的条目，半条稿子宁可丢掉（缺字段的条目进了下游也会被校验拒掉，不如让调用方加 token 重试）。
     * 其他小结构（选题、档案等）：去掉末尾没写完的键值，按括号栈补齐。
     */
    fun salvage(raw: String): String? {
        var s = raw.trim()
        if (s.startsWith("`" + "`" + "`")) s = s.removePrefix("`" + "`" + "`json").removePrefix("`" + "`" + "`").removeSuffix("`" + "`" + "`").trim()
        val a = s.indexOf('{'); if (a < 0) return null
        val body = s.substring(a)
        if (runCatching { json.parseToJsonElement(body) }.isSuccess) return null
        itemsArray.find(body)?.let { m ->
            val complete = completeObjects(body, m.range.last)
            if (complete.isEmpty()) return null
            val head = body.substring(0, m.range.last)
            val built = head + "[" + complete.joinToString(",") { body.substring(it.first, it.last + 1) } + "]" + closers(head)
            return built.takeIf { runCatching { json.parseToJsonElement(it) }.isSuccess }
        }
        return closeDangling(body)
    }

    /** 从数组 '[' 处扫描，返回每个写完整的顶层对象的闭区间下标 */
    private fun completeObjects(s: String, arrStart: Int): List<IntRange> {
        val out = ArrayList<IntRange>()
        var depth = 0; var inStr = false; var esc = false; var start = -1
        for (i in arrStart + 1 until s.length) {
            val c = s[i]
            if (inStr) { if (esc) esc = false; else if (c == '\\') esc = true; else if (c == '"') inStr = false; continue }
            when (c) {
                '\\' -> esc = true
                '"' -> inStr = true
                '{', '[' -> { if (depth == 0 && c == '{') start = i; depth++ }
                '}', ']' -> { depth--; if (depth == 0 && c == '}' && start >= 0) out.add(start..i); if (depth < 0) return out }
            }
        }
        return out
    }

    /** 前缀里还没闭合的括号，按相反顺序补上 */
    private fun closers(prefix: String): String {
        val stack = ArrayList<Char>(); var inStr = false; var esc = false
        for (c in prefix) {
            if (inStr) { if (esc) esc = false; else if (c == '\\') esc = true; else if (c == '"') inStr = false; continue }
            when (c) { '\\' -> esc = true; '"' -> inStr = true; '{', '[' -> stack.add(c); '}', ']' -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
        }
        return stack.reversed().joinToString("") { if (it == '{') "}" else "]" }
    }

    /** 最后一个「值写完了」的位置（完整的字符串值、数字/字面量、闭合的括号）；在其后截断并补齐括号 */
    private fun closeDangling(s: String): String? {
        var inStr = false; var esc = false; var strStart = -1
        val stack = ArrayList<Char>()
        var lastSafe = -1
        var safeStack = listOf<Char>()
        fun record(i: Int) { lastSafe = i; safeStack = stack.toList() }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') {
                    inStr = false
                    // 键不算：后面紧跟冒号，或前面紧挨着 '{' / ','
                    var j = i + 1
                    while (j < s.length && s[j].isWhitespace()) j++
                    var k = strStart - 1
                    while (k >= 0 && s[k].isWhitespace()) k--
                    val isKey = (j < s.length && s[j] == ':') || (k >= 0 && (s[k] == '{' || s[k] == ','))
                    if (!isKey) record(i)
                }
            } else when (c) {
                '"' -> { inStr = true; strStart = i }
                '{', '[' -> stack.add(c)
                '}', ']' -> { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex); record(i) }
                ',' -> if (i > 0 && (s[i - 1].isDigit() || s[i - 1].isLetter())) record(i - 1) // 数字 / true / false / null 写完了
            }
            i++
        }
        if (lastSafe < 0) return null
        var cut = s.substring(0, lastSafe + 1).trimEnd()
        if (cut.endsWith(",")) cut = cut.dropLast(1).trimEnd()
        val sb = StringBuilder(cut)
        for (k in safeStack.indices.reversed()) sb.append(if (safeStack[k] == '{') '}' else ']')
        return sb.toString().takeIf { runCatching { json.parseToJsonElement(it) }.isSuccess }
    }
}
