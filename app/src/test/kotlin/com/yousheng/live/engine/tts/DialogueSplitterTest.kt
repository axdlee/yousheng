package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 叙事稿引号对白切段 + 渲染器接入（2026-12-20 用户要求：故事里的对白用第二音色） */
class DialogueSplitterTest {
    private fun pieces(t: String) = DialogueSplitter.split(t).map { (if (it.dialogue) "D:" else "N:") + it.text }

    @Test
    fun `冒号引出的话是对白，旁白保留`() {
        val p = pieces("老张放下锤子：“今天的风挺好，不急。”他笑了笑。")
        assertEquals(listOf("N:老张放下锤子：", "D:“今天的风挺好，不急。”", "N:他笑了笑。"), p)
    }

    @Test
    fun `说话动词引出的话是对白，中间的旁白连接词留给主音色`() {
        val p = pieces("他说“别急”，又问“你渴不渴？”然后坐下。")
        assertEquals(listOf("N:他说", "D:“别急”", "N:，又问", "D:“你渴不渴？”", "N:然后坐下。"), p)
    }

    @Test
    fun `引用词语和书名不切`() {
        val p = pieces("这就是所谓的“慢工出细活”，《庄子》里也讲“庖丁解牛”。")
        assertEquals(listOf("N:这就是所谓的“慢工出细活”，《庄子》里也讲“庖丁解牛”。"), p)
    }

    @Test
    fun `独立成句且够长的引号算对白，太短的不算`() {
        assertEquals(listOf("N:门口传来一个声音。", "D:“谁在外面？进来吧。”"), pieces("门口传来一个声音。“谁在外面？进来吧。”"))
        assertEquals(1, DialogueSplitter.split("他写了一个“好”字。").size)
    }

    @Test
    fun `没闭合的引号原样保留`() {
        assertEquals(listOf("N:他说“今天不干了。"), pieces("他说“今天不干了。"))
    }

    @Test
    fun `无角色分段时切出对话角色，原片段停顿挪到最后一片`() {
        val src = listOf(SpeechPart("他问：“今晚还走吗？”然后不说话了。", pauseAfterMs = 600L, speedScale = 0.9f))
        val out = SoundScriptRenderer.withNarrativeDialogue(src)
        assertEquals(3, out.size)
        assertNull(out[0].role); assertEquals("他问：", out[0].text); assertEquals(0L, out[0].pauseAfterMs); assertEquals(0.9f, out[0].speedScale)
        assertEquals(SoundScriptRenderer.DIALOGUE_ROLE, out[1].role); assertEquals("“今晚还走吗？”", out[1].text)
        assertNull(out[2].role); assertEquals("然后不说话了。", out[2].text); assertEquals(600L, out[2].pauseAfterMs)
    }

    @Test
    fun `没有对白的片段与已有角色分段的素材原样返回`() {
        val plain = listOf(SpeechPart("没有引号的一段。", pauseAfterMs = 300L))
        assertEquals(plain, SoundScriptRenderer.withNarrativeDialogue(plain))
        val roles = listOf(SpeechPart("主播的话", role = null), SpeechPart("搭档的话", role = "搭档"))
        assertEquals(roles, SoundScriptRenderer.withNarrativeDialogue(roles))
        assertFalse(SoundScriptRenderer.withNarrativeDialogue(roles).any { it.role == SoundScriptRenderer.DIALOGUE_ROLE })
    }
}
