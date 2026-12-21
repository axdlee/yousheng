package com.yousheng.live.core.data

import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.ProgramPlan
import kotlinx.coroutines.flow.first

/**
 * 示例内容包升级清理（ADR 0019）：以前的版本把示例栏目/素材/方案随包自动种进库，新用户初始化后会混进
 * 与自己无关的示例内容。升级后只做一次：示例素材进回收站（可恢复）、示例方案删除、空示例栏目删行、
 * 风格预设里的行业示例文案换成通用写法。用户自己收藏/必播/复制/新建的内容一律不动。
 */
object SamplePackUpgrade {
    private val legacyPlanIds = setOf("plan-calm", "plan-life", "plan-joy", "plan-guofeng", "plan-gourd")
    private const val oldGourdStyle = "以一个做葫芦手作的人的眼光去看作品：手上的活、材料的脾气、慢工出细活，比喻和类比自然出现，不牵强。"

    suspend fun cleanupLegacySeeds(settings: SettingsRepository, db: YouShengDatabase) {
        if (settings.settings.first().sampleUpgradeDone) return
        val now = System.currentTimeMillis()
        // 1 示例素材：没收藏、没必播的软删进回收站（用户可在回收站恢复）
        val victims = db.materialDao().allLive().filter { it.id.startsWith("seed-") && !it.favorite && !it.pinned }
        if (victims.isNotEmpty()) db.materialDao().softDeleteAll(victims.map { it.id }, now)
        // 2 示例方案整张删（用户复制/新建的方案 builtin=false，不受影响）
        val gone = db.planDao().all().filter { it.builtin || it.id in legacyPlanIds }
        gone.forEach { db.planDao().delete(it.id) }
        val removed = gone.map { it.id }.toSet()
        val cur = settings.settings.first()
        if (cur.lastPlanId in removed) settings.setPlan("")
        // 3 空的示例栏目删行：仍有素材、或被剩余方案引用的保留（用户可能正在用）
        val referenced = db.planDao().all().flatMap { p: ProgramPlan -> runCatching { PlanCodec.decodeSegments(p.segmentsJson) }.getOrDefault(emptyList()) }.map { it.categoryId }.toSet()
        db.categoryDao().all().filter { it.builtin && it.id !in referenced && db.materialDao().countByCategory(it.id) == 0 }
            .forEach { db.categoryDao().deleteAny(it.id) }
        // 4 风格预设里的行业示例文案换成通用写法（用户改过的内容不动）
        db.knowledgeDao().byId("style-preset-5")?.takeIf { it.content == oldGourdStyle }?.let { db.knowledgeDao().upsert(it.copy(content = SeedData.stylePresets[5].second)) }
        settings.setSampleUpgradeDone(true)
    }
}
