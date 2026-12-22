package com.yousheng.live.engine

import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.LlmException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException

/** 失败文案要告诉用户下一步做什么，而不是把服务商的 JSON 原文甩给用户。 */
class LlmFriendlyErrorTest {

    @Test
    fun keyErrorsPointToAiSettings() {
        val m = LlmClient.friendly(LlmException("HTTP 401 {\"error\": {\"message\": \"Invalid API key provided\"}}", 401, false))
        assertTrue(m, m.contains("API Key") && m.contains("AI 设置"))
        assertTrue(LlmClient.friendly(LlmException("HTTP 403 forbidden", 403)).contains("没有权限"))
    }

    @Test
    fun serverAndRateLimitErrorsSayRetry() {
        assertTrue(LlmClient.friendly(LlmException("HTTP 429 slow down", 429, true)).contains("限流"))
        assertTrue(LlmClient.friendly(LlmException("HTTP 502 bad gateway", 502, true)).contains("重试"))
        assertTrue(LlmClient.friendly(LlmException("HTTP 404 no route", 404)).contains("Base URL"))
    }

    @Test
    fun networkErrorsAreExplained() {
        val connect = LlmClient.friendly(LlmException("网络错误：Failed to connect to /127.0.0.1:9", retryable = true))
        assertTrue(connect, connect.contains("连不上"))
        val timedOut = LlmClient.friendly(LlmException("网络错误：timeout（已收到 120 字后中断）", retryable = true))
        assertTrue(timedOut, timedOut.contains("超时") && timedOut.endsWith("（已收到 120 字后中断）"))
        assertTrue(LlmClient.friendly(ConnectException("Connection refused")).contains("连不上"))
        assertTrue(LlmClient.friendly(java.net.SocketTimeoutException("timeout")).contains("超时"))
    }

    @Test
    fun unknownErrorsFallBackToRedactedText() {
        assertEquals("boom sk-***", LlmClient.friendly(IllegalStateException("boom sk-abcd1234")))
    }
}
