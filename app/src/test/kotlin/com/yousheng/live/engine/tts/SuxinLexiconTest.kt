package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SuxinLexiconTest {
    @Test fun convertsInitialAndZeroInitial() {
        assertEquals("那得 n a 4 d ei 3", SuxinLexicon.convert("那得 n0 a4 d0 ei3"))
        assertEquals("儿 Ø er 2", SuxinLexicon.convert("儿  er2"))
        assertEquals("真得 zh en 1 d ei 3", SuxinLexicon.convert("真得 zh0 en1 d0 ei3"))
    }

    @Test fun skipsCommentsAndBrokenLines() {
        assertNull(SuxinLexicon.convert("# 注释"))
        assertNull(SuxinLexicon.convert(""))
        assertNull(SuxinLexicon.convert("那得 n0 a4"))
        assertNull(SuxinLexicon.convert("那得 n0 ax d0 ei3"))
    }

    @Test fun loadsWholeExtraFile() {
        val lines = sequenceOf("# x", "那得 n0 a4 d0 ei3", "就得 j0 iu4 d0 ei3")
        assertEquals(listOf("那得 n a 4 d ei 3", "就得 j iu 4 d ei 3"), SuxinLexicon.fromZipVoiceLines(lines))
    }
}