package com.yousheng.live.engine.tts

import kotlin.math.min

/**
 * 段内句间停顿（A2，2026-12-24 节奏统一）：段与段之间的停顿由 PlaybackService 按剧本补静音；一段内部还有多个句子时，
 * 各本地引擎自己分句合成，句间停顿在这里统一——此前 Matcha 整段送模型，句末停顿实测只有 120 ms（中位），ZipVoice 分句 crossfade 后约 100 ms。
 */
internal object SentencePacing {
    /** 句末（。！？…）之后的停顿，与 SoundScriptRenderer.basePauseMs 的句末口径一致 */
    const val SENTENCE_MS = 350L
    /** 分号之后的停顿（句中停顿口径） */
    const val CLAUSE_MS = 150L
    private const val SENTENCE_END = "。！？!?…"
    private const val CLAUSE_END = "；;"
    /** 句末标点后面跟着的收尾符号（引号 / 括号 / 再来的同类标点）跟句走，不算新句 */
    private const val CLOSERS = "”』」）》〉】’‘\"'"

    class Piece(val text: String, val pauseMs: Long)

    /** 按句末 / 分号标点切句，保留标点；连写的同类标点（？！」）与随后的收尾引号 / 括号跟句走；不含可读字的片段丢弃 */
    fun split(text: String): List<Piece> {
        val out = ArrayList<Piece>()
        val s = text.trim()
        var start = 0
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch in SENTENCE_END || ch in CLAUSE_END) {
                var j = i + 1
                while (j < s.length && (s[j] in SENTENCE_END || s[j] in CLAUSE_END || s[j] in CLOSERS)) j++
                val pause = if ((i until j).any { s[it] in SENTENCE_END }) SENTENCE_MS else CLAUSE_MS
                out += Piece(s.substring(start, j).trim(), pause)
                start = j
                i = j
            } else i++
        }
        val tail = s.substring(start).trim()
        if (tail.isNotEmpty()) out += Piece(tail, 0L)
        return out.filter { ZipVoicePrep.readableCount(it.text) > 0 }
    }

    /** 这段文本是否以句末标点结束（收尾引号 / 括号不算） */
    fun endsSentence(text: String): Boolean {
        for (i in text.indices.reversed()) {
            val c = text[i]
            if (c.isWhitespace() || c in CLOSERS) continue
            return c in SENTENCE_END
        }
        return false
    }

    /**
     * 分句合成后的拼接：[pauseMs] 是每块之后要补的停顿（最后一块的不用），0 表示与下一块直接 crossfade（同一句被切碎的接缝）；
     * 带停顿的接缝两侧各做 [fadeMs] 线性淡出 / 淡入再补静音，避免首尾电平不为 0 产生咔哒。
     */
    fun stitch(chunks: List<FloatArray>, pauseMs: IntArray, sampleRate: Int, fadeMs: Int = 10): FloatArray {
        if (chunks.isEmpty()) return FloatArray(0)
        if (chunks.size == 1) return chunks[0].copyOf()
        // 连续无停顿的块为一组（组内沿用 crossfadeConcat），组后补静音
        val groups = ArrayList<Pair<ArrayList<FloatArray>, Int>>()
        var run = ArrayList<FloatArray>()
        for (i in chunks.indices) {
            run += chunks[i]
            val gap = pauseMs.getOrElse(i) { 0 }
            if (gap > 0 || i == chunks.lastIndex) { groups += run to gap; run = ArrayList() }
        }
        val fade = sampleRate * fadeMs / 1000
        val gaps = IntArray(groups.size) { if (it < groups.lastIndex) sampleRate * groups[it].second / 1000 else 0 }
        val baked = groups.mapIndexed { gi, (run, _) ->
            val g = ZipVoicePrep.crossfadeConcat(run, sampleRate)
            val f = min(fade, g.size / 4)
            if (f > 0) {
                if (gi > 0) for (k in 0 until f) g[k] *= k.toFloat() / f
                if (gi < groups.lastIndex) for (k in 0 until f) g[g.size - 1 - k] *= k.toFloat() / f
            }
            g
        }
        val out = FloatArray(baked.sumOf { it.size } + gaps.sum())
        var pos = 0
        baked.forEachIndexed { gi, g ->
            g.copyInto(out, pos)
            pos += g.size + gaps[gi]
        }
        return out
    }
}
