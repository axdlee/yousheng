package com.yousheng.live.feature.remote

import android.util.Log
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.SettingsRepository
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.engine.command.LocalCommandParser
import com.yousheng.live.engine.remote.RemoteControlServer
import com.yousheng.live.feature.playback.PlaybackLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 副机遥控（F-19）：进程级单例，令牌存 DataStore（sha256），命令经 PlaybackLink 交给播放服务。 */
object RemoteControl {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val parser get() = LocalCommandParser()
    private var server: RemoteControlServer? = null
    /** 订阅协程：stop() 必须一并取消，否则反复开关会越积越多（12-22 第五轮审计） */
    private val jobs = mutableListOf<Job>()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running
    private val _url = MutableStateFlow<String?>(null)
    val url: StateFlow<String?> = _url
    private val _pairing = MutableStateFlow<RemoteControlServer.Pairing?>(null)
    val pairing: StateFlow<RemoteControlServer.Pairing?> = _pairing
    private val _pairedCount = MutableStateFlow(0)
    val pairedCount: StateFlow<Int> = _pairedCount
    val lastError = MutableStateFlow<String?>(null)

    private class DataStoreTokens(private val settings: SettingsRepository) : RemoteControlServer.TokenStore {
        private suspend fun all() = settings.settings.first().remoteTokens
        override suspend fun contains(sha: String) = sha in all()
        override suspend fun add(sha: String) { settings.addRemoteToken(sha) }
        override suspend fun count() = all().size
        override suspend fun clear() { settings.clearRemoteTokens() }
        override suspend fun remove(sha: String) { settings.removeRemoteToken(sha) }
    }

    /** 启动服务（已在运行则无操作）。返回是否成功。 */
    fun start(): Boolean {
        if (server != null) return true
        val s = RemoteControlServer(
            tokens = DataStoreTokens(AppGraph.settings),
            dispatch = { c -> PlaybackLink.send(AppGraph.appCtx, c) },
            parseText = { t, src -> parser.parse(t, src) },
            undo = { token -> PlaybackLink.undo(token) },
            options = {
                val db = AppGraph.db
                val profile = AppGraph.settings.settings.first().profile
                RemoteControlServer.Options(
                    stages = com.yousheng.live.core.model.StageRules.of(profile).map { it.key to it.label },
                    plans = db.planDao().all().map { it.id to it.name },
                    voices = db.voiceProfileDao().allActive().map { it.id to it.displayName },
                )
            },
        )
        return try {
            val port = s.start()
            if (port == 0) throw IllegalStateException(s.lastError.value ?: "遥控服务未启动")   // 无局域网地址：走下面的失败分支落下开关
            server = s
            _running.value = true
            _url.value = "http://" + (RemoteControlServer.localAddress() ?: "<本机IP>") + ":" + port + "/"
            lastError.value = null
            jobs += scope.launch { s.pairing.collect { _pairing.value = it } }
            jobs += scope.launch { AppGraph.settings.settings.collect { _pairedCount.value = it.remoteTokens.size } }
            Log.i("YS/REMOTE", "遥控服务已启动 " + _url.value)
            true
        } catch (e: Exception) {
            lastError.value = e.message
            Log.i("YS/REMOTE", "遥控服务启动失败: " + e.message)
            // 启动失败就把开关落下（端口被占 / 无网络），否则每次进程启动都重试一遍再写一条失败日志
            scope.launch { AppGraph.settings.setRemoteEnabled(false) }
            false
        }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        server?.stop()
        server = null
        _running.value = false
        _url.value = null
        _pairing.value = null
    }

    /** 打开/关闭并持久化；打开时立即启动。 */
    fun setEnabled(on: Boolean) {
        scope.launch {
            AppGraph.settings.setRemoteEnabled(on)
            if (on) start() else stop()
        }
    }

    fun newPairingCode() { start(); server?.let { _pairing.value = it.newPairingCode() } }

    fun revokeAll() {
        scope.launch {
            server?.revokeAll()
            _pairedCount.value = 0
            _pairing.value = null
        }
    }

    /** 进程启动时按设置自动恢复（启动失败由 start() 自己把开关落下）。 */
    fun autoStart() {
        scope.launch { if (AppGraph.settings.settings.first().remoteEnabled) start() }
    }

    /** 手动分发（单测/内部用）。 */
    suspend fun dispatch(c: Command): CommandResult? = PlaybackLink.dispatch(c)
}