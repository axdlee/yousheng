package com.yousheng.live.core.data

import android.content.Context
import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.core.model.StageRules
import com.yousheng.live.engine.ai.KeystoreSecretStore
import com.yousheng.live.engine.ai.LlmConfig
import com.yousheng.live.engine.ai.LlmProtocol
import com.yousheng.live.engine.ai.SecretStore
import com.yousheng.live.engine.tts.CloudTtsConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** 用户偏好（F-18：记住上次方案/音量/音色/自动补货）。服务是写入者，UI 只读。 */
data class Settings(
    val lastPlanId: String = "",
    val voiceId: String = "",
    val voiceVolume: Float = 0.75f,
    val musicVolume: Float = 0.20f,
    val autogen: Boolean = true,
    val aiAutoReview: Boolean = true,
    val aiRatio: Float = 0.5f,
    /** 双人对话第二音色（空=不用双人） */
    val duoVoiceId: String = "",
    /** 副机遥控开关与已配对设备的令牌（sha256） */
    val remoteEnabled: Boolean = false,
    val remoteTokens: Set<String> = emptySet(),
    /** 当前直播阶段 key（StageRules.DEFAULT_KEY 或档案自定义阶段） */
    val craftStage: String = StageRules.DEFAULT_KEY,
    /** F-16 音色选择：fixed 固定 / random 收藏随机池 / ai 按标签搭配 */
    val voiceMode: String = "fixed",
    /** 播讲引擎（ADR 0010）：auto 跟随所选音色家族（没选固定音色时云端优先）、云端兜底 / zipvoice 只用本地 / cloud 只用云端 */
    val ttsEngine: String = "auto",
    /** 本地合成过热保护：off 不拦 / relaxed 只在系统 Thermal Status ≥ 4（CRITICAL）才停本地补货（默认）/ standard ≥ 3 */
    val thermalGuard: String = "relaxed",
    /** 本地 ZipVoice 合成线程数（用户 12-20：想让用户指定用几个核）；真机实测见 docs/testing/阶段00-真机测试记录.md */
    val zipThreads: Int = 4,
    /** ZipVoice flow 步数：2 快速 / 3 均衡（默认）/ 4 稳。2026-12-20 用户要求默认 2→3：Mac 回环评测 3 步 CER 2.0% 优于 2 步 3.7%、相似度 0.881 对 0.865、大跳变 22/s 对 29/s */
    val zipSteps: Int = 3,
    /** 固定音色不换声（ADR 0029，默认关）：voiceMode=fixed 时只留在当前音色的引擎上，首选失败宁可垫场也不悄悄换别人的声音；随机 / AI 搭配不受限 */
    val voiceStrict: Boolean = false,
    /** 模型下载源（engine/model/DownloadMirrors）：auto = 按测速排名自动选最快 / 某个源的 id */
    val mirrorId: String = "auto",
    /** 最近一次测速排名（快的在前）与测速时间；排名过期或为空时下次下载前自动重测 */
    val mirrorRank: List<String> = emptyList(),
    val mirrorTestedAt: Long = 0L,
    /** 用户自填的镜像前缀（如 https://my-mirror.example/），为空 = 不用；DownloadMirrors.customPrefix 同步这份值 */
    val mirrorCustom: String = "",
    /** 离线 ASR 模型（engine/asr）：auto = Paraformer 就绪用 Paraformer、否则 SenseVoice / paraformer / sensevoice / x-asr 只用指定模型 */
    val asrModel: String = "auto",
    /** 已应用的多音字规则版本（PolyphoneFixer.VERSION）：不一致时播放服务作废全部音频缓存 */
    val pronVersion: Int = 0,
    /** 停顿倍率（%）：作用于剧本停顿与段落间静音 */
    val pauseScale: Int = 150,
    /** 底乐闪避渐变时长（ms，PRD F-17 可配置） */
    val duckAttackMs: Int = 250,
    val duckReleaseMs: Int = 600,
    /** 人工接管提醒间隔（秒；0 关，PRD F-19 可设 30/60/120，只提醒不自动抢话） */
    val takeoverRemindSec: Int = 60,
    /** 已合成音频缓存上限（MB；0 不限），超出按最久未用淘汰（PRD F-13） */
    val audioCacheMaxMb: Int = 2048,
    /** 示例内容包的一次性升级清理是否已做（ADR 0019） */
    val sampleUpgradeDone: Boolean = false,
    /** 主播档案：主题/背景/特长/语气/观众/禁忌/直播阶段，云端 LLM 的上下文来源 */
    val profile: BroadcasterProfile = BroadcasterProfile.DEFAULT,
    /** 首次引导是否已完成（含「先逛逛」）；false 时启动进引导页 */
    val onboarded: Boolean = false,
    /** 多音字消歧（ADR 0015）：内置同音替换规则的开关；用户自定义规则始终生效 */
    val polyphoneFix: Boolean = true,
    /** 用户自定义多音字规则，JSON [{from,to}]，见 PolyphoneFixer */
    val polyphoneRules: String = "[]",
    /** 文字指令栏最近用过的指令（新→旧、去重、最多 8 条） */
    val cmdHistory: List<String> = emptyList(),
    /** 上次作废音频缓存时的读法签名（内置开关 + 自定义规则）；变了缓存就作废重合成（ADR 0019） */
    val polySig: String = "",
)

/** 语音控制（F-20）：按住说话默认开（POC-02 真机已验证不抢直播麦克风）；单次录音默认 30 秒（V1.2）；识别后 ASR 常驻默认开——旗舰机上 230 MB 可接受，松手少等 1.5 秒（第十一轮）。 */
data class PttSettings(val enabled: Boolean = true, val maxSeconds: Int = 30, val keepAsrLoaded: Boolean = true)

/** AI 编导偏好（F-12）：自动入库开启时 AI 生成的内容直接入库可播（默认开，用户 12-20），否则进「未审核」等人工确认。 */
data class AiSettings(val autoReview: Boolean = true)

private const val CMD_SEP = '\u001F'
private const val CMD_HISTORY_MAX = 8

class SettingsRepository(private val context: Context, private val secrets: SecretStore = KeystoreSecretStore()) {
    private object K {
        val plan = stringPreferencesKey("last_plan_id")
        val voice = stringPreferencesKey("voice_id")
        val voiceVolume = floatPreferencesKey("voice_volume")
        val musicVolume = floatPreferencesKey("music_volume")
        val autogen = booleanPreferencesKey("autogen")
        val aiAutoReview = booleanPreferencesKey("ai_auto_review")
        val pttEnabled = booleanPreferencesKey("ptt_enabled")
        val pttMaxSeconds = intPreferencesKey("ptt_max_seconds")
        val pttKeepAsr = booleanPreferencesKey("ptt_keep_asr")
        val aiRatio = floatPreferencesKey("ai_ratio")
        val duoVoiceId = stringPreferencesKey("duo_voice_id")
        val voiceMode = stringPreferencesKey("voice_mode")
        val ttsEngine = stringPreferencesKey("tts_engine")
        val thermalGuard = stringPreferencesKey("thermal_guard")
        val zipThreads = intPreferencesKey("zip_threads")
        val zipSteps = intPreferencesKey("zip_steps")
        val voiceStrict = booleanPreferencesKey("voice_strict")
        val mirrorId = stringPreferencesKey("mirror_id")
        val mirrorRank = stringPreferencesKey("mirror_rank")
        val mirrorTestedAt = longPreferencesKey("mirror_tested_at")
        val mirrorCustom = stringPreferencesKey("mirror_custom")
        val asrModel = stringPreferencesKey("asr_model")
        val pronVersion = intPreferencesKey("pron_version")
        val pauseScale = intPreferencesKey("pause_scale")
        val duckAttackMs = intPreferencesKey("duck_attack_ms")
        val duckReleaseMs = intPreferencesKey("duck_release_ms")
        val takeoverRemindSec = intPreferencesKey("takeover_remind_sec")
        val audioCacheMaxMb = intPreferencesKey("audio_cache_max_mb")
        val sampleUpgradeDone = booleanPreferencesKey("sample_upgrade_done")
        val remoteEnabled = booleanPreferencesKey("remote_enabled")
        val remoteTokens = stringSetPreferencesKey("remote_tokens")
        val craftStage = stringPreferencesKey("craft_stage")
        val profile = stringPreferencesKey("broadcaster_profile")
        val onboarded = booleanPreferencesKey("onboarded")
        val polyphoneFix = booleanPreferencesKey("polyphone_fix")
        val polyphoneRules = stringPreferencesKey("polyphone_rules")
        val cmdHistory = stringPreferencesKey("cmd_history")
    val polySig = stringPreferencesKey("poly_sig")
        val llmBaseUrl = stringPreferencesKey("llm_base_url")
        val llmPath = stringPreferencesKey("llm_path")
        val llmProtocol = stringPreferencesKey("llm_protocol")
        val llmProvider = stringPreferencesKey("llm_provider_id")
        val llmModelCache = stringPreferencesKey("llm_model_cache")
        val llmHeaders = stringPreferencesKey("llm_headers")
        val llmModel = stringPreferencesKey("llm_model")
        val llmLightModel = stringPreferencesKey("llm_light_model")
        val llmFallback = stringPreferencesKey("llm_fallback_model")
        val llmKey = stringPreferencesKey("llm_api_key_enc")
        val llmTemperature = stringPreferencesKey("llm_temperature")
        val llmMaxTokens = stringPreferencesKey("llm_max_tokens")
        val cloudBaseUrl = stringPreferencesKey("cloud_tts_base_url")
        val cloudModel = stringPreferencesKey("cloud_tts_model")
        val cloudVoice = stringPreferencesKey("cloud_tts_voice")
        val cloudSpeed = stringPreferencesKey("cloud_tts_speed")
        val cloudKey = stringPreferencesKey("cloud_tts_api_key_enc")
        val llmTimeout = stringPreferencesKey("llm_timeout_sec")
        val llmConcurrency = stringPreferencesKey("llm_concurrency")
        val llmDailyLimit = stringPreferencesKey("llm_daily_token_limit")
        /** 一次性迁移：旧默认 2048/60 抬到 20480/120（2026-12-20） */
        val llmDefaultsV2 = booleanPreferencesKey("llm_defaults_v2")
        val llmDefaultsV3 = booleanPreferencesKey("llm_defaults_v3")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            lastPlanId = p[K.plan] ?: "",
            voiceId = p[K.voice]?.takeUnless { isLegacyVoiceId(it) } ?: "",
            voiceVolume = p[K.voiceVolume] ?: 0.75f,
            musicVolume = p[K.musicVolume] ?: 0.20f,
            autogen = p[K.autogen] ?: true,
            aiAutoReview = p[K.aiAutoReview] ?: true,
            aiRatio = p[K.aiRatio] ?: 0.5f,
            duoVoiceId = p[K.duoVoiceId] ?: "",
            voiceMode = p[K.voiceMode] ?: "fixed",
            ttsEngine = p[K.ttsEngine] ?: "auto",
            thermalGuard = p[K.thermalGuard] ?: "relaxed",
            zipThreads = (p[K.zipThreads] ?: 4).coerceIn(1, 8),
            zipSteps = (p[K.zipSteps] ?: 3).coerceIn(3, 4),
            voiceStrict = p[K.voiceStrict] ?: false,
            mirrorId = p[K.mirrorId] ?: "auto",
            mirrorRank = (p[K.mirrorRank] ?: "").split(',').filter { it.isNotBlank() },
            mirrorTestedAt = p[K.mirrorTestedAt] ?: 0L,
            mirrorCustom = p[K.mirrorCustom] ?: "",
            asrModel = p[K.asrModel] ?: "auto",
            pronVersion = p[K.pronVersion] ?: 0,
            pauseScale = p[K.pauseScale] ?: 150,
            duckAttackMs = p[K.duckAttackMs] ?: 250,
            duckReleaseMs = p[K.duckReleaseMs] ?: 600,
            takeoverRemindSec = p[K.takeoverRemindSec] ?: 60,
            audioCacheMaxMb = p[K.audioCacheMaxMb] ?: 2048,
            remoteEnabled = p[K.remoteEnabled] ?: false,
            remoteTokens = p[K.remoteTokens] ?: emptySet(),
            craftStage = p[K.craftStage] ?: StageRules.DEFAULT_KEY,
            profile = BroadcasterProfile.decode(p[K.profile]),
            onboarded = p[K.onboarded] ?: false,
            polyphoneFix = p[K.polyphoneFix] ?: true,
            polyphoneRules = p[K.polyphoneRules] ?: "[]",
            cmdHistory = (p[K.cmdHistory] ?: "").split(CMD_SEP).filter { it.isNotBlank() },
        polySig = p[K.polySig] ?: "",
            sampleUpgradeDone = p[K.sampleUpgradeDone] ?: false,
        )
    }

    suspend fun current(): Settings = settings.first()

    suspend fun setPlan(id: String) = context.dataStore.edit { it[K.plan] = id }
    suspend fun setVoice(id: String) = context.dataStore.edit { it[K.voice] = id }
    suspend fun setVoiceVolume(v: Float) = context.dataStore.edit { it[K.voiceVolume] = v.coerceIn(0f, 1f) }
    suspend fun setMusicVolume(v: Float) = context.dataStore.edit { it[K.musicVolume] = v.coerceIn(0f, 1f) }
    suspend fun setAutogen(on: Boolean) = context.dataStore.edit { it[K.autogen] = on }

    // ---------------------------------------------------------------- 云端 TTS（OpenAI 兼容 /audio/speech，ADR 0008）

    /** API Key 读取时经 SecretStore 解密只存在于内存；isConfigured 为 false 表示未配置。 */
    val cloudTts: Flow<CloudTtsConfig> = context.dataStore.data.map { p ->
        CloudTtsConfig(
            baseUrl = (p[K.cloudBaseUrl] ?: "").ifBlank { CloudTtsConfig.SILICONFLOW_URL },
            apiKey = runCatching { secrets.decrypt(p[K.cloudKey] ?: "") }.getOrDefault(""),
            model = p[K.cloudModel] ?: CloudTtsConfig.MODEL_COSYVOICE2,
            voice = p[K.cloudVoice] ?: "",
            speed = p[K.cloudSpeed]?.toFloatOrNull() ?: 1f,
        )
    }.flowOn(Dispatchers.IO)   // Keystore 解密是 binder 调用 + 文件 IO：别在收集方（主线程）里做
    suspend fun saveCloudTts(c: CloudTtsConfig) = context.dataStore.edit { p ->
        p[K.cloudBaseUrl] = c.baseUrl.trim()
        p[K.cloudModel] = c.model.trim()
        p[K.cloudVoice] = c.voice.trim()
        p[K.cloudSpeed] = c.speed.coerceIn(0.5f, 2f).toString()
        if (c.apiKey.isNotBlank()) p[K.cloudKey] = secrets.encrypt(c.apiKey.trim())
    }
    suspend fun clearCloudTtsKey() = context.dataStore.edit { it.remove(K.cloudKey) }
    suspend fun setProfile(p: BroadcasterProfile) = context.dataStore.edit { it[K.profile] = BroadcasterProfile.encode(p) }
    suspend fun setOnboarded(on: Boolean) = context.dataStore.edit { it[K.onboarded] = on }
    /** 原创比例 0–1（F-20「原创多一点/少一点」）。 */
    suspend fun setAiRatio(v: Float) = context.dataStore.edit { it[K.aiRatio] = v.coerceIn(0f, 1f) }
    suspend fun setDuoVoiceId(id: String) = context.dataStore.edit { it[K.duoVoiceId] = id }
    suspend fun setVoiceMode(mode: String) = context.dataStore.edit { it[K.voiceMode] = mode }
    suspend fun setTtsEngine(engine: String) = context.dataStore.edit { it[K.ttsEngine] = engine }
    suspend fun setThermalGuard(v: String) = context.dataStore.edit { it[K.thermalGuard] = v }
    suspend fun setZipThreads(n: Int) = context.dataStore.edit { it[K.zipThreads] = n.coerceIn(1, 8) }
    suspend fun setZipSteps(n: Int) = context.dataStore.edit { it[K.zipSteps] = n }
    suspend fun setVoiceStrict(on: Boolean) = context.dataStore.edit { it[K.voiceStrict] = on }
    suspend fun setMirror(id: String) = context.dataStore.edit { it[K.mirrorId] = id }
    suspend fun setMirrorCustom(prefix: String) = context.dataStore.edit { it[K.mirrorCustom] = prefix.trim() }
    suspend fun setAsrModel(id: String) = context.dataStore.edit { it[K.asrModel] = id }
    /** 保存一次测速结果：排名 + 测速时间 */
    suspend fun saveMirrorRank(rank: List<String>) = context.dataStore.edit { it[K.mirrorRank] = rank.joinToString(","); it[K.mirrorTestedAt] = System.currentTimeMillis() }
    suspend fun setPronVersion(v: Int) = context.dataStore.edit { it[K.pronVersion] = v }
    suspend fun setPauseScale(percent: Int) = context.dataStore.edit { it[K.pauseScale] = percent.coerceIn(50, 200) }
    suspend fun setDuckAttackMs(ms: Int) = context.dataStore.edit { it[K.duckAttackMs] = ms.coerceIn(50, 2000) }
    suspend fun setDuckReleaseMs(ms: Int) = context.dataStore.edit { it[K.duckReleaseMs] = ms.coerceIn(100, 4000) }
    suspend fun setTakeoverRemindSec(n: Int) = context.dataStore.edit { it[K.takeoverRemindSec] = if (n == 0 || n == 30 || n == 60 || n == 120) n else 60 }
    suspend fun setAudioCacheMaxMb(mb: Int) = context.dataStore.edit { it[K.audioCacheMaxMb] = mb.coerceIn(0, 16384) }
    suspend fun setSampleUpgradeDone(on: Boolean) = context.dataStore.edit { it[K.sampleUpgradeDone] = on }
    suspend fun setRemoteEnabled(on: Boolean) = context.dataStore.edit { it[K.remoteEnabled] = on }
    suspend fun addRemoteToken(sha: String) = context.dataStore.edit { it[K.remoteTokens] = (it[K.remoteTokens] ?: emptySet()) + sha }
    suspend fun clearRemoteTokens() = context.dataStore.edit { it[K.remoteTokens] = emptySet() }
    suspend fun removeRemoteToken(sha: String) = context.dataStore.edit { p -> p[K.remoteTokens] = (p[K.remoteTokens] ?: emptySet()) - sha }
    suspend fun setCraftStage(key: String) = context.dataStore.edit { it[K.craftStage] = key }

    // ---------------------------------------------------------------- AI 编导（F-12）

    val aiSettings: Flow<AiSettings> = context.dataStore.data.map { AiSettings(autoReview = it[K.aiAutoReview] ?: true) }
    suspend fun setAutoReview(on: Boolean) = context.dataStore.edit { it[K.aiAutoReview] = on }

val pttSettings: Flow<PttSettings> = context.dataStore.data.map { PttSettings(it[K.pttEnabled] ?: true, it[K.pttMaxSeconds] ?: 30, it[K.pttKeepAsr] ?: true) }
suspend fun setPttEnabled(on: Boolean) = context.dataStore.edit { it[K.pttEnabled] = on }
suspend fun setPttMaxSeconds(n: Int) = context.dataStore.edit { it[K.pttMaxSeconds] = n.coerceIn(5, 60) }
suspend fun setPttKeepAsr(on: Boolean) = context.dataStore.edit { it[K.pttKeepAsr] = on }

suspend fun setPolyphoneFix(on: Boolean) = context.dataStore.edit { it[K.polyphoneFix] = on }
suspend fun setPolyphoneRules(json: String) = context.dataStore.edit { it[K.polyphoneRules] = json }

    /** 记一条用过的文字指令（首页指令栏「最近」胶囊）：去重、新→旧、最多 8 条 */
    suspend fun rememberCommand(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        context.dataStore.edit { p ->
            val prev = (p[K.cmdHistory] ?: "").split(CMD_SEP).filter { it.isNotBlank() && it != t }
            p[K.cmdHistory] = (listOf(t) + prev).take(CMD_HISTORY_MAX).joinToString(CMD_SEP.toString())
        }
    }
suspend fun setPolySig(sig: String) = context.dataStore.edit { it[K.polySig] = sig }

    private val headersJson = Json { ignoreUnknownKeys = true }
    private fun decodeHeaders(s: String?): Map<String, String> = runCatching {
        headersJson.parseToJsonElement(s ?: "{}").jsonObject.mapValues { it.value.jsonPrimitive.content }
    }.getOrDefault(emptyMap())

    /** API Key 在读取时经 SecretStore 解密，只存在于内存；未配置时各字段为空。 */
    val llm: Flow<LlmConfig> = context.dataStore.data.map { p ->
        LlmConfig(
            baseUrl = p[K.llmBaseUrl] ?: "",
            protocol = p[K.llmProtocol]?.let { s -> LlmProtocol.entries.firstOrNull { it.name == s } } ?: LlmProtocol.OPENAI,
            providerId = p[K.llmProvider] ?: "",
            path = p[K.llmPath]?.takeIf { it.isNotBlank() } ?: (p[K.llmProtocol]?.let { s -> LlmProtocol.entries.firstOrNull { it.name == s } } ?: LlmProtocol.OPENAI).defaultPath,
            headers = decodeHeaders(p[K.llmHeaders]),
            model = p[K.llmModel] ?: "",
            lightModel = p[K.llmLightModel] ?: "",
            fallbackModel = p[K.llmFallback] ?: "",
            apiKey = runCatching { secrets.decrypt(p[K.llmKey] ?: "") }.getOrDefault(""),
            temperature = p[K.llmTemperature]?.toFloatOrNull() ?: 0.7f,
            maxOutputTokens = p[K.llmMaxTokens]?.toIntOrNull() ?: 20480,
            timeoutSec = p[K.llmTimeout]?.toIntOrNull() ?: 120,
            concurrency = (p[K.llmConcurrency]?.toIntOrNull() ?: 1).coerceIn(1, 8),
            dailyTokenLimit = p[K.llmDailyLimit]?.toLongOrNull() ?: DAILY_TOKEN_LIMIT_DEFAULT,
        )
    }.flowOn(Dispatchers.IO)
    suspend fun llmConfig(): LlmConfig = llm.first()

    /** 最近一次拉取到的服务商模型列表（换服务商后重新拉取会覆盖），供模型选择面板离线回显 */
    val llmModelCache: Flow<List<String>> = context.dataStore.data.map { p -> p[K.llmModelCache]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList() }
    suspend fun saveLlmModelCache(models: List<String>) = context.dataStore.edit { p -> p[K.llmModelCache] = models.take(500).joinToString("\n") }

    /** 保存 Provider 配置；apiKey 为空串表示保持原 Key 不变。 */
    suspend fun saveLlm(c: LlmConfig) = context.dataStore.edit { p ->
        p[K.llmBaseUrl] = c.baseUrl.trim()
        p[K.llmProtocol] = c.protocol.name
        p[K.llmProvider] = c.providerId
        p[K.llmPath] = c.path.trim()
        p[K.llmHeaders] = buildJsonObject { c.headers.forEach { (k, v) -> put(k, v) } }.toString()
        p[K.llmModel] = c.model.trim()
        p[K.llmLightModel] = c.lightModel.trim()
        p[K.llmFallback] = c.fallbackModel.trim()
        if (c.apiKey.isNotBlank()) p[K.llmKey] = secrets.encrypt(c.apiKey)
        p[K.llmTemperature] = c.temperature.toString()
        p[K.llmMaxTokens] = c.maxOutputTokens.toString()
        p[K.llmTimeout] = c.timeoutSec.toString()
        p[K.llmConcurrency] = c.concurrency.toString()
        p[K.llmDailyLimit] = c.dailyTokenLimit.toString()
    }

    suspend fun clearLlmKey() = context.dataStore.edit { it.remove(K.llmKey) }

    /**
     * 2026-12-20 用户要求默认 max_tokens ≥20480、超时 ≥120 s：老配置里仍是旧默认值（2048 / 60）的抬到新默认，
     * 用户自己改过的数值不动。只做一次（llmDefaultsV2 标记）。
     *
     * 2026-12-22 用户要求默认每日 token 上限 2000 万（自动补货 + 整库写稿一天跑不满；旧默认 20 万会把补货默默卡死）：
     * 老配置里仍是旧默认 200000 的抬到新默认，用户自己改过的数值不动（llmDefaultsV3 标记）。
     */
    suspend fun migrateLlmDefaults() = context.dataStore.edit { p ->
        if (p[K.llmDefaultsV2] != true) {
            if (p[K.llmMaxTokens] == "2048") p[K.llmMaxTokens] = "20480"
            if (p[K.llmTimeout] == "60") p[K.llmTimeout] = "120"
            p[K.llmDefaultsV2] = true
        }
        if (p[K.llmDefaultsV3] != true) {
            if (p[K.llmDailyLimit] == null || p[K.llmDailyLimit] == "200000") p[K.llmDailyLimit] = DAILY_TOKEN_LIMIT_DEFAULT.toString()
            p[K.llmDefaultsV3] = true
        }
    }
    /** 重置全部偏好（含 Key）；LlmConfig 的其他字段一并清掉。 */
    suspend fun clearAll() = context.dataStore.edit { it.clear() }
}

/** 每日 token 上限的默认值（2026-12-22 用户要求 2000 万；≤0 表示不限） */
const val DAILY_TOKEN_LIMIT_DEFAULT = 20_000_000L

/** 已停用引擎（Kokoro / CosyVoice3）留下的音色 id：任何地方都不该再选到 */
fun isLegacyVoiceId(id: String): Boolean = id.isNotEmpty() && !com.yousheng.live.engine.tts.FixedLocalEngines.isVoice(id) && !(id.startsWith("zv:") || id.startsWith("cloud-"))
