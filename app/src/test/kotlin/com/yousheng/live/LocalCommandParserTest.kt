package com.yousheng.live.engine

import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.engine.command.LocalCommandParser
import com.yousheng.live.engine.command.VolumeChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** V1.2 F-20 本地指令引擎：需求文档示例句、否定形式、超界确认、多意图 PLAN_PATCH、编辑距离容错。 */
class LocalCommandParserTest {
    private val p = LocalCommandParser()

    private fun one(text: String): LocalCommandParser.Outcome = p.parse(text, CommandSource.VOICE)

    @Test fun normalize_convertsChineseNumbers() {
        assertEquals("3分钟", LocalCommandParser.normalize("三分钟"))
        assertEquals("15分钟", LocalCommandParser.normalize("十五分钟"))
        assertEquals("20分钟", LocalCommandParser.normalize("二十分钟"))
        assertEquals("25分钟", LocalCommandParser.normalize("二十五分钟"))
        assertEquals("来2条冷笑话", LocalCommandParser.normalize("来两条冷笑话"))
        assertEquals("60", LocalCommandParser.normalize("６０"))
        assertEquals("", LocalCommandParser.normalize("  "))
    }

    @Test fun playbackControls() {
        assertEquals(CommandAction.PAUSE, one("暂停一下").commands.single().action)
        assertEquals(CommandAction.HUMAN_TAKEOVER, one("我来说两句").commands.single().action)
        assertEquals(CommandAction.RESUME, one("继续").commands.single().action)
        assertEquals(CommandAction.RESUME, one("接着说").commands.single().action)
        assertEquals(CommandAction.SKIP_ITEM, one("下一条").commands.single().action)
        assertEquals(CommandAction.STOP, one("停止陪伴").commands.single().action)
        assertEquals(CommandAction.FAVORITE_CURRENT, one("把这个收藏").commands.single().action)
        assertEquals(CommandAction.BLOCK_CURRENT, one("别再讲这一条").commands.single().action)
    }

    @Test fun negation_neverBecomesThePositiveAction() {
        val o = one("不要暂停")
        assertEquals(CommandAction.RESUME, o.commands.single().action)
        assertFalse(o.needsConfirm)
        val gen = one("不要再生成了")
        assertEquals(CommandAction.SET_AUTOGEN, gen.commands.single().action)
        assertEquals("false", gen.commands.single().args["enabled"])
        val no = one("不要换方案")
        assertTrue(no.commands.isEmpty())
        assertTrue(no.needsConfirm)
    }

    @Test fun presetAndVoice() {
        val preset = one("换成开心茶馆").commands.single()
        assertEquals(CommandAction.SET_PRESET, preset.action)
        assertEquals("plan-joy", preset.args["id"])
        assertEquals("plan-calm", one("安静一点").commands.single().args["id"])
        val voice = one("换个温柔的女声").commands.single()
        assertEquals(CommandAction.SET_VOICE, voice.action)
        assertEquals("female", voice.args["gender"])
        assertEquals("温柔", voice.args["tag"])
        assertEquals("male", one("改成男声").commands.single().args["gender"])
        // 未知名字的「换成 X」交给服务按音色名找（找不到时服务列出可选项），不再弹「要打开方案列表吗」
        val unknown = one("换成深夜电台").commands.single()
        assertEquals(CommandAction.SET_VOICE, unknown.action)
        assertEquals("深夜电台", unknown.args["query"])
        assertEquals("小雅", one("换成小雅").commands.single().args["query"])
    }

    @Test fun insertSegment() {
        val c = one("接下来讲三个冷笑话").commands.single()
        assertEquals(CommandAction.INSERT_SEGMENT, c.action)
        assertEquals("jokes", c.args["categoryId"])
        assertEquals("3", c.args["count"])
        assertEquals(ApplyMode.AFTER_ITEM, c.applyMode)
        val m = one("三分钟诗词").commands.single()
        assertEquals("3", m.args["minutes"])
        assertEquals("poetry", m.args["categoryId"])
        val single = one("来个冷笑话").commands.single()
        assertEquals("jokes", single.args["categoryId"])
    }

    @Test fun adjustWeights_planPatch() {
        val o = one("多讲一些葫芦的知识，少一点诗词")
        val patch = o.commands.single()
        assertEquals(CommandAction.PLAN_PATCH, patch.action)
        assertEquals(ApplyMode.AFTER_ITEM, patch.applyMode)
        val json = patch.args["commands"]!!
        assertTrue(json, json.contains("\"action\":\"ADJUST_PLAN\"") && json.contains("\"categoryId\":\"gourd-craft\"") && json.contains("\"delta\":\"+1\""))
        assertTrue(json, json.contains("\"categoryId\":\"poetry\"") && json.contains("\"delta\":\"-1\""))
    }

    @Test fun planPatch_multiIntent() {
        val patch = one("三分钟诗词，再两条笑话，换温柔女声").commands.single()
        assertEquals(CommandAction.PLAN_PATCH, patch.action)
        val json = patch.args["commands"]!!
        assertTrue(json, json.contains("\"minutes\":\"3\"") && json.contains("\"count\":\"2\"") && json.contains("\"SET_VOICE\""))
    }

    @Test fun volumeAndDurations() {
        val music = one("音乐小一点").commands.single()
        assertEquals(CommandAction.SET_VOLUME, music.action)
        assertEquals(VolumeChannel.MUSIC.key, music.args["channel"])
        assertEquals("-10", music.args["delta"])
        val voice = one("人声调到六十").commands.single()
        assertEquals("60", voice.args["value"])
        assertEquals(VolumeChannel.VOICE.key, voice.args["channel"])
        assertEquals("5", one("只放音乐五分钟").commands.single().args["minutes"])
        assertEquals("2", one("先安静两分钟").commands.single().args["minutes"])
        assertEquals(CommandAction.SILENCE, one("先安静两分钟").commands.single().action)
        val over = one("人声调到二百")
        assertTrue(over.needsConfirm || over.commands.isEmpty())
    }

    @Test fun refreshAiRatioAutogen() {
        assertEquals(CommandAction.REFRESH, one("今天内容换一批").commands.single().action)
        val ai = one("原创多一点").commands.single()
        assertEquals(CommandAction.SET_AI_RATIO, ai.action)
        assertEquals("+0.1", ai.args["delta"])
        assertEquals("-0.1", one("原创少一点").commands.single().args["delta"])
    }

    @Test fun unknownGivesHintWithoutCommand() {
        val o = one("今天天气怎么样")
        assertTrue(o.commands.isEmpty())
        assertFalse(o.needsConfirm)
        assertTrue(o.message.contains("没听懂"))
        assertEquals(0f, o.confidence, 0.001f)
    }

    @Test fun fuzzyMatchesHomophoneCategory() {
        val lex = LocalCommandParser.Lexicon(
            presets = listOf(LocalCommandParser.Lexicon.Term("plan-hu", "葫说八道", listOf("胡说道"))),
            categories = LocalCommandParser().lexicon.categories,
        )
        val o = LocalCommandParser(lex).parse("换成胡说八道")
        val c = o.commands.single()
        assertEquals(CommandAction.SET_PRESET, c.action)
        assertEquals("plan-hu", c.args["id"])
        assertNull(LocalCommandParser(lex).parse("换成随便说说的").commands.singleOrNull()?.args?.get("id"))
    }

    /** 探针内置 6 条 ASR 口令（assets/probe/asr_cmd_*.wav）必须全部解析为预期动作且无需确认。 */
    @Test fun asrSampleCommands_mapToExpectedActions() {
        val expect = mapOf(
            "下一首" to CommandAction.SKIP_ITEM,
            "声音小一点" to CommandAction.SET_VOLUME,
            "暂停一下" to CommandAction.PAUSE,
            "换一个话题" to CommandAction.SKIP_ITEM,
            "今天的葫芦知识" to CommandAction.INSERT_SEGMENT,
            "继续播放" to CommandAction.RESUME,
        )
        expect.forEach { (text, action) ->
            val o = one(text)
            assertFalse("需要确认: " + text + " " + o.message, o.needsConfirm)
            assertEquals(text + " => " + o.message + " [" + o.commands.joinToString { it.action.name } + "]", 1, o.commands.size)
            assertEquals(text, action, o.commands.single().action)
        }
        assertEquals("voice", one("声音小一点").commands.single().args["channel"])
        assertEquals("-10", one("声音小一点").commands.single().args["delta"])
    }
}
