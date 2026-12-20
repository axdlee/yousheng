package com.yousheng.live.engine.tts

import com.yousheng.live.core.data.PlanCodec
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.SoundScript
import com.yousheng.live.core.model.SoundScriptSegment
import kotlinx.serialization.json.Json

/**
 * F-15 V1.2「声音剧本 Adapter」：SoundScript → 引擎可执行的 SpeechPart 列表。
 * - 连续 speech 合并，pause 变成上一段的 pauseAfterMs，expression 变成下一段的 instruction；
 * - 引擎不支持的能力直接丢弃（不拼进正文），只保留 pace 作为速度缩放（需要 supportsPace 或 supportsSpeed）。
 */
object SoundScriptRenderer {
    private val json = Json { ignoreUnknownKeys = true }

    /** 素材优先用 soundScriptJson；没有剧本时退回 segmentsJson 或整段正文。 */
    fun partsOf(mat: Material, caps: TtsCapabilities): List<SpeechPart> {
        val script = mat.soundScriptJson?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(SoundScript.serializer(), it) }.getOrNull() }
        if (script != null && script.segments.isNotEmpty()) return withNarrativeDialogue(render(script, caps))
        val segs = mat.segmentsJson?.takeIf { it.isNotBlank() }?.let { runCatching { PlanCodec.decodeMaterialSegments(it) }.getOrNull() }.orEmpty()
        if (segs.isNotEmpty()) return withNarrativeDialogue(segs.filter { it.text.isNotBlank() }.map { SpeechPart(it.text.trim(), it.pauseMs, role = roleOf(it.role)) })
        return withNarrativeDialogue(listOf(SpeechPart((mat.speechText.ifBlank { mat.displayText }).trim())))
    }

    fun render(script: SoundScript, caps: TtsCapabilities): List<SpeechPart> {
        val pace = if (caps.supportsPace || caps.supportsSpeed) script.delivery.pace.coerceIn(0.7f, 1.4f) else 1f
        val out = ArrayList<SpeechPart>()
        var pendingInstruction: String? = null
        for (seg in script.segments) {
            when (seg) {
                is SoundScriptSegment.Speech -> {
                    val text = seg.text.trim()
                    if (text.isEmpty()) continue
                    val last = out.lastOrNull()
                    val emotion = (seg.emotion ?: script.delivery.emotion).takeIf { caps.supportsEmotion }
                    val paraling = seg.paralinguistic.takeIf { caps.supportsParalinguistic }
                    val role = roleOf(seg.speaker)
                    if (last != null && last.pauseAfterMs == 0L && pendingInstruction == null && last.emotion == emotion && last.paralinguistic == paraling && last.role == role) {
                        out[out.lastIndex] = last.copy(text = last.text + text)
                    } else {
                        // expression 只作用于紧随其后的一段；否则 instruction = 风格 + 本段情绪
                        val instruction = pendingInstruction ?: listOfNotNull(script.delivery.style.takeIf { it.isNotBlank() }, emotion).joinToString("，")
                        out += SpeechPart(
                            text = text,
                            emotion = emotion,
                            emphasis = seg.emphasis.takeIf { caps.supportsEmphasis }.orEmpty(),
                            paralinguistic = paraling,
                            instruction = instruction.takeIf { it.isNotBlank() }.takeIf { caps.supportsInstruction },
                            speedScale = pace,
                            role = role,
                        )
                        pendingInstruction = null
                    }
                }
                is SoundScriptSegment.Pause -> {
                    val last = out.lastOrNull() ?: continue
                    out[out.lastIndex] = last.copy(pauseAfterMs = last.pauseAfterMs + seg.durationMs.coerceIn(100, 10_000))
                }
                is SoundScriptSegment.Expression -> {
                    if (caps.supportsInstruction) pendingInstruction = seg.expression
                }
            }
        }
        return out.ifEmpty { listOf(SpeechPart("", speedScale = pace)) }
    }

    /** 「主播」与空都算主音色；其他角色（搭档/嘉宾/甲/乙）在双人对话里用第二音色。 */
    private fun roleOf(speaker: String?): String? = speaker?.trim()?.takeIf { it.isNotEmpty() && it != "主播" }

    /** 叙事稿切出来的引号对白用的角色名（非「主播」即走第二音色） */
    const val DIALOGUE_ROLE = "对话"

    /**
     * 素材没有任何角色分段时，把叙事里的「老张放下锤子：“……”」对白切出来（role=对话 → 第二音色），旁白保持主音色。
     * 模型已经给了 speaker 的素材原样返回。各段原有的 pauseAfterMs 挪到该段切出的最后一个片段上，停顿不变。
     */
    fun withNarrativeDialogue(parts: List<SpeechPart>): List<SpeechPart> {
        if (parts.any { it.role != null }) return parts
        val out = ArrayList<SpeechPart>()
        for (p in parts) {
            val pieces = DialogueSplitter.split(p.text)
            if (pieces.size <= 1 || pieces.none { it.dialogue }) { out += p; continue }
            for (piece in pieces) out += p.copy(text = piece.text, pauseAfterMs = 0L, role = if (piece.dialogue) DIALOGUE_ROLE else null)
            out[out.lastIndex] = out.last().copy(pauseAfterMs = p.pauseAfterMs)
        }
        return out
    }

    /** 换角色时的最小间隙：真人接话通常留 200–600 ms，段落自带的停顿多为 0，只剩 TTS 句尾静音会像一个人自问自答（用户 2026-12-20）。同角色沿用段落自带停顿。 */
    const val TURN_GAP_MS = 600L

    /** 只问「有没有角色」用的能力位：全部不支持，剧本按最保守方式退化，角色信息照常保留 */
    private val PLAIN_CAPS = TtsCapabilities(engineId = "plain", modelVersion = "", sampleRate = 24000, numSpeakers = 0, supportsSpeed = false)

    /** 素材是否含多个说话人（分段带角色，或叙事稿切得出引号对白）：决定缓存要不要带第二音色 */
    fun hasRoles(mat: Material): Boolean = runCatching { partsOf(mat, PLAIN_CAPS).any { it.role != null } }.getOrDefault(false)

    /** 句间基础停顿（用户反馈长稿句子之间太急）：剧本没给停顿时，句末标点 350 ms、句中 150 ms，再乘停顿倍率 */
    fun basePauseMs(part: SpeechPart): Long {
        if (part.pauseAfterMs > 0) return part.pauseAfterMs
        val last = part.text.trimEnd().lastOrNull() ?: return 0L
        return when (last) {
            '。', '！', '？', '!', '?', '…', '”', '"' -> 350L
            '，', ',', '、', '；', ';', '：', ':' -> 150L
            else -> 0L
        }
    }

    fun turnGapMs(part: SpeechPart, next: SpeechPart?, duoOn: Boolean, scale: Float): Long {
        val own = basePauseMs(part)
        // null 角色 = 主音色（旁白）：旁白 ↔ 搭档、旁白 ↔ 引号对白同样算换角色
        if (!duoOn || next == null || (part.role ?: "") == (next.role ?: "")) return if (own > 0) (own * scale).toLong() else 0L
        return maxOf(if (own > 0) (own * scale).toLong() else 0L, (TURN_GAP_MS * scale).toLong())
    }
}
