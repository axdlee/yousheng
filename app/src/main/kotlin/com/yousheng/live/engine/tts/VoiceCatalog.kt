package com.yousheng.live.engine.tts

import android.content.Context
import android.net.Uri
import com.yousheng.live.core.data.db.VoiceProfileDao
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.moss.MossTtsEngine
import java.io.File

/**
 * 音色目录：原名 ↔ 中文雅名映射、音色归属的引擎家族、按当前引擎设置判断能不能用。
 * 音色与引擎是绑定的：云端预设只存在于云端服务（请求时按名字指定发音人）；
 * 本地 ZipVoice 的音色是一段参考音频 + 一字不差的参考文本。两者不能互相指认，
 * 只能「借声音」：用云端合成一段参考音频再导入本地（见 VoiceClone）。
 */
object VoiceCatalog {
    suspend fun syncSuxin(context: Context, dao: VoiceProfileDao) {
        if (!SuxinLightTtsEngine.isModelReady(context)) return
        val old = dao.byId(SuxinLightTtsEngine.VOICE_ID)
        val profile = old ?: VoiceProfile(SuxinLightTtsEngine.VOICE_ID, SuxinLightTtsEngine.ID,
            SuxinLightTtsEngine.MODEL_VERSION, 0, "苏心·轻量", tags = "zh,en,本地,备用", builtin = true)
        val current = profile.copy(engineId = SuxinLightTtsEngine.ID, modelVersion = SuxinLightTtsEngine.MODEL_VERSION)
        if (current != old) dao.upsert(current)
    }

    suspend fun syncMatcha(context: Context, dao: VoiceProfileDao) {
        if (!MatchaTtsEngine.isModelReady(context)) return
        val old = dao.byId(MatchaTtsEngine.VOICE_ID)
        val profile = old ?: VoiceProfile(MatchaTtsEngine.VOICE_ID, MatchaTtsEngine.ID,
            MatchaTtsEngine.MODEL_VERSION, 0, MatchaTtsEngine.VOICE_NAME, tags = "zh,本地,备用", builtin = true)
        val current = profile.copy(engineId = MatchaTtsEngine.ID, modelVersion = MatchaTtsEngine.MODEL_VERSION)
        if (current != old) dao.upsert(current)
    }

    /** MOSS-TTS-Nano 的 18 个内置音色：模型就绪才建行；speakerId 跟 manifest 顺序（引擎 listVoices 同一下标），禁用态与收藏保留 */
    suspend fun syncMoss(context: Context, dao: VoiceProfileDao) {
        val voices = MossTtsEngine.builtinVoices(context)
        if (voices.isEmpty()) return
        val existing = dao.all().filter { it.id.startsWith(MossTtsEngine.VOICE_ID_PREFIX) }.associateBy { it.id }
        for (fv in voices) {
            val old = existing[fv.id]
            val profile = (old ?: VoiceProfile(fv.id, MossTtsEngine.ID, MossTtsEngine.MODEL_VERSION, fv.speakerId, fv.displayName,
                tags = listOfNotNull(fv.lang, "本地", "备用").joinToString(","), builtin = true))
                .copy(engineId = MossTtsEngine.ID, modelVersion = MossTtsEngine.MODEL_VERSION, speakerId = fv.speakerId, displayName = fv.displayName)
            if (profile != old) dao.upsert(profile)
        }
        existing.keys.filter { k -> voices.none { it.id == k } }.forEach { dao.deleteById(it) }
    }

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
        engineId.startsWith("zv") || engineId.startsWith(FAMILY_LOCAL) || FixedLocalEngines.isFixed(engineId) -> FAMILY_LOCAL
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

    /** 是否是「同步自服务商的克隆本体」：只有它删除时才连服务商账号一起删；用户复制出的副本只删本地 */
    fun isCloudCloneOriginal(v: VoiceProfile): Boolean =
        v.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX) && v.params.startsWith("speech:") && v.id == CloudTtsEngine.voiceIdOf(v.params)

    /** 哪些音色允许「删除」：本地用户克隆、云端克隆本体、云端非内置副本；模型自带示例与内置预设用「禁用」 */
    fun canDeleteVoice(v: VoiceProfile): Boolean = when {
        v.id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX) -> !v.id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX)
        familyOf(v.engineId) == FAMILY_CLOUD || v.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX) -> !v.builtin || isCloudCloneOriginal(v)
        else -> false
    }

    /**
     * 云端音色同步后要从本地删掉的行 id：只删「原生（builtin=true）且本次列表里已不存在」的云端行。
     * 用户复制的副本 builtin=false，本来就不在服务器预设列表里，不能被当成孤儿删掉。
     */
    fun staleCloudIds(existing: Collection<VoiceProfile>, freshIds: Set<String>): List<String> =
        existing.filter { it.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX) && it.builtin && it.id !in freshIds }.map { it.id }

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
            // 用户复制的预设副本（builtin=false、params 是「模型:发音人」）：按副本标注，不再误写成「云端克隆」
            if (!v.builtin && v.params.isNotBlank() && !v.params.startsWith("speech:")) {
                val sp = v.params.substringAfterLast(':').trim()
                return Meta(v.displayName.ifBlank { cloudPresetOriginal(sp) }, cloudPresetOriginal(sp), family, cloudModelLabel(v.modelVersion) + " · 预设副本", sample = false)
            }
            // 云端克隆：uri 形如 speech:<名字>:<模型id>:<音色id>，名字是用户在云端起的
            val uriName = v.params.takeIf { it.startsWith("speech:") }?.split(':')?.getOrNull(1)
            val name = v.displayName.removeSuffix("（克隆）").ifBlank { uriName ?: preset }
            // 克隆音色可能属于 CosyVoice2 或 MOSS-TTSD（modelVersion 由同步时按 voice/list 的 model 字段写入）
            return Meta(name, uriName, family, cloudModelLabel(v.modelVersion) + " · 云端克隆", sample = false)
        }
        if (family == FAMILY_LOCAL) {
            FixedLocalEngines.spec(v.engineId)?.let { return Meta(FixedLocalEngines.voiceName(it, v.id, v.displayName), null, family, it.label + " · " + it.note, sample = true) }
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
    /** 本地克隆被自动停用的具体原因（参考文本为空 / 含英文 / 参考音频丢失 / 模型缺失）；不是本地克隆或没问题返回 null */
    fun localProblem(v: VoiceProfile, localReady: Boolean, localUsable: Boolean): String? {
        if (FixedLocalEngines.isFixed(v.engineId) || familyOf(v.engineId) != FAMILY_LOCAL || isLocalSample(v.id)) return null
        if (!localReady) return "本地模型文件缺失"
        if (!localUsable) return "参考文本为空或含英文，本地引擎用不了"
        return null
    }

    fun unavailableReason(v: VoiceProfile, ttsEngine: String, localReady: Boolean, cloudReady: Boolean, localUsable: Boolean = true): String? {
        if (v.disabled) localProblem(v, localReady, localUsable)?.let { return it } ?: return "已禁用"
        val family = familyOf(v.engineId)
        if (family != FAMILY_LOCAL && family != FAMILY_CLOUD) return "来自已停用的引擎，用不了"
        // 固定了某个本地引擎（Suxin-Light / Matcha-Baker / ZipVoice）：其它引擎的音色都用不了
        FixedLocalEngines.spec(ttsEngine)?.let { if (v.engineId != ttsEngine) return "当前只用 " + it.label }
        if (ttsEngine == "zipvoice" && FixedLocalEngines.isFixed(v.engineId)) return "当前只用 ZipVoice"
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
    /** 同步结果：被删（参考音频丢了）与被停用（参考文本为空/含英文）的克隆，调用方据此清掉主音色设置并提示用户 */
    data class SyncResult(val removed: List<VoiceProfile>, val disabled: List<VoiceProfile>) { val changed get() = removed.isNotEmpty() || disabled.isNotEmpty() }

    /** 同步后的禁用态：用户手动禁用一直保留；系统停用只在参考文本不可用时成立 */
    internal fun disabledAfterSync(userDisabled: Boolean, broken: Boolean): Boolean = userDisabled || broken

    /** 已下架的模型自带示例（如噪声大的晓岚）：表里还有旧行但已不在扫描列表中，归入 removed 让调用方连带清缓存与主/副音色设置 */
    internal fun retiredSamples(existing: Map<String, VoiceProfile>, freshIds: Set<String>): List<VoiceProfile> =
        existing.values.filter { it.id !in freshIds && it.builtin && it.id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX) }

    suspend fun sync(context: Context, dao: VoiceProfileDao, voices: List<TtsVoice>): SyncResult {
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
        // 参考音频已丢的克隆：行删掉（没有音频就什么都不是）
        val lost = fresh.filter { !it.builtin && ZipVoiceTtsEngine.voiceProblem(context, it.id) == "参考音频不存在" }.map { it.id }.toSet()
        // 参考文本为空/含英文的克隆：录音是用户辛苦录的，行保留并标 disabled（音色管理页显示原因、可编辑修正），只是不参与选音色
        // 2026-12-21 事故：这里原来直接删行，主音色悄悄变成女声示例（pickVoiceFor 退回列表第一个），界面却没有任何提示
        val broken = fresh.filter { !it.builtin && it.id !in lost && !ZipVoiceTtsEngine.voiceUsable(context, it.id) }
        // 禁用态 = 用户手动禁用 ∪ 系统停用。系统停用跟着参考文本现状走：修好后不该还挂着「已禁用」（12-22 复测发现 disabled 一旦置 true 没人清）；
        // 用户手动禁用的不归同步管——此前 broken 之外一律恢复，用户禁用的克隆下次启动自己回来、重回随机池（2026-12-23 复审 H3）
        val brokenIds = broken.map { it.id }.toSet()
        fresh.filter { it.id !in lost }.forEach { fv -> dao.upsert(fv.copy(disabled = disabledAfterSync(fv.userDisabled, fv.id in brokenIds))) }
        if (lost.isNotEmpty()) android.util.Log.i("YS/Model", "清理参考音频已丢的本地克隆 " + lost.joinToString(","))
        if (broken.isNotEmpty()) android.util.Log.i("YS/Model", "本地克隆参考文本不可用，已停用待修正 " + broken.joinToString(",") { it.id })
        val freshIds = fresh.map { it.id }.toSet()
        val retired = retiredSamples(existing, freshIds)
        (existing.keys + lost).filter { k -> fresh.none { it.id == k } || k in lost }.distinct().forEach { k -> dao.deleteById(k) }
        if (retired.isNotEmpty()) android.util.Log.i("YS/Model", "清理已下架的模型示例音色 " + retired.joinToString(",") { it.id })
        return SyncResult(removed = fresh.filter { it.id in lost } + retired, disabled = broken)
    }

    /** 同步删掉的克隆（参考音频已丢）与下架示例：连带清掉它们合成的音频文件与缓存行，否则是永远清不掉的孤儿（第十轮审计）。 */
    suspend fun purgeAudio(db: com.yousheng.live.core.data.db.YouShengDatabase, voiceIds: Collection<String>) {
        for (id in voiceIds) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { db.audioCacheDao().byVoiceRows(id).forEach { r -> runCatching { File(r.path).delete() } } }
            db.audioCacheDao().deleteByVoice(id)
        }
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
