package com.yousheng.live.engine.inventory

import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.data.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 文字库存只算可播素材（简注不算），已有音频按真实时长：决定要不要再让 LLM 写稿。 */
class InventoryManagerTest {
    private fun mat(id: String, text: String, durationMs: Long? = null) = Material(
        id = id, title = id, displayText = id, speechText = text, categoryId = "c", normalizedHash = id, createdAt = 1, durationMs = durationMs,
    )

    @Test
    fun 文字库存排除简注并优先用真实时长() {
        val long = "字".repeat(600)
        val pool = mapOf("c" to listOf(mat("a", long, 60_000L), mat("b", long), mat("sketch", "静夜思 床前明月光")))
        val report = InventoryManager(30).report(listOf(ProgramSegment(id = "s", categoryId = "c", value = 3)), pool, cachedMs = mapOf("a" to 60_000L))
        assertEquals(60_000L, report.totalReadyMs)
        // a 用真实 60 s，b 用文字估算（600 字 × 220 ms = 132 s），简注不计
        assertEquals(60_000L + TextNormalizer.estimateSpeechMs(long), report.textReadyMs)
        assertTrue(report.textReadyMs < report.targetMs)
    }
}