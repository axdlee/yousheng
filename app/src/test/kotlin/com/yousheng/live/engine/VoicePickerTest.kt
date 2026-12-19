package com.yousheng.live.engine

import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.VoicePicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** F-16 音色选择策略：固定 / 随机池（收藏优先、稳定种子）/ AI 搭配（标签匹配，兜底固定）。 */
class VoicePickerTest {
    private fun v(id: String, tags: String = "", fav: Boolean = false, builtin: Boolean = true) =
        VoiceProfile(id = id, engineId = "kokoro-fp32", modelVersion = "v1_1", speakerId = 0, displayName = id, tags = tags, builtin = builtin, favorite = fav)

    private val all = listOf(v("a", "温柔,女"), v("b", "沉稳,男"), v("c", "温柔,欢快", fav = true), v("d", "欢快", builtin = false))

    @Test fun fixedPrefersRequestedThenSettingThenFirst() {
        assertEquals("b", VoicePicker.pick("fixed", all, "b", "a")?.id)
        assertEquals("a", VoicePicker.pick("fixed", all, null, "a")?.id)
        assertEquals("a", VoicePicker.pick("fixed", all, "zzz", "nope")?.id)
        assertNull(VoicePicker.pick("fixed", emptyList(), null, "a"))
    }

    @Test fun randomUsesFavoritesAndStableSeed() {
        val r1 = VoicePicker.pick("random", all, "m-001", "a")?.id
        assertEquals("c", r1)                         // 只有 c 收藏 → 池里只有 c
        assertEquals(r1, VoicePicker.pick("random", all, "m-001", "a")?.id)
        val noFav = all.map { it.copy(favorite = false) }
        assertEquals("d", VoicePicker.pick("random", noFav, "m-001", "a")?.id)  // 无收藏 → 自定义优先
        val poolAll = all.map { it.copy(builtin = false, favorite = false) }
        // 全非内置且无收藏 → 池为全部：任意种子都落在池内，且不同种子有变化
        org.junit.Assert.assertTrue((1..50).map { VoicePicker.pick("random", poolAll, "m-" + it, "a")?.id }.all { it in all.map { v -> v.id } })
        org.junit.Assert.assertTrue((1..50).map { VoicePicker.pick("random", poolAll, "m-" + it, "a")?.id }.toSet().size > 1)
    }

    @Test fun aiMatchesHintsThenFallsBack() {
        assertEquals("c", VoicePicker.pick("ai", all, null, "a", listOf("温柔", "欢快"))?.id)   // c 命中 2 个标签
        assertEquals("b", VoicePicker.pick("ai", all, null, "a", listOf("男"))?.id)
        assertEquals("a", VoicePicker.pick("ai", all, null, "a", listOf("无匹配"))?.id)       // 兜底固定音色
        assertEquals("b", VoicePicker.pick("ai", all, "b", "a", emptyList())?.id)               // preferred 优先于固定
    }
}
