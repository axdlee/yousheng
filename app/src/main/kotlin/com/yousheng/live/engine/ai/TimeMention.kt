package com.yousheng.live.engine.ai

/**
 * 稿子里的时间感（2026-12-20 用户提出）：合成音频按「素材 + 音色」缓存，一条稿子上午合成、晚上照播。
 * 解决分两层：生成时提示词禁止写钟点/相对日期，入库前把句首的具体钟点抹掉（不伤稿子）；
 * 调度时带时段词的条目若与当前时段不符就排到同栏目候选的后面（缓存键不变，只是先后问题）。
 */
object TimeMention {
    enum class Part(val hours: IntRange) { DAY(5..13), AFTERNOON(13..18), NIGHT(18..23) }

    private val nightExtra = 0..4
    private val words: List<Pair<Regex, Part>> = listOf(
        "清晨|早晨|早上|上午|今早|今儿早|午前|晌午|中午" to Part.DAY,
        "午后|下午|傍晚|黄昏|日暮|天黑前" to Part.AFTERNOON,
        "晚上|夜里|夜晚|深夜|半夜|凌晨|晚间|今晚|入夜|三更" to Part.NIGHT,
    ).map { it.first.toRegex() to it.second }

    /** 句首的具体钟点：时段词 + 数字 + 点（可带 多/钟/左右/半/分），前面可有「现在是 / 已经 / 到了」；必须有时段词或「现在」引出，避免误伤「三点建议」 */
    private val clock = Regex(
        "(^|[。！？!?；;\\n])\\s*(现在|现在是|已经|已经是|都快?|都快?到?|到了?|到了?)?\\s*(今天|今晚|今早|今儿|昨天|昨晚|昨儿|明天)?\\s*" +
            "(清晨|早晨|早上|上午|中午|午后|下午|傍晚|黄昏|晚上|夜里|夜晚|深夜|半夜|凌晨|晚间)?\\s*" +
            "([零〇一二两三四五六七八九十百\\d]{1,3})\\s*点\\s*(多|钟|左右|半|[零一二三四五六七八九十\\d]{1,2}\\s*分|一刻)?\\s*[，,、]?\\s*",
    )
    /** 必须有时段词才成立（防止「现在三点建议」被当成时间）；不成立时整段原样保留，不能只留句首标点 */
    private val clockPeriod = Regex("清晨|早晨|早上|上午|中午|午后|下午|傍晚|黄昏|晚上|夜里|夜晚|深夜|半夜|凌晨|晚间")

    /** 稿子提到的时段集合；没提返回空集 */
    /** 「晚上好」「早上好呀」是问候语不是时段：一句「晚上好」不能让白天播的稿子全部排到最后 */
    private val greeting = Regex("(清晨|早晨|早上|上午|中午|午后|下午|傍晚|黄昏|晚上|夜里|夜晚|深夜|半夜|凌晨|晚间)(好|好啊|好呀)")

    fun parts(text: String): Set<Part> = words.filter { it.first.containsMatchIn(greeting.replace(text, "$1")) }.map { it.second }.toSet()

    /** 稿子的时段与当前钟点是否不符（没提时段 = 不符为假） */
    fun mismatches(text: String, hourOfDay: Int): Boolean {
        val p = parts(text)
        if (p.isEmpty()) return false
        val ok = p.any { part ->
            when (part) {
                Part.NIGHT -> hourOfDay in part.hours || hourOfDay in nightExtra
                else -> hourOfDay in part.hours
            }
        }
        return !ok
    }

    /** 抹掉句首的具体钟点，保留句子其余部分；返回去掉的处数与结果 */
    fun soften(text: String): Pair<String, Int> {
        var n = 0
        val out = clock.replace(text) { m ->
            val body = m.groupValues[0]
            if (!clockPeriod.containsMatchIn(body)) body else { n++; m.groupValues[1] }
        }
        return out to n
    }
}