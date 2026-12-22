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

    /** PRD：音频库存 30 分钟、文字库存 60 分钟；文字不够才让 LLM 写稿，音频不够只合成（第十一轮） */
    @Test
    fun 文字库存目标独立于音频目标_默认60分钟() {
        val long = "字".repeat(600)
        val seg = listOf(ProgramSegment(id = "s", categoryId = "c", value = 3))
        val cached = mapOf("a" to 25 * 60_000L)
        val report = InventoryManager(30).report(seg, mapOf("c" to listOf(mat("a", long, 25 * 60_000L))), cachedMs = cached)
        assertTrue(report.totalReadyMs < report.targetMs)
        assertEquals(60 * 60_000L, report.textTargetMs)
        assertTrue("文字 25 分钟不够 60 分钟，要让 LLM 写稿", report.textReadyMs < report.textTargetMs)
        val lenient = InventoryManager(30, textTargetMinutes = 20).report(seg, mapOf("c" to listOf(mat("a", long, 25 * 60_000L))), cachedMs = cached)
        assertTrue("文字目标 20 分钟已够，只补合成不写稿", lenient.textReadyMs >= lenient.textTargetMs)
        assertTrue(lenient.totalReadyMs < lenient.targetMs)
    }
}