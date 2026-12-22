package com.yousheng.live.engine.tts

import android.content.Context
import com.yousheng.live.core.data.db.VoiceProfileDao
import com.yousheng.live.engine.tts.moss.MossTtsEngine

/**
 * 固定音色的本地引擎（Suxin-Light、Matcha-Baker、MOSS-TTS-Nano）：不做克隆、不用参考音频，音色是引擎自带的。
 * Suxin / Matcha 一个引擎一个音色；MOSS 是 18 个内置音色（按提示音频码选人），默认用第一个。
 * 播放服务 / 音色目录 / 各页面判断「这是不是固定音色引擎、它的模型装没装、某个音色名下是谁」统一走这里，新增同类引擎只改这一处。
 */
object FixedLocalEngines {
    data class Spec(val id: String, val voiceIds: List<String>, val defaultVoiceId: String, val voiceName: String, val label: String, val note: String, val voiceNameOf: (String) -> String) {
        fun isVoice(voiceId: String) = voiceIds.any { voiceId == it || voiceId.startsWith("$it:") }
    }

    val all: List<Spec> = listOf(
        Spec(SuxinLightTtsEngine.ID, listOf(SuxinLightTtsEngine.VOICE_ID), SuxinLightTtsEngine.VOICE_ID, "苏心·轻量", "Suxin-Light", "固定轻量中英音色 · 本地备用") { it },
        Spec(MatchaTtsEngine.ID, listOf(MatchaTtsEngine.VOICE_ID), MatchaTtsEngine.VOICE_ID, MatchaTtsEngine.VOICE_NAME, "Matcha-Baker", "固定中文女声 · 本地备用") { it },
        Spec(MossTtsEngine.ID, listOf(MossTtsEngine.VOICE_ID_PREFIX.dropLast(1)), MossTtsEngine.DEFAULT_VOICE_ID, "MOSS 内置音色", "MOSS-TTS-Nano", "18 个内置音色 · 本地备用", MossTtsEngine::prettyNameOf),
    )
    val ids: List<String> = all.map { it.id }

    fun spec(engineId: String): Spec? = all.firstOrNull { it.id == engineId }
    fun isFixed(engineId: String) = spec(engineId) != null
    /** 这条音色 id 是不是某个固定音色引擎的内置音色 */
    fun isVoice(voiceId: String) = all.any { it.isVoice(voiceId) }
    /** 某条音色 id 属于哪个固定引擎（不属于返回 null） */
    fun specOfVoice(voiceId: String): Spec? = all.firstOrNull { it.isVoice(voiceId) }
    /** 固定音色的显示名（MOSS 按音色 id 查雅名；单音色引擎用 profile 上的名字） */
    fun voiceName(spec: Spec, voiceId: String, profileName: String): String =
        if (spec.voiceIds.size > 1 || spec.id == MossTtsEngine.ID) spec.voiceNameOf(voiceId) else profileName.ifBlank { spec.voiceName }

    fun isReady(context: Context, engineId: String): Boolean = when (engineId) {
        SuxinLightTtsEngine.ID -> SuxinLightTtsEngine.isModelReady(context)
        MatchaTtsEngine.ID -> MatchaTtsEngine.isModelReady(context)
        MossTtsEngine.ID -> MossTtsEngine.isModelReady(context)
        else -> false
    }

    /** 开动时把各自的内置音色行同步进音色表（模型没装就不建行） */
    suspend fun syncAll(context: Context, dao: VoiceProfileDao) {
        VoiceCatalog.syncSuxin(context, dao)
        VoiceCatalog.syncMatcha(context, dao)
        VoiceCatalog.syncMoss(context, dao)
    }
}
