package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudTtsErrorTextTest {
    @Test fun kindMappingCoversMainHttpAndNetworkErrors() {
        assertEquals(CloudErrorKind.AUTH, CloudTtsErrorText.kindOf("HTTP 401 Unauthorized"))
        assertEquals(CloudErrorKind.AUTH, CloudTtsErrorText.kindOf("HTTP 403 Forbidden: invalid_api_key"))
        assertEquals(CloudErrorKind.QUOTA, CloudTtsErrorText.kindOf("HTTP 402 Payment Required"))
        assertEquals(CloudErrorKind.QUOTA, CloudTtsErrorText.kindOf("账户余额不足，余额不足请充值"))
        assertEquals(CloudErrorKind.RATE_LIMIT, CloudTtsErrorText.kindOf("HTTP 429 Too Many Requests"))
        assertEquals(CloudErrorKind.MODEL, CloudTtsErrorText.kindOf("HTTP 404 model_not_found"))
        assertEquals(CloudErrorKind.NETWORK, CloudTtsErrorText.kindOf("java.net.SocketTimeoutException: timeout"))
        assertEquals(CloudErrorKind.NETWORK, CloudTtsErrorText.kindOf("连接失败：Unable to resolve host"))
        assertEquals(CloudErrorKind.SERVER, CloudTtsErrorText.kindOf("HTTP 503 Service Unavailable"))
        assertEquals(CloudErrorKind.CANCELLED, CloudTtsErrorText.kindOf("已取消"))
        assertEquals(CloudErrorKind.NO_KEY, CloudTtsErrorText.kindOf("还没填云端 Key"))
        assertEquals(CloudErrorKind.OTHER, CloudTtsErrorText.kindOf(null))
    }

    @Test fun humanizeNeverLeaksApiKeyAndAlwaysGivesActionableAdvice() {
        val key = "sk-1234567890abcdef"
        val out = CloudTtsErrorText.humanize("HTTP 401 invalid_api_key: $key failed", key)
        assertFalse(out.contains(key))
        assertFalse(out.contains("sk-123456"))
        assertTrue(out.contains("401") || out.contains("API Key"))
        assertTrue(CloudTtsErrorText.humanize("HTTP 401", key).contains("硅基流动"))
        assertTrue(CloudTtsErrorText.humanize("HTTP 402", key).contains("充值"))
        assertTrue(CloudTtsErrorText.humanize("HTTP 429", key).contains("稍等"))
        assertTrue(CloudTtsErrorText.humanize("HTTP 404", key).contains("CosyVoice2"))
        assertTrue(CloudTtsErrorText.humanize("HTTP 500", key).contains("稍等"))
        assertTrue(CloudTtsErrorText.humanize("timeout", key).contains("网络"))
        assertTrue(CloudTtsErrorText.humanize("还没填 Key").contains("输入框"))
    }

    @Test fun humanizeSanitizesHtmlAndTruncatesLongBodies() {
        val raw = "云端报错 <html><body>" + "x".repeat(400) + "</body></html>"
        val out = CloudTtsErrorText.humanize(raw)
        assertFalse(out.contains("<html>"))
        assertFalse(out.contains("<body>"))
        assertTrue(out.length <= 170)
    }

    @Test fun emptyAndCancelStatesHaveSpecificMessages() {
        assertTrue(CloudTtsErrorText.humanize("").isNotBlank())
        assertEquals("已停止本次试听。", CloudTtsErrorText.humanize("用户已取消"))
        assertTrue(CloudTtsErrorText.fetchVoicesFailedHint().contains("重试"))
    }
}
