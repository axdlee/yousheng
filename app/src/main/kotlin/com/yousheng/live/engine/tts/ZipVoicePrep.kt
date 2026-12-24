package com.yousheng.live.engine.tts

import kotlin.math.max
import kotlin.math.min
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * ZipVoice 送模型前的参考音频与文本预处理、语义分句与 PCM 拼接（2026-12-24 电音/爆裂音根因治理）。
 *
 * 依据官方 ZipVoice 推理脚本（zipvoice/utils/infer.py）与 sherpa-onnx 2.0.4 源码实现，纯 Kotlin 无 Android 依赖便于单测：
 * - 参考音频：首尾 <-50 dBFS 静音各留最多 100 ms、中间超过 1 s 的长静音压到 1 s、末尾补 200 ms 静音
 *   （官方 remove_silence(only_edge=False, trail_sil=200)，注释明确尾补静音用于防止参考词泄漏进生成语音）；
 * - 参考文本：按官方 add_punctuation 在末尾补句点；
 * - 目标文本：在 Kotlin 侧按语义分句（优先句末/逗号边界，合并过短句，避免 1–2 字短句独立合成不稳），
 *   每句末尾统一为句末标点；配合 generate 时把 min/max_words_in_sentence 设为 60，避免 sherpa 再按 20 词拦腰硬切；
 * - 每句 PCM 先把首尾静音归一到 40/80 ms（消除逐句自带的前导死寂），再做轻参考响度回缩与线性峰值封顶（不超过 0.92，避免硬 clamp 削平顶产生谐波电音），
 *   相邻句做 20 ms 重叠线性 crossfade 后拼接，消除多句 PCM 直接硬拼的接缝爆音。
 *
 * 改任何影响输出音频的规则必须 [OUTPUT_VERSION] +1（缓存签名只给 ZipVoice 行加该版本，不误伤其它引擎缓存）。
 */
object ZipVoicePrep {
    const val OUTPUT_VERSION = 2   // 2：句末接缝按 350 ms × 倍率补停顿（A2 节奏统一）
    /** 官方 zipvoice_distill 训练第二阶段 guidance U(1, 3)，官方默认推理用 3.0；sherpa 默认 1.0 偏低。实验网格选定值： */
    const val DEFAULT_GUIDANCE_SCALE = 2.0f
    /** 允许的最少扩散步数（2 步在百字长稿上不稳定，由实验 C6 复核后收紧） */
    const val MIN_STEPS = 3
    /** 相邻句重叠融合毫秒数（消除多句 PCM 硬拼的相位接缝爆音） */
    const val CROSSFADE_MS = 20
    /** 整段拼接完成后首尾保留的静音毫秒数 */
    const val EDGE_KEEP_MS = 100
    /** 单个语义分句送 crossfade 前的头/尾静音保留上限：每句独立合成自带约 120 ms 前导静音，
     *  不归一则长稿句间白白多出几百毫秒死寂；40 + 80 − 20 ms 融合后句间停顿稳定在约 100 ms */
    const val CHUNK_HEAD_KEEP_MS = 40
    const val CHUNK_TAIL_KEEP_MS = 80
    /** 传给 sherpa extra 的 min/max_words_in_sentence：两者同取 60，使语义分句器切好的单句内部不再被二次切分 */
    const val SHERPA_WORDS_LIMIT = "60"
    /** 语义分句单块可读字数上限（留足句末标点后仍远低于 60 词上限） */
    const val MAX_CHUNK_READABLE = 28

    private val OFFICIAL_PUNCT = setOf(';', ':', ',', '.', '!', '?', '；', '：', '，', '。', '！', '？')
    private val SENT_END = setOf('。', '！', '？', '.', '!', '?')
    private val CLAUSE_PUNCT = setOf('，', ',', '、', '：', ':')
    private val MID_PUNCT_TO_PERIOD = setOf('，', ',', '、', '；', ';', ':', '：', '…', '—', '-')

    /** 与 Python 原型一致的「可读字」计数：汉字、字母或数字各计 1，标点/空白不计 */
    fun isReadable(c: Char): Boolean = (c in '\u4e00'..'\u9fff') || c.isLetterOrDigit()

    fun readableCount(s: String): Int {
        var n = 0
        for (c in s) if (isReadable(c)) n++
        return n
    }

    /** 官方 add_punctuation：strip 后末尾不在官方标点集合内则补 '.'（参考文本用） */
    fun addPromptPunctuation(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return t
        return if (t.last() in OFFICIAL_PUNCT) t else t + "."
    }

    /** 单句独立合成用的末尾标点归一：保留原句末标点，末尾逗号/顿号/冒号等换成句号（避免语调悬空像没说完），无标点补句号 */
    fun addSentencePunctuation(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return t
        if (t.last() in SENT_END) return t
        if (t.last() in MID_PUNCT_TO_PERIOD) return t.dropLast(1).trimEnd() + "。"
        return t + "。"
    }

    /**
     * 官方参考音频去静音 remove_silence(only_edge=False, trail_sil=200)：
     * 10 ms 帧 <-50 dBFS 判静音 → 中间超过 1 s 的连续静音只保留前 0.5 s 与后 0.5 s → 首尾静音裁到各最多留 100 ms → 末尾补 200 ms 全零静音。
     */
    fun preparePromptAudio(pcm: FloatArray, sampleRate: Int): FloatArray {
        val fl = max(1, sampleRate / 100)
        val nf = pcm.size / fl
        val trailN = sampleRate * 200 / 1000
        if (nf == 0) return FloatArray(trailN)
        val sil = BooleanArray(nf)
        for (i in 0 until nf) {
            var sum = 0.0
            val base = i * fl
            for (j in 0 until fl) { val v = pcm[base + j].toDouble(); sum += v * v }
            val db = 10.0 * log10(sum / fl + 1e-12)
            sil[i] = db < -50.0
        }
        val keep = BooleanArray(nf) { true }
        val maxKeep = 100 // 100 帧 = 1000 ms
        val half = maxKeep / 2
        var i = 0
        while (i < nf) {
            if (!sil[i]) { i++; continue }
            var j = i
            while (j < nf && sil[j]) j++
            if (j - i > maxKeep) {
                for (k in (i + half) until (j - half)) keep[k] = false
            }
            i = j
        }
        val edge = 100 / 10
        var first = -1; var last = -1
        for (k in 0 until nf) if (!sil[k]) { if (first < 0) first = k; last = k }
        if (first >= 0) {
            val lo = max(0, first - edge)
            val hi = min(nf, last + 1 + edge)
            for (k in 0 until lo) keep[k] = false
            for (k in hi until nf) keep[k] = false
        }
        var cnt = 0
        for (k in 0 until nf) if (keep[k]) cnt++
        val out = FloatArray(cnt * fl + trailN)
        var pos = 0
        for (k in 0 until nf) if (keep[k]) {
            pcm.copyInto(out, pos, k * fl, (k + 1) * fl)
            pos += fl
        }
        return out
    }

    /** 整段拼接完成后裁首尾多余死寂（各保留最多 keepMs 静音），不压中间停顿、不改长度以外的内容 */
    fun trimEdgeSilence(pcm: FloatArray, sampleRate: Int, keepMs: Int = 100): FloatArray {
        val fl = max(1, sampleRate / 100)
        val nf = pcm.size / fl
        if (nf == 0) return pcm
        val sil = BooleanArray(nf)
        for (i in 0 until nf) {
            var sum = 0.0
            val base = i * fl
            for (j in 0 until fl) { val v = pcm[base + j].toDouble(); sum += v * v }
            sil[i] = (10.0 * log10(sum / fl + 1e-12)) < -50.0
        }
        var first = -1; var last = -1
        for (k in 0 until nf) if (!sil[k]) { if (first < 0) first = k; last = k }
        if (first < 0) return pcm
        val keepFrames = keepMs / 10
        val lo = max(0, first - keepFrames) * fl
        val hi = min(pcm.size, (last + 1 + keepFrames) * fl)
        return pcm.copyOfRange(lo, hi)
    }

    /** [trimEdgeSilence] 的 PCM16 版：云端克隆上传前把参考首尾的死寂裁到各留 [keepMs]（ADR 0027） */
    fun trimEdgeSilence(pcm: ShortArray, sampleRate: Int, keepMs: Int = 100): ShortArray {
        val f = trimEdgeSilence(FloatArray(pcm.size) { pcm[it] / 32768f }, sampleRate, keepMs)
        if (f.size == pcm.size) return pcm
        return ShortArray(f.size) { (f[it].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort() }
    }

    /** 单个语义分句首尾静音归一（头最多留 [CHUNK_HEAD_KEEP_MS]、尾最多留 [CHUNK_TAIL_KEEP_MS]，只裁低于 −50 dBFS 的帧不切语音） */
    fun trimChunkEdges(pcm: FloatArray, sampleRate: Int, headKeepMs: Int = CHUNK_HEAD_KEEP_MS, tailKeepMs: Int = CHUNK_TAIL_KEEP_MS): FloatArray {
        val fl = max(1, sampleRate / 100)
        val nf = pcm.size / fl
        if (nf == 0) return pcm
        val sil = BooleanArray(nf)
        for (i in 0 until nf) {
            var sum = 0.0
            val base = i * fl
            for (j in 0 until fl) { val v = pcm[base + j].toDouble(); sum += v * v }
            sil[i] = (10.0 * log10(sum / fl + 1e-12)) < -50.0
        }
        var first = -1; var last = -1
        for (k in 0 until nf) if (!sil[k]) { if (first < 0) first = k; last = k }
        if (first < 0) return pcm
        val lo = max(0, first - headKeepMs / 10) * fl
        val hi = min(pcm.size, (last + 1 + tailKeepMs / 10) * fl)
        if (hi <= lo) return pcm
        return pcm.copyOfRange(lo, hi)
    }

    /**
     * 语义分句（与已验证原型 split_sentences_kt(max_len=28) 一致）：
     * 1) 先按句末标点与换行切自然句（保留标点）；
     * 2) 超 maxLen 可读字的自然句按逗号/顿号/冒号贪心装块，仍超长的无标点片段按 maxLen 硬切（避开切断连续英文单词）；
     * 3) 可读字 <6 的短块向后合并（合并后 ≤34），末尾 <4 的碎块并入前块；
     * 4) 只保留含可读字的块并统一句末标点。
     */
    fun splitSentences(text: String, maxLen: Int = MAX_CHUNK_READABLE): List<String> =
        splitTagged(text, maxLen).map { addSentencePunctuation(it.first) }

    private class Piece(text: String, val sentenceEnd: Boolean) { val text = text.trim() }

    /**
     * 同 [splitSentences]，每块另带「块尾是不是原文的句末标点（。！？!?）」：是 → 拼接时按句末停顿（350 ms × 倍率，A2 节奏统一）；
     * 否则（逗号 / 分号处切开的，补的句号只是给模型收语调）只做 crossfade。短块合并后以合并进来的最后一块为准。
     */
    fun splitTagged(text: String, maxLen: Int = MAX_CHUNK_READABLE): List<Pair<String, Boolean>> {
        val src = text.trim()
        if (src.isEmpty()) return emptyList()
        val raw = ArrayList<Piece>()
        val buf = StringBuilder()
        for (ch in src) {
            if (ch == '\r' || ch == '\n') {
                if (buf.isNotBlank()) raw.add(Piece(buf.toString(), false))
                buf.clear()
                continue
            }
            buf.append(ch)
            if (ch in "。！？!?；;") {
                if (buf.isNotBlank()) raw.add(Piece(buf.toString(), ch != '；' && ch != ';'))
                buf.clear()
            }
        }
        val tail = buf.toString().trim()
        if (tail.isNotEmpty()) raw.add(Piece(tail, false))

        val chunks = ArrayList<Piece>()
        for (sent in raw) {
            if (readableCount(sent.text) <= maxLen) {
                chunks.add(sent)
                continue
            }
            val parts = ArrayList<Piece>()
            val b = StringBuilder()
            for (ch in sent.text) {
                b.append(ch)
                if (ch in CLAUSE_PUNCT) {
                    if (b.isNotBlank()) parts.add(Piece(b.toString(), false))
                    b.clear()
                }
            }
            val bt = b.toString().trim()
            if (bt.isNotEmpty()) parts.add(Piece(bt, sent.sentenceEnd))

            var cur = Piece("", false)
            for (p in parts) {
                if (cur.text.isEmpty()) {
                    cur = p
                } else if (readableCount(cur.text + p.text) <= maxLen || readableCount(cur.text) < 8) {
                    if (readableCount(cur.text) < 8 && readableCount(cur.text + p.text) > maxLen + 8) {
                        chunks.add(cur); cur = p
                    } else {
                        cur = Piece(cur.text + p.text, p.sentenceEnd)
                    }
                } else {
                    chunks.add(cur); cur = p
                }
                while (readableCount(cur.text) > maxLen) {
                    var cnt = 0
                    var cut = 0
                    for (idx in cur.text.indices) {
                        if (isReadable(cur.text[idx])) cnt++
                        if (cnt >= maxLen) { cut = idx + 1; break }
                    }
                    if (cut < cur.text.length && cur.text[cut - 1].isAsciiLetter() && cur.text[cut].isAsciiLetter()) {
                        cut--
                        while (cut > 0 && cur.text[cut].isAsciiLetter()) cut--
                        if (cut == 0) cut = minOf(20, cur.text.length)
                    }
                    chunks.add(Piece(cur.text.substring(0, cut), false))
                    cur = Piece(cur.text.substring(cut), cur.sentenceEnd)
                }
            }
            if (cur.text.isNotEmpty()) chunks.add(cur)
        }

        val merged = ArrayList<Piece>()
        var i = 0
        while (i < chunks.size) {
            var cur = chunks[i]
            while (readableCount(cur.text) < 6 && i + 1 < chunks.size && readableCount(cur.text + chunks[i + 1].text) <= 34) {
                i++
                cur = Piece(cur.text + chunks[i].text, chunks[i].sentenceEnd)
            }
            merged.add(cur)
            i++
        }
        if (merged.size >= 2 && readableCount(merged.last().text) < 4 && readableCount(merged[merged.lastIndex - 1].text + merged.last().text) <= 34) {
            val last = merged.removeAt(merged.lastIndex)
            merged[merged.lastIndex] = Piece(merged[merged.lastIndex].text + last.text, last.sentenceEnd)
        }
        return merged.filter { readableCount(it.text) > 0 }.map { it.text to it.sentenceEnd }
    }

    /** 参考原始有效响度对应的输出回缩系数（官方 rms_norm 只把小于 target_rms 的参考放大到 target_rms，输出再乘回 prompt_rms/target_rms） */
    fun promptScaleFor(preparedPrompt: FloatArray): Float {
        if (preparedPrompt.isEmpty()) return 1f
        var sum = 0.0
        for (v in preparedPrompt) sum += v.toDouble() * v
        val rms = kotlin.math.sqrt(sum / preparedPrompt.size)
        return if (rms > 1e-6 && rms < TARGET_RMS) (rms / TARGET_RMS).toFloat() else 1f
    }

    /**
     * 块级线性峰值治理：先乘 promptScale 把轻参考的响度回缩到原始水平，再对峰值超 PEAK_CAP 的块整体等比缩放封顶。
     * 与官方硬 clamp(-1, 1) 不同，等比线性缩放不会把波峰削成平顶产生谐波失真（电音感来源之一），下游 AudioPost 会统一响度。
     */
    fun prepareChunkLinearInPlace(x: FloatArray, promptScale: Float): FloatArray {
        var pk = 0f
        for (v in x) { val a = kotlin.math.abs(v); if (a > pk) pk = a }
        var g = if (promptScale < 1f) promptScale else 1f
        if (pk * g > PEAK_CAP && pk > 0f) g = PEAK_CAP / pk
        if (g != 1f) for (i in x.indices) x[i] *= g
        return x
    }

    /** 峰值夹取到 [-1, 1]（不新增分配，原地夹取后返回同一数组） */
    fun clampInPlace(x: FloatArray): FloatArray {
        for (i in x.indices) {
            if (x[i] > 1f) x[i] = 1f else if (x[i] < -1f) x[i] = -1f
        }
        return x
    }

    /**
     * 相邻块重叠 [fadeMs] 毫秒线性 crossfade 拼接（与官方 cross_fade_concat 的重叠融合一致）：
     * prev 末尾 k 样本与 next 开头 k 样本按权重融合，避免首尾电平不为 0 直接硬拼产生的咔哒接缝。
     */
    fun crossfadeConcat(chunks: List<FloatArray>, sampleRate: Int, fadeMs: Int = CROSSFADE_MS): FloatArray {
        val nonEmpty = chunks.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return FloatArray(0)
        if (nonEmpty.size == 1) return nonEmpty[0].copyOf()
        val fade = sampleRate * fadeMs / 1000
        // 先算好每块写入后的累计长度，一次分配填装，避免逐块新建大数组的 O(N^2) 拷贝（长稿 GC 抖动）
        val ks = IntArray(nonEmpty.size)
        var total = nonEmpty[0].size
        for (idx in 1 until nonEmpty.size) {
            val next = nonEmpty[idx]
            val k = min(min(fade, total / 4), next.size / 4).coerceAtLeast(0)
            ks[idx] = k
            total = if (k <= 0) total + next.size else total - k + next.size
        }
        val out = FloatArray(total)
        nonEmpty[0].copyInto(out, 0)
        var pos = nonEmpty[0].size
        for (idx in 1 until nonEmpty.size) {
            val next = nonEmpty[idx]
            val k = ks[idx]
            if (k <= 0) {
                next.copyInto(out, pos)
                pos += next.size
                continue
            }
            val base = pos - k
            for (j in 0 until k) {
                val w = if (k > 1) j.toFloat() / (k - 1) else 0f
                out[base + j] = out[base + j] * (1f - w) + next[j] * w
            }
            next.copyInto(out, pos, k, next.size)
            pos += next.size - k
        }
        return out
    }

    /** 参考音频超过 [maxSeconds] 秒时优先在末尾往前 [windowSeconds] 秒内的自然停顿（20 ms 帧 RMS < −40 dB）处截断，避免切在半个字上 */
    fun capAtPause(pcm: ShortArray, sampleRate: Int, maxSeconds: Int, windowSeconds: Int = 3): ShortArray {
        val limit = sampleRate * maxSeconds
        if (pcm.size <= limit) return pcm
        val fl = max(1, sampleRate * 20 / 1000)
        val lo = max(0, limit - sampleRate * windowSeconds)
        var end = limit / fl
        val minEnd = lo / fl
        while (end > minEnd) {
            val from = end * fl
            val to = min(pcm.size, from + fl)
            if (to > from) {
                var sum = 0.0
                for (i in from until to) { val v = pcm[i].toDouble() / 32768.0; sum += v * v }
                if (10.0 * log10(sum / (to - from) + 1e-12) < -40.0) return pcm.copyOf(to)
            }
            end--
        }
        return pcm.copyOf(limit)
    }

    private const val TARGET_RMS = 0.1
    /** 块级线性峰值封顶（16-bit 软限幅 0.92 余量内，AudioPost 的 declick 与中值滤波不会误判正常波峰） */
    const val PEAK_CAP = 0.92f

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'
}