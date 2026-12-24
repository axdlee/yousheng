package com.yousheng.live.engine.tts

/**
 * 合成后回识别校验的文本部分（ADR 0028 A3）：把「送引擎的文本」与「ASR 听到的文本」都压成可读字符序列，
 * 算整体覆盖率与末段覆盖率，判定自回归模型有没有提前收束（漏读）或整段读坏。只做纯文本运算便于单测；ASR 调用在 MossCoverageVerifier。
 */
object TtsCoverage {
    /** 整体覆盖率下限。校准：47 条 MOSS 样本按静音分句后 Paraformer 回识别，正常样本最低 0.90；A05 的 0.78 是模型本身读坏（两套 ASR 一致），该判 */
    const val WHOLE_MIN = 0.70
    /** 末段覆盖率下限：末段是最后一个逗号 / 句号之后那一截，漏读时它整段不在（实测 0.00–0.13），正常样本最低 0.75 */
    const val FINAL_MIN = 0.50
    /** 末段至少这么多可读字：再短的话 ASR 错一两个字覆盖率就掉到门槛附近（T1 实测 4 字末段正好 0.5） */
    const val MIN_FINAL = 6

    /** 可读字不足这么多不校验：短句没有「末段」可言，续说归 A1 时长兜底 */
    const val MIN_CHARS = 12
    /** 汉字占比低于这个值不校验：中英混排的英文词 ASR 写法对不上（D01「GitHub / Kotlin」覆盖率 0.72），日文音色更是听不准 */
    const val CJK_MIN = 0.8

    private const val SENTENCE_END = "。！？!?；;\n"
    private const val CLAUSE_BREAK = "，、：,:…"
    private const val CLOSERS = "”’」』）)]}>"

    fun isCjk(ch: Char) = ch in '\u4e00'..'\u9fff'

    /** 只留汉字与字母（转小写）：数字与标点剔除——数字两头写法不一致（我们读「一百二十」，ASR 可能写 120） */
    fun readable(s: String): String {
        val sb = StringBuilder()
        for (ch in s) when {
            isCjk(ch) -> sb.append(ch)
            ch.isLetter() -> sb.append(ch.lowercaseChar())
        }
        return sb.toString()
    }

    fun cjkRatio(readable: String): Double =
        if (readable.isEmpty()) 0.0 else readable.count { isCjk(it) }.toDouble() / readable.length

    /** 最长公共子序列长度（按字符） */
    fun lcs(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var prev = IntArray(b.length + 1)
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            for (j in 1..b.length) cur[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] + 1 else maxOf(prev[j], cur[j - 1])
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    /**
     * 末段 = 最后一个句末标点之后的部分，再按逗号类标点从后往前并，凑够 6 个可读字为止（「茶也温着」4 个字太少：实测 ASR 写错两个字覆盖就掉到 0.5 的门槛上，
     * 并上「灯还亮着」变 8 个字才稳）。
     * 整段凑不够 4 个可读字返回 null（末尾是数字或单个词时没法判）。
     */
    fun finalClause(text: String): String? {
        // 先去掉收尾的句末标点与引号括号，再找上一个句末标点：它之后的就是末句
        val core = text.trimEnd { it.isWhitespace() || it in SENTENCE_END || it in CLOSERS }
        val cut = core.indexOfLast { it in SENTENCE_END }
        val last = if (cut >= 0) core.substring(cut + 1) else core
        val pieces = last.split(*(CLAUSE_BREAK + SENTENCE_END).toCharArray()).filter { it.isNotBlank() }
        val acc = StringBuilder()
        for (p in pieces.asReversed()) {
            acc.insert(0, p)
            val r = readable(acc.toString())
            if (r.length >= MIN_FINAL) return r
        }
        return null
    }

    data class Verdict(val skipped: Boolean, val whole: Double, val finalText: String?, val finalCoverage: Double?, val reason: String?)

    /** 不合格时 [reason] 带原因；[skipped] = 没法校验（短句 / 非中文为主 / ASR 没听到东西），一律放行 */
    fun check(text: String, heard: String): Verdict {
        val r = readable(text)
        if (r.length < MIN_CHARS || cjkRatio(r) < CJK_MIN) return Verdict(true, 0.0, null, null, null)
        val h = readable(heard)
        // ASR 什么都没听到：分不清是识别失败还是没声音，放行（没声音由空块 / 时长兜底管）
        if (h.isEmpty()) return Verdict(true, 0.0, null, null, null)
        val whole = lcs(r, h).toDouble() / r.length
        val fc = finalClause(text)
        // 末段只在听到的内容最后 1.5 倍末段长度里找：文本里前面重复过同一句不能算「末尾读到了」
        val fcov = fc?.let { lcs(it, h.takeLast(maxOf(it.length * 3 / 2, 10))).toDouble() / it.length }
        val reason = when {
            whole < WHOLE_MIN -> "整体覆盖 " + pct(whole)
            fcov != null && fcov < FINAL_MIN -> "末段「" + fc + "」覆盖 " + pct(fcov)
            else -> null
        }
        return Verdict(false, whole, fc, fcov, reason)
    }

    private fun pct(v: Double) = ((v * 100).toLong() / 100.0).toString()
}
