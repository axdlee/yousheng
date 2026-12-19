package com.yousheng.live.probe.device

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.PowerManager
import java.io.File

/** 温控/内存/CPU 频率采样，用于评估本地推理的资源影响（PRD 要求的发热与内存测试）。 */
class SystemMonitor(private val context: Context) {

    data class Metrics(
        val wall: Long,
        val headroomC: Float?,      // PowerManager.getThermalHeadroom：距温控阈值的余量（°C）
        val thermalStatus: Int?,    // PowerManager.getThermalStatus
        val batteryTempC: Float?,
        val pssTotalKb: Long,
        val nativePssKb: Long,
        val javaPssKb: Long,
        val cpuCurFreqKHz: List<Long>,
        val cpuMaxFreqKHz: List<Long>,
    ) {
        val headroomText: String get() = headroomC?.let { "%.1f C".format(it) } ?: "n/a"
        val batteryText: String get() = batteryTempC?.let { "%.1f C".format(it) } ?: "n/a"
        val pssText: String
            get() = "PSS %.1f MB (native %.1f / java %.1f)".format(
                pssTotalKb / 1024.0, nativePssKb / 1024.0, javaPssKb / 1024.0,
            )
        val cpuText: String get() = cpuCurFreqKHz.map { (it / 1000).toString() }.joinToString("/")
    }

    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    fun sample(): Metrics {
        val headroom = try {
            power.getThermalHeadroom(0)
        } catch (_: Throwable) {
            null
        }
        val status = try { power.currentThermalStatus } catch (_: Throwable) { null }
        val battery = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                ?.takeIf { it != Int.MIN_VALUE }?.div(10f)
        } catch (_: Throwable) { null }
        val mi = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        return Metrics(
            wall = System.currentTimeMillis(),
            // 部分时刻 getThermalHeadroom 返回 NaN（无可用数据），按无数据展示，避免日志里出现 NaN
            headroomC = headroom?.takeIf { !it.isNaN() },
            thermalStatus = status,
            batteryTempC = battery,
            pssTotalKb = mi.totalPss.toLong(),
            nativePssKb = mi.nativePss.toLong(),
            javaPssKb = mi.dalvikPss.toLong(),
            cpuCurFreqKHz = readPerCore("scaling_cur_freq"),
            cpuMaxFreqKHz = readPerCore("cpuinfo_max_freq"),
        )
    }

    private fun readPerCore(name: String): List<Long> {
        val out = mutableListOf<Long>()
        for (i in 0 until 16) {
            val f = File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/" + name)
            if (!f.exists()) break
            runCatching { out += f.readText().trim().toLong() }
        }
        return out
    }
}