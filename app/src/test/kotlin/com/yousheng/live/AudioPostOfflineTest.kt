package com.yousheng.live.engine

import com.yousheng.live.engine.tts.AudioPost
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 离线评测用：把 /tmp/ys-fade 里的真机合成 WAV 过一遍 AudioPost，写到 /tmp/ys-fade/post（目录不存在则跳过） */
class AudioPostOfflineTest {
    @Test
    fun 真机样本前后对比() {
        val dir = File("/tmp/ys-fade")
        assumeTrue(dir.isDirectory)
        val out = File("/tmp/ys-fade/post"); out.mkdirs()
        for (f in dir.listFiles { x -> x.name.endsWith(".wav") && x.name.startsWith("ai-") }!!) {
            val bytes = f.readBytes()
            val n = (bytes.size - 44) / 2
            val x = FloatArray(n) { ByteBuffer.wrap(bytes, 44 + it * 2, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() / 32768f }
            val y = AudioPost.process(x, 24000)
            File(out, f.name).writeBytes(bytes.copyOfRange(0, 44) + ByteBuffer.allocate(y.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { for (s in y) putShort(s) }.array())
        }
    }
}
