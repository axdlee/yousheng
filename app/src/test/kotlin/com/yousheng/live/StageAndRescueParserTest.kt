package com.yousheng.live.engine

import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.core.model.BroadcasterProfileRuntime
import com.yousheng.live.core.model.StageRule
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.engine.command.LocalCommandParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** 阶段 05：手作阶段切换与救场助手的口语指令。 */
class StageAndRescueParserTest {
    private val p = LocalCommandParser()
    private fun one(text: String) = p.parse(text, CommandSource.VOICE).commands.single()

    @Test fun stageSwitch() {
        // ADR 0020：默认阶段为通用四段（开场/正题/互动/收尾），不再有手作阶段词
        assertEquals("main", one("切到正题阶段").args["stage"])
        assertEquals(CommandAction.SET_STAGE, one("进入互动").action)
        assertEquals("close", one("换成收尾环节").args["stage"])
        assertEquals("open", one("现在转到开场").args["stage"])
    }

    @Test fun customStageName() {
        val saved = BroadcasterProfileRuntime.current
        try {
            BroadcasterProfileRuntime.current = BroadcasterProfile(stages = listOf(StageRule("st-a", "讲茶"), StageRule("st-b", "泡茶")))
            // 词表在构造解析器时生成，换了档案要新建一个（服务里 refreshLexicon 会重建）
            val custom = LocalCommandParser()
            assertEquals("st-a", custom.parse("切到讲茶阶段", CommandSource.VOICE).commands.single().args["stage"])
            assertEquals(CommandAction.SET_STAGE, custom.parse("进入泡茶", CommandSource.VOICE).commands.single().action)
        } finally {
            BroadcasterProfileRuntime.current = saved
        }
    }

    @Test fun rescue() {
        val a = one("救场一下")
        assertEquals(CommandAction.INSERT_SEGMENT, a.action)
        assertEquals("jokes", a.args["categoryId"])
        assertEquals("1", a.args["count"])
        assertEquals("riddles", one("来个谜语").args["categoryId"])
        assertEquals("warm", one("说句暖心的寄语").args["categoryId"])
    }
}
