package com.yousheng.live.engine.tts

/** 合成后时长合理性（A1，2026-12-24；ADR 0029 补下界与统一判据）：防自回归模型续说 / 复读 / 吞字。
 *  上限兜住 MOSS 超短句「下一首。」实测 7.1 s / 4 字；下界只抓明显偏短（历史正常样本最短 0.13 秒/字）。 */
internal object TtsSanity {
    /** 正常播讲约 0.2 秒/字；实测正常样本最慢 2.4 倍（MOSS「稍等一下。」2.5 s / 5 字），取 3 倍 */
    private const val SEC_PER_CHAR_CAP = 0.6
    /** 余量：短句起播 / 收尾静音与句内自然停顿 */
    private const val SLACK_MS = 1500L
    /** 下界：0.06 秒/字 + 300 ms（放到正常最快的一半以下）；8 字起判，更短的句子没有「吞字」可言 */
    private const val SEC_PER_CHAR_FLOOR = 0.06
    private const val FLOOR_SLACK_MS = 300L
    private const val MIN_UNDERRUN_CHARS = 8
    /** 疑似偏短（走回识别抽查）的门槛：0.10 秒/字，至少 12 个可读字（与 TtsCoverage.MIN_CHARS 一致） */
    private const val SEC_PER_CHAR_SUSPECT = 0.10
    private const val MIN_SUSPECT_CHARS = 12
    /** MOSS 超短句不稳：2–6 字 6 条里 5 条续说 / 幻听（2026-12-24 实测），自动兜底链里少于这么多可读字时排到最后 */
    const val MOSS_SHORT_CHARS = 10

    const val OVERRUN = "输出异常：时长明显超过文本长度（疑似续说或复读）"
    const val UNDERRUN = "输出异常：时长明显短于文本长度（疑似吞字）"

    fun maxDurationMs(readableChars: Int): Long = (SEC_PER_CHAR_CAP * 1000 * readableChars).toLong() + SLACK_MS
    fun minDurationMs(readableChars: Int): Long = (SEC_PER_CHAR_FLOOR * 1000 * readableChars).toLong() + FLOOR_SLACK_MS

    /** 157 条正常样本 0 误报，只命中 MOSS「下一首。」（7.1 s，上限 3.9 s） */
    fun isOverrun(sampleCount: Int, sampleRate: Int, readableChars: Int): Boolean =
        readableChars > 0 && sampleRate > 0 && isOverrunMs(sampleCount * 1000L / sampleRate, readableChars)

    fun isOverrunMs(durationMs: Long, readableChars: Int): Boolean =
        readableChars > 0 && durationMs > maxDurationMs(readableChars)

    fun isUnderrunMs(durationMs: Long, readableChars: Int): Boolean =
        readableChars >= MIN_UNDERRUN_CHARS && durationMs < minDurationMs(readableChars)

    /** 统一输出时长判据：超长（续说 / 复读）或过短（吞字 / 空转）返回原因，合格返回 null */
    fun problem(durationMs: Long, readableChars: Int): String? = when {
        isOverrunMs(durationMs, readableChars) -> OVERRUN
        isUnderrunMs(durationMs, readableChars) -> UNDERRUN
        else -> null
    }

    /** 「疑似偏短」：正常语速不会触发（历史样本最短 0.13 秒/字），命中后由调用方再做一次回识别抽查 */
    fun suspiciouslyShort(durationMs: Long, readableChars: Int): Boolean =
        readableChars >= MIN_SUSPECT_CHARS && durationMs < (SEC_PER_CHAR_SUSPECT * 1000 * readableChars).toLong()

    /** 可读字数：只数文字与数字（标点、空白不算） */
    fun effectiveChars(text: String): Int = text.count { it.isLetterOrDigit() }

    /** 自动兜底链里 MOSS 不适合接这种超短句（显式指定 MOSS 引擎或固定 MOSS 音色不在此列） */
    fun tooShortForMoss(text: String): Boolean = effectiveChars(text) in 1 until MOSS_SHORT_CHARS
}