package com.yousheng.live.feature.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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

        // startForegroundService 之后必须给系统一点时间把 startForeground 走完：作业瞬间结束（例如没配 AI 立刻失败）就
        // 立刻 stopService，系统会报 ForegroundServiceDidNotStartInTimeException 把应用杀掉（Android 16 模拟器实测，走查首启盘查第 3 条）
        private const val STOP_DELAY_MS = 1500L
        private val main = Handler(Looper.getMainLooper())

        private fun stopLater(context: Context, onlyIfIdle: Boolean) {
            main.postDelayed({
                if (onlyIfIdle && AiJobRunner.tasks.value.isNotEmpty()) return@postDelayed
                runCatching { context.stopService(Intent(context, AiJobService::class.java)) }
            }, STOP_DELAY_MS)
        }

        /** 用户点了「全部取消」：正在跑的 HTTP 请求打断不了（结果会被丢弃），但通知要立刻撤掉，不能挂到请求超时 */
        fun stop(context: Context) {
            stopLater(context, onlyIfIdle = false)
            runCatching { nm(context).cancel(NOTIF_ID) }
        }

        /** 作业清空：停服务，再补一条可点掉的完成通知（前台通知会随 stopService 一起消失） */
        fun finish(context: Context) {
            stopLater(context, onlyIfIdle = true)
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

    override fun onCreate() {
        super.onCreate()
        nm(this).createNotificationChannel(NotificationChannel(CHANNEL_ID, "AI 生成任务", NotificationManager.IMPORTANCE_LOW))
        // 服务一创建就进前台：startForegroundService 的契约在 onCreate 里就兑现，不等 onStartCommand
        ensureForeground()
    }

    private fun ensureForeground() {
        // 刚起的新作业要撤销上一轮「作业清空 1.5 s 后停服务」的延迟任务，否则新作业跑着却被停掉（审计 L9）
        main.removeCallbacksAndMessages(null)
        try {
            startForeground(NOTIF_ID, build(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            Log.i(TAG, "AI 作业前台服务已启动 tasks=" + AiJobRunner.tasks.value.size)
        } catch (e: Exception) {
            Log.i(TAG, "startForeground(dataSync) 失败 " + e)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            Log.i(TAG, "收到全部取消 tasks=" + AiJobRunner.tasks.value.size)
            AiJobRunner.cancelAll()
            return START_NOT_STICKY
        }
        ensureForeground()
        return START_NOT_STICKY
    }
}
