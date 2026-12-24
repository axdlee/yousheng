package com.yousheng.live.engine.tts

import android.util.Log
import java.util.Locale

/**
 * 送 TTS 前的文本归一（第六轮审计 2026-12-22）。
 * - [clean]：所有引擎都走——去 Markdown 符号、emoji、网址，西文破折号/省略号归一为中文标点，保留换行（段落切分靠它）。
 * - [localize]：只给本地词典引擎（ZipVoice / Suxin-Light 的词典里没有数字、字母、%、℃）——数字翻成中文读法，常见缩写与字母翻成读音。
 * 真机回识别实测：未归一时「2024年他50岁，卖25%」被 ZipVoice 念成「年他岁，卖」，数字全部无声消失。
 * 改 [clean] / [localize] 任何规则必须 [VERSION] +1：缓存签名带着它（ADR 0025），旧音频才会作废。
 * - [localize] 的 `spellEnglish = false`（Suxin-Light 用，ADR 0027）：数字规则照旧，但英文单词原样留给模型——Suxin 词典带 11.7 万条英文 IPA（hello / world / iphone 都有），
 *   ZipVoice 的词典没有字母，才需要把英文翻成字母读音；这条分支不改任何读法规则，旧缓存由 SuxinLightTtsEngine.MODEL_VERSION 作废。
 */
object SpokenText {
    /** 文本归一规则版本：改 clean / localize 任何规则必须 +1（缓存签名带它，旧音频才作废；此前只写在注释里，没有版本号进签名） */
    const val VERSION = 1
    private const val TAG = "YS/TTS"
    private val URL = Regex("(?:https?|ftp)://\\S+|www\\.\\S+", RegexOption.IGNORE_CASE)
    // 增补平面（emoji）在 Java 正则里必须写 \x{...}：\u1F000 这种五位写法会被解析成「\u1F00 到 0」的大区间，把数字字母全吃掉（首版单测抓到）
    private val EMOJI = Regex("[\\u200D\\u2190-\\u21FF\\u2600-\\u27BF\\u2B00-\\u2BFF\\uFE0F\\x{1F000}-\\x{1FAFF}]")
    private val CONTROL = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")
    private val MD_IMAGE = Regex("!\\[([^\\]]*)]\\([^)]*\\)")
    private val MD_LINK = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val MD_HEADING = Regex("(?m)^#{1,6}\\s*")
    private val MD_BULLET = Regex("(?m)^\\s[-*•]\\s+")
    private val MD_QUOTE = Regex("(?m)^>\\s?")
    private val SLASH = Regex("(?<!\\d)\\s*/\\s*(?!\\d)")
    private val TILDE = Regex("(?<!\\d)\\s*[~～]\\s*(?!\\d)")
    // 不用 \p{Han}：JVM 单测的正则引擎不认，写死 CJK 区间
    private val DASH_HAN = Regex("(?<=[\\u4E00-\\u9FFF\\u3400-\\u4DBF])\\s*-\\s*(?=[\\u4E00-\\u9FFF\\u3400-\\u4DBF])")
    private val SPACES = Regex("[ \\t\\u3000]{2,}")
    private val EDGE = Regex("(?m)^[ \\t\\u3000]+|[ \\t\\u3000]+$")
    private val BLANKS = Regex("\\n{3,}")

    private val DIGITS = "零一二三四五六七八九"
    private val LETTERS = mapOf('a' to "诶", 'b' to "比", 'c' to "西", 'd' to "迪", 'e' to "衣", 'f' to "夫", 'g' to "鸡", 'h' to "尺", 'i' to "爱", 'j' to "街", 'k' to "开", 'l' to "勒", 'm' to "姆", 'n' to "恩", 'o' to "欧", 'p' to "批", 'q' to "扣", 'r' to "儿", 's' to "丝", 't' to "提", 'u' to "优", 'v' to "维", 'w' to "达不溜", 'x' to "艾克斯", 'y' to "歪", 'z' to "贼")
    /** 常见缩写与单位的读法（键小写）；不在表里的英文 ≤8 个字母逐字母读，更长的整词丢弃（本地词典没有英文；上限原为 4，常见短词被整词吞掉，复审 L9） */
    private val ABBR = mapOf("ai" to "诶爱", "app" to "诶批批", "ppt" to "批批提", "ok" to "欧凯", "cv" to "西维", "gdp" to "鸡迪批", "ufo" to "优艾夫欧", "tv" to "提维", "ceo" to "西衣欧", "usb" to "优艾丝比", "wifi" to "无线", "cpu" to "西批优", "gpu" to "鸡批优", "pdf" to "批迪艾夫", "bgm" to "比吉艾姆", "mv" to "艾姆维", "diy" to "迪艾歪", "ui" to "优艾", "id" to "艾迪", "vip" to "维艾批", "pc" to "批西", "vr" to "维儿", "km" to "公里", "kg" to "公斤", "cm" to "厘米", "mm" to "毫米", "ml" to "毫升", "kb" to "千字节", "mb" to "兆字节", "gb" to "吉字节")
    // 第七轮审计：LLM 常输出 Unicode 负号（−5℃）与「≈ ≠ ∞ × ÷」，先归一成能读的形式，再剥 emoji（EMOJI 区间含 U+2212，不先归一就把负号删掉）
    private val MINUS = Regex("[\\u2212\\uFE63\\uFF0D]")
    private val DATE = Regex("(?<!\\d)(\\d{4})-(\\d{1,2})-(\\d{1,2})(?!\\d)")
    // 带单位/百分号/时刻的范围「50%-60%」「9:30-10:30」「3.5万-4万」：连字符读「到」而不是落到 NEG 读「负」
    private val UNIT_RANGE = Regex("(?<=[\\d%％万亿])\\s*[-~～]\\s*(?=\\d)")
    private val UNIT = Regex("(\\d+(?:\\.\\d+)?)\\s*(kg|km|cm|mm|ml|GB|MB|KB|g|k|min|h|L|t)(?![A-Za-z])", RegexOption.IGNORE_CASE)
    private val UNITS = mapOf("kg" to "公斤", "km" to "公里", "cm" to "厘米", "mm" to "毫米", "ml" to "毫升", "gb" to "吉", "mb" to "兆", "kb" to "千字节", "g" to "克", "k" to "千", "min" to "分钟", "h" to "小时", "l" to "升", "t" to "吨")
    private val TIME = Regex("(?<!\\d)(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?!\\d)")
    private val NEG_TEMP = Regex("(?<![\\dA-Za-z])-(\\d+(?:\\.\\d+)?)\\s*[℃°]C?")
    private val PERCENT = Regex("(\\d+(?:\\.\\d+)?)\\s*%")
    private val RANGE = Regex("(\\d+(?:\\.\\d+)?)\\s*[-~～]\\s*(\\d+(?:\\.\\d+)?)")
    private val FRACTION = Regex("(?<!\\d)(\\d+)\\s*/\\s*(\\d+)(?!\\d)")
    private val PHONE = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val YEAR = Regex("(?<!\\d)(\\d{4})(?=年)")
    private val DECIMAL = Regex("(\\d+)\\.(\\d+)")
    private val NEG = Regex("(?<![\\dA-Za-z])-")
    private val NUMBER = Regex("\\d+")
    private val WORD = Regex("[A-Za-z]+(?:-[A-Za-z]+)*")
    private val LEFTOVER = Regex("[A-Za-z0-9]")
    // 「十二点」不能变「十两点」：前面已是数字时不动
    private val TWO = Regex("(?<![十百千零一二三四五六七八九两第])二(?=[个位人天年种只条次岁块件句页斤元倍成折点])")

    fun clean(text: String): String {
        var t = text.replace(MINUS, "-").replace("≈", "约").replace("≠", "不等于").replace("∞", "无限").replace("×", "乘以").replace("÷", "除以")
        t = t.replace(MD_IMAGE, "$1").replace(MD_LINK, "$1").replace(URL, "").replace(EMOJI, "").replace(CONTROL, "")
        t = t.replace(MD_HEADING, "").replace(MD_BULLET, "").replace(MD_QUOTE, "")
        t = t.replace("**", "").replace("__", "").replace("~~", "").replace("`", "").replace('*', ' ').replace('#', ' ').replace('_', ' ')
        t = t.map { c -> when { c in '０'..'９' -> ('0' + (c - '０')); c in 'Ａ'..'Ｚ' -> ('A' + (c - 'Ａ')); c in 'ａ'..'ｚ' -> ('a' + (c - 'ａ')); c == '％' -> '%'; c == '．' -> '.'; else -> c } }.joinToString("")
        t = t.replace("——", "，").replace("……", "。").replace("...", "。").replace("…", "。").replace("—", "，").replace("–", "，").replace("―", "，")
        t = t.replace(SLASH, "，").replace(TILDE, "，").replace(DASH_HAN, "，").replace('&', ' ').replace('|', '，').replace('@', ' ')
        t = t.replace(SPACES, " ").replace(EDGE, "").replace(BLANKS, "\n\n")
        return t.trim()
    }

    fun localize(raw: String, spellEnglish: Boolean = true): String {
        var out = clean(raw)
        out = DATE.replace(out) { m -> digits(m.groupValues[1]) + "年" + cn(m.groupValues[2].toLong()) + "月" + cn(m.groupValues[3].toLong()) + "日" }
        out = UNIT_RANGE.replace(out, "到")
        out = UNIT.replace(out) { m -> readNum(m.groupValues[1]) + UNITS[m.groupValues[2].lowercase(Locale.ROOT)].orEmpty() }
        out = TIME.replace(out) { m -> cn(m.groupValues[1].toLong()) + "点" + minute(m.groupValues[2]) + m.groupValues[3].takeIf { it.isNotEmpty() }?.let { cn(it.toLong()) + "秒" }.orEmpty() }
        out = NEG_TEMP.replace(out) { m -> "零下" + readNum(m.groupValues[1]) + "摄氏度" }
        out = Regex("(\\d+(?:\\.\\d+)?)\\s*℃").replace(out) { m -> readNum(m.groupValues[1]) + "摄氏度" }
        out = Regex("(\\d+(?:\\.\\d+)?)\\s*°C").replace(out) { m -> readNum(m.groupValues[1]) + "摄氏度" }
        out = Regex("(\\d+(?:\\.\\d+)?)\\s*°").replace(out) { m -> readNum(m.groupValues[1]) + "度" }
        out = PERCENT.replace(out) { m -> "百分之" + readNum(m.groupValues[1]) }
        out = RANGE.replace(out) { m -> readNum(m.groupValues[1]) + "到" + readNum(m.groupValues[2]) }
        // 「3/4」「1/10」是分数；「2024/2025」是年份区间（逐位读），「10/9」这类前数不小于后数的按「到」读——此前一律当分数，年份区间读成「二千零二十五分之二千零二十四」（复审 L6）
        out = FRACTION.replace(out) { m ->
            val top = m.groupValues[1]
            val bottom = m.groupValues[2]
            val a = top.toLong()
            val b = bottom.toLong()
            when {
                a < b && b < 1000L -> cn(b) + "分之" + cn(a)
                top.length == 4 && bottom.length == 4 -> digits(top) + "到" + digits(bottom)
                else -> cn(a) + "到" + cn(b)
            }
        }
        out = PHONE.replace(out) { m -> digits(m.value) }
        out = YEAR.replace(out) { m -> digits(m.groupValues[1]) }
        out = DECIMAL.replace(out) { m -> cn(m.groupValues[1].toLong()) + "点" + digits(m.groupValues[2]) }
        out = NEG.replace(out, "负")
        out = NUMBER.replace(out) { m -> readNum(m.value) }
        // 英文交给模型自己读的引擎（Suxin 词典有英文词条）不走缩写表、字母拼读与「读不了就丢词」
        if (spellEnglish) {
            out = WORD.replace(out) { m ->
                val w = m.value.replace("-", "")
                ABBR[w.lowercase(Locale.ROOT)] ?: if (w.length <= 8) w.map { LETTERS[it.lowercaseChar()].orEmpty() }.joinToString("")
                else { Log.w(TAG, "本地引擎读不了英文词，已跳过：$w"); "" }
            }
            out = LEFTOVER.replace(out, "")
        }
        out = out.replace("℃", "摄氏度").replace("%", "")
        out = TWO.replace(out, "两")
        return out.replace(SPACES, " ").replace(EDGE, "").trim()
    }

    private fun minute(mm: String): String = when { mm == "00" -> "整"; mm[0] == '0' -> "零" + DIGITS[mm[1] - '0'] + "分"; else -> cn(mm.toLong()) + "分" }

    private fun digits(s: String): String = s.map { DIGITS[it - '0'] }.joinToString("")

    /** 超过 12 位的数字（订单号之类）按位读 */
    private fun readNum(s: String): String = s.toLongOrNull()?.takeIf { it < 1_000_000_000_000L }?.let { cn(it) } ?: digits(s.filter { it.isDigit() })

    private val UNIT4 = intArrayOf(1000, 100, 10, 1)

    /** 1..9999 的中文读法 */
    private fun four(x: Int): String {
        val sb = StringBuilder(); var y = x; var zero = false
        for (u in UNIT4) {
            val k = y / u; y %= u
            if (k == 0) { if (sb.isNotEmpty()) zero = true } else {
                if (zero) sb.append('零'); zero = false
                sb.append(DIGITS[k])
                if (u == 1000) sb.append('千') else if (u == 100) sb.append('百') else if (u == 10) sb.append('十')
            }
        }
        return sb.toString()
    }

    private fun cn(n: Long): String {
        if (n == 0L) return "零"
        val yi = (n / 100_000_000L).toInt(); val wan = ((n / 10_000L) % 10_000L).toInt(); val ge = (n % 10_000L).toInt()
        val parts = ArrayList<String>(3)
        if (yi > 0) parts += four(yi) + "亿"
        if (wan > 0) { if (yi > 0 && wan < 1000) parts += "零"; parts += four(wan) + "万" }
        if (ge > 0) { if ((yi > 0 || wan > 0) && ge < 1000) parts += "零"; parts += four(ge) }
        // 开头的「一十」按口语读成「十」：10、12 万、15 亿
        return parts.joinToString("").let { if (it.startsWith("一十")) it.removePrefix("一") else it }
    }
}
