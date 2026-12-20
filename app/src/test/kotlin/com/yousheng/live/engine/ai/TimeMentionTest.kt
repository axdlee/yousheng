package com.yousheng.live.engine.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 稿子时间感：句首具体钟点抹掉、时段与当前钟点核对（2026-12-20 用户提出）。 */
class TimeMentionTest {
    @Test fun 抹掉句首钟点_保留其余() {
        assertEquals("外头下起了小雨，咱们慢慢聊。" to 1, TimeMention.soften("下午三点多，外头下起了小雨，咱们慢慢聊。"))
        assertEquals("灯先点上。直播间里人渐渐多了。" to 1, TimeMention.soften("灯先点上。现在是晚上八点，直播间里人渐渐多了。"))
        assertEquals("给你三点建议，都实用。" to 0, TimeMention.soften("给你三点建议，都实用。"))
        assertEquals("三点建议，都实用。" to 0, TimeMention.soften("三点建议，都实用。"))
    }

    @Test fun 时段与当前钟点核对() {
        assertTrue(TimeMention.mismatches("下午三点多，外头下起了小雨", 22))
        assertFalse(TimeMention.mismatches("下午三点多，外头下起了小雨", 15))
        assertFalse(TimeMention.mismatches("外头下起了小雨", 22))
        assertFalse(TimeMention.mismatches("深夜了，灯还亮着", 1))
        assertTrue(TimeMention.mismatches("早上好，新的一天", 20))
    }
}