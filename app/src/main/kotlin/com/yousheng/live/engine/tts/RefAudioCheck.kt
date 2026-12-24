package com.yousheng.live.engine.tts

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 参考音频导入体检（纯 DSP，不依赖模型；阈值依据见 ADR 0024）。
 * ZipVoice 是零样本克隆：参考里的停顿底噪、削顶毛刺会被原样「学」进每一条合成里，事后在输出上救不回来
 * （2026-12-23 调研 E2：对合成输出做降噪会把轻声语音当噪声吃掉），所以只能在导入这一关量出来。
 * 指标口径：20 ms 帧电平算底噪；相邻样本差 > 0.6 满幅算一次大跳变（抓电火花/爆裂），
 * 连续 ≥3 个样本几乎同值且平均幅度 > 0.85 满幅记一段削顶平顶（抓增益过载）。
 * 2026-12-24 修订：旧跳变阈值 0.3 会把官方干净女声 news-female.wav（每秒 84 处差分）误杀，
 * 而削平后的波形斜率变缓、跳变反而变小，因此跳变与平顶分开量。
 */
object RefAudioCheck {
    /** 停顿底噪高于它 → 导入前先降噪一次（dBFS；模型包干净参考约 −60，现场演讲参考 −45） */
    const val NOISY_PAUSE_DB = -55.0
    /** 大跳变密度高于它 → 判为爆裂/电火花，拒绝导入（次/秒；明亮干净女声实测 0.0–0.6） */
    const val CRACKLE_PER_SEC = 40.0
    /** 近满幅平顶段密度高于它 → 判为增益过载削顶，拒绝导入（段/秒；干净女声为 0，1.5 倍过载削顶约 32） */
    const val FLAT_TOP_PER_SEC = 25.0
    /** 短于它只提醒不拒绝（秒） */
    const val SHORT_SECONDS = 3.0
    private const val JUMP = 0.6
    private const val FLAT_TOP_LEVEL = 0.85
    private const val FRAME_MS = 20

    data class Metrics(
        val seconds: Double,
        /** 帧电平中位数（dBFS），大致代表说话响度 */
        val p50Db: Double,
        /** 停顿底噪（dBFS）：比中位帧低 15 dB 以上的帧的中位电平 */
        val pauseDb: Double,
        val jumpsPerSec: Double,
        val peakDb: Double,
        /** 近满幅平顶段数（段/秒）；默认 0 兼容只传前五项的构造 */
        val flatTopPerSec: Double = 0.0,
    )

    data class Verdict(
        val metrics: Metrics,
        /** 非空 = 拒绝导入的原因（已经是写给用户看的话） */
        val rejectReason: String?,
        val shouldDenoise: Boolean,
        val warnings: List<String>,
    )

    fun measure(pcm: ShortArray, sampleRate: Int): Metrics {
        val n = pcm.size
        val fl = maxOf(1, sampleRate * FRAME_MS / 1000)
        val frames = n / fl
        val db = DoubleArray(maxOf(1, frames))
        for (f in 0 until frames) {
            var acc = 0.0
            val base = f * fl
            for (i in 0 until fl) { val v = pcm[base + i] / 32768.0; acc += v * v }
            db[f] = 20 * log10(max(sqrt(acc / fl), 1e-6))
        }
        if (frames == 0) db[0] = -120.0
        val p50 = percentile(db, 0.5)
        val pauses = DoubleArray(db.size)
        var pc = 0
        for (d in db) if (d < p50 - 15) { pauses[pc++] = d }
        val pauseDb = if (pc > 0) percentile(pauses.copyOf(pc), 0.5) else db.min()
        var jumps = 0
        var peak = 0
        var flatTops = 0
        var runDiffs = 0
        var runAbsSum = 0L
        val limit = FLAT_TOP_LEVEL * 32768.0
        for (i in 0 until n) {
            val v = abs(pcm[i].toInt())
            if (v > peak) peak = v
            if (i > 0) {
                val diff = abs(pcm[i].toInt() - pcm[i - 1].toInt())
                if (diff > JUMP * 32768.0) jumps++
                if (diff <= 1) {
                    if (runDiffs == 0) runAbsSum = abs(pcm[i - 1].toInt()).toLong()
                    runDiffs++
                    runAbsSum += v
                } else {
                    if (runDiffs >= 2 && runAbsSum > (runDiffs + 1) * limit) flatTops++
                    runDiffs = 0
                    runAbsSum = 0L
                }
            }
        }
        if (runDiffs >= 2 && runAbsSum > (runDiffs + 1) * limit) flatTops++
        val seconds = n.toDouble() / sampleRate
        return Metrics(
            seconds = seconds,
            p50Db = r1(p50),
            pauseDb = r1(pauseDb),
            jumpsPerSec = r1(jumps / max(0.1, seconds)),
            peakDb = r1(20 * log10(max(peak / 32768.0, 1e-6))),
            flatTopPerSec = r1(flatTops / max(0.1, seconds)),
        )
    }

    fun judge(m: Metrics): Verdict {
        val warnings = ArrayList<String>()
        if (m.seconds < SHORT_SECONDS) warnings += "参考只有 " + "%.1f".format(m.seconds) + " 秒，偏短，克隆可能不稳（建议 5–10 秒）"
        val reject = if (m.jumpsPerSec > CRACKLE_PER_SEC || m.flatTopPerSec > FLAT_TOP_PER_SEC) {
            "参考音频削顶或爆裂严重（每秒 " + "%.0f".format(m.jumpsPerSec) + " 处大跳变、" + "%.0f".format(m.flatTopPerSec) + " 段削顶平顶，峰值 " + "%.1f".format(m.peakDb) + " dBFS），克隆会把这份毛刺一起学走，降噪也去不掉。请离麦克风远一点或调低录音增益重录"
        } else null
        return Verdict(m, reject, reject == null && m.pauseDb > NOISY_PAUSE_DB, warnings)
    }

    private fun percentile(sorted: DoubleArray, q: Double): Double {
        sorted.sort()
        if (sorted.size == 1) return sorted[0]
        val pos = q * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = minOf(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }

    private fun r1(v: Double) = Math.round(v * 10.0) / 10.0

    /** 一行日志用 */
    fun describe(m: Metrics) = "sec=" + "%.1f".format(m.seconds) + " p50=" + "%.1f".format(m.p50Db) + " pause=" + "%.1f".format(m.pauseDb) +
        " jumps=" + "%.1f".format(m.jumpsPerSec) + " flat=" + "%.1f".format(m.flatTopPerSec) + " peak=" + "%.1f".format(m.peakDb)
}