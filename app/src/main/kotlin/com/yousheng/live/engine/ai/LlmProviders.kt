package com.yousheng.live.engine.ai

/** 云端 LLM 接口格式：OpenAI Chat Completions 或 Anthropic Messages。地址、模型、Key 都由用户自定义，预设只是帮忙填好。 */
enum class LlmProtocol(val label: String, val defaultPath: String) {
    OPENAI("OpenAI 兼容", "/v1/chat/completions"),
    ANTHROPIC("Anthropic 兼容", "/v1/messages"),
}

/**
 * 服务商预设：地址取各服务商公开文档的兼容端点，模型名是可改的默认值（服务商更新后去控制台复制即可）。
 * id 为空串表示自定义（LlmProviders.CUSTOM）。
 */
data class LlmPreset(
    val id: String,
    val label: String,
    val protocol: LlmProtocol,
    val baseUrl: String,
    val path: String,
    val model: String,
    val lightModel: String,
    val note: String,
    val signupUrl: String,
)

object LlmProviders {
    const val CUSTOM = "custom"

    val all: List<LlmPreset> = listOf(
        // 用户 2026-12-19 定口径：主力用 glm-5.3-flash（glm-5.4 思考慢，长生成 60 s+ 且易把 max_tokens 用光）
        LlmPreset("zhipu", "智谱 GLM", LlmProtocol.OPENAI, "https://open.bigmodel.cn/api/paas/v4", "/chat/completions", "glm-5.3-flash", "glm-5.3-flash", "按量付费，中文节目稿稳", "https://open.bigmodel.cn"),
        LlmPreset("zhipu-coding", "智谱 GLM · 编码套餐", LlmProtocol.OPENAI, "https://open.bigmodel.cn/api/coding/paas/v4", "/chat/completions", "glm-5.3-flash", "glm-5.3-flash", "订阅了编码套餐的用这个地址", "https://open.bigmodel.cn"),
        LlmPreset("deepseek", "DeepSeek", LlmProtocol.OPENAI, "https://api.deepseek.com/v1", "/chat/completions", "deepseek-chat", "deepseek-chat", "便宜、稳，中文好", "https://platform.deepseek.com"),
        LlmPreset("qwen", "通义千问 · 阿里百炼", LlmProtocol.OPENAI, "https://dashscope.aliyuncs.com/compatible-mode/v1", "/chat/completions", "qwen-plus", "qwen-flash", "DashScope 兼容模式", "https://bailian.console.aliyun.com"),
        LlmPreset("kimi", "Kimi · 月之暗面", LlmProtocol.OPENAI, "https://api.moonshot.cn/v1", "/chat/completions", "kimi-k2-0905-preview", "moonshot-v1-8k", "长文友好", "https://platform.moonshot.cn"),
        LlmPreset("doubao", "豆包 · 火山方舟", LlmProtocol.OPENAI, "https://ark.cn-beijing.volces.com/api/v3", "/chat/completions", "doubao-seed-1-6-250615", "doubao-seed-1-6-flash-250615", "需先在方舟控制台开通模型", "https://console.volcengine.com/ark"),
        LlmPreset("qianfan", "文心 · 百度千帆", LlmProtocol.OPENAI, "https://qianfan.baidubce.com/v2", "/chat/completions", "ernie-4.5-turbo-128k", "ernie-speed-128k", "千帆 V2 兼容端点", "https://console.bce.baidu.com/qianfan"),
        LlmPreset("hunyuan", "混元 · 腾讯云", LlmProtocol.OPENAI, "https://api.hunyuan.cloud.tencent.com/v1", "/chat/completions", "hunyuan-turbos-latest", "hunyuan-lite", "OpenAI 兼容端点", "https://console.cloud.tencent.com/hunyuan"),
        LlmPreset("siliconflow", "硅基流动", LlmProtocol.OPENAI, "https://api.siliconflow.cn/v1", "/chat/completions", "deepseek-ai/DeepSeek-V3", "Qwen/Qwen2.5-7B-Instruct", "与云端 TTS 共用同一个 Key", "https://cloud.siliconflow.cn"),
        LlmPreset("minimax", "MiniMax", LlmProtocol.OPENAI, "https://api.minimaxi.com/v1", "/chat/completions", "MiniMax-M1", "abab6.5s-chat", "OpenAI 兼容端点", "https://platform.minimaxi.com"),
        LlmPreset("stepfun", "阶跃星辰 StepFun", LlmProtocol.OPENAI, "https://api.stepfun.com/v1", "/chat/completions", "step-2-16k", "step-1-8k", "OpenAI 兼容端点", "https://platform.stepfun.com"),
        LlmPreset("openai", "OpenAI 官方", LlmProtocol.OPENAI, "https://api.openai.com/v1", "/chat/completions", "gpt-4o", "gpt-4o-mini", "GPT 系列", "https://platform.openai.com"),
        LlmPreset("deepseek-anthropic", "DeepSeek · Anthropic 格式", LlmProtocol.ANTHROPIC, "https://api.deepseek.com/anthropic", "/v1/messages", "deepseek-chat", "deepseek-chat", "给 Claude Code 用的同一端点", "https://platform.deepseek.com"),
        LlmPreset("anthropic", "Anthropic 官方", LlmProtocol.ANTHROPIC, "https://api.anthropic.com", "/v1/messages", "claude-sonnet-4-5", "claude-haiku-4-5", "Claude 系列", "https://console.anthropic.com"),
    )

    fun byId(id: String): LlmPreset? = all.firstOrNull { it.id == id }

    /** 按接口格式 + 地址（+ 路径）反查预设；查不到就是自定义。 */
    fun match(protocol: LlmProtocol, baseUrl: String, path: String): LlmPreset? {
        val b = baseUrl.trim().trimEnd('/')
        val p = path.trim()
        return all.firstOrNull { it.protocol == protocol && it.baseUrl.trimEnd('/') == b && p.isNotBlank() && it.path == p }
            ?: all.firstOrNull { it.protocol == protocol && it.baseUrl.trimEnd('/') == b }
    }
}
