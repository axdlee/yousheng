package com.yousheng.live.feature.settings

import com.yousheng.live.engine.ai.LlmProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiFormRulesTest {
    private val valid = AiFormValues(
        baseUrl = "https://open.bigmodel.cn/api/coding/paas/v4",
        model = "glm-5.3-flash",
        apiKey = "test-key",
    )

    @Test fun validFormPassesAndToConfigDoesNotSilentlyCoerce() {
        assertNull(valid.validate(forTest = true))
        val c = valid.copy(maxTokens = "32000", temperature = "1.5", timeout = "60").toConfig("zhipu")
        assertEquals(32000, c.maxOutputTokens)
        assertEquals(60, c.timeoutSec)
        assertEquals(1.5f, c.temperature)
        assertEquals(valid.baseUrl, c.baseUrl)
        assertEquals("glm-5.3-flash", c.model)
    }

    @Test fun outOfRangeNumbersAreRejectedWithFieldSpecificMessage() {
        assertTrue(valid.copy(temperature = "abc").validate()!!.contains("温度"))
        assertTrue(valid.copy(temperature = "3.5").validate()!!.contains("0 到 2"))
        assertTrue(valid.copy(temperature = "-0.1").validate()!!.contains("温度"))
        assertTrue(valid.copy(maxTokens = "10").validate()!!.contains("最大输出"))
        assertTrue(valid.copy(maxTokens = "99999").validate()!!.contains("最大输出"))
        assertTrue(valid.copy(timeout = "5").validate()!!.contains("超时"))
        assertTrue(valid.copy(concurrency = "0").validate()!!.contains("并发"))
        assertTrue(valid.copy(concurrency = "20").validate()!!.contains("并发"))
        assertTrue(valid.copy(dailyLimit = "-5").validate()!!.contains("每日 token"))
    }

    @Test fun missingUrlModelHeadersAndKeyAreExplainedClearly() {
        assertTrue(valid.copy(baseUrl = "").validate()!!.contains("Base URL"))
        assertTrue(valid.copy(baseUrl = "ftp://x").validate()!!.contains("https://"))
        assertTrue(valid.copy(model = "  ").validate()!!.contains("主模型"))
        assertTrue(valid.copy(headers = "X-Ok: 1\nbad-line").validate()!!.contains("第 2 行"))
        assertNotNull(valid.copy(apiKey = " ").validate(forTest = true, hasSavedKey = false))
        assertNull(valid.copy(apiKey = " ").validate(forTest = true, hasSavedKey = true))
    }

    @Test fun headersMapParsesColonAndValuesWithColonInside() {
        val m = valid.copy(headers = "X-Title: YouSheng\nAuthorization2: Bearer a:b:c\n\n").headersMap()
        assertEquals("YouSheng", m["X-Title"])
        assertEquals("Bearer a:b:c", m["Authorization2"])
        assertEquals(2, m.size)
    }

    @Test fun changedLabelsListsOnlyModifiedFields() {
        val same = AiFormValues.from(valid.toConfig("zhipu"))
        assertTrue(same.changedLabels(AiFormValues.from(valid.toConfig("zhipu"))).isEmpty())
        val edited = same.copy(model = "glm-5.4", timeout = "180", protocol = LlmProtocol.ANTHROPIC)
        val labels = edited.changedLabels(same)
        assertEquals(listOf("接口格式", "主模型", "超时"), labels)
    }
}
