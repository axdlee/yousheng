package com.yousheng.live

import com.yousheng.live.core.model.BroadcasterProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class BroadcasterProfileTest {
    @Test
    fun factualBackground_dropsQuestionsAndPlaceholders() {
        val p = BroadcasterProfile(background = "我是小筑，一个爱做葫芦手作的人，待补充。做这行几年了？擅长雕刻还是彩绘？平时在工作室做烙画。")
        assertEquals("我是小筑，一个爱做葫芦手作的人。平时在工作室做烙画。", p.factualBackground())
    }

    @Test
    fun personaBlock_usesFactualBackground() {
        val p = BroadcasterProfile(background = "做竹编五年。想听什么？")
        assert(p.personaBlock().contains("背景介绍：做竹编五年。"))
        assert(!p.personaBlock().contains("想听什么"))
    }
}
