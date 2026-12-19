package com.yousheng.live.probe.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yousheng.live.MainActivity
import com.yousheng.live.probe.report.ProbeLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * POC-02：以「前台启动 + microphone 类型」为本应用保住麦克风的 while-in-use 资格。
 * 真机实测（2026-12-19 01:24）：仅 mediaPlayback 类型的后台 FGS 里 AudioRecord.read 立即返回 -3（ERROR_INVALID_OPERATION）。
 * 与播放服务分离：Media3 每次 startForeground 只带 mediaPlayback 类型，若共用一个服务会把麦克风类型覆盖掉。
 * 必须由前台 Activity 发起启动，之后应用退到后台仍可录音；由 adb / 后台启动会被系统拒绝。
 */
class ProbeMicService : Service() {
    companion object {
        const val CHANNEL_ID = "probe_mic"
        const val NOTIF_ID = 2002

        /** 服务是否在运行，供探针页显示 */
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ProbeMicService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ProbeMicService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "探针麦克风前台服务", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("有声小筑探针")
            .setContentText("麦克风前台服务运行中（POC-02）")
            .setContentIntent(android.app.PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            // 典型：非前台启动时系统拒绝 microphone 类型；如实记录，供 POC-02 判定
            ProbeLog.add("MIC", "麦克风前台服务启动失败", mapOf("error" to (e.message ?: e.toString())))
            stopSelf()
            return START_NOT_STICKY
        }
        _running.value = true
        ProbeLog.add("MIC", "麦克风前台服务已启动", mapOf("type" to "microphone", "pid" to android.os.Process.myPid()))
        return START_STICKY
    }

    override fun onDestroy() {
        _running.value = false
        ProbeLog.add("MIC", "麦克风前台服务已停止")
        super.onDestroy()
    }
}
