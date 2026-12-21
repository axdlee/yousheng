package com.yousheng.live.feature.onboarding

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 重看引导不该静默重跑初始化（闭环审计 A3）：只有空库或用户明确点「AI 一键建节目」才自动跑 */
class OnboardingAutoInitTest {

    @Test
    fun emptyLibraryRunsRightAway() {
        assertTrue(autoRunInit(force = false, materials = 0, plans = 0))
    }

    @Test
    fun existingContentAsksFirst() {
        assertFalse(autoRunInit(force = false, materials = 3, plans = 1))
        assertFalse(autoRunInit(force = false, materials = 0, plans = 2))
        assertFalse(autoRunInit(force = false, materials = 5, plans = 0))
    }

    @Test
    fun explicitOneClickBuildAlwaysRuns() {
        assertTrue(autoRunInit(force = true, materials = 40, plans = 3))
    }
}
