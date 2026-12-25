package com.yousheng.live

import com.yousheng.live.core.model.QueueItem
import com.yousheng.live.core.model.QueueItemStatus
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.engine.playback.QueueProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueProjectionTest {
    private fun item(id: String, mid: String?, pos: Int, status: QueueItemStatus = QueueItemStatus.PENDING) = QueueItem(
        id = id, sessionId = "s1", planRevision = 1, segmentId = "insert", segmentIndex = 0,
        kind = SegmentKind.SPEECH, materialId = mid, plannedMs = 120_000, status = status, position = pos, enqueuedAt = 1L,
    )

    @Test
    fun `position 严格单调递增，finishItem 清空 currentItem 也不归零`() {
        assertEquals(2, QueueProjection.nextPosition(1, null))
        assertEquals(1, QueueProjection.nextPosition(0, null))
        assertEquals(5, QueueProjection.nextPosition(3, 4))
        var seq = 0
        val positions = mutableListOf<Int>()
        for (i in 1..6) {
            seq = QueueProjection.nextPosition(seq, if (i == 3) null else seq)
            positions += seq
        }
        assertEquals(listOf(1, 2, 3, 4, 5, 6), positions)
    }

    @Test
    fun `正在播放或已结束的条目不可从队列移除，只有未播 PENDING 行可移除`() {
        assertFalse(QueueProjection.canRemoveQueueRow(true, QueueItemStatus.PENDING))
        assertFalse(QueueProjection.canRemoveQueueRow(false, QueueItemStatus.PLAYING))
        assertFalse(QueueProjection.canRemoveQueueRow(false, QueueItemStatus.SKIPPED))
        assertFalse(QueueProjection.canRemoveQueueRow(false, null))
        assertTrue(QueueProjection.canRemoveQueueRow(false, QueueItemStatus.PENDING))
    }

    @Test
    fun `待播插播排在最前且可移除，调度预告补足且不可移除`() {
        val out = QueueProjection.buildUpcoming(
            pendingInserts = listOf(item("q1", "joke-1", 10)),
            lookaheadIds = listOf("m2", "joke-1", "m3"),
            titleOf = { mapOf("joke-1" to "鹦鹉学舌", "m2" to "灯下读诗二", "m3" to "灯下读诗三")[it] },
            categoryOf = { if (it.startsWith("joke")) "笑话" else "灯下读诗" },
            readyIds = setOf("joke-1", "m2"),
            durationOf = { 150_000L },
        )
        assertEquals(3, out.size)
        assertEquals("q1", out[0].queueItemId)
        assertEquals("鹦鹉学舌", out[0].title)
        assertEquals("笑话", out[0].categoryName)
        assertTrue(out[0].removable)
        assertTrue(out[0].audioReady)
        // 已经排在待播插播里的素材，预告里不重复出现
        assertEquals(listOf("m2", "m3"), out.drop(1).map { it.materialId })
        assertTrue(out.drop(1).none { it.removable || it.queueItemId != null })
    }

    @Test
    fun `插播超过 5 条按上限截断且最多 5 条`() {
        val ins = (1..7).map { item("q" + it, "m" + it, it) }
        val out = QueueProjection.buildUpcoming(ins, listOf("x"), { it }, { "栏目" }, emptySet(), { null })
        assertEquals(5, out.size)
        assertEquals("q5", out.last().queueItemId)
    }

    @Test
    fun `方案外素材查不到标题时回退素材 id 而不回退成方案名`() {
        val out = QueueProjection.buildUpcoming(listOf(item("q1", "other-cat-1", 1)), emptyList(), { null }, { null }, emptySet(), { null })
        assertEquals("other-cat-1", out[0].title)
        assertEquals("", out[0].categoryName)
        assertFalse(out[0].audioReady)
    }
}
