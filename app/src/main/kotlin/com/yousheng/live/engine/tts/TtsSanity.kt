package com.yousheng.live.engine.tts

/** 合成后时长合理性（A1，2026-12-24）：防自回归模型续说 / 复读。MOSS 超短句实测「下一首。」7.1 s / 4 字，靠时长上限兜住 */
internal object TtsSanity {
    /** 正常播讲约 0.2 秒/字；实测正常样本最慢 2.4 倍（MOSS「稍等一下。」2.5 s / 5 字），取 3 倍 */
    private const val SEC_PER_CHAR_CAP = 0.6
    /** 余量：短句起播 / 收尾静音与句内自然停顿 */
    private const val SLACK_MS = 1500L

    fun maxDurationMs(readableChars: Int): Long = (SEC_PER_CHAR_CAP * 1000 * readableChars).toLong() + SLACK_MS

    /** 157 条正常样本 0 误报，只命中 MOSS「下一首。」（7.1 s，上限 3.9 s） */
    fun isOverrun(sampleCount: Int, sampleRate: Int, readableChars: Int): Boolean =
        readableChars > 0 && sampleRate > 0 && isOverrunMs(sampleCount * 1000L / sampleRate, readableChars)

    fun isOverrunMs(durationMs: Long, readableChars: Int): Boolean =
        readableChars > 0 && durationMs > maxDurationMs(readableChars)
}
