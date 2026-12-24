package com.yousheng.live.engine.tts

import java.io.File

/** 拼音词条按音节分组，英文 IPA 按词分组。0 只加在组尾，不跟在 BOS 后。 */
internal class SuxinFrontend(lines: Sequence<String>, private val tokens: Map<String, Int>) {
    private val words = HashMap<String, ByteArray>()
    private var longest = 1
    private val pad = tokens.getValue("_").toByte()
    private val digits = "零一二三四五六七八九"
    private val number = Regex("[0-9]{1,2}:[0-9]{2}|[0-9]+(?:[.][0-9]+)?")

    init {
        for (line in lines) {
            val word = line.substringBefore(' ')
            if (word.isEmpty()) continue
            val phones = line.substringAfter(' ').split(' ')
            val english = word.first() in 'a'..'z'
            if (!english && phones.size != word.length * 3) continue
            val group = ByteArray(phones.size + if (english) 1 else word.length) { pad }
            for ((i, sym) in phones.withIndex()) {
                val id = tokens[sym] ?: continue
                group[if (english) i else i + i / 3] = id.toByte()
            }
            words[word] = group
            if (!english) longest = maxOf(longest, word.length)
        }
        require(words.isNotEmpty())
    }

    private fun spoken(s: String, year: Boolean = false): String {
        if (s.length > 4 || year) return s.map { digits[it.digitToInt()] }.joinToString("")
        val n = s.toInt()
        if (n < 10) return digits[n].toString()
        return buildString {
            var zero = false
            for ((i, c) in n.toString().reversed().withIndex().reversed()) {
                if (c == '0') { zero = true; continue }
                if (zero) append('零')
                zero = false
                if (!(i == 1 && c == '1' && isEmpty())) append(digits[c.digitToInt()])
                if (i > 0) append("十百千"[i - 1])
            }
        }
    }

    internal fun normalize(text: String): String = number.replace(text) { m ->
        val s = m.value
        when {
            ':' in s -> {
                val minutes = s.substringAfter(':')
                spoken(s.substringBefore(':')) + "点" + if (minutes == "00") "" else spoken(minutes, minutes.startsWith("0")) + "分"
            }
            '.' in s -> spoken(s.substringBefore('.')) + "点" + spoken(s.substringAfter('.'), true)
            else -> spoken(s, s.length == 4 && text.getOrNull(m.range.last + 1) == '年')
        }
    }.replace("℃", "摄氏度")

    fun encode(raw: String): List<LongArray> {
        val text = normalize(raw.trim())
        val chunks = mutableListOf<LongArray>()
        val buf = LongArray(MAX_PHONEMES + 1)
        buf[0] = tokens.getValue("^").toLong()
        var size = 1
        var previous = ' '
        var speech = false
        fun flush() {
            if (size > 1 && speech) {
                buf[size] = tokens.getValue("$").toLong()
                chunks += buf.copyOf(size + 1)
            }
            size = 1
            speech = false
            previous = ' '
        }
        fun append(group: ByteArray, ch: Char, chinese: Boolean = false) {
            require(group.size <= 256)
            if (size + group.size > MAX_PHONEMES) flush()
            if (chinese && previous in "一不") {
                val tone = group[2].toInt()
                if (tone == tokens["4"]) buf[size - 2] = tokens.getValue("2").toLong()
                else if (previous == '一' && tone in 64..66) buf[size - 2] = tokens.getValue("4").toLong()
            }
            for (id in group) buf[size++] = (id.toInt() and 255).toLong()
            previous = ch
            if (group.size > 2 || ch.isLetter()) speech = true
        }
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch.lowercaseChar() in 'a'..'z' -> {
                    val start = i
                    while (i < text.length && text[i].lowercaseChar() in 'a'..'z') i++
                    val word = text.substring(start, i)
                    val ipa = words[word.lowercase()]
                    if (ipa != null && !word.all { it.isUpperCase() }) append(ipa, ch)
                    else for (c in word) {
                        // 本地词典没有的字母：跳过并留日志，不再抛异常（抛了会被当成引擎故障进 45 s 冷却，第六轮审计）
                        val b = words[c.lowercase()]
                        if (b != null) append(b, c) else android.util.Log.w("YS/TTS", "Suxin 词典没有英文音素，跳过：$c")
                    }
                }
                ch.isLetter() -> {
                    val word = (minOf(longest, text.length - i) downTo 1).firstNotNullOfOrNull { n ->
                        text.substring(i, i + n).takeIf(words::containsKey)
                    }
                    if (word == null) {
                        // 罗马数字/希腊字母/生僻符号等词典外字符：跳过并留日志（ZipVoice 对未知字也是跳过），整段都没音素再报错
                        android.util.Log.w("YS/TTS", "Suxin 词典没有读音，跳过：$ch")
                        i++
                    } else {
                        val phones = words.getValue(word)
                        for (k in word.indices) append(phones.copyOfRange(k * 4, k * 4 + 4), word[k], true)
                        i += word.length
                    }
                }
                else -> {
                    val mark = if (ch.isWhitespace()) " " else ch.toString()
                    if (mark in "。，、？！：；,.?!:;—… " && speech) {
                        append(byteArrayOf(tokens.getValue(mark).toByte(), pad), ch)
                    }
                    i++
                }
            }
        }
        flush()
        if (chunks.isEmpty()) throw TtsException("文本没有可用音素")
        return chunks
    }

    companion object {
        /** 一句的音素上限：官方分句最长 120 字（约 480 音素）整句送模型，模型本身不限长（Mac 实测 1600 音素输出时长线性）；超限只作兜底硬切 */
        const val MAX_PHONEMES = 768

        fun load(dir: File, extraLexicon: List<String> = emptyList()): SuxinFrontend {
            val tokens = File(dir, "tokens.txt").readLines().associate {
                it.substringBefore('\t') to it.substringAfter('\t').toInt()
            }
            // 补充词条排在模型词典之后：同名词条后者覆盖前者（如把「得」读 děi 的词）
            return File(dir, "lexicon.txt").useLines { SuxinFrontend(it + extraLexicon.asSequence(), tokens) }
        }
    }


}

/**
 * ZipVoice 补充词典行（「那得 n0 a4 d0 ei3」：每字 声母0 韵母+声调，零声母是空字段）转成 Suxin 三符号行（「那得 n a 4 d ei 3」，零声母写 Ø）。
 * 字数与音节对不上、声调不是 1–5 的行返回 null 丢弃，不让一条坏词拖垮整个词典。
 */
internal object SuxinLexicon {
    private val initials = setOf("b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "zh", "ch", "sh", "r", "z", "c", "s", "y", "w")

    fun convert(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
        val word = trimmed.substringBefore(' ')
        val toks = trimmed.substringAfter(' ', "").split(' ')
        val sb = StringBuilder(word)
        var i = 0
        var count = 0
        while (i < toks.size) {
            val t = toks[i]
            val init: String
            val fin: String
            if (t.isEmpty()) {
                if (i + 1 >= toks.size) return null
                init = "Ø"; fin = toks[i + 1]; i += 2
            } else if (t.lastOrNull() == '0' && t.dropLast(1) in initials) {
                if (i + 1 >= toks.size) return null
                init = t.dropLast(1); fin = toks[i + 1]; i += 2
            } else {
                init = "Ø"; fin = t; i += 1
            }
            if (fin.isEmpty()) return null
            val tone = fin.last()
            if (tone !in '1'..'5') return null
            sb.append(' ').append(init).append(' ').append(fin.dropLast(1)).append(' ').append(tone)
            count++
        }
        if (count != word.length) return null
        return sb.toString()
    }

    fun fromZipVoiceLines(lines: Sequence<String>): List<String> = lines.mapNotNull { convert(it) }.toList()
}
