package com.yousheng.live.engine.playback

import com.yousheng.live.core.model.QueueItem
import com.yousheng.live.core.model.QueueItemStatus
import com.yousheng.live.core.model.SegmentKind

/** 「接下来」卡片的一行：queueItemId 非空表示真实待播队列项（可移除），为空表示调度器预告（只展示、不提供假移除）。 */
data class UpcomingItem(
    val queueItemId: String?,
    val materialId: String?,
    val kind: SegmentKind,
    val title: String,
    val categoryName: String,
    val plannedMs: Long?,
    val audioReady: Boolean,
    val removable: Boolean,
)

/** 队列位置、可移除性与「接下来」列表拼装（纯函数，供 PlaybackService 与 JVM 单测共用）。 */
object QueueProjection {
    /** seq 为上次已分配的 position（新会话初值 0 → 首次返回 1）；同时保证不小于 currentPosition + 1。 */
    fun nextPosition(seq: Int, currentPosition: Int?): Int = maxOf(seq, currentPosition ?: 0) + 1

    fun canRemoveQueueRow(isCurrentItem: Boolean, rowStatus: QueueItemStatus?): Boolean =
        !isCurrentItem && rowStatus == QueueItemStatus.PENDING

    fun buildUpcoming(
        pendingInserts: List<QueueItem>,
        lookaheadIds: List<String>,
        titleOf: (String) -> String?,
        categoryOf: (String) -> String?,
        readyIds: Set<String>,
        durationOf: (String) -> Long?,
        limit: Int = 5,
    ): List<UpcomingItem> {
        val out = ArrayList<UpcomingItem>(limit)
        val seen = HashSet<String>()
        for (q in pendingInserts) {
            if (out.size >= limit) return out
            val mid = q.materialId
            if (mid != null) seen += mid
            val title = (mid?.let(titleOf)?.takeIf { it.isNotBlank() }) ?: mid ?: q.segmentId.ifBlank { "待播内容" }
            out += UpcomingItem(
                queueItemId = q.id, materialId = mid, kind = q.kind,
                title = title,
                categoryName = (mid?.let(categoryOf)).orEmpty(),
                plannedMs = q.plannedMs ?: mid?.let(durationOf),
                audioReady = mid != null && mid in readyIds,
                removable = true,
            )
        }
        for (mid in lookaheadIds) {
            if (out.size >= limit) break
            if (mid in seen) continue
            seen += mid
            out += UpcomingItem(
                queueItemId = null, materialId = mid, kind = SegmentKind.SPEECH,
                title = titleOf(mid)?.takeIf { it.isNotBlank() } ?: mid,
                categoryName = categoryOf(mid).orEmpty(),
                plannedMs = durationOf(mid),
                audioReady = mid in readyIds,
                removable = false,
            )
        }
        return out
    }
}
