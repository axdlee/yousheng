package com.yousheng.live.engine.tts

import com.yousheng.live.core.model.VoiceProfile
import kotlin.math.abs

/** F-16 音色选择策略：固定 / 随机池（收藏中按素材稳定随机）/ AI 智能搭配（按素材 voiceHint+标签匹配音色标签）。 */
object VoicePicker {
    fun pick(mode: String, all: List<VoiceProfile>, preferred: String?, fixedId: String, hints: List<String> = emptyList()): VoiceProfile? {
        if (all.isEmpty()) return null
        val byPreferred = preferred?.takeIf { it.isNotBlank() }?.let { p -> all.firstOrNull { it.id == p } }
        return when (mode) {
            "random" -> {
                val pool = all.filter { it.favorite }.ifEmpty { all.filter { !it.builtin } }.ifEmpty { all }
                // 以素材 id 作稳定种子：同一条内容始终同一音色（命中音频缓存），不同条目之间变化
                pool[abs((preferred ?: fixedId).hashCode()) % pool.size]
            }
            "ai" -> {
                val hintSet = hints.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                val scored = all.map { v -> v to v.tags.split(',').count { it.trim() in hintSet } }.filter { it.second > 0 }
                scored.maxByOrNull { it.second }?.first ?: byPreferred ?: all.firstOrNull { it.id == fixedId } ?: all.first()
            }
            else -> byPreferred ?: all.firstOrNull { it.id == fixedId } ?: all.first()
        }
    }
}
