package com.yousheng.live.engine.preference

import com.yousheng.live.core.data.db.CategorySkipStat

/** 偏好记忆（PRD「智能偏好 / 连续性记忆」）：只记录收藏/屏蔽/跳过，不建观众画像；可查看、可重置。 */
object PreferenceMath {
    /** 样本不足（< minSamples）视为无数据 0；否则 跳过 / (跳过+完成)。 */
    fun skipRate(skips: Int, total: Int, minSamples: Int = 3): Float =
        if (total < minSamples) 0f else skips.toFloat() / total

    fun skipRates(stats: List<CategorySkipStat>, minSamples: Int = 3): Map<String, Float> =
        stats.associate { it.categoryId to skipRate(it.skips, it.total, minSamples) }.filterValues { it > 0f }
}
