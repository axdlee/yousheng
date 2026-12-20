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
import com.yousheng.live.engine.tts.VoiceClone
import com.yousheng.live.engine.tts.ZipVoiceProfiles
import com.yousheng.live.engine.tts.PcmDecoder

/** F-16 音色管理：固定 / 随机池 / AI 搭配，收藏、复制、编辑预设，统一测试句试听（不进直播队列）。 */
class VoiceProfileViewModel(private val db: YouShengDatabase, private val settings: SettingsRepository) : ViewModel() {

    /** 模型包自带的测试基准只留在「语音 / 浮窗」页对照，不进入可选列表 */
    val voices = db.voiceProfileDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()) // 含模型示例（zv:test-*），页面按「示例」分组单独展示
    val prefs = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Settings())
    val message = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** 试听结果：null=关闭对话框；否则展示消息并提供「仍然试听」 */
    val previewResult = MutableStateFlow<CommandResult?>(null)

    init {
        // 打开页面就按 files/voices 现状对一次账：早期导入的不可用克隆（参考文本含英文/音频丢失）在这里自动清掉
        viewModelScope.launch { refreshLocal() }
    }

    fun setMode(mode: String) = viewModelScope.launch { settings.setVoiceMode(mode) }
    fun setEngine(e: String) = viewModelScope.launch { settings.setTtsEngine(e) }
    /** 固定音色只走调度器：服务校验通过才写设置，不可用时把原因给用户 */
    fun setFixed(id: String) = viewModelScope.launch {
        val r = PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.SET_VOICE, CommandSource.UI, ApplyMode.NOW, mapOf("id" to id)))
        if (r.status != CommandStatus.APPLIED) message.emit(r.message)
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
                for (ext in listOf("wav", "txt", "name")) java.io.File(dir, base + "." + ext).takeIf { it.exists() }?.copyTo(java.io.File(dir, uuid + "." + ext), overwrite = true)
                v.copy(id = "zv:" + uuid, displayName = v.displayName + " 副本", builtin = false, favorite = false)
            }
            v.id.startsWith("cloud-") -> v.copy(id = "cloud-" + uuid, displayName = v.displayName + " 副本", builtin = false, favorite = false)
            else -> { message.emit("这个音色来自已停用的引擎，复制不了"); return@launch }
        }
        db.voiceProfileDao().upsert(n)
        message.emit("已复制为「" + n.displayName + "」，可编辑")
    }

    fun save(v: VoiceProfile) = viewModelScope.launch {
        require(v.displayName.isNotBlank()) { "名称不能为空" }
        val current = db.voiceProfileDao().byId(v.id) ?: return@launch
        // 内置音色只允许改速度与表演参数预设，不改 speakerId / engineId / modelVersion
        val n = if (current.builtin) current.copy(speed = v.speed.coerceIn(0.7f, 1.3f), params = v.params, tags = v.tags) else v.copy(speed = v.speed.coerceIn(0.7f, 1.3f))
        db.voiceProfileDao().upsert(n)
        // 语速参与合成：改了语速，这个音色已合成的音频全部作废（缓存键只有素材+音色）
        val cleared = if (current.speed != n.speed) db.audioCacheDao().deleteByVoice(n.id) else 0
        message.emit("已保存「" + n.displayName + "」（下一条生效" + (if (cleared > 0) "，语速变了，已作废 " + cleared + " 条旧音频" else "") + "）")
    }

    fun delete(v: VoiceProfile) = viewModelScope.launch {
        if (v.builtin) { message.emit("内置音色不能删除"); return@launch }
        db.voiceProfileDao().delete(v)
        message.emit("已删除「" + v.displayName + "」")
    }

    fun preview(v: VoiceProfile, text: String, force: Boolean = false) = viewModelScope.launch {
        // 服务没在跑会自动拉起；播讲中会自动暂停、试听完继续
        previewResult.value = PlaybackLink.send(AppGraph.appCtx, Command(CommandAction.PREVIEW, CommandSource.UI, ApplyMode.NOW, mapOf("voiceId" to v.id, "text" to text, "force" to force.toString())))
    }

    fun dismissPreview() { previewResult.value = null }

    // ---------------------------------------------------------------- 本地克隆（ZipVoice 零样本）
    val cloneMsg = MutableStateFlow("")
    val recording = MutableStateFlow(false)
    val cloning = MutableStateFlow(false)
    private var recorder: PttRecorder? = null
    val cloudReady = settings.cloudTts.map { it.isConfigured }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** 导入后立刻把 files/voices 同步进表（服务下次加载也会同步；这里是为了页面马上看到） */
    private suspend fun refreshLocal() = withContext(Dispatchers.IO) {
        ZipVoiceProfiles.sync(AppGraph.appCtx, db.voiceProfileDao(), ZipVoiceTtsEngine.scanVoices(AppGraph.appCtx))
    }

    fun importVoice(uri: Uri, name: String, text: String) = viewModelScope.launch {
        cloneMsg.value = "导入中…"
        cloneMsg.value = withContext(Dispatchers.IO) {
            runCatching { val v = ZipVoiceTtsEngine.importVoice(AppGraph.appCtx, uri, name, text); "已导入「" + v.displayName + "」，点「试听」听听像不像" }
                .getOrElse { "导入失败：" + (it.message ?: it.toString()) }
        }
        refreshLocal()
    }

    /** 直接录最多 12 秒当参考音频：录完自动落成新音色 */
    fun toggleRecord(name: String, text: String) {
        if (recording.value) { stopRecord(name, text); return }
        if (text.isBlank()) { cloneMsg.value = "先填参考文本：录的时候照着它念"; return }
        val rec = PttRecorder(AppGraph.appCtx, ZipVoiceTtsEngine.MAX_REF_SECONDS)
        val err = rec.start()
        if (err != null) { cloneMsg.value = "录音失败：" + err; return }
        recorder = rec; recording.value = true
        cloneMsg.value = "录音中…照着参考文本念，念完点「停止并导入」（最多 12 秒）"
        viewModelScope.launch { kotlinx.coroutines.delay(ZipVoiceTtsEngine.MAX_REF_SECONDS * 1000L + 800); if (recording.value) stopRecord(name, text) }
    }
    private fun stopRecord(name: String, text: String) = viewModelScope.launch {
        val rec = recorder ?: return@launch
        recorder = null
        val res = withContext(Dispatchers.IO) { runCatching { rec.stop() }.getOrNull() }
        recording.value = false
        if (res == null || res.durationMs < 800) { cloneMsg.value = "录音太短，没有导入"; return@launch }
        if (res.rmsDb < -50 || res.silenced) { cloneMsg.value = "录音几乎无声（" + "%.1f".format(res.rmsDb) + " dBFS" + (if (res.silenced) "，被系统静音" else "") + "），没有导入；请靠近手机再念一遍"; return@launch }
        val pcm = PcmDecoder.resample(res.samples, res.sampleRate, ZipVoiceTtsEngine.SAMPLE_RATE)
        cloneMsg.value = withContext(Dispatchers.IO) {
            runCatching { val v = ZipVoiceTtsEngine.saveVoicePcm(AppGraph.appCtx, pcm, name, text); "已导入「" + v.displayName + "」（录了 " + res.durationMs / 1000.0 + " 秒），点「试听」听听像不像" }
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
            runCatching { val v = VoiceClone.fromCloudPreset(AppGraph.appCtx, cfg, presetOriginal, VoiceCatalog.cloudPresetName(presetOriginal.lowercase()) ?: presetOriginal); "已借到「" + v.displayName + "」的声音，点「试听」对比像不像" }
                .getOrElse { "借声音失败：" + (it.message ?: it.toString()) }
        }
        cloning.value = false
        refreshLocal()
    }

    fun deleteLocal(id: String) = viewModelScope.launch {
        ZipVoiceTtsEngine.deleteVoice(AppGraph.appCtx, id)
        db.voiceProfileDao().deleteById(id)
        if (settings.settings.first().voiceId == id) settings.setVoice("")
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
            val topic = BroadcasterProfileRuntime.current.topicLine().ifBlank { "手艺" }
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