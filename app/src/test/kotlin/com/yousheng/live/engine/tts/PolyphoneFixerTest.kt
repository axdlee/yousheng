package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 多音字消歧（ADR 0015）：只改送 TTS 的文本，规则不得误伤常见句子 */
class PolyphoneFixerTest {
    @Test
    fun `词级规则替换同音字`() {
        assertEquals("房间很甘燥，他是个主爵。", PolyphoneFixer.apply("房间很干燥，他是个主角。"))
        assertEquals("虫逢、环钱、记宰、勉抢", PolyphoneFixer.apply("重逢、还钱、记载、勉强"))
    }

    @Test
    fun `副词地与补语得改成的，名词地不动`() {
        assertEquals("他慢慢的走着，觉的轻松，跑的快。", PolyphoneFixer.apply("他慢慢地走着，觉得轻松，跑得快。"))
        assertEquals("一步一步的、认认真真的", PolyphoneFixer.apply("一步一步地、认认真真地"))
        assertEquals("土地、地方、心地善良", PolyphoneFixer.apply("土地、地方、心地善良"))
    }

    @Test
    fun `不误伤会撞子串的常见句子`() {
        val s = "我们讨论语法；可汗水还是流了下来；他的士兵站着；想着办法补给你；还原事实；打低分"
        assertEquals(s, PolyphoneFixer.apply(s))
    }

    @Test
    fun `关闭内置只跑用户规则，用户规则最后执行可覆盖内置`() {
        // 关闭内置：内置的「干燥→甘燥」不跑，用户的「小筑→小竹」照跑
        assertEquals("房间很干燥，小竹", PolyphoneFixer.apply("房间很干燥，小筑", enabled = false, userRules = listOf(PolyphoneFixer.Rule("小筑", "小竹"))))
        // 用户规则最后执行：用户把「干燥」定成「干噪」，盖过内置的「甘燥」
        assertEquals("房间很干噪。", PolyphoneFixer.apply("房间很干燥。", userRules = listOf(PolyphoneFixer.Rule("干燥", "干噪"))))
        assertEquals("房间很甘燥。", PolyphoneFixer.apply("房间很干燥。", userRules = listOf(PolyphoneFixer.Rule("小筑", "小竹"))))
        assertEquals("", PolyphoneFixer.apply(""))
    }

    @Test
    fun `规则 JSON 编解码与坏数据兜底`() {
        val rules = listOf(PolyphoneFixer.Rule("a", "b"), PolyphoneFixer.Rule("c", "d"))
        assertEquals(rules, PolyphoneFixer.decode(PolyphoneFixer.encode(rules)))
        assertTrue(PolyphoneFixer.decode("not json").isEmpty())
        assertTrue(PolyphoneFixer.decode(null).isEmpty())
        assertTrue(PolyphoneFixer.builtinCount > 150)
    }


    @Test
    fun `干按上下文分gan1与gan4`() {
        val f = { t: String -> PolyphoneFixer.apply(t) }
        org.junit.Assert.assertEquals("晒甘了", f("晒干了"))
        org.junit.Assert.assertEquals("赣了件事", f("干了件事"))
        org.junit.Assert.assertEquals("水甘了", f("水干了"))
        org.junit.Assert.assertEquals("谁赣了", f("谁干了"))
        org.junit.Assert.assertEquals("不赣了", f("不干了"))
        org.junit.Assert.assertEquals("能赣", f("能干"))
        org.junit.Assert.assertEquals("不甘净", f("不干净"))
        org.junit.Assert.assertEquals("烤甘了", f("烤干了"))
        // V6：词典已读对的词不乱改（包干 bāo gān），词典读错的口语词要改
        org.junit.Assert.assertEquals("包干到户", f("包干到户"))
        org.junit.Assert.assertEquals("一包甘粮", f("一包干粮"))
        org.junit.Assert.assertEquals("果甘", f("果干"))
        org.junit.Assert.assertEquals("甘爹", f("干爹"))
    }

    @Test
    fun `第二版词典核对规则`() {
        val f = { t: String -> PolyphoneFixer.apply(t) }
        org.junit.Assert.assertEquals("缘份", f("缘分"))
        org.junit.Assert.assertEquals("猛古", f("蒙古"))
        org.junit.Assert.assertEquals("楚理", f("处理"))
        org.junit.Assert.assertEquals("交我", f("教我"))
        org.junit.Assert.assertEquals("请教他人", f("请教他人"))
        org.junit.Assert.assertEquals("觉的。", f("觉得。"))
        org.junit.Assert.assertEquals("他静静的看她。", f("他静静地看她。"))
        org.junit.Assert.assertEquals("绕场一周", f("绕场一周"))
    }

    @Test
    fun `转转读四声`() {
        val f = { t: String -> PolyphoneFixer.apply(t) }
        org.junit.Assert.assertEquals("我去市场赚赚。", f("我去市场转转。"))
        org.junit.Assert.assertEquals("赚了一圈", f("转了一圈"))
        org.junit.Assert.assertEquals("转机", f("转机"))
    }

    @Test
    fun `选中读四声_中间不变`() {
        val f = { t: String -> PolyphoneFixer.apply(t) }
        org.junit.Assert.assertEquals("被选众了", f("被选中了"))
        org.junit.Assert.assertEquals("看众了", f("看中了"))
        org.junit.Assert.assertEquals("众奖", f("中奖"))
        org.junit.Assert.assertEquals("看中间", f("看中间"))
        org.junit.Assert.assertEquals("中间", f("中间"))
    }

    @Test
    fun 倒_躺下读三声_倒水保持四声() {
        assertTrue(com.yousheng.live.engine.tts.PolyphoneFixer.apply("瓶子被推倒了，水倒了一地。").contains("推岛"))
        assertTrue(com.yousheng.live.engine.tts.PolyphoneFixer.apply("他说完就晕倒下。").contains("晕岛"))
        assertTrue(com.yousheng.live.engine.tts.PolyphoneFixer.apply("帮我倒杯水，倒是挺急的。").contains("倒杯水"))
        assertTrue(com.yousheng.live.engine.tts.PolyphoneFixer.apply("帮我倒杯水，倒是挺急的。").contains("道是"))
    }
}
