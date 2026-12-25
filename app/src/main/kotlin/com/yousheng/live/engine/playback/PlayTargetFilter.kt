package com.yousheng.live.engine.playback

import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.ReviewStatus

data class PlayTargetSelection(
    val items: List<Material>,
    /** 因未审核通过（UNREVIEWED / REJECTED）被拦下的条数 */
    val reviewRejected: Int,
    /** 不存在或已进回收站（deletedAt != null）的条数 */
    val missingOrDeleted: Int,
)

/** 点播审核门槛：手动点播只允许已审核通过（APPROVED）且未软删的素材；已屏蔽但 APPROVED 的手动点播仍允许（与素材页「自动排播不再选用」口径一致）。 */
fun filterPlayableTargets(want: List<String>, fetched: List<Material>): PlayTargetSelection {
    val byId = fetched.associateBy { it.id }
    val ids = want.distinct()
    val items = mutableListOf<Material>()
    var reviewRejected = 0
    var missingOrDeleted = 0
    for (id in ids) {
        val m = byId[id]
        when {
            m == null || m.deletedAt != null -> missingOrDeleted++
            m.reviewStatus != ReviewStatus.APPROVED -> reviewRejected++
            else -> items += m
        }
    }
    return PlayTargetSelection(items, reviewRejected, missingOrDeleted)
}
