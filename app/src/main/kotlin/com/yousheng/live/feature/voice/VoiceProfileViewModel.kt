package com.yousheng.live.feature.voice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yousheng.live.core.model.BroadcasterProfileRuntime
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.Settings
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.SettingsRepository
import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.command.Command
import com.yousheng.live.feature.playback.PlaybackLink
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import com.yousheng.live.engine.tts.VoiceCatalog
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.Context
import android.net.Uri
import com.yousheng.live.core.data.db.VoiceProfileDao
import com.yousheng.live.engine.asr.PttRecorder
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.CloudTtsEngine
import com.yousheng.live.engine.tts.VoiceClone
import com.yousheng.live.engine.tts.ZipVoicePrep
import com.yousheng.live.engine.tts.ZipVoiceProfiles
import com.yousheng.live.engine.tts.PcmDecoder

/** F-16 音色管理：固定 / 随机池 / AI 搭配，收藏、复制、编辑预设，统一测试句试听（不进直播队列）。 */
class VoiceProfileViewModel(private val db: YouShengDatabase, private val settings: SettingsRepository) : ViewModel() {

    /** 模型包自带的测试基准只留在「语音 / 浮窗」页对照，不进入可选列表 */
    val voices = db.voiceProfileDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()) // 含模型示例（zv:test-*），页面按「示例」分组单独展示
    val prefs = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Settings())
    val message = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** 试听结果：null=关闭对话框；否则展示消息并提供「仍然试听」 */


    init {
        // 打开页面就按 files/voices 现状对一次账：早期导入的不可用克隆（参考文本含英文/音频丢失）在这里自动清掉
        viewModelScope.launch { refreshLocal() }
    }

    fun setMode(mode: String) = viewModelScope.launch { settings.setVoiceMode(mode) }
    fun setEngine(e: String) = viewModelScope.launch { settings.setTtsEngine(e) }
    /** 固定音色只走调度器：服务校验通过才写设置，不可用时把原因给用户 */
    fun setFixed(id: String) = viewModelScope.launch {
        // 回执（含失败原因）由根级 snackbar 统一提示，页面不再重复一次
        PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.SET_VOICE, CommandSource.UI, ApplyMode.NOW, mapOf("id" to id)))
    }
    fun setPauseScale(percent: Int) = viewModelScope.launch { settings.setPauseScale(percent) }
    fun toggleFavorite(v: VoiceProfile) = viewModelScope.launch { db.voiceProfileDao().setFavorite(v.id, !v.favorite) }

    /** 禁用 / 启用（用户要求：不想用但不想删）：禁用的不参与固定音色、随机池、AI 搭配与遥控；若是当前主音色 / 对话音色则一并清掉 */
    fun setDisabled(v: VoiceProfile, on: Boolean) = viewModelScope.launch {
        db.voiceProfileDao().setDisabled(v.id, on)
        if (on) {
            if (settings.settings.first().voiceId == v.id) settings.setVoice("")
            if (settings.settings.first().duoVoiceId == v.id) settings.setDuoVoiceId("")
            message.emit("已禁用「" + v.displayName + "」，不再参与选音色；想用回来点「启用」")
        } else message.emit("已启用「" + v.displayName + "」")
    }

    /** 复制为可编辑预设：内置音色只能复制后改，不改种子数据。 */
    fun copy(v: VoiceProfile) = viewModelScope.launch {
        val uuid = java.util.UUID.randomUUID().toString().take(8)
        // 本地克隆音色的本体是 files/voices/<名>.wav|.txt|.name：副本要连参考音频一起复制才用得了
        val n = when {
            v.id.startsWith("zv:") -> {
                val dir = java.io.File(AppGraph.appCtx.filesDir, "voices")
                val base = v.id.removePrefix("zv:")
                // 拷文件放 IO 线程；拷失败（空间不足）要说清楚，不能留下半个音色（第十一轮审计）
                val copied = withContext(Dispatchers.IO) { runCatching { for (ext in listOf("wav", "txt", "name")) java.io.File(dir, base + "." + ext).takeIf { it.exists() }?.copyTo(java.io.File(dir, uuid + "." + ext), overwrite = true) } }
                if (copied.isFailure) { for (ext in listOf("wav", "txt", "name")) java.io.File(dir, uuid + "." + ext).delete(); message.emit("复制失败：" + (copied.exceptionOrNull()?.message ?: "检查手机剩余空间")); return@launch }
                v.copy(id = "zv:" + uuid, displayName = v.displayName + " 副本", builtin = false, favorite = false)
            }
            v.id.startsWith("cloud-") -> v.copy(id = "cloud-" + uuid, displayName = v.displayName + " 副本", builtin = false, favorite = false)
            else -> { message.emit("这个音色来自已停用的引擎，复制不了"); return@launch }
        }
        db.voiceProfileDao().upsert(n)
        if (n.id.startsWith("cloud-")) PlaybackLink.invalidateCloudVoices()   // 让播放服务下次取云端引擎时带上新副本的音色行
        message.emit("已复制为「" + n.displayName + "」，可编辑")
    }

    fun save(v: VoiceProfile) = viewModelScope.launch {
        require(v.displayName.isNotBlank()) { "名称不能为空" }
        val current = db.voiceProfileDao().byId(v.id) ?: return@launch
        // 内置音色只允许改速度与表演参数预设，不改 speakerId / engineId / modelVersion
        // 云端行的 params 存的是合成用的 ref（模型:发音人或 speech: uri），绝不能被编辑页的表演参数 JSON 覆盖
        val isCloudRow = current.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX)
        val n = if (isCloudRow) current.copy(displayName = v.displayName.trim(), speed = v.speed.coerceIn(0.7f, 1.3f), tags = v.tags)
                else if (current.builtin) current.copy(speed = v.speed.coerceIn(0.7f, 1.3f), params = v.params, tags = v.tags)
                else v.copy(speed = v.speed.coerceIn(0.7f, 1.3f))
        db.voiceProfileDao().upsert(n)
        // 语速与表演参数参与合成：改了任一项，这个音色已合成的音频全部作废（缓存签名 PlaybackService.cacheSigOf 也会兜住，这里先删文件不留孤儿）
        // 语速变了：先删这个音色的 wav 文件再删表行（只删行会在 files/audio 留孤儿文件）
        val cleared = if (current.speed != n.speed || current.params != n.params) withContext(Dispatchers.IO) {
            val rows = db.audioCacheDao().byVoiceRows(n.id)
            rows.forEach { r -> runCatching { java.io.File(r.path).delete() } }
            db.audioCacheDao().deleteByVoice(n.id)
        } else 0
        message.emit("已保存「" + n.displayName + "」（下一条生效" + (if (cleared > 0) "，语速或表演参数变了，已作废 " + cleared + " 条旧音频" else "") + "）")
    }

    /** 删除音色：云端预设不能删；云端克隆（params 是 speech: uri）先从服务商账号删掉再删本地这一行，账号删不掉就不删（否则下次同步又回来） */
    fun delete(v: VoiceProfile) = viewModelScope.launch {
        val isSyncedClone = VoiceCatalog.isCloudCloneOriginal(v)
        if (v.builtin && !isSyncedClone) { message.emit("云端预设音色不能删除；不想要可以点「禁用」"); return@launch }
        if (isSyncedClone) {
            val cfg = settings.cloudTts.first()
            val ok = withContext(Dispatchers.IO) { runCatching { CloudTtsEngine.deleteCustomVoice(cfg, v.params) }.getOrElse { message.emit("删除云端音色失败：" + (it.message ?: it.toString())); false } }
            if (!ok) return@launch
            PlaybackLink.invalidateCloudVoices()
        }
        withContext(Dispatchers.IO) { db.audioCacheDao().byVoiceRows(v.id).forEach { r -> runCatching { java.io.File(r.path).delete() } } }
        db.audioCacheDao().deleteByVoice(v.id)
        db.voiceProfileDao().delete(v)
        if (settings.settings.first().voiceId == v.id) settings.setVoice("")
        if (settings.settings.first().duoVoiceId == v.id) settings.setDuoVoiceId("")
        message.emit("已删除「" + v.displayName + "」" + (if (isSyncedClone) "（服务商账号里的克隆也一起删了）" else ""))
    }

    fun preview(v: VoiceProfile, text: String, force: Boolean = false) = viewModelScope.launch {
        // 服务没在跑会自动拉起；播讲中会自动暂停、试听完继续；结果由全局 PlaybackLink.snackbar 单条展示
        PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.PREVIEW, CommandSource.UI, ApplyMode.NOW, mapOf("voiceId" to v.id, "text" to text, "force" to force.toString())))
    }

    // ---------------------------------------------------------------- 本地克隆（ZipVoice 零样本）
    val cloneMsg = MutableStateFlow("")
    /** 克隆成功事件（新音色 id）：面板据此切到「完成」结果卡，失败仍走 cloneMsg */
    val cloneSuccess = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val recording = MutableStateFlow(false)
    val cloning = MutableStateFlow(false)
    private var recorder: PttRecorder? = null
    val cloudReady = settings.cloudTts.map { it.isConfigured }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** 导入后立刻把 files/voices 同步进表（服务下次加载也会同步；这里是为了页面马上看到） */
    private suspend fun refreshLocal() = withContext(Dispatchers.IO) {
        com.yousheng.live.engine.tts.FixedLocalEngines.syncAll(AppGraph.appCtx, db.voiceProfileDao())
        ZipVoiceProfiles.sync(AppGraph.appCtx, db.voiceProfileDao(), ZipVoiceTtsEngine.scanVoices(AppGraph.appCtx))
    }

    /** 导入时体检 / 降噪的说明拼进成功提示（拒绝的原因走异常 message） */
    private fun notesText(notes: List<String>) = if (notes.isEmpty()) "" else "（" + notes.joinToString("；") + "）"

    fun importVoice(uri: Uri, name: String, text: String) = viewModelScope.launch {
        cloneMsg.value = "导入中…"
        cloneMsg.value = withContext(Dispatchers.IO) {
            runCatching { val notes = ArrayList<String>(); val v = ZipVoiceTtsEngine.importVoice(AppGraph.appCtx, uri, name, text) { notes += it }; cloneSuccess.tryEmit(v.id); "已导入「" + v.displayName + "」" + notesText(notes) + "，点「试听」听听像不像" }
                .getOrElse { "导入失败：" + (it.message ?: it.toString()) }
        }
        refreshLocal()
    }

    /** 直接录最多 12 秒当参考音频：录完自动落成新音色 */
    /** 录音克隆的目标：null = 本地 ZipVoice；否则为云端模型 id（录完直接上传，不落本地） */
    private var recordCloudModel: String? = null

    fun toggleRecord(name: String, text: String, cloudModel: String? = null) {
        if (recording.value) { stopRecord(name, text, cloudModel); return }
        recordCloudModel = cloudModel
        if (text.isBlank()) { cloneMsg.value = "先填参考文本：录的时候照着它念"; return }
        if (text.any { it in 'A'..'Z' || it in 'a'..'z' }) { cloneMsg.value = "参考文本里有英文字母：当前模型对英文参考会失控，换成中文说法再录"; return }
        val rec = PttRecorder(AppGraph.appCtx, ZipVoiceTtsEngine.MAX_REF_SECONDS)
        val err = rec.start()
        if (err != null) { cloneMsg.value = "录音失败：" + err; return }
        recorder = rec; recording.value = true
        cloneMsg.value = "录音中…照着参考文本念，念完点「停止并导入」（最多 12 秒）"
        viewModelScope.launch { kotlinx.coroutines.delay(ZipVoiceTtsEngine.MAX_REF_SECONDS * 1000L + 800); if (recording.value) stopRecord(name, text, recordCloudModel) }
    }
    /** 面板被收起时放弃正在进行的录音：不放弃的话 12 秒后会自动落成一个音色（第二十轮） */
    fun cancelRecord() {
        val rec = recorder ?: return
        recorder = null
        recording.value = false
        cloneMsg.value = "已取消录音"
        viewModelScope.launch(Dispatchers.IO) { runCatching { rec.stop() } }
    }
    private fun stopRecord(name: String, text: String, cloudModel: String? = recordCloudModel) = viewModelScope.launch {
        val rec = recorder ?: return@launch
        recorder = null
        val res = withContext(Dispatchers.IO) { runCatching { rec.stop() }.getOrNull() }
        recording.value = false
        if (res == null || res.durationMs < 800) { cloneMsg.value = "录音太短，没有导入"; return@launch }
        if (res.rmsDb < -50 || res.silenced) { cloneMsg.value = "录音几乎无声（" + "%.1f".format(res.rmsDb) + " dBFS" + (if (res.silenced) "，被系统静音" else "") + "），没有导入；请靠近手机再念一遍"; return@launch }
        if (cloudModel != null) {
            // 云端克隆也过参考管线（截断 / 体检 / 降噪 / 裁静音，ADR 0027）：此前原始采样直接上传，麦克风底噪与首尾长静音被云端学走
            val prepared = withContext(Dispatchers.IO) { runCatching { prepareCloudReference(res.samples, res.sampleRate) } }
            val r = prepared.getOrElse { cloneMsg.value = "这段录音不能用来克隆：" + (it.message ?: it.toString()); return@launch }
            uploadClone(r.first, "audio/wav", "ref.wav", name, text, cloudModel, r.second); return@launch
        }
        val pcm = PcmDecoder.resample(res.samples, res.sampleRate, ZipVoiceTtsEngine.SAMPLE_RATE)
        cloneMsg.value = withContext(Dispatchers.IO) {
            runCatching { val notes = ArrayList<String>(); val v = ZipVoiceTtsEngine.saveVoicePcm(AppGraph.appCtx, pcm, name, text) { notes += it }; cloneSuccess.tryEmit(v.id); "已导入「" + v.displayName + "」（录了 " + res.durationMs / 1000.0 + " 秒）" + notesText(notes) + "，点「试听」听听像不像" }
                .getOrElse { "导入失败：" + (it.message ?: it.toString()) }
        }
        refreshLocal()
    }

    /** 借云端预设的声音：云端念参考句 → 导入本地 */
    fun cloneFromCloud(presetOriginal: String) = viewModelScope.launch {
        cloning.value = true
        cloneMsg.value = "正在让云端「" + presetOriginal + "」念参考句…"
        val cfg = settings.cloudTts.first()
        cloneMsg.value = withContext(Dispatchers.IO) {
            runCatching { val v = VoiceClone.fromCloudPreset(AppGraph.appCtx, cfg, presetOriginal, VoiceCatalog.cloudPresetName(presetOriginal.lowercase()) ?: presetOriginal); cloneSuccess.tryEmit(v.id); "已借到「" + v.displayName + "」的声音，点「试听」对比像不像" }
                .getOrElse { "借声音失败：" + (it.message ?: it.toString()) }
        }
        cloning.value = false
        refreshLocal()
    }

    // ---------------------------------------------------------------- 克隆到云端（硅基流动 CosyVoice2 / MOSS-TTSD）
    /** 可克隆的云端模型（音色管理页「克隆到」芯片）；预设音色只有 CosyVoice2 有 */
    val cloudCloneModels = listOf(CloudTtsConfig.MODEL_COSYVOICE2 to "CosyVoice2", CloudTtsConfig.MODEL_MOSS_TTSD to "MOSS-TTSD")

    /**
     * 选音频文件克隆到云端：能解码的（wav / mp3 / m4a）先过与录音相同的参考管线再以 24 kHz wav 上传，
     * 解码不了的格式退回原字节上传由云端转码；参考文本必须是音频原文
     */
    fun cloneToCloud(uri: Uri, name: String, text: String, model: String) = viewModelScope.launch {
        if (name.isBlank()) { cloneMsg.value = "先给这个声音起个名字"; return@launch }
        if (text.isBlank()) { cloneMsg.value = "先填参考文本：音频里说的那句话，一字不差"; return@launch }
        val decoded = withContext(Dispatchers.IO) { runCatching { PcmDecoder.decode(AppGraph.appCtx, uri, ZipVoiceTtsEngine.SAMPLE_RATE, ZipVoiceTtsEngine.MAX_REF_SECONDS) }.getOrNull() }
        if (decoded != null) {
            // 体检不过（削顶 / 爆裂）要带着原因停下，不能当成解码失败退回原字节上传
            val prepared = withContext(Dispatchers.IO) { runCatching { prepareCloudReference(decoded, ZipVoiceTtsEngine.SAMPLE_RATE) } }
            val r = prepared.getOrElse { cloneMsg.value = "这份音频不能用来克隆：" + (it.message ?: it.toString()); return@launch }
            uploadClone(r.first, "audio/wav", "ref.wav", name, text, model, r.second); return@launch
        }
        val bytes = withContext(Dispatchers.IO) { runCatching { readAudio(uri) }.getOrElse { cloneMsg.value = "读取音频失败：" + (it.message ?: it.toString()); null } } ?: return@launch
        uploadClone(bytes.first, bytes.second, bytes.third, name, text, model)
    }

    /**
     * 云端克隆上传前的参考管线，与本地导入同一条（ADR 0027）：24 kHz 单声道、超过 [ZipVoiceTtsEngine.MAX_REF_SECONDS] 在停顿处截断、
     * 削顶 / 爆裂拒绝（抛 IllegalArgumentException，message 给用户看）、停顿底噪偏高用 DPDFNet2 降噪一次、首尾静音各留 100 ms。
     * 返回 wav 字节 + 给用户看的说明。
     */
    private fun prepareCloudReference(pcm: ShortArray, sampleRate: Int): Pair<ByteArray, List<String>> {
        val notes = ArrayList<String>()
        val pcm24 = if (sampleRate == ZipVoiceTtsEngine.SAMPLE_RATE) pcm else PcmDecoder.resample(pcm, sampleRate, ZipVoiceTtsEngine.SAMPLE_RATE)
        val capped = ZipVoicePrep.capAtPause(pcm24, ZipVoiceTtsEngine.SAMPLE_RATE, ZipVoiceTtsEngine.MAX_REF_SECONDS)
        val kept = ZipVoiceTtsEngine.refCheckAndDenoise(AppGraph.appCtx, capped) { notes += it }
        val trimmed = ZipVoicePrep.trimEdgeSilence(kept, ZipVoiceTtsEngine.SAMPLE_RATE)
        return CloudTtsEngine.wavBytes(trimmed, ZipVoiceTtsEngine.SAMPLE_RATE) to notes
    }

    /** 从 SAF 读音频字节 + MIME + 文件名（上传要带扩展名，文件名只留 ASCII） */
    private fun readAudio(uri: Uri): Triple<ByteArray, String, String> {
        val ctx = AppGraph.appCtx
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("打不开这个文件")
        require(bytes.size in 1_000..20_000_000) { "音频文件太大或太小（" + bytes.size / 1024 + " KB），云端克隆建议 3–15 秒" }
        var fname = ""
        runCatching { ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) fname = c.getString(0) ?: "" } }
        val mime = ctx.contentResolver.getType(uri) ?: if (fname.endsWith(".mp3", true)) "audio/mpeg" else "audio/wav"
        return Triple(bytes, mime, fname.ifBlank { "ref.wav" })
    }

    private suspend fun uploadClone(audio: ByteArray, mime: String, fileName: String, name: String, text: String, model: String, notes: List<String> = emptyList()) {
        val modelName = cloudCloneModels.firstOrNull { it.first == model }?.second ?: model
        cloning.value = true
        cloneMsg.value = "正在上传到云端 " + modelName + "…"
        val cfg = settings.cloudTts.first()
        cloneMsg.value = withContext(Dispatchers.IO) {
            runCatching {
                val v = CloudTtsEngine.cloneVoice(cfg, audio, mime, fileName, name.trim(), text.trim(), model)
                // 先把新音色写进库，页面马上能看到；speakerId 由播放服务重新拉取 voice/list 后对齐
                db.voiceProfileDao().upsert(VoiceProfile(id = v.id, engineId = CloudTtsEngine.ID, modelVersion = v.model ?: cfg.model, speakerId = 0, displayName = v.displayName, tags = "zh,云端", speed = cfg.speed, builtin = true, params = v.ref ?: "", capabilities = ""))
                cloneSuccess.tryEmit(v.id)
                "已克隆到云端「" + v.displayName + "」（" + modelName + "），点「试听」听听像不像" + notesText(notes)
            }.getOrElse { "云端克隆失败：" + (it.message ?: it.toString()) }
        }
        cloning.value = false
        PlaybackLink.invalidateCloudVoices()
    }

    fun deleteLocal(id: String) = viewModelScope.launch {
        ZipVoiceTtsEngine.deleteVoice(AppGraph.appCtx, id)
        // 连带清掉这条音色合成的音频（文件 + 表行）：trimAudioCache 只按表行算量，留着就是永远清不掉的孤儿；第二音色指向它也要清（第十轮审计）
        withContext(Dispatchers.IO) { db.audioCacheDao().byVoiceRows(id).forEach { r -> runCatching { java.io.File(r.path).delete() } } }
        db.audioCacheDao().deleteByVoice(id)
        db.voiceProfileDao().deleteById(id)
        if (settings.settings.first().voiceId == id) settings.setVoice("")
        if (settings.settings.first().duoVoiceId == id) settings.setDuoVoiceId("")
        refreshLocal()
        message.emit("已删除，播放服务下次加载时同步")
    }

    fun saveReferenceText(id: String, text: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) { ZipVoiceTtsEngine.updateReferenceText(AppGraph.appCtx, id, text) }
        refreshLocal()
        message.emit("参考文本已更新")
    }

    fun rename(id: String, name: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) { ZipVoiceTtsEngine.renameVoice(AppGraph.appCtx, id, name) }
        refreshLocal()
        message.emit("已改名为「" + name + "」")
    }

    companion object {
        /** 统一测试句（PRD F-16）：古诗 / 笑话 / 长故事 / 行话 / 数字；涉及主题的句子取自主播档案，不写死任何主题。 */
        fun testSentences(): List<Pair<String, String>> {
            val topic = BroadcasterProfileRuntime.current.topicLine().ifBlank { "日常陪伴" }
            return listOf(
                "古诗" to "床前明月光，疑是地上霜。举头望明月，低头思故乡。",
                "笑话" to "有人问我，做" + topic + "这行最难的是什么？我说，是忍住不解释。",
                "长故事" to "小时候，爷爷在院子里做活儿。每年秋天，他挑最周正的一件留下来，挂在屋檐下慢慢阴干。他说，好东西都不着急，慢慢做，慢慢等。",
                "行话" to "说到" + topic + "，很多人第一步就搞错：先挑料，再谈手艺，顺序不能反，急不得。",
                "数字" to "今天直播间来了 1286 位朋友，第 3 件作品拍了 260 元。",
            )
        }

        fun factory() = viewModelFactory { initializer { VoiceProfileViewModel(AppGraph.db, AppGraph.settings) } }
    }
}