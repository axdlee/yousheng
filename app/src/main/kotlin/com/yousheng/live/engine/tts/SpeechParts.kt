package com.yousheng.live.engine.tts

import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.moss.MossTtsEngine
import java.util.Locale

/** 送引擎文本的纯函数，合成（PlaybackService）与缓存签名共用同一份（PRD F-13 cacheKey 的文本部分）。
 *  2026-12-23 起缓存签名按「实际送引擎的每段文本」算：改一条多音字规则 / 补充词典，只有真的被改写到的素材签名才变，其余缓存照常命中。 */
object SpeechParts {

    private val TERMINALS = setOf('。', '！', '？', '；', '…', '.', '!', '?', ';', '，', ',', '：', ':')

    /** 把素材渲染成实际送引擎的段：剧本 / 分段 / 正文 → 去空段 → 含换行的段按行拆开（段落间停顿 600 ms × 倍率，最后一行沿用原停顿） */
    fun render(mat: Material, caps: TtsCapabilities, scale: Float): List<SpeechPart> =
        SoundScriptRenderer.partsOf(mat, caps).filter { it.text.isNotBlank() }.flatMap { p ->
            // 正文含换行（段落）时切段，段落间插入精确静音（F-16 段落/句间停顿）
            if (!p.text.contains('\n')) listOf(p)
            else {
                val lines = p.text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                if (lines.size <= 1) listOf(p.copy(text = lines.firstOrNull() ?: p.text)) else lines.mapIndexed { i, line ->
                    p.copy(text = line, pauseAfterMs = if (i == lines.lastIndex) p.pauseAfterMs else (600 * scale).toLong())
                }
            }
        }

    /** 同角色、同语速的相邻段合并（本地引擎用）：前段结尾补句号保证断句，停顿取组内最后一段的 pauseAfterMs */
    fun mergeForLocal(parts: List<SpeechPart>): List<SpeechPart> {
        val out = ArrayList<SpeechPart>()
        for (p in parts) {
            val last = out.lastOrNull()
            if (last != null && last.role == p.role && last.speedScale == p.speedScale) {
                val head = last.text.trimEnd()
                val bridged = if (head.lastOrNull() in TERMINALS) head + " " else head + "。"
                out[out.lastIndex] = last.copy(text = bridged + p.text, pauseAfterMs = p.pauseAfterMs)
            } else out += p
        }
        return out
    }

    /** 送引擎文本的指纹：每段「主/第二音色 | 语速 | 送引擎文本」。[spoken] 由调用方给（文本归一 + 多音字规则），合成用的就是它的输出 */
    fun fingerprint(parts: List<SpeechPart>, duo: Boolean, spoken: (String) -> String, spokenDuo: (String) -> String = spoken): String {
        var mainRole: String? = null
        return parts.joinToString("\u0002") { p ->
            // 角色归并与合成时的 roleVoices 一致：引号对白与「搭档」用第二音色；其余第一个出现的角色算主播
            val role = when {
                !duo || p.role == null -> 'm'
                p.role == SoundScriptRenderer.DIALOGUE_ROLE || p.role == "搭档" -> 'd'
                else -> { if (mainRole == null) mainRole = p.role; if (p.role == mainRole) 'm' else 'd' }
            }
            // 第二音色段用 [spokenDuo]：多音字同音替换只给 ZipVoice（ADR 0029），主/第二音色可能分属不同家族
            role.toString() + "|" + String.format(Locale.ROOT, "%.3f", p.speedScale) + "|" + (if (role == 'd') spokenDuo(p.text) else spoken(p.text))
        }
    }

    /** 一条素材的完整文本指纹。能力位按引擎家族静态取（算签名时引擎实例可能还没加载）：MOSS 与 ZipVoice 不吃 pace
     *  （ZipVoice 固定 1× 合成规避官方 ONNX speed≠1 错位，语速走播放器 ADR 0023，与 ZipVoiceTtsEngine.capabilities 一致）；
     *  主音色或第二音色是 ZipVoice 家族时先合并相邻段（与合成一致） */
    fun fingerprint(mat: Material, v: VoiceProfile, duo: VoiceProfile?, scale: Float, spoken: (String) -> String, spokenDuo: (String) -> String = spoken): String {
        val caps = TtsCapabilities(v.engineId, "", 0, 0, supportsSpeed = v.engineId != MossTtsEngine.ID && v.engineId != ZipVoiceTtsEngine.ID)
        val rendered = render(mat, caps, scale)
        val parts = if (v.engineId == ZipVoiceTtsEngine.ID || duo?.engineId == ZipVoiceTtsEngine.ID) mergeForLocal(rendered) else rendered
        return fingerprint(parts, duo != null, spoken, spokenDuo)
    }
}
