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
        if (script != null && script.segments.isNotEmpty()) return render(script, caps)
        val segs = mat.segmentsJson?.takeIf { it.isNotBlank() }?.let { runCatching { PlanCodec.decodeMaterialSegments(it) }.getOrNull() }.orEmpty()
        if (segs.isNotEmpty()) return segs.filter { it.text.isNotBlank() }.map { SpeechPart(it.text.trim(), it.pauseMs, role = roleOf(it.role)) }
        return listOf(SpeechPart((mat.speechText.ifBlank { mat.displayText }).trim()))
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
}
