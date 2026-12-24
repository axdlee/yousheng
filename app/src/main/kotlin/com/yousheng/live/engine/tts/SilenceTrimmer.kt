package com.yousheng.live.engine.tts

import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 自回归模型输出的停顿压缩与尾部静音裁剪（A2，2026-12-24）：MOSS 句内停顿中位 480 ms、p90 1.25 s、最长 2.8 s，尾部静音最长 340 ms，
 * 比 Matcha / ZipVoice / Suxin 慢一拍。有声判定用 20 ms 帧 RMS 低于「最响帧 − [belowTopDb] dB」，与盘点脚本同一口径。
 */
internal object SilenceTrimmer {
    private fun frameDb(x: FloatArray, from: Int, fl: Int): Double {
        var sum = 0.0
        val to = min(x.size, from + fl)
        for (j in from until to) { val v = x[j].toDouble(); sum += v * v }
        return 10.0 * log10(sum / (to - from).coerceAtLeast(1) + 1e-12)
    }

    private fun silentFrames(x: FloatArray, hop: Int, nf: Int, belowTopDb: Float): BooleanArray {
        val db = DoubleArray(nf)
        var top = -1.0e9
        for (i in 0 until nf) {
            db[i] = frameDb(x, i * hop, hop)
            if (db[i] > top) top = db[i]
        }
        val sil = BooleanArray(nf)
        val gate = top - belowTopDb
        for (i in 0 until nf) sil[i] = db[i] < gate
        return sil
    }

    /**
     * 段落内部超过 [triggerMs] 的静音压到 [keepMs]（保留开头 [headMs] 的余韵与结尾 [keepMs] − [headMs] 的换气，接缝 10 ms 交叉淡化）；
     * 尾部静音不在这里处理，交给 [trimTail]。
     */
    fun compress(
        x: FloatArray, sampleRate: Int, keepMs: Int, triggerMs: Int, headMs: Int = 100,
        frameMs: Int = 20, belowTopDb: Float = 40f, fadeMs: Int = 10,
    ): FloatArray {
        if (x.isEmpty()) return x
        val hop = (sampleRate * frameMs / 1000).coerceAtLeast(1)
        val nf = x.size / hop
        if (nf == 0) return x
        val keep = sampleRate * keepMs / 1000
        val trig = sampleRate * triggerMs / 1000
        val head = min(keep, sampleRate * headMs / 1000)
        val sil = silentFrames(x, hop, nf, belowTopDb)
        val cuts = ArrayList<IntRange>()
        var i = 0
        while (i < nf) {
            if (!sil[i]) { i++; continue }
            var j = i
            while (j < nf && sil[j]) j++
            val from = i * hop
            val to = j * hop
            if (j < nf && to - from > trig && to - from > keep) cuts += (from + head) until (to - (keep - head))
            i = j
        }
        if (cuts.isEmpty()) return x
        val fadeWanted = sampleRate * fadeMs / 1000
        val fades = cuts.mapIndexed { k, c -> min(min(fadeWanted, (c.first - if (k == 0) 0 else cuts[k - 1].last + 1) / 2), (x.size - c.last - 1) / 2).coerceAtLeast(0) }
        val out = FloatArray(x.size - cuts.indices.sumOf { cuts[it].last + 1 - cuts[it].first + fades[it] })
        var pos = 0
        var src = 0
        for ((k, c) in cuts.withIndex()) {
            val f = fades[k]
            x.copyInto(out, pos, src, c.first - f)
            pos += c.first - f - src
            for (q in 0 until f) {
                val w = (q + 1f) / (f + 1)
                out[pos + q] = x[c.first - f + q] * (1 - w) + x[c.last + 1 + q] * w
            }
            pos += f
            src = c.last + 1 + f
        }
        x.copyInto(out, pos, src, x.size)
        return out
    }

    /** 最后一个有声帧之后的静音只留 [keepMs]，结尾 [fadeMs] 线性淡出 */
    fun trimTail(x: FloatArray, sampleRate: Int, keepMs: Int = 120, frameMs: Int = 20, belowTopDb: Float = 40f, fadeMs: Int = 10): FloatArray {
        if (x.isEmpty()) return x
        val hop = (sampleRate * frameMs / 1000).coerceAtLeast(1)
        val nf = x.size / hop
        if (nf == 0) return x
        val sil = silentFrames(x, hop, nf, belowTopDb)
        var last = nf - 1
        while (last >= 0 && sil[last]) last--
        if (last < 0) return x
        val end = min(x.size, (last + 1) * hop + sampleRate * keepMs / 1000)
        if (end >= x.size) return x
        val f = min(sampleRate * fadeMs / 1000, end / 2)
        for (k in 0 until f) x[end - 1 - k] *= k.toFloat() / f
        return x.copyOfRange(0, end)
    }

    /**
     * 按静音切成一句一段（回识别校验用）：相邻有声段间隔 ≥ [gapMs] 即断开；短于 [minMs] 的碎片丢给相邻段（不单独成段）。
     * Paraformer-small 整段送 20 s 以上的朗读会在少数样本上识别失败（47 条里 3 条只认出头一句），按句切开就正常。
     */
    fun segments(x: FloatArray, sampleRate: Int, gapMs: Int = 300, minMs: Int = 150, frameMs: Int = 20, belowTopDb: Float = 40f): List<FloatArray> {
        if (x.isEmpty()) return emptyList()
        val hop = (sampleRate * frameMs / 1000).coerceAtLeast(1)
        val nf = x.size / hop
        if (nf == 0) return listOf(x)
        val sil = silentFrames(x, hop, nf, belowTopDb)
        val gapFrames = (gapMs + frameMs - 1) / frameMs
        val minFrames = (minMs + frameMs - 1) / frameMs
        // 先把有声帧按间隔聚成段（帧区间 [a, b)）
        val runs = ArrayList<IntArray>()
        var i = 0
        while (i < nf) {
            if (sil[i]) { i++; continue }
            var j = i
            while (j < nf && !sil[j]) j++
            if (runs.isNotEmpty() && i - runs.last()[1] < gapFrames) runs.last()[1] = j else runs += intArrayOf(i, j)
            i = j
        }
        val kept = runs.filter { it[1] - it[0] >= minFrames }
        if (kept.isEmpty()) return listOf(x)
        return kept.map { r -> x.copyOfRange(r[0] * hop, min(x.size, r[1] * hop)) }
    }
}
