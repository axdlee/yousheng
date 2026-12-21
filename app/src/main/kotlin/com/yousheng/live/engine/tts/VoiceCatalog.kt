package com.yousheng.live.engine.tts

import android.content.Context
import android.net.Uri
import com.yousheng.live.core.data.db.VoiceProfileDao
import com.yousheng.live.core.model.VoiceProfile
import java.io.File

/**
 * 音色目录：原名 ↔ 中文雅名映射、音色归属的引擎家族、按当前引擎设置判断能不能用。
 * 音色与引擎是绑定的：云端预设只存在于云端服务（请求时按名字指定发音人）；
 * 本地 ZipVoice 的音色是一段参考音频 + 一字不差的参考文本。两者不能互相指认，
 * 只能「借声音」：用云端合成一段参考音频再导入本地（见 VoiceClone）。
 */
object VoiceCatalog {
    const val FAMILY_LOCAL = "zipvoice"
    const val FAMILY_CLOUD = "cloud"

    /** 云端 CosyVoice2 预设：原名 → (雅名, 特点)。顺序即展示顺序。 */
    val CLOUD_PRESETS: Map<String, Pair<String, String>> = linkedMapOf(
        "anna" to ("温言" to "女声 · 温柔"),
        "claire" to ("书瑶" to "女声 · 知性"),
        "bella" to ("知夏" to "女声 · 亲切"),
        "diana" to ("小满" to "女声 · 活力"),
        "alex" to ("沉岳" to "男声 · 沉稳"),
        "benjamin" to ("墨川" to "男声 · 低音"),
        "charles" to ("述白" to "男声 · 叙述"),
        "david" to ("云开" to "男声 · 清朗"),
    )

    /** 模型包自带测试参考（只作对照基准）：文件名 → 雅名 */
    val LOCAL_SAMPLES: Map<String, String> = linkedMapOf(
        "news-female" to "晓岚",
        "news-female-2" to "语晴",
        "leijun-1" to "远山",
    )

    data class Meta(val name: String, val original: String?, val family: String, val note: String, val sample: Boolean)

    fun familyOf(engineId: String): String = when {
        engineId.startsWith("zv") || engineId.startsWith(FAMILY_LOCAL) || engineId.startsWith(SuxinLightTtsEngine.ID) -> FAMILY_LOCAL
        engineId.startsWith(FAMILY_CLOUD) -> FAMILY_CLOUD
        else -> engineId
    }

    fun labelOf(family: String): String = when (family) {
        FAMILY_LOCAL -> "本地"
        FAMILY_CLOUD -> "云端"
        else -> family
    }

    fun cloudPresetName(n: String): String? = CLOUD_PRESETS[n]?.first
    fun cloudPresetNote(n: String): String = CLOUD_PRESETS[n]?.second ?: ""
    fun cloudPresetGender(n: String): String? = CLOUD_PRESETS[n]?.second?.substringBefore(' ')

    /** 云端模型 id → 页面用的短名 */
    fun cloudModelLabel(model: String): String = when {
        model.contains("CosyVoice", ignoreCase = true) -> "CosyVoice2"
        model.contains("MOSS", ignoreCase = true) -> "MOSS-TTSD"
        model.isNotBlank() -> model
        else -> "CosyVoice2"
    }

    /** 预设原名首字母大写（Anna / Alex），给「原名」栏用 */
    fun cloudPresetOriginal(n: String): String = n.replaceFirstChar { it.uppercase() }

    /** 本地音色 id → 文件名 stem；非本地返回 null */
    fun localStem(id: String): String? = if (id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX)) id.removePrefix(ZipVoiceTtsEngine.VOICE_ID_PREFIX) else null

    fun isLocalSample(id: String): Boolean = id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX) &&
        id.removePrefix(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX) in LOCAL_SAMPLES

    fun meta(v: VoiceProfile): Meta {
        val family = familyOf(v.engineId)
        if (family == FAMILY_CLOUD) {
            val preset = v.id.removePrefix(CloudTtsEngine.VOICE_ID_PREFIX)
            CLOUD_PRESETS[preset]?.let { (name, note) ->
                return Meta(name, cloudPresetOriginal(preset), family, "CosyVoice2 · " + note, sample = false)
            }
            // 云端克隆：uri 形如 speech:<名字>:<模型id>:<音色id>，名字是用户在云端起的
            val uriName = v.params.takeIf { it.startsWith("speech:") }?.split(':')?.getOrNull(1)
            val name = v.displayName.removeSuffix("（克隆）").ifBlank { uriName ?: preset }
            // 克隆音色可能属于 CosyVoice2 或 MOSS-TTSD（modelVersion 由同步时按 voice/list 的 model 字段写入）
            return Meta(name, uriName, family, cloudModelLabel(v.modelVersion) + " · 云端克隆", sample = false)
        }
        if (family == FAMILY_LOCAL) {
            localStem(v.id)?.removePrefix("test-")?.takeIf { isLocalSample(v.id) }?.let { stem ->
                // 参考音频底噪（2026-12-20 实测 5% 分位帧响度）：零样本克隆会把参考的底噪一起复刻，这是「第二音色有电磁音」的来源
                // 爆裂点 = 相邻样本突变 >0.3 满幅，2026-12-20 18:50 逐样本实测参考 WAV：news-female 84 次/秒，其余 ≤0.2
                val noiseNote = when (stem) {
                    "leijun-1" -> "参考是现场演讲录音，底噪约 -42 dB，克隆后停顿里能听到噪声；正式播讲建议用「借云端的声音」做干净克隆"
                    "news-female" -> "参考本身带爆裂点（每分钟约 90 次），克隆后每个字都带「呲啦」；只适合当基准，别当主音色或搭档"
                    else -> "参考底噪约 -61 dB、无爆裂点，可用；克隆音色（如借云端预设做的）更干净"
                }
                return Meta(LOCAL_SAMPLES[stem] ?: v.displayName, stem, family, "ZipVoice · 模型自带示例 · $noiseNote", sample = true)
            }
            return Meta(v.displayName.ifBlank { localStem(v.id) ?: v.id }, null, family, "ZipVoice · 本地克隆", sample = false)
        }
        return Meta(v.displayName, null, family, "已停用引擎", sample = false)
    }

    /**
     * 当前引擎设置下这个音色能不能用；不能用时返回给用户看的原因。
     * @param localReady 本地模型文件齐全
     * @param cloudReady 云端 Key 已配置
     * @param localUsable 本地参考文本可用（不含英文）；非本地音色忽略
     */
    fun unavailableReason(v: VoiceProfile, ttsEngine: String, localReady: Boolean, cloudReady: Boolean, localUsable: Boolean = true): String? {
        if (v.disabled) return "已禁用"
        val family = familyOf(v.engineId)
        if (family != FAMILY_LOCAL && family != FAMILY_CLOUD) return "来自已停用的引擎，用不了"
        if (ttsEngine == "zipvoice" && family != FAMILY_LOCAL) return "云端音色 · 当前设置为「只用本地」"
        if (ttsEngine == "cloud" && family != FAMILY_CLOUD) return "本地音色 · 当前设置为「只用云端」"
        if (family == FAMILY_LOCAL && !localReady) return "本地模型文件缺失"
        if (family == FAMILY_LOCAL && !localUsable) return "参考文本为空或含英文，本地引擎用不了"
        if (family == FAMILY_CLOUD && !cloudReady) return "云端音色 · 还没填 API Key"
        return null
    }
}

/**
 * 本地参考音色 → voice_profiles 表的同步（播放服务与音色管理页共用，保证两处口径一致）：
 * 用户导入的克隆音色 builtin=false（可改名/可删），模型包自带的示例 builtin=true；收藏/速度/标签保留；文件已删的行移除。
 */
object ZipVoiceProfiles {
    suspend fun sync(context: Context, dao: VoiceProfileDao, voices: List<TtsVoice>) {
        val existing = dao.all().filter { it.id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX) }.associateBy { it.id }
        val fresh = voices.map { fv ->
            val old = existing[fv.id]
            val test = fv.id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX)
            val base = old?.copy(id = fv.id, engineId = ZipVoiceTtsEngine.ID, modelVersion = ZipVoiceTtsEngine.MODEL_VERSION, speakerId = fv.speakerId, displayName = fv.displayName)
                ?: VoiceProfile(fv.id, ZipVoiceTtsEngine.ID, ZipVoiceTtsEngine.MODEL_VERSION, fv.speakerId, fv.displayName)
            base.copy(
                displayName = VoiceCatalog.meta(base).name,
                tags = old?.tags?.takeIf { it.isNotBlank() } ?: listOfNotNull(fv.lang, "本地", if (test) "示例" else "克隆").joinToString(","),
                builtin = test, params = "", capabilities = "",
            )
        }
        // 用户克隆若参考文本为空/含英文（早期导入口径不同）或音频已丢，本地引擎用不了：自动清掉，不让它继续出现在音色列表里
        val stale = fresh.filter { !it.builtin && !ZipVoiceTtsEngine.voiceUsable(context, it.id) }.map { it.id }.toSet()
        fresh.filter { it.id !in stale }.forEach { dao.upsert(it) }
        if (stale.isNotEmpty()) android.util.Log.i("YS/Model", "清理不可用的本地克隆 " + stale.joinToString(","))
        (existing.keys + stale).filter { k -> fresh.none { it.id == k } || k in stale }.distinct().forEach { k -> dao.deleteById(k) }
    }
}

/** 「借声音」：云端预设只能云端用；要给本地用，就让云端念一段参考文本，把这段音频导入成本地音色。 */
object VoiceClone {
    /** 参考句：6–10 秒、中文、无主题词；本地 ZipVoice 对齐靠它 */
    const val REFERENCE_SCRIPT = "晚上好，欢迎来到直播间。今晚我们不赶时间，慢慢聊，慢慢说，把心里的话讲给懂的人听。"

    suspend fun fromCloudPreset(context: Context, cfg: CloudTtsConfig, presetOriginal: String, displayName: String): TtsVoice {
        require(cfg.isConfigured) { "云端 TTS 还没配置 API Key" }
        val preset = presetOriginal.lowercase()
        require(preset in CloudTtsConfig.COSYVOICE2_PRESETS) { "未知的云端预设 " + presetOriginal }
        val eng = CloudTtsEngine(cfg.copy(voice = CloudTtsConfig.MODEL_COSYVOICE2 + ":" + preset))
        eng.prepare()
        val tmp = File(context.cacheDir, "clone-ref-" + System.currentTimeMillis() + ".wav")
        try {
            eng.synthesize(REFERENCE_SCRIPT, TtsParams(0), tmp)
            val pcm = PcmDecoder.decode(context, Uri.fromFile(tmp), ZipVoiceTtsEngine.SAMPLE_RATE, ZipVoiceTtsEngine.MAX_REF_SECONDS)
                ?: throw TtsException("云端返回的音频无法解码")
            return ZipVoiceTtsEngine.saveVoicePcm(context, pcm, displayName, REFERENCE_SCRIPT)
        } finally { tmp.delete() }
    }
}
