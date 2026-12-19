package com.yousheng.live.engine.inventory

import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.SegmentKind

/** 每个栏目的库存状态（以已合成音频时长计）。 */
data class CategoryStock(val categoryId: String, val readyMs: Long, val targetMs: Long, val uncachedCount: Int) {
    val deficient: Boolean get() = readyMs < targetMs
}

data class InventoryReport(val totalReadyMs: Long, val targetMs: Long, val categories: List<CategoryStock>) {
    val sufficient: Boolean get() = totalReadyMs >= targetMs && categories.none { it.deficient }
}

/**
 * 库存与补货（F-09 子集，纯 Kotlin）：按方案涉及的栏目统计已合成音频时长，
 * 不足目标（默认 30 分钟）时挑出最缺的栏目里尚未合成的素材；库存不足只放宽冷却，绝不生成伪内容。
 */
class InventoryManager(private val targetMinutes: Int = 30) {

    fun report(segments: List<ProgramSegment>, pool: Map<String, List<Material>>, cachedMs: Map<String, Long>): InventoryReport {
        val cats = segments.filter { it.kind == SegmentKind.SPEECH }.map { it.categoryId }.distinct()
        val targetMs = targetMinutes * 60_000L
        val per = targetMs / cats.size.coerceAtLeast(1)
        val stocks = cats.map { cat ->
            val mats = pool[cat].orEmpty()
            val ready = mats.sumOf { cachedMs[it.id] ?: 0L }
            CategoryStock(cat, ready, per, mats.count { it.id !in cachedMs })
        }
        return InventoryReport(stocks.sumOf { it.readyMs }, targetMs, stocks)
    }

    /** 下一步该补哪些素材：优先当前栏目，其次最缺的栏目；每次最多 limit 条，按冷却/播放记录排序让老素材先补。 */
    fun selectBatch(
        report: InventoryReport, pool: Map<String, List<Material>>, cached: Set<String>,
        currentCategoryId: String?, limit: Int = 3,
    ): List<Material> {
        val order = report.categories.sortedWith(
            compareBy<CategoryStock> { it.categoryId != currentCategoryId }.thenBy { it.readyMs.toDouble() / it.targetMs }
        )
        val out = ArrayList<Material>(limit)
        for (stock in order) {
            val pending = pool[stock.categoryId].orEmpty()
                .filter { it.id !in cached && it.deletedAt == null }
                .sortedWith(compareBy<Material> { it.lastPlayedAt ?: Long.MIN_VALUE }.thenBy { it.playCount }.thenBy { it.createdAt })
            out += pending.take(limit - out.size)
            if (out.size >= limit) break
        }
        return out
    }
}
