package com.yousheng.live.core.data

import java.security.MessageDigest
import kotlin.math.abs

/** 文本归一化与去重指纹（F-09）：精确哈希用于完全重复，N-gram SimHash 用于近似重复。 */
object TextNormalizer {
    private val noise = Regex("[\\s\\p{P}\\p{S}，。！？、；：“”‘’（）《》【】…—·]+")

    fun normalize(text: String): String = noise.replace(text.lowercase(), "")

    fun sha256(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(normalize(text).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** 字符 3-gram SimHash（64 位）：海明距离 ≤ 3 视为近似重复。 */
    fun simhash(text: String): Long {
        val t = normalize(text)
        if (t.length < 3) return t.hashCode().toLong()
        val weights = LongArray(64)
        var h = 1125899906842597L
        for (i in 0..t.length - 3) {
            val gram = t.substring(i, i + 3)
            var hv = h
            for (ch in gram) { hv = (hv xor ch.code.toLong()) * 1099511628211L }
            for (b in 0 until 64) if (hv and (1L shl b) != 0L) weights[b]++ else weights[b]--
        }
        var sig = 0L
        for (b in 0 until 64) if (weights[b] > 0) sig = sig or (1L shl b)
        return sig
    }

    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    fun isNearDuplicate(sigA: Long?, sigB: Long?): Boolean =
        sigA != null && sigB != null && hamming(sigA, sigB) <= 3

    /** 粗略口播时长估计（中文约 4.5 字/秒），用于未合成前的规划。 */
    fun estimateSpeechMs(text: String): Long = (normalize(text).length * 220L).coerceAtLeast(1500L)
}
