package com.yousheng.live.probe.report

import org.junit.Assert.assertEquals
import org.junit.Test

class TextMetricsTest {
    @Test
    fun identicalTextHasZeroCer() {
        assertEquals(0.0, TextMetrics.cer("声音小一点", "声音小一点"), 0.0)
    }

    @Test
    fun punctuationAndSpacesAreIgnored() {
        assertEquals(0.0, TextMetrics.cer("下一首", "下一首。 "), 0.0)
    }

    @Test
    fun oneSubstitutionOfThreeCharsIsOneThird() {
        assertEquals(1.0 / 3, TextMetrics.cer("下一首", "下一手"), 1e-9)
    }

    @Test
    fun deletionCountsAsError() {
        assertEquals(0.25, TextMetrics.cer("继续播放", "继续播"), 1e-9)
    }
}
