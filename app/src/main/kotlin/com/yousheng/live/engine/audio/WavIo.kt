package com.yousheng.live.engine.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavIo {
    class WavData(val samples: ShortArray, val sampleRate: Int, val channels: Int) {
        val durationSec: Float get() = if (sampleRate == 0) 0f else samples.size / channels.toFloat() / sampleRate
    }

    /** 写 PCM16 WAV（AudioRecord/Kokoro 原始采样的留证格式）。 */
    fun write(file: File, samples: ShortArray, sampleRate: Int, channels: Int = 1) {
        val dataBytes = samples.size * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()); buf.putInt(36 + dataBytes); buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray()); buf.putInt(16); buf.putShort(1); buf.putShort(channels.toShort())
        buf.putInt(sampleRate); buf.putInt(sampleRate * channels * 2); buf.putShort((channels * 2).toShort()); buf.putShort(16)
        buf.put("data".toByteArray()); buf.putInt(dataBytes)
        samples.forEach { buf.putShort(it) }
        file.parentFile?.mkdirs()
        // 先写 .tmp 再改名：写到一半被杀/断电不会留下半个 WAV 被当成完整缓存（第十一轮审计）
        val tmp = File(file.parentFile, file.name + "." + System.nanoTime() + ".tmp")   // 带唯一后缀：同名的两路并发写不共用一个临时文件
        try {
            tmp.writeBytes(buf.array())
            if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /** 读 WAV：支持 PCM16 / PCM32 / float32，多声道只取第一声道。 */
    fun read(file: File): WavData {
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(12)
            raf.readFully(header)
            require(String(header, 0, 4) == "RIFF" && String(header, 8, 4) == "WAVE") { "不是 WAV 文件" }
            var fmt: ByteBuffer? = null
            var data: ByteBuffer? = null
            while (true) {
                val chunkHead = ByteArray(8)
                if (raf.read(chunkHead) < 8) break
                val id = String(chunkHead, 0, 4)
                // 流式服务端写出的 WAV 其 RIFF/data 长度可能是 0xFFFFFFFF（未知）：按实际剩余文件长度截断
                val declared = ByteBuffer.wrap(chunkHead).order(ByteOrder.LITTLE_ENDIAN).getInt(4).toLong() and 0xffffffffL
                val size = minOf(declared, raf.length() - raf.filePointer).toInt()
                val body = ByteArray(size)
                if (id == "fmt " || id == "data") {
                    raf.readFully(body)
                    val bb = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
                    if (id == "fmt ") fmt = bb else data = bb
                } else {
                    raf.seek(raf.filePointer + size + (size and 1))
                }
                if (fmt != null && data != null) break
            }
            val f = fmt ?: error("WAV 缺少 fmt 块")
            val d = data ?: error("WAV 缺少 data 块")
            val audioFormat = f.short.toInt()
            val channels = f.short.toInt()
            val sampleRate = f.int
            f.int // byteRate
            f.short // blockAlign
            val bits = f.short.toInt()
            val bytesPerSample = bits / 8
            val frames = d.remaining() / bytesPerSample / channels
            val out = ShortArray(frames)
            fun skip(): Int { var x = 0; for (c in 1 until channels) { x = if (bytesPerSample == 2) d.short.toInt() else d.int }; return x }
            for (i in 0 until frames) {
                out[i] = when (audioFormat to bits) {
                    1 to 16 -> d.short.also { skip() }
                    1 to 32 -> (d.int / 65536).toShort().also { skip() }
                    3 to 32 -> (d.float.coerceIn(-1f, 1f) * 32767f).toInt().toShort().also { skip() }
                    else -> error("不支持的 WAV 格式 audioFormat=" + audioFormat + " bits=" + bits)
                }
            }
            return WavData(out, sampleRate, channels)
        }
    }

    fun toFloat(samples: ShortArray): FloatArray = FloatArray(samples.size) { samples[it] / 32768f }

    /** 线性插值重采样（SenseVoice 固定 16 kHz 输入，Kokoro 输出 24 kHz）。 */
    fun resample(src: ShortArray, srcRate: Int, dstRate: Int): ShortArray {
        if (srcRate == dstRate || src.isEmpty()) return src
        val ratio = srcRate.toDouble() / dstRate
        val n = (src.size / ratio).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val pos = i * ratio
            val i0 = pos.toInt()
            val frac = pos - i0
            val s0 = src[i0]
            val s1 = src[minOf(i0 + 1, src.size - 1)]
            out[i] = (s0 + (s1 - s0) * frac).toInt().toShort()
        }
        return out
    }

    /** dBFS RMS；全零返回 -120。 */
    fun rmsDb(samples: ShortArray, from: Int = 0, to: Int = samples.size): Double {
        if (to <= from) return -120.0
        var acc = 0.0
        for (i in from until to) {
            val v = samples[i] / 32768.0
            acc += v * v
        }
        val rms = Math.sqrt(acc / (to - from))
        return if (rms <= 0.0) -120.0 else 20 * Math.log10(rms)
    }

    fun peak(samples: ShortArray, from: Int = 0, to: Int = samples.size): Int {
        var p = 0
        for (i in from until to) p = maxOf(p, Math.abs(samples[i].toInt()))
        return p
    }
}
