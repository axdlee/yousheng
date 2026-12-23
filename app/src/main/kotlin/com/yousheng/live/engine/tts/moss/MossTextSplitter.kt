package com.yousheng.live.engine.tts.moss

/**
 * 官方 onnx_tts_runtime.py 的 split_voice_clone_text(max_tokens=75) 移植：
 * 单次生成最多 375 帧（12.5 Hz，约 30 s），长稿先按句切块，超长句再按子句、再按 token 预算切，相邻句贪心合并到预算内。
 * 纯 Kotlin，token 计数由调用方注入（分词器在引擎里）。
 */
internal class MossTextSplitter(private val countTokens: (String) -> Int, private val maxTokens: Int = 75) {
    fun split(raw: String): List<String> {
        val normalized = raw.trim()
        if (normalized.isEmpty()) return emptyList()
        val prepared = prepare(normalized)
        val sentenceCandidates = splitByPunctuation(prepared, SENTENCE_END).ifEmpty { listOf(prepared.trim()) }
        val slices = ArrayList<Pair<Int, String>>()
        for (candidate in sentenceCandidates) {
            val sentence = candidate.trim()
            if (sentence.isEmpty()) continue
            val sentenceTokens = countTokens(sentence)
            if (sentenceTokens <= maxTokens) { slices += sentenceTokens to sentence; continue }
            var clauses = splitByPunctuation(sentence, CLAUSE)
            if (clauses.size <= 1) clauses = listOf(sentence)
            for (c in clauses) {
                val clause = c.trim()
                if (clause.isEmpty()) continue
                val clauseTokens = countTokens(clause)
                if (clauseTokens <= maxTokens) { slices += clauseTokens to clause; continue }
                for (piece in splitByBudget(clause)) {
                    val p = piece.trim()
                    if (p.isNotEmpty()) slices += countTokens(p) to p
                }
            }
        }
        val chunks = ArrayList<String>()
        var current = ""
        var currentTokens = 0
        for ((tokens, text) in slices) {
            if (current.isEmpty()) { current = text; currentTokens = tokens; continue }
            if (currentTokens + tokens > maxTokens) {
                chunks += current.trim()
                current = text
                currentTokens = tokens
            } else {
                current = join(current, text)
                currentTokens = countTokens(current)
            }
        }
        if (current.isNotEmpty()) chunks += current.trim()
        // 单块也用 prepare 之后的文本：补上句末标点、英文短句的引导空格（此前单块直接返回原文，没有收尾标点的短句读起来生硬，复审 L7）
        return if (chunks.size == 1) listOf(prepared) else chunks
    }

    /** 块间静音：官方口径，空白分词 ≤4 个词（中文整块算 1）用 0.40 s，否则 0.24 s */
    fun pauseSeconds(chunk: String): Float =
        if (chunk.trim().split(' ').count { it.isNotEmpty() } <= 4) 0.40f else 0.24f

    private fun prepare(text: String): String {
        var s = text.replace('\r', ' ').replace('\n', ' ')
        while ("  " in s) s = s.replace("  ", " ")
        if (containsCjk(s)) {
            if (s.last() !in SENTENCE_END) s += "。"
            return s
        }
        if (s.first().isLowerCase()) s = s.first().uppercaseChar() + s.substring(1)
        if (s.last().isLetterOrDigit()) s += "."
        if (s.split(' ').count { it.isNotEmpty() } < 5) s = "        " + s
        return s
    }

    private fun splitByPunctuation(text: String, punctuation: Set<Char>): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            current.append(c)
            if (c in punctuation) {
                var look = i + 1
                while (look < text.length && text[look] in CLOSING) { current.append(text[look]); look++ }
                val sentence = current.toString().trim()
                if (sentence.isNotEmpty()) out += sentence
                current.setLength(0)
                while (look < text.length && text[look].isWhitespace()) look++
                i = look
                continue
            }
            i++
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) out += tail
        return out
    }

    /** 二分找 ≤ 预算的最长前缀，再在末尾 25 字内优先落在标点或空格上 */
    private fun splitByBudget(text: String): List<String> {
        var remaining = text.trim()
        if (remaining.isEmpty()) return emptyList()
        val pieces = ArrayList<String>()
        while (remaining.isNotEmpty()) {
            if (countTokens(remaining) <= maxTokens) { pieces += remaining; break }
            var best = 1
            var low = 1
            var high = remaining.length
            while (low <= high) {
                val middle = (low + high) / 2
                val candidate = remaining.substring(0, middle).trim()
                if (candidate.isEmpty()) { low = middle + 1; continue }
                if (countTokens(candidate) <= maxTokens) { best = middle; low = middle + 1 } else high = middle - 1
            }
            val prefix = remaining.substring(0, best)
            val scanMin = maxOf(-1, prefix.length - 25)
            var preferred = -1
            var index = prefix.length - 1
            while (index > scanMin) {
                if (prefix[index] in BOUNDARY) { preferred = index + 1; break }
                index--
            }
            var cut = if (preferred > 0) preferred else best
            var piece = remaining.substring(0, cut).trim()
            if (piece.isEmpty()) { piece = remaining.substring(0, best).trim(); cut = best }
            pieces += piece
            remaining = remaining.substring(cut).trim()
        }
        return pieces
    }

    private fun join(left: String, right: String): String =
        if (left.isEmpty()) right else if (right.isEmpty()) left
        else if (containsCjk(left) || containsCjk(right)) left + right else "$left $right"

    private fun containsCjk(s: String): Boolean =
        s.any { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF || it.code in 0x3000..0x303F || it.code in 0xFF00..0xFFEF }

    companion object {
        val SENTENCE_END: Set<Char> = ".!?。！？；;".toSet()
        val CLAUSE: Set<Char> = ",，、；;：:".toSet()
        val CLOSING: Set<Char> = "\"'”’)]}）】》」』".toSet()
        private val BOUNDARY: Set<Char> = CLAUSE + SENTENCE_END + ' '
    }
}