package com.yousheng.live.engine.preference

import com.yousheng.live.core.data.db.CategorySkipStat
import org.junit.Assert.assertEquals
import org.junit.Test

class PreferenceMathTest {
    @Test fun 样本不足不计入() {
        assertEquals(0f, PreferenceMath.skipRate(2, 2))
        assertEquals(0.5f, PreferenceMath.skipRate(2, 4))
    }

    @Test fun 只保留有数据的栏目() {
        val r = PreferenceMath.skipRates(listOf(CategorySkipStat("a", 3, 4), CategorySkipStat("b", 0, 10), CategorySkipStat("c", 1, 2)))
        assertEquals(mapOf("a" to 0.75f), r)
    }
}
