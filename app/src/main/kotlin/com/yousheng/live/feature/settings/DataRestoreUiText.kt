package com.yousheng.live.feature.settings

import com.yousheng.live.core.data.BackupManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 数据管理页的格式化与提示文案（纯函数，JVM 单测覆盖）。 */
object DataRestoreUiText {
    fun sizeText(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= 1024L * 1024 * 1024 -> String.format(Locale.CHINA, "%.2f GB", b / 1073741824.0)
            b >= 1024L * 1024 -> String.format(Locale.CHINA, "%.1f MB", b / 1048576.0)
            b >= 1024L -> String.format(Locale.CHINA, "%.0f KB", b / 1024.0)
            else -> b.toString() + " B"
        }
    }

    /** 预检通过后备份卡上展示的真实内容摘要 */
    fun backupSummary(meta: BackupManager.Meta): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(meta.exportedAt))
        val lines = mutableListOf("备份时间 " + time + " · 来自 v" + meta.appVersion.ifBlank { "未知版本" })
        val c = meta.counts
        val parts = mutableListOf<String>()
        if ("materials" in c) parts += "素材 " + c["materials"] + " 条"
        if ("plans" in c) parts += "方案 " + c["plans"] + " 个"
        if ("categories" in c) parts += "栏目 " + c["categories"] + " 个"
        if (parts.isNotEmpty()) lines += parts.joinToString(" · ")
        val extra = mutableListOf<String>()
        if ((c["voiceFiles"] ?: 0) > 0) extra += "本机声音文件 " + c["voiceFiles"] + " 个"
        if ((c["musicFiles"] ?: 0) > 0) extra += "音乐文件 " + c["musicFiles"] + " 首"
        if (extra.isNotEmpty()) lines += extra.joinToString(" · ")
        lines += "（备份不含 API Key，恢复后保留本机当前 Key）"
        return lines.joinToString("\n")
    }

    fun cleanCacheDone(freedBytes: Long, remainingBytes: Long, wasPlaying: Boolean): String {
        val base = if (freedBytes > 0L) "已清理 " + sizeText(freedBytes) + " 缓存（合成好的语音与临时文件已释放，文字素材和设置都不受影响）"
            else "缓存已经是干净的（当前占用 " + sizeText(remainingBytes) + "），没有需要清理的文件"
        return base + if (wasPlaying) "，播讲已暂停" else ""
    }
}
