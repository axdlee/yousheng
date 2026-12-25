package com.yousheng.live.engine.model

import android.content.Context
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.CloudTtsEngine
import com.yousheng.live.engine.tts.ZipVoiceProfiles
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * 瘦身包「无本地模型」声音引导的状态收敛逻辑（ADR 0030）：
 * 纯函数部分只做决策，方便 JVM 单测直接覆盖「不覆盖已选有效音色」「不误把手动静默当故障垫场」等边界。
 */
object LocalTtsBootstrap {
    /** 无 TTS 时底乐垫场的 statusText 前缀（PlaybackService.playItem 写入；用户手动「只听音乐」不带它） */
    const val FALLBACK_MUSIC_PREFIX = "播讲引擎暂不可用"
    private const val ZV_PREFIX = "zv:"
    private const val CLOUD_PREFIX = "cloud-"
    /** ZipVoice 包自带测试参考里的默认示例音色（远山）：与 AppGraph.ensureDefaultVoice 的本地首选一致 */
    val PREFERRED_LOCAL_VOICE_ID: String get() = ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX + "lei" + "jun-1"

    /** 下载/导入 ZipVoice 后挑默认本地音色：优先远山，其次本地克隆（zv: 非 test-），再其它本地示例 */
    fun pickDefaultLocalVoice(localVoiceIds: List<String>): String? =
        localVoiceIds.firstOrNull { it == PREFERRED_LOCAL_VOICE_ID }
            ?: localVoiceIds.firstOrNull { it.startsWith(ZV_PREFIX) && !it.startsWith(ZV_PREFIX + "test-") }
            ?: localVoiceIds.firstOrNull { it.startsWith(ZV_PREFIX) }

    /**
     * 装好本地模型（ZipVoice）后的主音色选择：
     * - 当前已选音色仍在启用音色表里（且若是云端音色则云端 Key 已配置）→ 保持不变，不抢用户选择；
     * - 当前音色为空/失效，或残留着已无 Key 可用的云端音色 → 选本地示例音色。
     */
    fun voiceAfterZipInstall(currentVoiceId: String, activeVoiceIds: List<String>, localVoiceIds: List<String>, cloudConfigured: Boolean = true): String? {
        // 当前音色有效且（若它是云端音色）云端 Key 仍可用 → 保持不变；
        // 云端 Key 已清掉/未配时，继续留着云端音色当主音色会让首页显示一个播不了的声音，下载完本地模型后切到本地默认音色更诚实。
        val cloudKeyMissing = currentVoiceId.startsWith(CLOUD_PREFIX) && !cloudConfigured
        if (currentVoiceId.isNotBlank() && currentVoiceId in activeVoiceIds && !cloudKeyMissing) return null
        return pickDefaultLocalVoice(localVoiceIds) ?: activeVoiceIds.firstOrNull()
    }

    /**
     * 固定本地引擎（suxin-light / matcha-baker / moss-nano）未就绪、或「只用云端（cloud）」但云端 Key 未配置时，下载完 ZipVoice 自动切回 auto 才真能用它；
     * 已是 auto、固定引擎已就绪、或 cloud 且云端 Key 已配置 → 返回 null 不改引擎。
     */
    fun engineAfterLocalInstall(currentTtsEngine: String, fixedEngineReady: Boolean, cloudConfigured: Boolean = true): String? =
        when {
            currentTtsEngine == "auto" -> null
            currentTtsEngine == "cloud" -> if (cloudConfigured) null else "auto"
            else -> if (fixedEngineReady) null else "auto"
        }

    /**
     * 保存云端好声音配置后的主音色决策：
     * 当前音色有效就保留（遵守 CloudTtsSheet「不覆盖已选主音色」的既有承诺）；无效或为空时切到刚配置的云端音色。
     */
    fun voiceAfterCloudSave(currentVoiceId: String, activeVoiceIds: List<String>, cloudVoiceProfileId: String): String? =
        if (currentVoiceId.isNotBlank() && currentVoiceId in activeVoiceIds) null else cloudVoiceProfileId

    /** 固定本地引擎缺失且当前引擎不是 auto 时，保存云端 Key 也允许切回 auto（否则即便有云端 Key，固定引擎仍不可用） */
    fun engineAfterCloudSave(currentTtsEngine: String, fixedEngineReady: Boolean): String? =
        if (currentTtsEngine in listOf("auto", "cloud")) null else if (fixedEngineReady) null else "auto"

    /**
     * 是否应当触发「结束故障底乐垫场、重新播讲」：
     * 必须处于 MUSIC_ONLY 且 statusText 以「播讲引擎暂不可用」开头（排除用户手动点的「只听音乐」与「留白」），且本次有配置变化或外部强制通知。
     */
    fun shouldRecheckAfterFallback(phaseIsMusicOnly: Boolean, statusText: String, relevantChange: Boolean): Boolean =
        phaseIsMusicOnly && statusText.startsWith(FALLBACK_MUSIC_PREFIX) && relevantChange

    /**
     * 本地 ZipVoice 模型落盘（下载完成或 zip 导入成功）后统一收尾：
     * 1. 同步 voice_profiles 里的 zv: 音色并清理已消失音色的音频缓存；
     * 2. 当前主音色为空/失效时补上本地默认音色（已有有效音色不抢）；
     * 3. 固定本地引擎原本不可用时把播讲引擎切回 auto，保证立即可用。
     * @return (生效后的 voiceId 或 null 表示未改, 生效后的 ttsEngine 或 null 表示未改)
     */
    suspend fun syncAfterZipInstall(context: Context): Pair<String?, String?> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val dao = AppGraph.db.voiceProfileDao()
        val sync = runCatching { ZipVoiceProfiles.sync(app, dao, ZipVoiceTtsEngine.scanVoices(app)) }.getOrNull()
        if (sync != null && sync.removed.isNotEmpty()) runCatching { ZipVoiceProfiles.purgeAudio(AppGraph.db, sync.removed.map { it.id }) }
        val s = AppGraph.settings.settings.first()
        val active = dao.allActive()
        val localIds = active.map { it.id }.filter { it.startsWith(ZV_PREFIX) }
        val cloudConfigured = AppGraph.settings.cloudTts.first().isConfigured
        val nextVoice = voiceAfterZipInstall(s.voiceId, active.map { it.id }, localIds, cloudConfigured)
        if (nextVoice != null) AppGraph.settings.setVoice(nextVoice)
        val nextEngine = engineAfterLocalInstall(s.ttsEngine, fixedEngineReady(app, s.ttsEngine), cloudConfigured)
        if (nextEngine != null) AppGraph.settings.setTtsEngine(nextEngine)
        Pair(nextVoice, nextEngine)
    }

    /**
     * 把 CloudTtsSheet 里保存的 voice ref（如 "FunAudioLLM/CosyVoice2-0.5B:anna"）确保写进 voice_profiles 并返回对应 VoiceProfile.id。
     * 预设音色 id 用 presetVoices 的 fv.id（cloud-anna 这种，与引擎列表匹配一致）；克隆音色用 voiceIdOf(uri/ref)。
     */
    suspend fun ensureCloudVoiceProfile(model: String, voiceRef: String, speed: Float = 1f): String = withContext(Dispatchers.IO) {
        val dao = AppGraph.db.voiceProfileDao()
        val effModel = model.trim().ifBlank { CloudTtsConfig.MODEL_COSYVOICE2 }
        val preset = CloudTtsEngine.presetVoices(effModel).firstOrNull { it.ref == voiceRef.trim() || it.id == voiceRef.trim() }
        val profile = if (preset != null) {
            VoiceProfile(
                id = preset.id,
                engineId = CloudTtsEngine.ID,
                modelVersion = effModel,
                speakerId = 0,
                displayName = preset.displayName,
                tags = listOfNotNull(preset.lang, "云端", preset.gender).joinToString(","),
                speed = speed,
                builtin = true,
                params = preset.ref ?: voiceRef.trim(),
            )
        } else {
            val ref = voiceRef.trim()
            val vid = if (ref.startsWith(CLOUD_PREFIX)) ref else CloudTtsEngine.voiceIdOf(ref)
            val name = ref.substringAfterLast(':').ifBlank { ref }
            VoiceProfile(
                id = vid,
                engineId = CloudTtsEngine.ID,
                modelVersion = effModel,
                speakerId = 0,
                displayName = name,
                tags = "云端",
                speed = speed,
                builtin = false,
                params = ref,
            )
        }
        val existing = dao.byId(profile.id)
        dao.upsert(if (existing != null) existing.copy(modelVersion = profile.modelVersion, displayName = profile.displayName, speed = profile.speed, params = profile.params) else profile)
        profile.id
    }

    suspend fun fixedEngineReady(context: Context, ttsEngine: String): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        when (ttsEngine) {
            "zipvoice" -> runCatching { ZipVoiceTtsEngine.isModelReady(app) }.getOrDefault(false)
            "suxin-light" -> runCatching { com.yousheng.live.engine.tts.SuxinLightTtsEngine.isModelReady(app) }.getOrDefault(false)
            com.yousheng.live.engine.tts.MatchaTtsEngine.ID -> runCatching { com.yousheng.live.engine.tts.MatchaTtsEngine.isModelReady(app) }.getOrDefault(false)
            com.yousheng.live.engine.tts.moss.MossTtsEngine.ID -> runCatching { com.yousheng.live.engine.tts.moss.MossTtsEngine.isModelReady(app) }.getOrDefault(false)
            else -> true
        }
    }

    /** 保存云端配置后补齐音色行、必要时设主音色/切引擎，返回改动摘要供日志 */
    suspend fun applyCloudSaveBootstrap(model: String, voiceRef: String, speed: Float): Pair<String?, String?> = withContext(Dispatchers.IO) {
        val app = AppGraph.appCtx
        val cloudVoiceId = ensureCloudVoiceProfile(model, voiceRef, speed)
        val s = AppGraph.settings.settings.first()
        val activeIds = AppGraph.db.voiceProfileDao().allActive().map { it.id }
        val nextVoice = voiceAfterCloudSave(s.voiceId, activeIds, cloudVoiceId)
        if (nextVoice != null) AppGraph.settings.setVoice(nextVoice)
        val nextEngine = engineAfterCloudSave(s.ttsEngine, fixedEngineReady(app, s.ttsEngine))
        if (nextEngine != null) AppGraph.settings.setTtsEngine(nextEngine)
        Pair(nextVoice, nextEngine)
    }
}