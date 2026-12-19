package com.yousheng.live.feature.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yousheng.live.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 按住说话的麦克风前台服务（foregroundServiceType=microphone）。
 * POC-02 实测（2026-12-19）：仅 mediaPlayback 类型的后台服务里 AudioRecord.read 立即返回 -3；
 * 必须「应用在前台时启动 + microphone 类型」。与播放服务分离，避免 Media3 的 startForeground 覆盖类型。
 */
class PttMicService : Service() {
    companion object {
        const val CHANNEL_ID = "ptt_mic"
        const val NOTIF_ID = 2003
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, PttMicService::class.java)); true
        } catch (e: Exception) {
            Log.i(TAG, "麦克风前台服务启动失败 " + e); false
        }
        fun stop(context: Context) { context.stopService(Intent(context, PttMicService::class.java)) }
        private const val TAG = "YS/PttMic"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "语音控制", NotificationManager.IMPORTANCE_LOW))
        val n: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("有声小筑")
            .setContentText("语音控制待命（按住说话时录音）")
            .setContentIntent(android.app.PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIF_ID, n)
            _running.value = true
            Log.i(TAG, "麦克风前台服务已启动")
            START_STICKY
        } catch (e: Exception) {
            Log.i(TAG, "startForeground(microphone) 失败 " + e)
            _running.value = false
            stopSelf()
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        _running.value = false
        Log.i(TAG, "麦克风前台服务已停止")
        super.onDestroy()
    }
}
