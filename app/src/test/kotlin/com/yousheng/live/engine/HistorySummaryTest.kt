package com.yousheng.live.engine

import com.yousheng.live.core.model.PlayEvent
import com.yousheng.live.core.model.PlayEventType
import com.yousheng.live.feature.history.summarizePlayEvents
import org.junit.Assert.assertEquals
import org.junit.Test

/** 播放历史统计口径（PRD「播放历史 / 复盘」：播放次数、跳过、收藏、重复）。 */
class HistorySummaryTest {
    private fun ev(type: PlayEventType, material: String?, at: Long) = PlayEvent(sessionId = "s", materialId = material, type = type, at = at)

    @Test fun repeated_countsMaterialsCompletedTwiceOrMore() {
        val s = summarizePlayEvents(listOf(
            ev(PlayEventType.COMPLETE, "a", 1), ev(PlayEventType.COMPLETE, "b", 2), ev(PlayEventType.COMPLETE, "a", 3),
            ev(PlayEventType.COMPLETE, "a", 4), ev(PlayEventType.SKIP, "c", 5), ev(PlayEventType.FAVORITE, "b", 6),
            ev(PlayEventType.TAKEOVER_BEGIN, null, 7), ev(PlayEventType.COMPLETE, null, 8),
        ))
        // 播出数所有 COMPLETE（含无素材 id 的底乐段），重复只看有素材 id 的
        assertEquals(5, s.played)
        assertEquals(1, s.skipped)
        assertEquals(1, s.favorites)
        assertEquals(1, s.takeovers)
        assertEquals(1, s.repeated)
    }

    @Test fun repeated_ignoresStartsAndNullMaterial() {
        val s = summarizePlayEvents(listOf(ev(PlayEventType.START, "a", 1), ev(PlayEventType.START, "a", 2), ev(PlayEventType.COMPLETE, null, 3)))
        assertEquals(0, s.repeated)
        assertEquals(1, s.played)
    }
}

