package com.yousheng.live.engine.ai

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * AI 未配置时的统一提示信号（2026-12-21 闭环审计 A1）。
 * 任何 AI 入口发现 settings.llmConfig().isConfigured == false 时调用 show()；
 * MainActivity 根部的 YsAiMissingDialog 监听它，给出「去 AI 设置」一步直达，
 * 不再只是弹一句「更多 → AI 设置」让用户自己翻三层菜单。
 */
object AiMissingPrompt {
    val visible = MutableStateFlow(false)

    fun show() { visible.value = true }

    fun dismiss() { visible.value = false }
}
