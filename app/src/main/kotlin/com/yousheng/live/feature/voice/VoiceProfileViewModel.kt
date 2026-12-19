package com.yousheng.live.feature.voice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** F-16 音色管理：固定 / 随机池 / AI 搭配，收藏、复制、编辑预设，统一测试句试听（不进直播队列）。 */
class VoiceProfileViewModel(private val db: YouShengDatabase, private val settings: SettingsRepository) : ViewModel() {

    val voices = db.voiceProfileDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val prefs = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Settings())
    val message = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** 试听结果：null=关闭对话框；否则展示消息并提供「仍然试听」 */
    val previewResult = MutableStateFlow<CommandResult?>(null)

    fun setMode(mode: String) = viewModelScope.launch { settings.setVoiceMode(mode) }
    fun setFixed(id: String) = viewModelScope.launch { settings.setVoice(id); PlaybackLink.dispatchBlocking(CommandAction.SET_VOICE, mapOf("id" to id)) }
    fun setPauseScale(percent: Int) = viewModelScope.launch { settings.setPauseScale(percent) }
    fun toggleFavorite(v: VoiceProfile) = viewModelScope.launch { db.voiceProfileDao().setFavorite(v.id, !v.favorite) }

    /** 复制为可编辑预设：内置音色只能复制后改，不改种子数据。 */
    fun copy(v: VoiceProfile) = viewModelScope.launch {
        val n = v.copy(id = "voice-" + java.util.UUID.randomUUID().toString().take(8), displayName = v.displayName + " 副本", builtin = false, favorite = false)
        db.voiceProfileDao().upsert(n)
        message.emit("已复制为「" + n.displayName + "」，可编辑")
    }

    fun save(v: VoiceProfile) = viewModelScope.launch {
        require(v.displayName.isNotBlank()) { "名称不能为空" }
        val current = db.voiceProfileDao().byId(v.id) ?: return@launch
        // 内置音色只允许改速度与表演参数预设，不改 speakerId / engineId / modelVersion
        val n = if (current.builtin) current.copy(speed = v.speed.coerceIn(0.7f, 1.3f), params = v.params, tags = v.tags) else v.copy(speed = v.speed.coerceIn(0.7f, 1.3f))
        db.voiceProfileDao().upsert(n)
        message.emit("已保存「" + n.displayName + "」（下一条生效）")
    }

    fun delete(v: VoiceProfile) = viewModelScope.launch {
        if (v.builtin) { message.emit("内置音色不能删除"); return@launch }
        db.voiceProfileDao().delete(v)
        message.emit("已删除「" + v.displayName + "」")
    }

    fun preview(v: VoiceProfile, text: String, force: Boolean = false) = viewModelScope.launch {
        val r = PlaybackLink.dispatch(Command(CommandAction.PREVIEW, CommandSource.UI, ApplyMode.NOW, mapOf("voiceId" to v.id, "text" to text, "force" to force.toString())))
        previewResult.value = r ?: CommandResult("", CommandStatus.FAILED, "播放服务未运行：请先在首页点开始，再回来试听")
    }

    fun dismissPreview() { previewResult.value = null }

    companion object {
        /** 统一测试句（PRD F-16）：古诗 / 笑话 / 长故事 / 葫芦术语 / 数字。 */
        val TEST_SENTENCES: List<Pair<String, String>> = listOf(
            "古诗" to "床前明月光，疑是地上霜。举头望明月，低头思故乡。",
            "笑话" to "有人问我，葫芦为什么长得这么圆？我说，因为它心里不装事。",
            "长故事" to "小时候，爷爷在院子里种了一架葫芦。每年秋天，他挑最周正的一只留下来，挂在屋檐下风干。他说，好东西都不着急，慢慢长，慢慢等。",
            "葫芦术语" to "这道工序叫勒扎，选的是三年生的扁圆葫芦，去皮之后要阴干半个月，再做烙画。",
            "数字" to "今天直播间来了 1286 位朋友，第 3 件作品拍了 260 元。",
        )

        fun factory() = viewModelFactory { initializer { VoiceProfileViewModel(AppGraph.db, AppGraph.settings) } }
    }
}
