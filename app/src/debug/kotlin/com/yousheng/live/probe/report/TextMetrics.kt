package com.yousheng.live.probe.report

/** 文本比对指标（纯 Kotlin，可单元测试）。 */
object TextMetrics {
    /** 去掉标点与空白，只保留字母数字（中文按字）。 */
    fun normalize(s: String): String = s.filter { it.isLetterOrDigit() }

    /** 字错率（Levenshtein 编辑距离 / 参考字数）。 */
    fun cer(ref: String, hyp: String): Double {
        val r = normalize(ref)
        val h = normalize(hyp)
        if (r.isEmpty()) return if (h.isEmpty()) 0.0 else 1.0
        val dp = Array(h.length + 1) { IntArray(r.length + 1) }
        for (i in 0..h.length) dp[i][0] = i
        for (j in 0..r.length) dp[0][j] = j
        for (i in 1..h.length) for (j in 1..r.length) {
            val cost = if (h[i - 1] == r[j - 1]) 0 else 1
            dp[i][j] = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
        }
        return dp[h.length][r.length].toDouble() / r.length
    }
}
