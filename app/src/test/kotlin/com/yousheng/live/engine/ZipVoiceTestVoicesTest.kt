package com.yousheng.live.engine

import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.ZipVoiceProfiles
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 语晴（news-female-2）默认隐藏后：晓岚与远山保留、旧库里的语晴归入 removed 清理（2026-12-23）。 */
class ZipVoiceTestVoicesTest {
    private fun vp(id: String, builtin: Boolean) = VoiceProfile(id, ZipVoiceTtsEngine.ID, ZipVoiceTtsEngine.MODEL_VERSION, 0, id, builtin = builtin)

    @Test
    fun `语晴被隐藏而晓岚与远山保留`() {
        assertFalse(ZipVoiceTtsEngine.includeTestStem("news-female-2"))
        assertTrue(ZipVoiceTtsEngine.includeTestStem("news-female"))
        assertTrue(ZipVoiceTtsEngine.includeTestStem("leijun-1"))
    }

    @Test
    fun `MOSS 默认音色是灵语`() {
        assertEquals("moss:Lingyu", com.yousheng.live.engine.tts.moss.MossTtsEngine.DEFAULT_VOICE_ID)
        assertEquals("moss:Lingyu", com.yousheng.live.engine.tts.FixedLocalEngines.spec("moss-nano")?.defaultVoiceId)
    }

    @Test
    fun `旧库里的语晴判为下架示例而晓岚与用户克隆不误判`() {
        val xiaolan = vp("zv:test-news-female", true)
        val yuqing = vp("zv:test-news-female-2", true)
        val clone = vp("zv:my-voice", false)
        val freshIds = setOf(xiaolan.id, clone.id)
        val retired = ZipVoiceProfiles.retiredSamples(mapOf(xiaolan.id to xiaolan, yuqing.id to yuqing, clone.id to clone), freshIds)
        assertEquals(listOf("zv:test-news-female-2"), retired.map { it.id })
    }
}
