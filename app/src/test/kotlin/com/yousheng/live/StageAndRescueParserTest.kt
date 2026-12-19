package com.yousheng.live.engine

import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.engine.command.LocalCommandParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** 阶段 05：手作阶段切换与救场助手的口语指令。 */
class StageAndRescueParserTest {
    private val p = LocalCommandParser()
    private fun one(text: String) = p.parse(text, CommandSource.VOICE).commands.single()

    @Test fun craftStage() {
        assertEquals("make", one("切到制作阶段").args["stage"])
        assertEquals(CommandAction.SET_STAGE, one("进入展示").action)
        assertEquals("pack", one("换成包装环节").args["stage"])
        assertEquals("select", one("现在转到选材").args["stage"])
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
