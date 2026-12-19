package com.yousheng.live.engine

import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.ProfileAssistant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** 「AI 帮我填」草稿合并：换人设时旧档案的特长/禁忌不能混进新草稿 */
class ProfileAssistantTest {
    private val assistant = ProfileAssistant(LlmClient())

    private fun draft(specialties: String, avoid: String) = Json.parseToJsonElement(
        """{"profile":{"name":"阿禾","specialties":[$specialties],"avoid":[$avoid]}}"""
    ).jsonObject

    @Test fun 换人设时特长与禁忌以模型为准不混入旧档案() {
        val old = BroadcasterProfile(name = "老周", topics = listOf("葫芦烙画"), specialties = listOf("葫芦烙画", "葫芦雕刻"), avoid = listOf("老档案的禁忌"))
        val d = assistant.parse(draft("\"竹编\",\"藤编\"", "\"政治话题\""), old, emptyList())
        assertEquals("阿禾", d.profile.name)
        assertEquals(listOf("竹编", "藤编"), d.profile.specialties)
        assertEquals(listOf("政治话题"), d.profile.avoid)
    }

    @Test fun 模型没给列表时沿用旧档案() {
        val old = BroadcasterProfile(name = "老周", specialties = listOf("葫芦烙画"), avoid = listOf("政治话题"))
        val d = assistant.parse(draft("", ""), old, emptyList())
        assertEquals(listOf("葫芦烙画"), d.profile.specialties)
        assertEquals(listOf("政治话题"), d.profile.avoid)
    }
}