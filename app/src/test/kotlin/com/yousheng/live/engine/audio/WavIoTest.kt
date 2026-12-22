package com.yousheng.live.engine.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WavIoTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun writeThenReadRoundTripsPcm16() {
        val samples = ShortArray(1600) { (1000 * kotlin.math.sin(it * 0.12)).toInt().toShort() }
        val f = tmp.newFile("a.wav")
        WavIo.write(f, samples, 16000)
        val back = WavIo.read(f)
        assertEquals(16000, back.sampleRate)
        assertEquals(1, back.channels)
        assertEquals(1600, back.samples.size)
        assertTrue(back.samples.indices.all { back.samples[it] == samples[it] })
    }

    @Test
    fun resampleChangesLengthProportionally() {
        val src = ShortArray(16000) { it.toShort() }
        assertEquals(8000, WavIo.resample(src, 16000, 8000).size)
        assertEquals(24000, WavIo.resample(src, 16000, 24000).size)
        assertEquals(src, WavIo.resample(src, 16000, 16000))
    }

    @Test
    fun rmsAndPeakOfSilenceAndFullScale() {
        assertEquals(-120.0, WavIo.rmsDb(ShortArray(1000)), 0.0)
        assertEquals(0, WavIo.peak(ShortArray(1000)))
        val loud = ShortArray(1000) { 32767 }
        assertEquals(32767, WavIo.peak(loud))
        assertEquals(0.0, WavIo.rmsDb(loud), 0.01)
    }

    /** 先写 .tmp 再改名：写完后目录里只有目标文件，没有半截临时文件（第十一轮） */
    @Test
    fun 写入后不留临时文件且长度正确() {
        val dir = java.nio.file.Files.createTempDirectory("wavio").toFile()
        try {
            val f = java.io.File(dir, "a.wav")
            WavIo.write(f, shortArrayOf(1, -2, 3), 16000)
            assertTrue(f.exists())
            assertEquals(44L + 6L, f.length())
            assertEquals("目录里只能有目标文件", 1, dir.listFiles()!!.size)
            assertEquals(3, WavIo.read(f).samples.size)
        } finally { dir.deleteRecursively() }
    }
}
