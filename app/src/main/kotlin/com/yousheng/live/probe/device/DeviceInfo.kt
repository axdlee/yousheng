package com.yousheng.live.probe.device

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import java.io.File

/** 设备与环境快照（PRD §02 要求：型号/SoC/Android 版本/OEM 系统版本）。 */
object DeviceInfo {
    private val OPLUS_PROPS = listOf(
        "ro.build.version.oplusrom",
        "ro.build.version.opporom",
        "ro.oplus.version",
        "ro.vendor.oplus.version",
        "ro.product.market.name",
        "ro.build.flavor",
        "ro.vendor.oplus.optimize",
        "ro.vendor.audio.fx.type",
    )

    /** 反射读取系统属性；SystemProperties.get 在 SDK 白名单内，失败则返回空串。 */
    fun prop(key: String): String = try {
        val clazz = Class.forName("android.os.SystemProperties")
        (clazz.getMethod("get", String::class.java).invoke(null, key) as? String) ?: ""
    } catch (_: Throwable) {
        ""
    }

    fun snapshot(context: Context): Map<String, String> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val stat = StatFs(context.dataDir.absolutePath)
        val map = linkedMapOf<String, String>(
            "brand" to Build.BRAND,
            "market_name" to Build.MODEL,
            "product" to Build.PRODUCT,
            "device" to Build.DEVICE,
            "manufacturer" to Build.MANUFACTURER,
            "soc_manufacturer" to Build.SOC_MANUFACTURER,
            "soc_model" to Build.SOC_MODEL,
            "hardware" to Build.HARDWARE,
            "board" to Build.BOARD,
            "android_release" to Build.VERSION.RELEASE,
            "sdk_int" to Build.VERSION.SDK_INT.toString(),
            "security_patch" to Build.VERSION.SECURITY_PATCH,
            "build_display" to Build.DISPLAY,
            "build_fingerprint" to Build.FINGERPRINT,
            "abi" to Build.SUPPORTED_ABIS.joinToString(","),
            "ram_total_gb" to "%.1f".format(mem.totalMem / 1073741824.0),
            "ram_avail_gb" to "%.1f".format(mem.availMem / 1073741824.0),
            "storage_avail_gb" to "%.1f".format(stat.availableBytes / 1073741824.0),
        )
        OPLUS_PROPS.forEach { key ->
            val v = prop(key)
            if (v.isNotBlank()) map[key] = v
        }
        return map
    }
}
