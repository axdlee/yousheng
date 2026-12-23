package com.yousheng.live.engine.tts

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * 本地 TTS 输出后处理（ADR 0018）。真机拉回的合成 WAV 证明两类问题都在模型输出本身、与播放无关：
 *  1. 段内响度漂移：一句话中间连续 1–2 s 掉到 -30…-40 dB（用户形容「声音越来越远、像离开话筒」）；
 *  2. 原先的峰值归一：一个尖峰就把整段拉低 10 dB，段与段之间响度差到 15 dB； noisy 参考音色还会把底噪一起克隆进来。
 * 处理链：去孤立毛刺 → 帧响度分析 → 门限 + 慢速自动增益（只抬语音、不抬底噪）→ 有效帧响度归一 → 软限幅 → 边缘淡入淡出。
 * 纯 Kotlin、无依赖，便于单测；输入输出采样率不变。
 */
object AudioPost {
    const val VERSION = 2
    /** 云端段响度归一的版本：改了 [matchLoudness] 的算法要 +1，缓存签名跟着变、旧音频按签名作废重合成 */
    const val CLOUD_NORM_VERSION = 1

    /** 有效语音帧的目标响度（dBFS，RMS），与盲听基准（峰值 -1 dBFS 的语音）听感相当 */
    private const val TARGET_DB = -18f
    /** 单帧最多抬升的增益：再大就会把模型「故意」的弱读也拉平 */
    private const val MAX_MAKEUP_DB = 10f
    /** 短语之间最多抬升：整句比中位响度轻 15 dB 以上时抬 14 dB，剩下 1–2 dB 留给听感判断 */
    private const val PHRASE_RATIO = 0.8f
    private const val MAX_PHRASE_DB = 14f
    /** 抬升比例：只补回差距的六成，保留一点自然起伏 */
    private const val MAKEUP_RATIO = 0.6f
    /** 门限 = 底噪 + 该值；低于门限的帧按扩张器压下去，让停顿里的底噪/电磁音安静 */
    private const val GATE_ABOVE_NOISE_DB = 12f
    private const val GATE_FLOOR_DB = -50f
    private const val MAX_GATE_DB = -30f
    private const val PEAK_CEIL = 0.92f

    fun process(samples: FloatArray, sampleRate: Int): ShortArray {
        if (samples.isEmpty()) return ShortArray(0)
        val x = samples.copyOf()
        declick(x)
        val fl = max(1, sampleRate / 50)                 // 20 ms
        val n = x.size / fl
        if (n < 4) return toShort(x)
        val db = FloatArray(n)
        for (i in 0 until n) {
            var acc = 0.0
            val base = i * fl
            for (j in 0 until fl) { val v = x[base + j]; acc += v * v }
            db[i] = (20 * Math.log10(Math.sqrt(acc / fl) + 1e-9)).toFloat()
        }
        val sorted = db.sorted()
        val noise = sorted[(n * 0.1f).toInt().coerceIn(0, n - 1)]
        val loud = sorted[(n * 0.9f).toInt().coerceIn(0, n - 1)]
        // 没有停顿的信号里 10% 分位就是语音本身，门限不能高过「响的部分 − 10 dB」，否则整段被当成噪声
        val gateDb = min(max(noise + GATE_ABOVE_NOISE_DB, GATE_FLOOR_DB), loud - 10f)
        // 按停顿切成「短语」（门限以下连续 ≥ 240 ms 算断开），短语之间统一响度：模型输出里常见下一句比上一句轻 10–15 dB，
        // 这就是「越说越远」；短语内部再做慢速自动增益，把句中下坠的 1–2 s 抬回来。纯停顿/底噪按扩张器压下去。
        // 有声判定不能只看电平：模型输出里句中「越说越远」的 1–2 s 低到 -35 dB，但仍是周期性的浊音。
        // 只看电平会把它们当成停顿，扩张器反而把这段压得更小（用户听到「声音突然没了」）。
        // 所以按 8 kHz 降采样做自相关周期性检测（70–400 Hz）：周期性强的帧即使很轻也算语音，只抬不压。
        val voiced = voicedFrames(x, fl, n, sampleRate)
        val active = BooleanArray(n) { db[it] > gateDb || (voiced[it] && db[it] > noise + 8f) }
        val gapFrames = max(2, (0.24f * sampleRate / fl).toInt())
        val phraseOf = IntArray(n) { -1 }
        val phraseDb = ArrayList<Float>()
        val phraseFrames = ArrayList<Int>()
        var i = 0
        while (i < n) {
            if (!active[i]) { i++; continue }
            var j = i; var gap = 0
            while (j < n && gap <= gapFrames) { if (active[j]) gap = 0 else gap++; j++ }
            val end = j - gap - 1
            var acc = 0.0; var cnt = 0
            for (k in i..end) if (active[k]) { acc += Math.pow(10.0, (db[k] / 10.0)); cnt++ }
            val id = phraseDb.size
            phraseDb.add((10 * Math.log10(acc / max(1, cnt))).toFloat()); phraseFrames.add(cnt)
            for (k in i..end) phraseOf[k] = id
            i = j
        }
        if (phraseDb.isEmpty()) return toShort(x)
        val target = phraseDb.sorted()[phraseDb.size / 2]   // 短语响度中位数 = 本段「正常」响度
        val gainDb = FloatArray(n)
        for (f in 0 until n) {
            val d = db[f]
            val pid = phraseOf[f]
            if (pid < 0 || !active[f]) { gainDb[f] = max(-(gateDb - d) * 1.5f, MAX_GATE_DB); continue }
            val p = phraseDb[pid]
            // 少于 60 ms 的「短语」多半是爆破或杂音，不抬
            val phraseGain = if (p < target - 2f && phraseFrames[pid] >= 3) min((target - p) * PHRASE_RATIO, MAX_PHRASE_DB) else 0f
            // 掉 8 dB 以内按六成补回（保留自然起伏）；掉更多的绝不是「故意弱读」，按八成补、最多 16 dB
            val frameGain = when {
                d < p - 8f -> min((p - d) * 0.8f, 16f)
                d < p - 2f -> min((p - d) * MAKEUP_RATIO, MAX_MAKEUP_DB)
                else -> 0f
            }
            gainDb[f] = phraseGain + frameGain
        }
        // 攻克/释放平滑（线性域），避免增益跳变带来的抽吸
        val atk = Math.exp(-1.0 / (0.040 * sampleRate / fl)).toFloat()
        val rel = Math.exp(-1.0 / (0.250 * sampleRate / fl)).toFloat()
        val lin = FloatArray(n); var g = 1f
        for (i in 0 until n) {
            val want = Math.pow(10.0, (gainDb[i] / 20.0)).toFloat()
            val c = if (want < g) atk else rel
            g = c * g + (1 - c) * want
            lin[i] = g
        }
        // 帧增益线性插值到样本
        val out = FloatArray(x.size); var acc = 0.0; var cnt = 0
        for (i in 0 until n) {
            val g0 = lin[i]; val g1 = if (i + 1 < n) lin[i + 1] else g0
            val base = i * fl
            for (j in 0 until fl) {
                val v = x[base + j] * (g0 + (g1 - g0) * j / fl)
                out[base + j] = v
                if (db[i] > gateDb) { acc += v * v; cnt++ }
            }
        }
        for (i in n * fl until x.size) out[i] = x[i]
        val speechRms = Math.sqrt(acc / max(1, cnt))
        var norm = if (speechRms > 1e-6) (Math.pow(10.0, (TARGET_DB / 20.0)) / speechRms).toFloat() else 1f
        // 归一增益不让峰值越过限幅点太多（由软限幅兜底）
        var peak = 0f
        for (v in out) if (abs(v) > peak) peak = abs(v)
        if (peak > 0f) norm = min(norm, 1.6f / peak)
        for (i in out.indices) out[i] = softLimit(out[i] * norm)
        fade(out, sampleRate)
        return toShort(out)
    }

    /** 每帧归一化自相关峰值（0..1）：浊音元音 > 0.5，白噪/底噪 < 0.35。帧内按 3 取一降到 8 kHz 省算力。 */
    private fun voicedFrames(x: FloatArray, fl: Int, n: Int, sampleRate: Int): BooleanArray {
        val step = max(1, sampleRate / 8000)
        val len = fl / step
        if (len < 40) return BooleanArray(n)
        val lo = max(4, len * 70 / (sampleRate / step))
        val hi = min(len - 2, len * 400 / (sampleRate / step))
        if (hi <= lo) return BooleanArray(n)
        val fr = FloatArray(len)
        val out = BooleanArray(n)
        for (i in 0 until n) {
            val base = i * fl
            var e = 0.0
            for (j in 0 until len) { val v = x[base + j * step]; fr[j] = v; e += v * v }
            if (e < 1e-9) continue
            var best = 0.0
            for (lag in lo..hi) {
                var acc = 0.0
                for (j in 0 until len - lag) acc += (fr[j] * fr[j + lag]).toDouble()
                val r = acc / e
                if (r > best) best = r
            }
            out[i] = best > 0.5
        }
        return out
    }

    /** 孤立尖峰（与 5 点中值偏差远大于邻域幅度）用中值替代；连续的正常高頻瞬态不会被误伤 */
    private fun declick(x: FloatArray) {
        val w = FloatArray(5)
        for (i in 2 until x.size - 2) {
            w[0] = x[i - 2]; w[1] = x[i - 1]; w[2] = x[i]; w[3] = x[i + 1]; w[4] = x[i + 2]
            val s = w.sorted()
            val med = s[2]
            // 邻域幅度用中值而不是均值：连续两个尖峰不会把自己的阈值抬高
            val neigh = FloatArray(5) { abs(w[it]) }.sorted()[2]
            val dev = abs(x[i] - med)
            if (dev > max(0.1f, 3.5f * neigh)) x[i] = med
        }
    }

    private fun softLimit(v: Float): Float {
        val a = abs(v)
        if (a <= PEAK_CEIL - 0.06f) return v
        val over = (a - (PEAK_CEIL - 0.06f)) / 0.06f
        return Math.signum(v) * ((PEAK_CEIL - 0.06f) + 0.06f * tanh(over.toDouble()).toFloat())
    }

    private fun fade(x: FloatArray, sampleRate: Int) {
        val f = min(x.size / 2, (sampleRate * 0.006f).toInt())
        for (i in 0 until f) { val g = i.toFloat() / f; x[i] *= g; x[x.size - 1 - i] *= g }
    }

    private fun toShort(x: FloatArray) = ShortArray(x.size) { (x[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }

    /**
     * 云端段的响度归一：只做 [process] 末段那一步（有效帧 RMS 归到 TARGET_DB、限峰、软限幅），不做门限 / 扩张器 / 短语增益 / 淡入淡出。
     * 本地引擎各自已经归到有效帧 −18 dBFS，云端直出的响度随音色 / 模型走；云端与本地来回兜底时，同一档节目不会一条响一条轻。
     * 段首尾还要和别的段拼接，所以不加淡入淡出；增益不到 0.05 dB 时原样返回。
     */
    fun matchLoudness(samples: ShortArray, sampleRate: Int): ShortArray {
        val fl = max(1, sampleRate / 50)                 // 20 ms，与 process 同口径
        val n = samples.size / fl
        if (n < 10) return samples                      // 不足 200 ms：分位数不可靠
        val db = FloatArray(n)
        for (i in 0 until n) {
            var acc = 0.0
            val base = i * fl
            for (j in 0 until fl) { val v = samples[base + j] / 32768f; acc += v * v }
            db[i] = (20 * Math.log10(Math.sqrt(acc / fl) + 1e-9)).toFloat()
        }
        val sorted = db.sorted()
        val noise = sorted[(n * 0.1f).toInt().coerceIn(0, n - 1)]
        val loud = sorted[(n * 0.9f).toInt().coerceIn(0, n - 1)]
        // 门限与 process 同口径：没有停顿的信号里门限不高于「响的部分 − 10 dB」，否则整段被当成噪声
        val gateDb = min(max(noise + GATE_ABOVE_NOISE_DB, GATE_FLOOR_DB), loud - 10f)
        var power = 0.0; var cnt = 0
        for (i in 0 until n) if (db[i] > gateDb) { power += Math.pow(10.0, db[i] / 10.0); cnt++ }
        val speechRms = Math.sqrt(power / max(1, cnt))
        if (speechRms <= 1e-6) return samples
        var norm = (Math.pow(10.0, TARGET_DB / 20.0) / speechRms).toFloat()
        if (abs(20 * Math.log10(norm.toDouble())) < 0.05) return samples
        var peak = 0
        for (s in samples) if (abs(s.toInt()) > peak) peak = abs(s.toInt())
        if (peak > 0) norm = min(norm, 1.6f * 32768f / peak)
        val out = ShortArray(samples.size)
        for (i in samples.indices) out[i] = (softLimit(samples[i] / 32768f * norm).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        return out
    }

    // 以下给单测用：按区间算 RMS（dBFS）
    fun rmsDb(x: ShortArray, fromSec: Float, toSec: Float, sampleRate: Int): Float {
        val a = (fromSec * sampleRate).toInt().coerceIn(0, x.size - 1); val b = (toSec * sampleRate).toInt().coerceIn(a + 1, x.size)
        var acc = 0.0
        for (i in a until b) { val v = x[i] / 32768f; acc += v * v }
        return (20 * Math.log10(Math.sqrt(acc / (b - a)) + 1e-9)).toFloat()
    }
}
