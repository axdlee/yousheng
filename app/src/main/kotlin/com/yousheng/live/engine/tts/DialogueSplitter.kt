package com.yousheng.live.engine.tts

/**
 * 叙事稿里的引号对白切段（2026-12-20 用户要求：故事里的「某某说：“……”」要用对话第二音色）。
 * 只在素材没带角色分段（模型没给 speaker）时由 SoundScriptRenderer 调用。判定宁可不切也不切错：
 *  1. 引号前紧跟「：」或说话动词（说道问答喊叫笑叹念读唱嘱咐嘀咕吼嚷哼骂夸赞驳斥）→ 对白
 *  2. 引号独立成句（前面是句末标点或开头），引号里有句末标点且 ≥ 6 字 → 对白
 *  3. 其余引号（引用词语、强调、书名、术语）不切，留在旁白
 */
object DialogueSplitter {
    data class Piece(val text: String, val dialogue: Boolean)

    private val OPEN = mapOf('“' to '”', '「' to '」', '『' to '』', '"' to '"')
    private const val SPEECH_VERBS = "说道问答喊叫笑叹念读唱嘱咐嘀咕吼嚷哼骂夸赞驳斥"
    private val SENTENCE_END = "。！？；…".toSet()
    private val INNER_END = "。！？…".toSet()

    fun split(text: String): List<Piece> {
        val raw = ArrayList<Piece>()
        val narration = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val close = OPEN[c]
            if (close != null) {
                val end = text.indexOf(close, i + 1)
                if (end > i && isDialogue(narration.toString(), text.substring(i + 1, end))) {
                    if (narration.isNotBlank()) raw += Piece(narration.toString(), false)
                    narration.setLength(0)
                    raw += Piece(text.substring(i, end + 1), true)
                    i = end + 1
                    continue
                }
            }
            narration.append(c)
            i++
        }
        if (narration.isNotBlank()) raw += Piece(narration.toString(), false)
        // 相邻同类片段合并（两段对白中间只有空白时不拆成两段）
        val out = ArrayList<Piece>()
        for (p in raw) {
            val last = out.lastOrNull()
            if (last != null && last.dialogue == p.dialogue) out[out.lastIndex] = last.copy(text = last.text + p.text) else out += p
        }
        return out
    }

    /** before = 引号前的旁白；inner = 引号里的内容 */
    fun isDialogue(before: String, inner: String): Boolean {
        if (inner.isBlank()) return false
        val b = before.trimEnd()
        val last = b.lastOrNull() ?: return false // 引号在开头：不知道是谁说的，不切
        if (last == '：' || last == ':') return true
        if (SPEECH_VERBS.indexOf(last) >= 0 && inner.length >= 2) return true
        val startsSentence = b.length <= 1 || SENTENCE_END.contains(last)
        return startsSentence && inner.length >= 6 && inner.any { it in INNER_END }
    }
}
