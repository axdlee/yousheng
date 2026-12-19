package com.yousheng.live.probe.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.Looper
import com.yousheng.live.probe.report.ProbeLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 观察系统音频路由、其它 App 的录音/播放配置变化。这是 POC-01/02 的客观数据源：
 * 直播 App 开始录音时，这里能看到它的 AudioSource、我们的录音是否被 isClientSilenced 静音、输出设备是否切换。
 */
class FocusAndRoutingObserver(private val context: Context) {
    data class RecInfo(val source: Int, val silenced: Boolean, val sampleRate: Int, val channels: Int, val sessionId: Int)
    data class PlayInfo(val usage: Int, val contentType: Int, val device: String?, val raw: String)

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var started = false

    private val _recordings = MutableStateFlow<List<RecInfo>>(emptyList())
    val recordings: StateFlow<List<RecInfo>> = _recordings
    private val _playbacks = MutableStateFlow<List<PlayInfo>>(emptyList())
    val playbacks: StateFlow<List<PlayInfo>> = _playbacks
    private val _outputDevices = MutableStateFlow<List<String>>(emptyList())
    val outputDevices: StateFlow<List<String>> = _outputDevices

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            added.forEach { ProbeLog.add("ROUTE", "输出设备加入", mapOf("device" to deviceName(it), "isSink" to it.isSink)) }
            refreshDevices()
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            removed.forEach { ProbeLog.add("ROUTE", "输出设备移除", mapOf("device" to deviceName(it), "isSink" to it.isSink)) }
            refreshDevices()
        }
    }

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            val infos = configs.map { toRecInfo(it) }
            _recordings.value = infos
            infos.forEach { ProbeLog.add("RECORD", "录音配置变化", mapOf("source" to sourceName(it.source), "silenced" to it.silenced, "rate" to it.sampleRate, "ch" to it.channels, "sessionId" to it.sessionId)) }
        }
    }

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            val infos = configs.map { c -> PlayInfo(c.audioAttributes.usage, c.audioAttributes.contentType, c.audioDeviceInfo?.let { deviceName(it) }, c.toString()) }
            _playbacks.value = infos
            infos.forEach { ProbeLog.add("PLAYBACK", "播放配置", mapOf("usage" to it.usage, "contentType" to it.contentType, "device" to it.device, "raw" to it.raw)) }
        }
    }

    fun start() {
        if (started) return
        started = true
        audioManager.registerAudioDeviceCallback(deviceCallback, handler)
        audioManager.registerAudioRecordingCallback(recordingCallback, handler)
        audioManager.registerAudioPlaybackCallback(playbackCallback, handler)
        refreshDevices()
        onRecordingConfigChanged(audioManager.activeRecordingConfigurations)
        ProbeLog.add("ROUTE", "观察者已启动", mapOf("mode" to audioManager.mode, "ringerMode" to audioManager.ringerMode, "musicVolume" to musicVolumeText()))
    }

    fun stop() {
        if (!started) return
        started = false
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        audioManager.unregisterAudioRecordingCallback(recordingCallback)
        audioManager.unregisterAudioPlaybackCallback(playbackCallback)
    }

    private fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
        val infos = configs.map { toRecInfo(it) }
        _recordings.value = infos
    }

    private fun refreshDevices() {
        _outputDevices.value = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { deviceName(it) }
    }

    private fun musicVolumeText(): String =
        audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toString() + "/" + audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    private fun deviceName(d: AudioDeviceInfo): String = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "SPEAKER"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT(" + d.productName + ")"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB(" + d.productName + ")"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "BUILTIN_MIC"
        AudioDeviceInfo.TYPE_TELEPHONY -> "TELEPHONY"
        else -> "type" + d.type + "(" + d.productName + ")"
    }

    companion object {
        fun toRecInfo(c: AudioRecordingConfiguration): RecInfo = RecInfo(
            source = runCatching { c.audioSource }.getOrDefault(-1),
            silenced = runCatching { c.isClientSilenced }.getOrDefault(false),
            sampleRate = c.format?.sampleRate ?: 0,
            channels = c.format?.channelCount ?: 0,
            sessionId = runCatching { c.clientAudioSessionId }.getOrDefault(0),
        )

        fun sourceName(source: Int): String = when (source) {
            0 -> "DEFAULT"
            1 -> "MIC"
            2 -> "VOICE_UPLINK"
            3 -> "VOICE_DOWNLINK"
            4 -> "VOICE_CALL"
            5 -> "CAMCORDER"
            6 -> "VOICE_RECOGNITION"
            7 -> "VOICE_COMMUNICATION"
            1998 -> "REMOTE_SUBMIX"
            else -> "src" + source
        }
    }
}