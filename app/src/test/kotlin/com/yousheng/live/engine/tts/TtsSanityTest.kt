package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
