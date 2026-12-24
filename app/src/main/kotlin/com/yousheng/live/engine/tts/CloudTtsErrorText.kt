package com.yousheng.live.engine.tts

/** 云端好声音试听/拉取失败的错误分类与「看得懂、有出路」文案（纯函数，JVM 单测覆盖）。 */
enum class CloudErrorKind { EMPTY_INPUT, NO_KEY, AUTH, QUOTA, RATE_LIMIT, MODEL, NETWORK, SERVER, CANCELLED, OTHER }

object CloudTtsErrorText {
    /** 把 Key 字面值、sk- 串与 HTML 标签清掉，绝不让敏感信息出现在界面或日志提示里 */
    fun sanitize(raw: String?, apiKey: String = ""): String {
        var s = raw.orEmpty()
        if (apiKey.length >= 6) s = s.replace(apiKey, "***")
        s = s.replace(Regex("sk-[A-Za-z0-9_-]{6,}"), "sk-***")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (s.length > 160) s.take(160) + "…" else s
    }

    fun kindOf(raw: String?): CloudErrorKind {
        val s = raw.orEmpty()
        val l = s.lowercase()
        return when {
            s.contains("已取消") || l.contains("cancelled") || l.contains("canceled") -> CloudErrorKind.CANCELLED
            s.isBlank() -> CloudErrorKind.OTHER
            s.contains("还没填") || (s.contains("未填") && s.contains("Key", ignoreCase = true)) || l.contains("api key is required") -> CloudErrorKind.NO_KEY
            Regex("HTTP 40[13]", RegexOption.IGNORE_CASE).containsMatchIn(s) || "invalid_api_key" in l || "invalid api key" in l || "incorrect api key" in l || "unauthorized" in l || "authentication" in l -> CloudErrorKind.AUTH
            Regex("HTTP 402", RegexOption.IGNORE_CASE).containsMatchIn(s) || "insufficient" in l || "balance" in l || "欠费" in l || "余额" in l || "quota exceeded" in l -> CloudErrorKind.QUOTA
            Regex("HTTP 429", RegexOption.IGNORE_CASE).containsMatchIn(s) || "too many requests" in l || "rate limit" in l || "rate_limit" in l -> CloudErrorKind.RATE_LIMIT
            Regex("HTTP 404", RegexOption.IGNORE_CASE).containsMatchIn(s) || "model_not_found" in l || "does not exist" in l || ("not found" in l && ("model" in l || "模型" in s)) || ("model" in l && ("not support" in l || "invalid" in l)) -> CloudErrorKind.MODEL
            "连接失败" in s || "failed to connect" in l || "unknownhost" in l || "timed out" in l || "timeout" in l || "sockettimeout" in l || "software caused connection abort" in l || "network is unreachable" in l || "unable to resolve host" in l -> CloudErrorKind.NETWORK
            Regex("HTTP 5[0-9]{2}", RegexOption.IGNORE_CASE).containsMatchIn(s) || "internal server error" in l || "bad gateway" in l || "service unavailable" in l -> CloudErrorKind.SERVER
            else -> CloudErrorKind.OTHER
        }
    }

    /** 返回给用户看的红卡正文：先说出哪里出了问题，再给一句能照做的办法 */
    fun humanize(raw: String?, apiKey: String = ""): String {
        val clean = sanitize(raw, apiKey)
        return when (kindOf(clean)) {
            CloudErrorKind.EMPTY_INPUT -> "试听文本是空的，先填一句想听的话。"
            CloudErrorKind.NO_KEY -> "还没填云端 API Key。点上方输入框粘贴硅基流动的 Key，保存后再试听。"
            CloudErrorKind.AUTH -> "API Key 不对或已失效（401/403）。请核对 Key 是否复制完整（开头一般是 sk-、前后不要带空格），或去硅基流动后台重新生成一个。"
            CloudErrorKind.QUOTA -> "云端账户余额不足或额度已用完（402）。请到硅基流动控制台充值，或换一个有余额的 Key。"
            CloudErrorKind.RATE_LIMIT -> "请求太频繁，被云端限流了（429）。稍等十几秒再点试听，别连续点。"
            CloudErrorKind.MODEL -> "云端没找到这个模型（404 或模型名不支持）。点上方「播讲模型」选回 CosyVoice2 · 预设好声音，或展开「接口地址 / 高级设置」检查接口地址。"
            CloudErrorKind.NETWORK -> "连不上云端服务器。检查手机网络或 Wi-Fi 是否正常（代理 / 私人 DNS 也可能挡住），网络恢复后再试。"
            CloudErrorKind.SERVER -> "云端服务这会儿繁忙或开小差了（5xx），通常过一会儿自己就好。稍等半分钟再试。"
            CloudErrorKind.CANCELLED -> "已停止本次试听。"
            CloudErrorKind.OTHER -> if (clean.isBlank()) "云端没返回声音，也没给出原因。请检查网络和 Key 后再试一次。" else "云端没能合成声音：" + clean
        }
    }

    /** 拉取云端克隆音色返回 null（网络/HTTP 非 200）时的提示 */
    fun fetchVoicesFailedHint(): String = "云端音色列表没拉下来（可能是网络不稳或服务繁忙）。你可以稍后点「重试」再拉一次，不影响先听预设好声音。"
}
