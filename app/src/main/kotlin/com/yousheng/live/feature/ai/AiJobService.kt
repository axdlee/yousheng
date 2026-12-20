package com.yousheng.live.feature.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yousheng.live.MainActivity
import com.yousheng.live.R
import com.yousheng.live.engine.ai.AiJobRunner

/**
 * AI 作业前台服务（dataSync）：只是为了让生成在页面退出 / 切后台时继续跑，并挂一条进度通知。
 * 由 AiJobRunner 在有作业时启动、作业清空时停止；通知上的「全部取消」回调 AiJobRunner.cancelAll。
 */
class AiJobService : Service() {
    companion object {
        const val CHANNEL_ID = "ai_jobs"
        const val NOTIF_ID = 2005
        const val ACTION_CANCEL = "com.yousheng.live.ai.CANCEL"
        private const val TAG = "YS/AiJob"

        fun start(context: Context) = try {
            ContextCompat.startForegroundService(context, Intent(context, AiJobService::class.java))
        } catch (e: Exception) {
            Log.i(TAG, "AI 作业前台服务启动失败 " + e)
        }

        /** 作业清单变化时刷新前台通知文字 */
        fun refresh(context: Context) {
            runCatching { nm(context).notify(NOTIF_ID, build(context)) }
        }

        /** 用户点了「全部取消」：正在跑的 HTTP 请求打断不了（结果会被丢弃），但通知和前台服务要立刻撤掉，不能挂到请求超时 */
        fun stop(context: Context) {
            context.stopService(Intent(context, AiJobService::class.java))
            runCatching { nm(context).cancel(NOTIF_ID) }
        }

        /** 作业清空：停服务，再补一条可点掉的完成通知（前台通知会随 stopService 一起消失） */
        fun finish(context: Context) {
            context.stopService(Intent(context, AiJobService::class.java))
            runCatching {
                val manager = nm(context)
                if (!manager.areNotificationsEnabled()) return
                manager.notify(NOTIF_ID + 1, NotificationCompat.Builder(context, CHANNEL_ID)
                    .setContentTitle("有声小筑")
                    .setContentText("AI 任务完成：写好的内容已入库，可到「AI 创作室」查看")
                    .setSmallIcon(R.drawable.ys_ic_sparkle)
                    .setAutoCancel(true)
                    .setContentIntent(openApp(context))
                    .build())
            }
        }

        private fun nm(context: Context) = context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        private fun openApp(context: Context): PendingIntent =
            PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

        private fun build(context: Context): Notification {
            val tasks = AiJobRunner.tasks.value
            val text = "AI 正在" + tasks.joinToString("、") { it.label } + "，可以先去做别的，完成会提示"
            val cancel = PendingIntent.getService(context, 1, Intent(context, AiJobService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle("有声小筑")
                .setContentText(text)
                .setSmallIcon(R.drawable.ys_ic_sparkle)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp(context))
                .addAction(0, "全部取消", cancel)
                .build()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            Log.i(TAG, "收到全部取消 tasks=" + AiJobRunner.tasks.value.size)
            AiJobRunner.cancelAll()
            return START_NOT_STICKY
        }
        nm(this).createNotificationChannel(NotificationChannel(CHANNEL_ID, "AI 生成任务", NotificationManager.IMPORTANCE_LOW))
        return try {
            startForeground(NOTIF_ID, build(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            Log.i(TAG, "AI 作业前台服务已启动 tasks=" + AiJobRunner.tasks.value.size)
            START_NOT_STICKY
        } catch (e: Exception) {
            Log.i(TAG, "startForeground(dataSync) 失败 " + e)
            stopSelf()
            START_NOT_STICKY
        }
    }
}
