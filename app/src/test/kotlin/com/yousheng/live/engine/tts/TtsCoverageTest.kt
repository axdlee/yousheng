package com.yousheng.live.engine.tts

import org.junit.Assert.*
import org.junit.Test

class TtsCoverageTest {
    private fun verdict(text: String, heard: String) = TtsCoverage.check(text, heard)

    @Test fun 正常朗读整体与末段都过() {
        val v = verdict("夜深了，院子里的风停了。我们把今天的事收个尾，明天再接着忙。灯还亮着，茶也温着。", "夜深了院子里的风停了我们把今天的事收个尾明天再接着忙灯还亮着茶也温着")
        assertNull(v.reason); assertEquals(1.0, v.whole, 0.0001); assertEquals(1.0, v.finalCoverage!!, 0.0001); assertEquals("灯还亮着茶也温着", v.finalText)
    }

    @Test fun 丢了末句按末段覆盖判漏读() {
        // 真机 / 模拟器实测的 Junhao 漏读形态：前两句完整，第三句没了，时长仍正常
        val v = verdict("夜深了，院子里的风停了。我们把今天的事收个尾，明天再接着忙。灯还亮着，茶也温着。", "夜深了院子里的风停了我们把今天的事收个尾明天再接着忙")
        assertNull("整体覆盖 30/40 = 0.75 高于下限，不能靠整体判", if (v.whole < TtsCoverage.WHOLE_MIN) "x" else null)
        assertNotNull(v.reason)
        assertEquals("灯还亮着茶也温着", v.finalText); assertEquals(0.125, v.finalCoverage!!, 0.0001)   // 只有「接着忙」的「着」碰上一个字
        assertTrue(v.reason!!.startsWith("末段「灯还亮着茶也温着」"))
        assertTrue(v.finalCoverage!! < TtsCoverage.FINAL_MIN)
    }

    @Test fun 整段读坏按整体覆盖判() {
        // A05 形态：同音错字多到只剩一半对得上
        val v = verdict("我们把今天的事收个尾，明天再接着忙，灯还亮着，茶也温着呢。", "我把今天的事收个卫明天在借这忙灯海亮这茶也温着")
        assertNotNull(v.reason); assertTrue(v.reason!!.startsWith("整体覆盖"))
    }

    @Test fun 同音错字不影响覆盖() {
        // ASR 写法差异（的/地/得、他/她）算对：按字比对时 ASR 常见同音替换应尽量少，这里只保证少量错字不触发
        val v = verdict("我们把今天的事收个尾，明天再接着忙。灯还亮着，茶也温着。", "我们把今天的事收个尾明天在接着忙灯还亮着茶也温着")
        assertNull(v.reason)
    }

    @Test fun 末段前面重复过的句子不算末段听到() {
        // 文本末句「茶也温着」在前面出现过一次：听到的内容在中间提过、末尾没读 → 只在听到的末尾里匹配，仍判漏读
        val text = "灯还亮着，茶也温着。我们把今天的事收个尾，明天再接着忙。灯还亮着，茶也温着。"
        val v = verdict(text, "灯还亮着茶也温着我们把今天的事收个尾明天再接着忙")
        assertNotNull(v.reason)
    }

    @Test fun 短句与非中文不校验() {
        assertTrue(verdict("好的。", "好的说到就这样").skipped)
        assertTrue(verdict("Next, we look at the GitHub repo and the Kotlin code for it.", "foo bar").skipped)
        // 中英混排、汉字占比 6/13 < 0.8：不校验（D01 形态）
        assertTrue(verdict("用 Kotlin 写 GitHub 插件，先装 Android Studio 再说。", "").let { it.skipped })
        // 纯中文长句才校验
        val ok = verdict("我们今天先把手里的事情都收个尾，明天再接着忙下一件事情。", "我们今天先把手里的事情都收个尾明天再接着忙下一件事情")
        assertFalse(ok.skipped); assertNull(ok.reason)
    }

    @Test fun 没听到任何东西放行() {
        val v = verdict("我们把今天的事收个尾，明天再接着忙。灯还亮着，茶也温着。", "")
        assertTrue(v.skipped)
    }

    @Test fun 末段不足四字往前并一截() {
        // 4 个字不够，往前并一截
        assertEquals("灯还亮着茶也温着", TtsCoverage.finalClause("明天再接着忙。灯还亮着，茶也温着。"))
        // 末句只有 5 个字：一直往前并到句首
        assertEquals("我们把今天的事收个尾明天接着忙", TtsCoverage.finalClause("我们把今天的事收个尾，明天接着忙。"))
        // 收尾带引号括号不影响
        assertEquals("灯还亮着茶也温着呢", TtsCoverage.finalClause("他说：“灯还亮着，茶也温着呢。”"))
                assertNull(TtsCoverage.finalClause("我们明天再说。8"))
        // 末尾标点之后没内容：退回标点前那一句
        assertEquals("我们明天再说", TtsCoverage.finalClause("我们明天再说。"))
    }

    @Test fun 末段只有四个字时ASR错两个字不误判() {
        // T1 实测形态：重抽后读全了，但 ASR 把「茶也温着」写错两个字——末段并成 8 个字后覆盖 0.75，过
        val v = verdict("夜深了，院子里的风停了。我们把今天的事收个尾，明天再接着忙。灯还亮着，茶也温着。", "夜深了院子里的风停了我们把今天的事收个尾明天再接着忙灯还亮着茶叶文着")
        assertNull(v.reason)
        assertEquals(0.75, v.finalCoverage!!, 0.0001)
    }

    @Test fun 可读字符只留汉字与字母() {
        assertEquals("用kotlin写插件年", TtsCoverage.readable("用 Kotlin 写插件，2024 年。"))
        assertEquals(3, TtsCoverage.lcs("abcde", "ace"))
        assertEquals(0, TtsCoverage.lcs("", "ace"))
    }
}
