package com.yousheng.live.core.data

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/** 运行日志环（诊断页「错误日志」用，导出诊断时一并带出；不含 Key 等敏感值）。 */
object RunLog {
    private const val MAX = 300
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA)

    @Synchronized
    fun add(tag: String, msg: String, args: Map<String, Any?> = emptyMap()) {
        val line = StringBuilder(msg)
        if (args.isNotEmpty()) line.append(' ').append(args.entries.joinToString(" ") { it.key + "=" + it.value })
        val full = fmt.format(Date()) + " [" + tag + "] " + line
        lines.addLast(full)
        while (lines.size > MAX) lines.removeFirst()
        Log.i("YS/" + tag, line.toString())
    }

    @Synchronized fun snapshot(): List<String> = lines.toList()
    @Synchronized fun clear() = lines.clear()
}
