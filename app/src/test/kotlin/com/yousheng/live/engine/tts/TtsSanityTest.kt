package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsSanityTest {
    @Test
    fun 时长上限_只兜续说不误伤正常慢句() {
        assertEquals(3900L, TtsSanity.maxDurationMs(4))
        assertEquals(4500L, TtsSanity.maxDurationMs(5))
        // MOSS「下一首。」7.1 s / 4 字 → 超限；「稍等一下。」2.5 s / 5 字（实测最慢的正常句）→ 放行
        assertTrue(TtsSanity.isOverrunMs(7100, 4))
        assertFalse(TtsSanity.isOverrunMs(2500, 5))
        assertFalse(TtsSanity.isOverrunMs(3900, 4))
        assertTrue(TtsSanity.isOverrun(7100 * 48, 48000, 4))
        assertFalse(TtsSanity.isOverrun(30 * 24, 24000, 4))
        // 没有可读字（纯标点 / 空）不判
        assertFalse(TtsSanity.isOverrunMs(7100, 0))
        assertFalse(TtsSanity.isOverrun(7100 * 48, 48000, 0))
    }

    @Test
    fun 时长下界_只抓明显吞字不误伤短句() {
        // 8 字起判：下界 = 8 × 60 + 300 = 780 ms
        assertEquals(780L, TtsSanity.minDurationMs(8))
        assertTrue(TtsSanity.isUnderrunMs(700, 8))
        assertFalse(TtsSanity.isUnderrunMs(780, 8))
        // 7 字及以下不判下界：超短句本来就可能只有几百毫秒
        assertFalse(TtsSanity.isUnderrunMs(100, 7))
        // 正常样本最短 0.13 秒/字：20 字 2.6 s 放行；20 字只出 1.4 s（下界 1.5 s）判吞字
        assertFalse(TtsSanity.isUnderrunMs(2600, 20))
        assertTrue(TtsSanity.isUnderrunMs(1400, 20))
    }

    @Test
    fun 统一判据_problem区分超长过短与合格() {
        assertEquals(TtsSanity.OVERRUN, TtsSanity.problem(7100, 4))
        assertEquals(TtsSanity.UNDERRUN, TtsSanity.problem(500, 20))
        assertNull(TtsSanity.problem(2600, 20))
        // 没有可读字不判
        assertNull(TtsSanity.problem(0, 0))
        assertNull(TtsSanity.problem(99_999, 0))
    }

    @Test
    fun 疑似偏短_仅12字起且低于0点10秒每字() {
        assertTrue(TtsSanity.suspiciouslyShort(1199, 12))
        assertFalse(TtsSanity.suspiciouslyShort(1200, 12))
        assertFalse(TtsSanity.suspiciouslyShort(100, 11))
        // 正常样本最短 0.13 秒/字 → 不触发
        assertFalse(TtsSanity.suspiciouslyShort(2600, 20))
    }

    @Test
    fun 可读字数与MOSS超短句门槛() {
        assertEquals(3, TtsSanity.effectiveChars("下一首。"))
        assertEquals(3, TtsSanity.effectiveChars("下一首？\n"))
        assertEquals(2, TtsSanity.effectiveChars("a b"))
        assertTrue(TtsSanity.tooShortForMoss("下一首。"))
        assertTrue(TtsSanity.tooShortForMoss("好的"))
        // 边界：9 个可读字算超短句，10 个起不算
        assertTrue(TtsSanity.tooShortForMoss("今天晚上我们一起读"))
        assertFalse(TtsSanity.tooShortForMoss("今天晚上我们一起读书"))
        // 没有可读字不归 MOSS 超短句管（空文本另有去空段兜底）
        assertFalse(TtsSanity.tooShortForMoss("……"))
    }
}
