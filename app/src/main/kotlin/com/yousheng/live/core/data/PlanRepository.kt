package com.yousheng.live.core.data

import androidx.room.withTransaction
import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.PlanRevision
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.ProgramSegment
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/** 每个方案最多保留的撤销版本数 */
private const val REVISIONS_KEEP = 20

/** F-08 方案库：版本化保存（每次保存先存快照再原子切换）、撤销、复制、库存统计。 */
class PlanRepository(private val db: YouShengDatabase) {

    fun observePlans(): Flow<List<ProgramPlan>> = db.planDao().observeAll()
    fun observePlan(id: String): Flow<ProgramPlan?> = db.planDao().observeById(id)
    suspend fun plan(id: String): ProgramPlan? = db.planDao().byId(id)
    suspend fun plans(): List<ProgramPlan> = db.planDao().all()

    fun segmentsOf(plan: ProgramPlan): List<ProgramSegment> =
        plan.segmentsJson.takeIf { it.isNotBlank() }?.let { runCatching { PlanCodec.decodeSegments(it) }.getOrNull() } ?: emptyList()

    fun encode(segments: List<ProgramSegment>): String = PlanCodec.encodeSegments(segments)

    suspend fun create(name: String, description: String, segments: List<ProgramSegment>): String {
        val id = "plan-" + UUID.randomUUID().toString().take(8)
        val now = System.currentTimeMillis()
        db.planDao().upsert(ProgramPlan(id = id, name = name, description = description, builtin = false, segmentsJson = encode(segments), createdAt = now, updatedAt = now))
        return id
    }

    suspend fun duplicate(sourceId: String): String? {
        val src = db.planDao().byId(sourceId) ?: return null
        return create(src.name + "（副本）", src.description, segmentsOf(src))
    }

    /**
     * 保存：旧版本写入 plan_revisions（含原因），再以 revision+1 原子切换。服务在条目边界读到新 revision 后热切换。
     * segments 为 null 表示不改段落（只改名称/描述等）。
     */
    suspend fun save(plan: ProgramPlan, segments: List<ProgramSegment>?, reason: String): ProgramPlan {
        val now = System.currentTimeMillis()
        val updated = plan.copy(segmentsJson = segments?.let { encode(it) } ?: plan.segmentsJson, revision = plan.revision + 1, updatedAt = now)
        db.withTransaction {
            db.planRevisionDao().insert(PlanRevision(planId = plan.id, revision = plan.revision, name = plan.name, segmentsJson = plan.segmentsJson, savedAt = now, reason = reason))
            db.planRevisionDao().pruneBeyond(plan.id, REVISIONS_KEEP)   // 只留最近 20 个版本
            db.planDao().upsert(updated)
        }
        return updated
    }

    /** 撤销到上一版本（删除该快照，revision 继续递增）。没有历史返回 null。 */
    suspend fun undo(planId: String): ProgramPlan? {
        val plan = db.planDao().byId(planId) ?: return null
        val rev = db.planRevisionDao().latest(planId) ?: return null
        val restored = plan.copy(name = rev.name, segmentsJson = rev.segmentsJson, revision = plan.revision + 1, updatedAt = System.currentTimeMillis())
        db.withTransaction {
            db.planDao().upsert(restored)
            db.planRevisionDao().delete(rev.id)
        }
        return restored
    }

    suspend fun revisions(planId: String, limit: Int = 20): List<PlanRevision> = db.planRevisionDao().byPlan(planId, limit)

    suspend fun delete(plan: ProgramPlan) {
        require(!plan.builtin) { "内置方案不能删除" }
        db.planDao().delete(plan.id)
        db.planRevisionDao().deleteByPlan(plan.id)
    }

    /** 每个栏目的可用素材数，用于编辑页的「无库存」修复入口。 */
    suspend fun stockByCategory(): Map<String, Int> = db.materialDao().allLive().groupBy { it.categoryId }.mapValues { it.value.size }
}
