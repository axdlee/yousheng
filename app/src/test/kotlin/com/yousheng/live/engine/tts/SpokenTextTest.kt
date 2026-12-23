package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenTextTest {
    @Test fun clean_stripsMarkdownEmojiUrl_keepsLineBreaks() {
        assertEquals("重点：看这里，\n第二行", SpokenText.clean("**重点**：看这里——https://x.y/z 🙂\n# 第二行"))
        assertEquals("你好\n\n世界", SpokenText.clean("你好\n\n\n\n世界"))
    }

    @Test fun localize_readsNumbersAloud() {
        assertEquals(
            "二零二四年他五十岁，卖了百分之二十五，涨了三点五个点，零下五摄氏度，十到二十分钟，一共一千二百三十四点五六元",
            SpokenText.localize("2024年他50岁，卖了25%，涨了3.5个点，-5℃，10-20分钟，一共1234.56元")
        )
    }

    @Test fun localize_spellsLettersAndAbbreviations() {
        // 表外英文 ≤8 个字母逐字母读（复审 L9：此前超过 4 个字母整词丢弃，本地引擎直接少读一个词）；更长的仍丢弃
        assertEquals("诶爱、诶批批、欧凯、无线、丝尺衣儿批诶", SpokenText.localize("AI、APP、ok、Wi-Fi、Sherpa"))
        assertEquals("诶比肝", SpokenText.localize("AB肝"))
        assertEquals("开始，结束", SpokenText.localize("开始，sherpa-onnx结束"))
    }

    @Test fun slash_betweenYears_readsDao_notFraction() {
        // 「2024/2025」是年份范围不是分数（复审 L6）；真分数仍读「几分之几」
        assertEquals("二零二四到二零二五年", SpokenText.localize("2024/2025年"))
        assertEquals("二分之一，五分之二", SpokenText.localize("1/2，2/5"))
    }

    @Test fun localize_readsTimeAndPhoneNumbers() {
        assertEquals("十二点三十分 出发，两点整，电话一三八一二三四五六七八", SpokenText.localize("12:30 出发，2:00，电话13812345678"))
    }

    @Test fun cn_coversZeroGroupsAndTeens() {
        assertEquals("十个人，一百一十，一千零一，一万零五，一亿零五十万，负三", SpokenText.localize("10个人，110，1001，10005，100500000，-3"))
    }

    @Test fun two_becomesLiangBeforeMeasureWords() {
        assertEquals("两个两天，二月", SpokenText.localize("2个2天，2月"))
    }

    // 第七轮审计补的边界
    @Test fun two_staysErAfterDi() {
        assertEquals("第二天早上讲第二点", SpokenText.localize("第二天早上讲第二点"))
    }

    @Test fun unicodeMinusAndMathSymbols_areNormalized() {
        assertEquals("零下五摄氏度", SpokenText.localize("−5℃"))
        assertEquals("三乘以二不等于十", SpokenText.localize("3×2≠10".replace("3", "三").replace("2", "二").replace("10", "十")))
    }

    @Test fun rangesWithUnits_readDaoNotFu() {
        assertEquals("百分之五十到百分之六十", SpokenText.localize("50%-60%"))
        assertEquals("九点三十分到十点三十分", SpokenText.localize("9:30-10:30"))
        assertEquals("三点五万到四万", SpokenText.localize("3.5万-4万"))
        assertEquals("二零二四年五月六日", SpokenText.localize("2024-05-06"))
    }

    @Test fun unitsAfterNumbers_readAloud() {
        assertEquals("五百克", SpokenText.localize("500g"))
        assertEquals("一千", SpokenText.localize("1k"))
        assertEquals("三十分钟", SpokenText.localize("30min"))
        assertEquals("五公里", SpokenText.localize("5km"))
    }
}
