package com.yousheng.live.core.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class LimitPagerTest {
    @Test fun flowRequeriesWithGrowingLimitAndResetReturnsToFirstPage() = runTest {
        val pager = LimitPager(3)
        val seen = mutableListOf<Int>()
        val job = launch { pager.flow { limit -> seen += limit; flowOf((1..limit).toList()) }.collect {} }
        testScheduler.runCurrent()
        pager.more()
        testScheduler.runCurrent()
        pager.more()
        testScheduler.runCurrent()
        pager.reset()
        testScheduler.runCurrent()
        job.cancel()
        assertEquals(listOf(3, 6, 9, 3), seen)
        assertEquals(1, pager.pages.value)
    }

    @Test fun initialPagesSetsTheFirstLimit() = runTest {
        val pager = LimitPager(30, initialPages = 2)
        assertEquals(2, pager.pages.value)
        assertEquals(listOf(60), pager.flow { limit -> flowOf(listOf(limit)) }.first())
        pager.more()
        assertEquals(listOf(90), pager.flow { limit -> flowOf(listOf(limit)) }.first())
    }
}