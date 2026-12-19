package com.yousheng.live.engine.scheduler

import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.ProgramSegment

/** F-09 目标：新鲜度 = 窗口内此前未播素材的占比；AI 原创比例 = AI 素材占比（0–100）。 */
data class QuotaTarget(val freshness: Int, val aiRatio: Int) {
    companion object {
        /** 全局默认（PRD 示例 F=70%、A=60%）；设置页可改。 */
        val DEFAULT = QuotaTarget(70, 60)
        fun resolve(seg: ProgramSegment, plan: ProgramPlan, global: QuotaTarget): QuotaTarget = QuotaTarget(
            freshness = seg.freshness ?: plan.defaultFreshness ?: global.freshness,
            aiRatio = seg.aiRatio ?: plan.defaultAiRatio ?: global.aiRatio,
        )
    }
}

/** 四象限：是否 AI 原创 × 此前是否播过。 */
enum class QuotaSlot(val ai: Boolean, val played: Boolean) {
    CURATED_NEW(false, false), CURATED_PLAYED(false, true), AI_NEW(true, false), AI_PLAYED(true, true);
}

/**
 * 滚动 20 条的最大余数配额：先算 20 条里每个象限应占的整数条数（最大余数法），
 * 再看窗口里已占多少，优先补差值最大的象限；差值随窗口滚动自然带入，不另存余差。
 */
class FreshnessPolicy(val windowSize: Int = 20) {

    /** 每个 20 条窗口的整数配额；比例乘 20 后按最大余数取整，总和恒等于窗口大小。 */
    fun quota(target: QuotaTarget): Map<QuotaSlot, Int> {
        val a = target.aiRatio.coerceIn(0, 100) / 100.0
        val f = target.freshness.coerceIn(0, 100) / 100.0
        val raw = mapOf(
            QuotaSlot.CURATED_NEW to windowSize * (1 - a) * f,
            QuotaSlot.CURATED_PLAYED to windowSize * (1 - a) * (1 - f),
            QuotaSlot.AI_NEW to windowSize * a * f,
            QuotaSlot.AI_PLAYED to windowSize * a * (1 - f),
        )
        val floors = raw.mapValues { it.value.toInt() }
        var left = windowSize - floors.values.sum()
        val byRemainder = raw.entries.sortedByDescending { it.value - it.value.toInt() }
        val result = floors.toMutableMap()
        for (e in byRemainder) {
            if (left <= 0) break
            result[e.key] = result.getValue(e.key) + 1
            left--
        }
        return result
    }

    /**
     * 下一条应落在哪个象限：在可用象限里取（配额 − 窗口已占）最大者；并列时未播优先、精选优先。
     * 返回 null 表示可用象限配额都满了（此时调用方应放宽并记录原因）。
     */
    fun preferredSlot(window: List<QuotaSlot>, quota: Map<QuotaSlot, Int>, available: Set<QuotaSlot>): QuotaSlot? {
        val counts = window.groupingBy { it }.eachCount()
        return available
            .map { it to (quota.getValue(it) - (counts[it] ?: 0)) }
            .filter { it.second > 0 }
            .maxWithOrNull(compareBy({ it.second }, { !it.first.played }, { !it.first.ai }))
            ?.first
    }

    /** 窗口内实际比例（百分比），用于「显示实际比例及原因」。 */
    fun actual(window: List<QuotaSlot>): QuotaTarget {
        if (window.isEmpty()) return QuotaTarget(0, 0)
        val n = window.size.toDouble()
        return QuotaTarget(
            freshness = (window.count { !it.played } * 100 / n).toInt(),
            aiRatio = (window.count { it.ai } * 100 / n).toInt(),
        )
    }
}

/** 把素材归入象限；「新鲜」默认=从未播过，高级可设为最近 N 天未播。 */
fun slotOf(m: Material, pool: MaterialPool, now: Long): QuotaSlot {
    val played = when (val days = pool.freshRecentDays) {
        null -> m.lastPlayedAt != null
        else -> m.lastPlayedAt != null && now - m.lastPlayedAt < days * 86_400_000L
    }
    val ai = m.origin == MaterialOrigin.AI || m.origin == MaterialOrigin.AI_COMMENTARY
    return when {
        ai && played -> QuotaSlot.AI_PLAYED
        ai -> QuotaSlot.AI_NEW
        played -> QuotaSlot.CURATED_PLAYED
        else -> QuotaSlot.CURATED_NEW
    }
}
