package com.yousheng.live.engine.tts

/**
 * Suxin-Light 的分句与拼接，逐行对照官方 suxin_tts/synthesizer.py（split_sentences / _trim_silence / _crossfade / _stitch_stream_chunk），ADR 0027。
 * 此前前端「攒到 128 音素后逢标点即切」再硬拼：接缝两侧是两次独立推理的输出，没有淡入淡出、没有静音归一，句边容易出「咔」或拖尾。
 * 官方口径：句末标点切句，≤ 80 字整句送；更长的按子句标点切（子句 ≥ 6 字即收），没有标点的长句在 120 字处强切（优先切在空格上）；
 * 每块先裁掉首尾静音，块间 64 样本交叉淡化并补 50 ms 静音。纯 Kotlin，JVM 单测直接对着官方行为验。
 */
internal object SuxinStitcher {
    private val SENTENCE = Regex("([。？！；\\n?!;]|(?<!\\d)\\.(?!\\d))")
    private val CLAUSE = Regex("([，、：]|(?<!\\d)[,:](?!\\d))")
    private const val CLAUSE_SPLIT_THRESHOLD = 80
    private const val FORCE_SPLIT_LIMIT = 120
    /** 子句缓冲攒够这个长度才在子句标点处收（官方 len(sub_buf) >= 6） */
    private const val CLAUSE_MIN = 6
    const val INTER_SENTENCE_SILENCE = 0.05f
    const val CROSSFADE_SAMPLES = 64

    /** 官方 split_sentences：返回的每条都带上自己的句末标点 */
    fun splitSentences(text: String): List<String> {
        // 官方：正文与分隔符依次攒进 buf，遇到句末标点就把 buf（含标点）收成一句
        val sentences = ArrayList<String>()
        val buf = StringBuilder()
        splitOn(text, SENTENCE) { part, isDelimiter ->
            buf.append(part)
            if (isDelimiter) {
                val s = buf.toString().trim()
                if (s.isNotEmpty()) sentences += s
                buf.setLength(0)
            }
        }
        buf.toString().trim().takeIf { it.isNotEmpty() }?.let { sentences += it }
        val result = ArrayList<String>()
        for (sent in sentences) {
            if (sent.length <= CLAUSE_SPLIT_THRESHOLD) {
                result += sent
                continue
            }
            val sub = StringBuilder()
            splitOn(sent, CLAUSE) { part, isDelimiter ->
                sub.append(part)
                if (isDelimiter && sub.length >= CLAUSE_MIN) {
                    result += sub.toString().trim()
                    sub.setLength(0)
                } else if (sub.length >= FORCE_SPLIT_LIMIT) {
                    while (sub.length >= FORCE_SPLIT_LIMIT) {
                        val s = sub.toString()
                        val cut = forceCutPos(s)
                        result += s.substring(0, cut).trim()
                        sub.setLength(0)
                        sub.append(s, cut, s.length)
                    }
                }
            }
            val tail = sub.toString().trim()
            if (tail.isNotEmpty()) result += tail
        }
        return result.filter { it.isNotEmpty() }
    }

    /** 把文本按分隔正则切成「正文 / 分隔符 / 正文…」依次回调（等价 Python re.split 带捕获组的扁平结果） */
    private inline fun splitOn(text: String, delimiters: Regex, onPart: (String, Boolean) -> Unit) {
        var last = 0
        for (m in delimiters.findAll(text)) {
            if (m.range.first > last) onPart(text.substring(last, m.range.first), false)
            onPart(m.value, true)
            last = m.range.last + 1
        }
        if (last < text.length) onPart(text.substring(last), false)
    }

    /** 官方 _force_cut_pos：前 120 字里靠后半段的最后一个空格处切，没有就切在 120 */
    internal fun forceCutPos(buffer: String): Int {
        val head = if (buffer.length > FORCE_SPLIT_LIMIT) buffer.substring(0, FORCE_SPLIT_LIMIT) else buffer
        val sp = head.lastIndexOf(' ')
        return if (sp > FORCE_SPLIT_LIMIT / 2) sp + 1 else FORCE_SPLIT_LIMIT
    }

    /** 官方 _trim_silence：按窗峰值找首尾有声范围，起点前留 200 样本、终点 = 末个有声窗起点 + 窗长 400 + 300 样本 */
    fun trimSilence(audio: FloatArray): FloatArray {
        val n = audio.size
        if (n < 1024) return audio
        var peak = 0f
        for (a in audio) { val v = kotlin.math.abs(a); if (v > peak) peak = v }
        if (peak < 1e-6f) return audio
        val threshold = maxOf(peak * 0.015f, 1e-3f)
        val window = 400
        val hop = window / 2
        val nWindows = (n - window) / hop + 1
        if (nWindows <= 0) return audio
        var first = -1
        var lastAbove = -1
        for (i in 0 until nWindows) {
            val start = i * hop
            var energy = 0f
            for (k in start until start + window) { val v = kotlin.math.abs(audio[k]); if (v > energy) energy = v }
            if (energy > threshold) {
                if (first < 0) first = i
                lastAbove = i
            }
        }
        if (first < 0) return audio.copyOf(100)
        val from = maxOf(0, first * hop - 200)
        val to = minOf(n, (lastAbove + 1) * hop + window + 300)
        return audio.copyOfRange(from, to)
    }

    /** 官方 _crossfade：上一块末 n 个样本淡出、下一块首 n 个样本淡入，中间补静音 */
    fun crossfade(prev: FloatArray, curr: FloatArray, silence: FloatArray): FloatArray {
        val n = minOf(CROSSFADE_SAMPLES, prev.size / 4, curr.size / 4)
        if (n <= 0) return concat(prev, silence, curr)
        val out = FloatArray(prev.size + silence.size + curr.size)
        var o = 0
        for (i in 0 until prev.size) {
            val fade = if (i >= prev.size - n) 1f - (i - (prev.size - n)).toFloat() / (n - 1) else 1f
            out[o++] = prev[i] * fade
        }
        for (s in silence) out[o++] = s
        for (i in 0 until curr.size) {
            val fade = if (i < n) i.toFloat() / (n - 1) else 1f
            out[o++] = curr[i] * fade
        }
        return out
    }

    /**
     * 官方 synthesize_long：逐句合成（空块跳过）→ 裁静音 → 与上一块交叉淡化（这里每个接缝都补停顿，不只是成对的那些）。
     * 句末接缝补 [sentenceGapMs]（A2 节奏统一：与 Matcha / ZipVoice 同口径的 350 ms × 倍率；官方为 50 ms），子句接缝仍补 50 ms。
     */
    fun synthesizeLong(
        text: String,
        sampleRate: Int,
        sentenceGapMs: Int = (INTER_SENTENCE_SILENCE * 1000).toInt(),
        synth: (String) -> FloatArray,
    ): FloatArray {
        val clauseSilence = FloatArray((sampleRate * INTER_SENTENCE_SILENCE).toInt())
        val sentenceSilence = FloatArray((sampleRate * sentenceGapMs.coerceAtLeast(0) / 1000))
        val out = ArrayList<FloatArray>()
        var tail: FloatArray? = null   // 等着和下一句交叉淡化的一块
        var prevText = ""
        for (sentence in splitSentences(text)) {
            val audio = synth(sentence)
            if (audio.isEmpty()) continue
            val trimmed = trimSilence(audio)
            val t = tail
            if (t == null) {
                // 官方成对拼接会让第 3、5… 句直接硬接在上一对后面（没有停顿）：这里每个接缝都补，两侧都是裁过静音的近零边
                if (out.isNotEmpty()) out += if (SentencePacing.endsSentence(prevText)) sentenceSilence else clauseSilence
                tail = trimmed
            } else {
                out += crossfade(t, trimmed, if (SentencePacing.endsSentence(prevText)) sentenceSilence else clauseSilence)
                tail = null
            }
            prevText = sentence
        }
        tail?.let { out += it }
        return concat(*out.toTypedArray())
    }

    private fun concat(vararg parts: FloatArray): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var o = 0
        for (p in parts) {
            p.copyInto(out, o)
            o += p.size
        }
        return out
    }
}
