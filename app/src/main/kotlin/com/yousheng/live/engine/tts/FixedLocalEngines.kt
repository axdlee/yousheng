package com.yousheng.live.engine.tts

import android.content.Context
import com.yousheng.live.core.data.db.VoiceProfileDao

/**
 * 固定音色的本地引擎（Suxin-Light、Matcha-Baker）：一个引擎一个音色、不做克隆、不用参考音频。
 * 播放服务 / 音色目录 / 各页面判断「这是不是固定音色引擎、它的模型装没装」统一走这里，新增同类引擎只改这一处。
 */
object FixedLocalEngines {
    data class Spec(val id: String, val voiceId: String, val voiceName: String, val label: String, val note: String)

    val all: List<Spec> = listOf(
        Spec(SuxinLightTtsEngine.ID, SuxinLightTtsEngine.VOICE_ID, "苏心·轻量", "Suxin-Light", "固定轻量中英音色 · 本地备用"),
        Spec(MatchaTtsEngine.ID, MatchaTtsEngine.VOICE_ID, MatchaTtsEngine.VOICE_NAME, "Matcha-Baker", "固定中文女声 · 本地备用"),
    )
    val ids: List<String> = all.map { it.id }

    fun spec(engineId: String): Spec? = all.firstOrNull { it.id == engineId }
    fun isFixed(engineId: String) = spec(engineId) != null
    /** 这条音色 id 是不是某个固定音色引擎的内置音色 */
    fun isVoice(voiceId: String) = all.any { it.voiceId == voiceId }

    fun isReady(context: Context, engineId: String): Boolean = when (engineId) {
        SuxinLightTtsEngine.ID -> SuxinLightTtsEngine.isModelReady(context)
        MatchaTtsEngine.ID -> MatchaTtsEngine.isModelReady(context)
        else -> false
    }

    /** 开动时把各自的内置音色行同步进音色表（模型没装就不建行） */
    suspend fun syncAll(context: Context, dao: VoiceProfileDao) {
        VoiceCatalog.syncSuxin(context, dao)
        VoiceCatalog.syncMatcha(context, dao)
    }
}
