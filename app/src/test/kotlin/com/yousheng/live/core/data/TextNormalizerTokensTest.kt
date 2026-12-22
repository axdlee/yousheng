package com.yousheng.live.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** 今日 token 可读格式（第十二轮：设置页与创作室不再显示 435900 这样的裸数字）。 */
class TextNormalizerTokensTest {
    @Test fun 万级写成万() {
        assertEquals("43.6 万", TextNormalizer.tokens(435_900))
        assertEquals("2000.0 万", TextNormalizer.tokens(20_000_000))
    }

    @Test fun 万以下用千分位() {
        assertEquals("9,999", TextNormalizer.tokens(9_999))
        assertEquals("0", TextNormalizer.tokens(0))
    }

    @Test fun 亿级写成亿() {
        assertEquals("1.2 亿", TextNormalizer.tokens(123_456_789))
    }
}
