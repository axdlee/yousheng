package com.yousheng.live.probe.report

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.yousheng.live.BuildConfig
import com.yousheng.live.probe.device.DeviceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** 结构化探针事件：t 为开机后毫秒，wall 为 epoch 毫秒。 */
@Serializable
data class ProbeEvent(
    val t: Long,
    val wall: Long,
    val tag: String,
    val msg: String,
    val data: Map<String, String> = emptyMap(),
)

@Serializable
data class ProbeReport(
    val app: String,
    val versionName: String,
    val exportedAt: Long,
    val device: Map<String, String>,
    val events: List<ProbeEvent>,
)

/**
 * 阶段 00 探针日志：环形内存缓冲 + 导出 JSON。所有关键音频事件（焦点、录音配置、路由、播放状态）都经过这里，
 * 既写入 logcat（TAG 前缀 YS/）也留在内存中供导出，真机测试时无需同时抓 logcat。
 */
object ProbeLog {
    private const val CAP = 4000
    private val lock = Any()
    private val _events = MutableStateFlow<List<ProbeEvent>>(emptyList())
    val events: StateFlow<List<ProbeEvent>> = _events

    fun add(tag: String, msg: String, data: Map<String, Any?> = emptyMap()) {
        val ev = ProbeEvent(
            t = SystemClock.elapsedRealtime(),
            wall = System.currentTimeMillis(),
            tag = tag,
            msg = msg,
            data = data.mapValues { (_, v) -> v?.toString() ?: "null" },
        )
        val line = buildString {
            append(msg)
            if (ev.data.isNotEmpty()) {
                append("  ")
                ev.data.forEach { (k, v) -> append(k).append('=').append(v).append(' ') }
            }
        }
        // ColorOS 会丢弃第三方应用代码的 Log.d（框架层 D 级日志正常），探针日志必须用 I 级才能进 logcat
        Log.i("YS/" + tag, line)
        synchronized(lock) {
            _events.value = (_events.value + ev).takeLast(CAP)
        }
    }

    fun add(tag: String, msg: String, vararg kv: Pair<String, Any?>) = add(tag, msg, kv.toMap())

    fun snapshot(): List<ProbeEvent> = synchronized(lock) { _events.value.toList() }

    fun clear() = synchronized(lock) { _events.value = emptyList() }

    private val json = Json { prettyPrint = true }

    fun export(context: Context): List<File> {
        val report = ProbeReport(
            app = BuildConfig.APPLICATION_ID,
            versionName = BuildConfig.VERSION_NAME,
            exportedAt = System.currentTimeMillis(),
            device = DeviceInfo.snapshot(context),
            events = snapshot(),
        )
        val name = "probe-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".json"
        val out = mutableListOf<File>()
        val text = json.encodeToString(report)
        runCatching {
            val internal = File(context.filesDir, "reports").apply { mkdirs() }.resolve(name)
            internal.writeText(text)
            out += internal
        }.onFailure { Log.w("YS/Report", "写内部报告失败", it) }
        context.getExternalFilesDir(null)?.let { ext ->
            runCatching {
                val f = File(File(ext, "reports").apply { mkdirs() }, name)
                f.writeText(text)
                out += f
            }.onFailure { Log.w("YS/Report", "写外部报告失败", it) }
        }
        return out
    }
}
