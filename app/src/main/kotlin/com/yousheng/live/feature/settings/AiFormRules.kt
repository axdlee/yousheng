package com.yousheng.live.feature.settings

import com.yousheng.live.engine.ai.LlmConfig
import com.yousheng.live.engine.ai.LlmProtocol

/** AI 设置表单草稿与本地校验（纯函数，JVM 单测覆盖）：非法数值不静默夹取或换默认值，明确告诉用户哪项填错、怎么改。 */
data class AiFormValues(
    val baseUrl: String = "",
    val protocol: LlmProtocol = LlmProtocol.OPENAI,
    val path: String = "",
    val headers: String = "",
    val model: String = "",
    val lightModel: String = "",
    val fallbackModel: String = "",
    val apiKey: String = "",
    val temperature: String = "0.7",
    val maxTokens: String = "20480",
    val timeout: String = "120",
    val concurrency: String = "1",
    val dailyLimit: String = "20000000",
) {
    /** headers 文本解析成 Map；格式错误由 validate 先行拦截 */
    fun headersMap(): Map<String, String> = headers.lines().mapNotNull { l ->
        val s = l.trim()
        if (s.isEmpty()) return@mapNotNull null
        val idx = s.indexOf(':')
        if (idx <= 0) null else s.substring(0, idx).trim() to s.substring(idx + 1).trim()
    }.toMap()

    fun toConfig(providerId: String): LlmConfig = LlmConfig(
        baseUrl = baseUrl.trim(), path = path.trim().ifBlank { protocol.defaultPath }, protocol = protocol,
        providerId = providerId, headers = headersMap(),
        model = model.trim(), lightModel = lightModel.trim(), fallbackModel = fallbackModel.trim(),
        apiKey = apiKey.trim(),
        temperature = temperature.trim().toFloat(),
        maxOutputTokens = maxTokens.trim().toInt(), timeoutSec = timeout.trim().toInt(),
        concurrency = concurrency.trim().toInt(), dailyTokenLimit = dailyLimit.trim().toLong(),
    )

    fun validate(forTest: Boolean = false, hasSavedKey: Boolean = false, requireModel: Boolean = true): String? {
        val url = baseUrl.trim()
        if (url.isBlank()) return "Base URL 还没填。点上方服务商预设自动填入，或手动粘贴服务商的接口地址。"
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) return "Base URL 要以 https://（或 http://）开头，当前是「" + url.take(40) + "」。"
        if (requireModel && model.trim().isBlank()) return "主模型名还没填。点「拉取模型列表」后点右侧「选」，或选上方服务商预设自动填入。"
        headers.lines().forEachIndexed { i, raw ->
            val l = raw.trim()
            if (l.isNotEmpty()) {
                val idx = l.indexOf(':')
                if (idx <= 0) return "额外请求头第 " + (i + 1) + " 行格式不对：每行写成 Key: Value（中间是英文冒号），例如 X-Title: YouSheng。"
            }
        }
        val t = temperature.trim().toFloatOrNull()
        if (t == null || t.isNaN() || t.isInfinite() || t < 0f || t > 2f) return "温度要填 0 到 2 之间的数字（比如 0.7），当前是「" + temperature.take(20) + "」。"
        val mt = maxTokens.trim().toIntOrNull()
        if (mt == null || mt < 1024 || mt > 32000) return "最大输出要填 1024–32000 之间的整数（太小长稿会被截断），当前是「" + maxTokens.take(20) + "」。"
        val to = timeout.trim().toIntOrNull()
        if (to == null || to < 30 || to > 300) return "超时要填 30–300 秒之间的整数（长稿生成建议 120 秒以上），当前是「" + timeout.take(20) + "」。"
        val cc = concurrency.trim().toIntOrNull()
        if (cc == null || cc < 1 || cc > 8) return "并发要填 1–8 之间的整数，当前是「" + concurrency.take(20) + "」。"
        val dl = dailyLimit.trim().toLongOrNull()
        if (dl == null || dl < 0L) return "每日 token 上限要填不小于 0 的整数（0 表示不限），当前是「" + dailyLimit.take(20) + "」。"
        if (forTest && apiKey.isBlank() && !hasSavedKey) return "还没填 API Key。先把服务商给的 Key 粘贴到下方输入框，再点连接测试或拉取模型。"
        return null
    }

    /** 返回相对已保存基线改动的字段中文名，用于「放弃未保存的修改？」确认框逐项列给用户看 */
    fun changedLabels(base: AiFormValues?): List<String> {
        if (base == null) return emptyList()
        val out = mutableListOf<String>()
        if (baseUrl.trim() != base.baseUrl.trim()) out += "Base URL"
        if (protocol != base.protocol) out += "接口格式"
        if (path.trim() != base.path.trim()) out += "请求路径"
        if (headers.trim() != base.headers.trim()) out += "额外请求头"
        if (model.trim() != base.model.trim()) out += "主模型"
        if (lightModel.trim() != base.lightModel.trim()) out += "轻量模型"
        if (fallbackModel.trim() != base.fallbackModel.trim()) out += "备用模型"
        if (apiKey.trim() != base.apiKey.trim()) out += "API Key"
        if (temperature.trim() != base.temperature.trim()) out += "温度"
        if (maxTokens.trim() != base.maxTokens.trim()) out += "最大输出"
        if (timeout.trim() != base.timeout.trim()) out += "超时"
        if (concurrency.trim() != base.concurrency.trim()) out += "并发"
        if (dailyLimit.trim() != base.dailyLimit.trim()) out += "每日上限"
        return out
    }

    companion object {
        fun from(c: LlmConfig) = AiFormValues(
            baseUrl = c.baseUrl, protocol = c.protocol, path = c.path,
            headers = c.headers.entries.joinToString("\n") { it.key + ": " + it.value },
            model = c.model, lightModel = c.lightModel, fallbackModel = c.fallbackModel, apiKey = c.apiKey,
            temperature = c.temperature.toString(), maxTokens = c.maxOutputTokens.toString(), timeout = c.timeoutSec.toString(),
            concurrency = c.concurrency.toString(), dailyLimit = c.dailyTokenLimit.toString(),
        )
    }
}
