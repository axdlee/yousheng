package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 补充词典（assets/tts/lexicon-extra.txt）格式校验：ZipVoice 按最长匹配查词，条目格式必须是「词 音节…」且含「得」的条目读 děi（d0 ei3）。 */
class LexiconExtraTest {
    private val lines: List<String> by lazy {
        val f = sequenceOf(File("src/main/assets/tts/lexicon-extra.txt"), File("app/src/main/assets/tts/lexicon-extra.txt")).first { it.isFile }
        f.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
    }

    @Test fun 每条都是词加音节_含得的条目读děi() {
        assertTrue(lines.size >= 50)
        lines.forEach { l ->
            val p = l.split(" ")
            assertTrue(l, p.size >= 3)
            assertTrue(l, p[0].length >= 2 && p[0].contains('得'))
            assertTrue(l, p.any { it == "d0" } && p.any { it == "ei3" })
        }
    }

    @Test fun 得字替换规则不与补充词典冲突() {
        // PolyphoneFixer 不碰「得」；「那得看你」原样送引擎，由词典给 děi
        assertEquals("那得看你。", PolyphoneFixer.apply("那得看你。"))
        assertEquals("那得花不少钱。", PolyphoneFixer.apply("那得花不少钱。"))
    }
}
