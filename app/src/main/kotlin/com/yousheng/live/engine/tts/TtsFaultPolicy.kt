package com.yousheng.live.engine.tts

/**
 * 引擎故障冷却分级（ADR 0029）：一次失败冷却 45 s；同一引擎连续失败升级 45 s → 2 min → 5 min → 10 min；
 * 内存不足（OOM）直接按 5 min 起；成功一次清零。偶发一次失败别把引擎锁太久，连续失败（模型损坏、内存不够、服务异常）
 * 也别每 45 秒就白试一遍拖慢整条兜底链。
 */
object TtsFaultPolicy {
    private val STEPS = longArrayOf(45_000L, 120_000L, 300_000L, 600_000L)
    /** MOSS 冷启动峰值 RSS 1.8–1.9 GB（模拟器实测），给系统与直播 App 留余量后要求可用内存至少这么多才加载 */
    const val MOSS_MIN_AVAIL_BYTES = 2200L * 1024 * 1024
    /** 可用内存不够时只短暂退避：内存随时可能回来（别的 App 退出），不要按故障档冷却几分钟 */
    const val MOSS_LOW_MEM_COOLDOWN_MS = 60_000L

    /** [consecutive] 从 1 起数（第几次连续失败） */
    fun cooldownMs(consecutive: Int, oom: Boolean = false): Long {
        val base = STEPS[(consecutive - 1).coerceIn(0, STEPS.lastIndex)]
        return if (oom) maxOf(base, 300_000L) else base
    }

    /** 文案里认得出「内存不够」的失败：马上重试只会再失败，冷却更长 */
    fun isOom(message: String?): Boolean {
        val m = message?.lowercase() ?: return false
        return "outofmemory" in m || "out of memory" in m || "内存不足" in m || "bad_alloc" in m ||
            "cannot allocate" in m || "failed to allocate" in m
    }

    fun enoughForMoss(availBytes: Long): Boolean = availBytes >= MOSS_MIN_AVAIL_BYTES
}

/** 每引擎连续失败计数（只在服务主线程的合成协程里用，不加锁）。[recordFailure] 返回这一次该冷却多久；[recordSuccess] 清零。 */
class TtsFaultTracker {
    private val streak = HashMap<String, Int>()

    fun recordFailure(engineId: String, why: String?): Long {
        val n = (streak[engineId] ?: 0) + 1
        streak[engineId] = n
        return TtsFaultPolicy.cooldownMs(n, TtsFaultPolicy.isOom(why))
    }

    fun recordSuccess(engineId: String) { streak.remove(engineId) }

    fun consecutive(engineId: String): Int = streak[engineId] ?: 0

    fun reset() { streak.clear() }
}