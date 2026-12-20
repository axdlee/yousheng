package com.yousheng.live.engine.ai

import com.yousheng.live.core.model.AiCallLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
    val maxOutputTokens: Int = 2048,
    val timeoutSec: Int = 60,
    val concurrency: Int = 1,
    val dailyTokenLimit: Long = 200_000,
) {
    val isConfigured: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank()
    fun endpoint(): String = baseUrl.trimEnd('/') + (if (path.startsWith("/")) path else "/" + path)
}

data class LlmReply(val content: String, val model: String, val promptTokens: Int, val completionTokens: Int, val latencyMs: Long)

/** httpCode 非空表示服务端返回了状态码；retryable=false（4xx 配置类错误）时调用方不得重试。 */
class LlmException(message: String, val httpCode: Int? = null, val retryable: Boolean = false, /** 输出被 max_tokens 截断：重试时应放大上限 */ val truncated: Boolean = false) : Exception(message)

/** 可替换的 HTTP 层，便于单测用假服务端验证退避与备用模型切换。 */
interface HttpTransport {
    data class Response(val code: Int, val body: String)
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
    override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): HttpTransport.Response = send("POST", url, headers, body, timeoutMs)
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
            return HttpTransport.Response(code, text)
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
    private val json = Json { ignoreUnknownKeys = true }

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
        try { return chatRaw(config, messages, purpose, model, maxOutputTokens, onCall) } finally { AiActivity.end(op) }
    }

    private suspend fun chatRaw(
        config: LlmConfig,
        messages: List<Pair<String, String>>,
        purpose: String,
        model: String? = null,
        maxOutputTokens: Int? = null,
        onCall: (AiCallLog) -> Unit = {},
    ): LlmReply = withContext(Dispatchers.IO) {
        var useModel = model?.takeIf { it.isNotBlank() } ?: config.model
        var maxTokens = maxOutputTokens ?: config.maxOutputTokens
        var attempt = 0
        var reply: LlmReply? = null
        var failure: LlmException? = null
        while (reply == null && failure == null) {
            attempt++
            val t0 = System.currentTimeMillis()
            try {
                val r = request(config, messages, useModel, t0, maxTokens)
                onCall(AiCallLog(at = t0, model = useModel, purpose = purpose, promptTokens = r.promptTokens, completionTokens = r.completionTokens, latencyMs = r.latencyMs, ok = true))
                AiLog.log("$purpose ok model=$useModel ${r.latencyMs}ms in=${r.promptTokens} out=${r.completionTokens} attempt=$attempt")
                reply = r
            } catch (e: LlmException) {
                onCall(AiCallLog(at = t0, model = useModel, purpose = purpose, promptTokens = 0, completionTokens = 0, latencyMs = System.currentTimeMillis() - t0, ok = false, error = redact(e.message)))
                AiLog.log("$purpose fail model=$useModel ${redact(e.message)} attempt=$attempt retryable=${e.retryable}")
                if (!e.retryable) { failure = e; break }
                // 被 max_tokens 截断（GLM 思考把额度用完、正文为空）：放大上限再试，而不是原样重跑三次
                if (e.truncated && maxTokens < 32_000) maxTokens = (maxTokens * 2).coerceAtMost(32_000)
                val canFallback = config.fallbackModel.isNotBlank() && useModel != config.fallbackModel
                if (attempt >= 3) {
                    if (canFallback) { useModel = config.fallbackModel; attempt = 0 } else { failure = e; break }
                } else delay(backoffBaseMs shl (attempt - 1))
            }
        }
        failure?.let { throw it }
        reply!!
    }

    /** 严格 JSON 提示 + 本地解析；无效 JSON 做有限修复（剥代码块、截到首尾花括号）。 */
    suspend fun chatJson(
        config: LlmConfig,
        system: String,
        user: String,
        purpose: String,
        model: String? = null,
        maxOutputTokens: Int? = null,
        onCall: (AiCallLog) -> Unit = {},
    ): JsonElement {
        val reply = chat(config, listOf("system" to (system + "\n\n只输出一个 JSON 对象，不要 Markdown 代码块，不要任何解释文字。"), "user" to user), purpose, model, maxOutputTokens, onCall)
        return parseJson(reply.content) ?: run { AiLog.log("$purpose 非法JSON: " + redact(reply.content.take(200))); throw LlmException("模型返回的不是有效 JSON：" + redact(reply.content.take(120)), retryable = false) }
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

    private fun request(config: LlmConfig, messages: List<Pair<String, String>>, model: String, t0: Long, maxTokens: Int): LlmReply {
        val headers = authHeaders(config)
        headers.putAll(config.headers)
        val body = when (config.protocol) {
            LlmProtocol.OPENAI -> openAiBody(config, messages, model, maxTokens)
            LlmProtocol.ANTHROPIC -> anthropicBody(config, messages, model, maxTokens)
        }
        val resp = try {
            transport.post(config.endpoint(), headers, body, config.timeoutSec * 1000)
        } catch (e: IOException) {
            throw LlmException("网络错误：" + redact(e.message), retryable = true)
        }
        if (resp.code !in 200..299) {
            val retryable = resp.code == 408 || resp.code == 429 || resp.code >= 500
            throw LlmException("HTTP " + resp.code + " " + redact(resp.body.take(200)), resp.code, retryable)
        }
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
            throw LlmException("网络错误：" + redact(e.message), retryable = true)
        }
        if (resp.code !in 200..299) {
            throw LlmException("HTTP " + resp.code + " " + redact(resp.body.take(200)), resp.code, resp.code == 408 || resp.code == 429 || resp.code >= 500)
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
        return LlmReply(content, got, tok("prompt_tokens"), tok("completion_tokens"), System.currentTimeMillis() - t0)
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
        return LlmReply(content, got, tok("input_tokens"), tok("output_tokens"), System.currentTimeMillis() - t0)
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
        /** 错误信息脱敏：去掉可能的 Bearer 令牌与 sk- 开头的 Key。 */
        fun redact(s: String?): String = (s ?: "").replace(Regex("Bearer [A-Za-z0-9._-]+"), "Bearer ***").replace(Regex("sk-[A-Za-z0-9_-]{4,}"), "sk-***").take(200)
    }
}

/** 读取 JSON 对象里的字符串字段（缺失或类型不符返回空串）。 */
fun JsonObject.str(key: String): String = this[key]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: ""
