package com.yousheng.live.engine.scheduler

import com.yousheng.live.core.model.AudioState
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.OrderMode
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.QueueItem
import com.yousheng.live.core.model.QueueItemStatus
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.core.model.SegmentUnit
import kotlin.random.Random

/** 调度器可见的素材池与栏目信息：服务从 Room 取快照后传入，调度器本身不碰数据库，便于 JVM 测试。 */
/** 偏好记忆：栏目跳过率阈值（样本 ≥ [SKIP_MIN_SAMPLES] 才计入）。 */
const val DEPRIORITIZE_SKIP_RATE = 0.6f
const val SKIP_MIN_SAMPLES = 3

data class MaterialPool(
    val byCategory: Map<String, List<Material>>,
    val cooldownDays: Map<String, Int> = emptyMap(),
    /** 经典栏目（如诗词）：锁定原文来源，AI 只允许明确标注的赏析/仿作（AI_COMMENTARY）。 */
    val classicCategories: Set<String> = emptySet(),
    /** 高级设置：新鲜 = 最近 N 天未播；null = 从未播过（默认）。 */
    val freshRecentDays: Int? = null,
    /** 全局默认配额（方案/栏目可覆盖）。 */
    val globalQuota: QuotaTarget = QuotaTarget.DEFAULT,
    /** 偏好记忆：栏目跳过率（0–1，样本不足为 0）；≥ [DEPRIORITIZE_SKIP_RATE] 的栏目让位给其他未完成栏目。 */
    val skipRate: Map<String, Float> = emptyMap(),
    /** 偏好记忆：本场之外被连续跳过 ≥2 次的素材，默认不再出现（全部被排除时放宽）。 */
    val dislikedIds: Set<String> = emptySet(),
) {
    fun cooldownMsFor(categoryId: String): Long = (cooldownDays[categoryId] ?: 7) * 86_400_000L

    fun find(materialId: String): Material? = byCategory.values.firstNotNullOfOrNull { list -> list.firstOrNull { it.id == materialId } }
}

/** 调度状态：服务在每条播放结束后把计数回写，再向调度器要下一条。 */
data class ScheduleState(
    val plan: ProgramPlan,
    val segments: List<ProgramSegment>,
    val segmentIndex: Int = 0,
    /** 当前段内成功完成的条数（跳过不计）。 */
    val completedInSegment: Int = 0,
    /** 当前段内累计时长（含间隔），按分钟的段用它判定是否到达目标。 */
    val elapsedInSegmentMs: Long = 0,
    /** 循环模式下每个栏目的游标。 */
    val loopCursor: Map<String, Int> = emptyMap(),
    /** 本场已出现过的素材（含跳过），保证本场不重复。 */
    val playedThisSession: Set<String> = emptySet(),
    /** 最近成功播出的象限（F-09 滚动窗口，最新的在末尾）。 */
    val recentWindow: List<QuotaSlot> = emptyList(),
) {
    companion object {
        fun of(plan: ProgramPlan, segments: List<ProgramSegment>, played: Set<String> = emptySet()) =
            ScheduleState(plan = plan, segments = segments, playedThisSession = played)
    }
}

sealed class ScheduleEvent {
    data class SegmentChanged(val from: Int, val to: Int) : ScheduleEvent()
    data class SegmentExhausted(val segmentIndex: Int, val categoryId: String) : ScheduleEvent()
    data class CooldownRelaxed(val segmentIndex: Int, val categoryId: String) : ScheduleEvent()
    /** 本场已把该栏目素材全部播过：清空本场去重，按最久未播开始新一轮（直播不能因为库存播完而停播） */
    data class RoundRestarted(val segmentIndex: Int, val categoryId: String) : ScheduleEvent()

    /** 配额无法满足（库存不足或窗口已满）而放宽：reason 说明想要什么、实际拿到什么。 */
    data class QuotaRelaxed(val segmentIndex: Int, val categoryId: String, val reason: String) : ScheduleEvent()

    /** 当前不在栏目可用时间段内，整段跳过。 */
    data class SegmentNotInWindow(val segmentIndex: Int) : ScheduleEvent()

    /** 偏好记忆：该栏目近期跳过率过高，让位给其他未完成栏目（本轮稍后再回来）。 */
    data class SegmentDeprioritized(val segmentIndex: Int, val categoryId: String, val skipRate: Float) : ScheduleEvent()
}

sealed class Step {
    data class Next(val item: QueueItem, val state: ScheduleState, val events: List<ScheduleEvent>) : Step()
    data class Done(val reason: String, val state: ScheduleState, val events: List<ScheduleEvent>) : Step()
}

/**
 * 节目调度状态机（PRD F-08/F-09 子集，纯 Kotlin）。
 * - 顺序：循环（固定顺序游标）/ 随机 / 智能（最久未播优先）。冷却 7 天（栏目可改），库存不足时放宽而不是生成伪内容。
 * - 计量：按条数——跳过不计完成但进入本场去重；按分钟——到达目标后完整播完当前条再切栏目（由服务在边界调用）。
 * - 必播（素材 pinned 或段内 pinnedMaterialIds）优先于一切策略；音乐/静默段以时间为主。
 * - 方案循环：最后一段结束后回到第一段，计数清零，本场去重保留。
 * - 切换方案由服务在条目边界整体替换 state（revision 原子），不在段中途切换。
 */
class ProgramScheduler(
    private val random: Random = Random.Default,
    private val idGen: () -> String,
    private val policy: FreshnessPolicy = FreshnessPolicy(),
) {

    /**
     * 取下一条。minuteOfDay 为当前时刻（0–1439），用于栏目的可用时间段；null 表示不检查。
     */
    fun next(state: ScheduleState, pool: MaterialPool, now: Long, sessionId: String, position: Int, minuteOfDay: Int? = null): Step {
        currentPlan = state.plan
        var st = state
        val events = mutableListOf<ScheduleEvent>()
        val n = st.segments.size
        if (n == 0) return Step.Done("方案没有栏目", st, events)
        // 最多检查 n 段：每段都"已结束或无库存"即整轮无可播
        val deprioritized = mutableSetOf<Int>()
        repeat(n) {
            val seg = st.segments[st.segmentIndex]
            if (!segmentFinished(st, seg)) {
                // 偏好记忆：跳过率高的栏目先让位一轮；所有未完成栏目都高跳过率时照常播放
                val rate = pool.skipRate[seg.categoryId] ?: 0f
                val target = if (rate >= DEPRIORITIZE_SKIP_RATE && st.segmentIndex !in deprioritized) betterSegment(st, pool, deprioritized) else null
                if (target != null) {
                    deprioritized += st.segmentIndex
                    events += ScheduleEvent.SegmentDeprioritized(st.segmentIndex, seg.categoryId, rate)
                    // 直接跳到让位的对象栏目，而不是下一段：下一段可能是音乐/留白，用户会先听几分钟没人说话
                    val from = st.segmentIndex
                    if (from != target) events += ScheduleEvent.SegmentChanged(from, target)
                    st = st.copy(segmentIndex = target)
                    return@repeat
                }
                if (!inWindow(seg, minuteOfDay)) events += ScheduleEvent.SegmentNotInWindow(st.segmentIndex)
                else {
                when (seg.kind) {
                    SegmentKind.MUSIC, SegmentKind.SILENCE -> {
                        val item = QueueItem(
                            id = idGen(), sessionId = sessionId, planRevision = st.plan.revision,
                            segmentId = seg.id, segmentIndex = st.segmentIndex, kind = seg.kind,
                            plannedMs = seg.value * 60_000L, audioState = AudioState.NOT_REQUIRED,
                            status = QueueItemStatus.PENDING, position = position, enqueuedAt = now,
                        )
                        return Step.Next(item, st, events)
                    }
                    SegmentKind.SPEECH -> {
                        val pick = pickMaterial(seg, pool, st.playedThisSession, st.loopCursor, now, st.recentWindow)
                        if (pick != null) {
                            val (material, cursor, relaxed, quotaReason, newRound) = pick
                            if (relaxed) events += ScheduleEvent.CooldownRelaxed(st.segmentIndex, seg.categoryId)
                            if (newRound) events += ScheduleEvent.RoundRestarted(st.segmentIndex, seg.categoryId)
                            if (quotaReason != null) events += ScheduleEvent.QuotaRelaxed(st.segmentIndex, seg.categoryId, quotaReason)
                            val item = QueueItem(
                                id = idGen(), sessionId = sessionId, planRevision = st.plan.revision,
                                segmentId = seg.id, segmentIndex = st.segmentIndex, kind = SegmentKind.SPEECH,
                                materialId = material.id, durationMs = material.durationMs,
                                status = QueueItemStatus.PENDING, position = position, enqueuedAt = now,
                            )
                            // 新一轮：清空本场去重，后续条目重新按冷却/最久未播挑选
                            return Step.Next(item, if (newRound) st.copy(loopCursor = cursor, playedThisSession = emptySet()) else st.copy(loopCursor = cursor), events)
                        }
                        events += ScheduleEvent.SegmentExhausted(st.segmentIndex, seg.categoryId)
                    }
                }
                }
            }
            val from = st.segmentIndex
            st = st.copy(segmentIndex = (from + 1) % n, completedInSegment = 0, elapsedInSegmentMs = 0)
            events += ScheduleEvent.SegmentChanged(from, st.segmentIndex)
        }
        return Step.Done("方案所有栏目均无可用素材", st, events)
    }

    /**
     * 条目结束后服务调用：回写完成/跳过与时长。跳过不计完成，但进入本场去重。
     * 成功播出的素材按播前状态归入象限写入滚动窗口（pool 用于查素材来源与播前状态）。
     */
    fun onItemFinished(state: ScheduleState, skipped: Boolean, item: QueueItem, durationMs: Long, pool: MaterialPool? = null): ScheduleState {
        val seg = state.segments.getOrNull(state.segmentIndex) ?: return state
        val gapMs = if (seg.kind == SegmentKind.SPEECH) seg.gapSeconds * 1000L else 0L
        val played = if (item.materialId != null) state.playedThisSession + item.materialId else state.playedThisSession
        val m = item.materialId?.let { pool?.find(it) }
        val window = if (!skipped && m != null) (state.recentWindow + slotOf(m, pool!!, System.currentTimeMillis())).takeLast(policy.windowSize) else state.recentWindow
        return state.copy(
            // 语音条目被跳过不计入完成；音乐/留白段被「下一条」跳过视为该段结束，避免无限重复同一音乐段
            completedInSegment = state.completedInSegment + (if (skipped && item.kind == SegmentKind.SPEECH) 0 else 1),
            elapsedInSegmentMs = state.elapsedInSegmentMs + durationMs + gapMs,
            playedThisSession = played,
            recentWindow = window,
        )
    }

    /** 服务在条目边界应用新方案：保留本场去重，从第一段开始（PRD：默认当前条目结束后执行）。 */
    fun applyPlan(state: ScheduleState, newPlan: ProgramPlan, segments: List<ProgramSegment>): ScheduleState =
        state.copy(plan = newPlan, segments = segments, segmentIndex = 0, completedInSegment = 0, elapsedInSegmentMs = 0)

    /** 偏好记忆：下一个未完成、且跳过率未达阈值的内容栏目（让位对象）；没有返回 null。音乐/留白段不算——内容不能为了让位而变成几分钟没人说话。 */
    private fun betterSegment(state: ScheduleState, pool: MaterialPool, excluding: Set<Int>): Int? =
        state.segments.indices.firstOrNull { i -> i != state.segmentIndex && i !in excluding && state.segments[i].kind == SegmentKind.SPEECH && !segmentFinished(state, state.segments[i]) && (pool.skipRate[state.segments[i].categoryId] ?: 0f) < DEPRIORITIZE_SKIP_RATE }

    private fun segmentFinished(state: ScheduleState, seg: ProgramSegment): Boolean = when (seg.kind) {
        SegmentKind.MUSIC, SegmentKind.SILENCE -> state.completedInSegment >= 1
        SegmentKind.SPEECH -> when (seg.unit) {
            SegmentUnit.COUNT -> state.completedInSegment >= seg.value
            SegmentUnit.MINUTES -> state.elapsedInSegmentMs >= seg.targetMs
        }
    }

    private fun inWindow(seg: ProgramSegment, minuteOfDay: Int?): Boolean {
        val start = seg.allowedStartMinutes ?: return true
        val end = seg.allowedEndMinutes ?: return true
        if (minuteOfDay == null) return true
        return if (start <= end) minuteOfDay in start until end else minuteOfDay >= start || minuteOfDay < end
    }

    /** 返回 (素材, 新游标, 是否放宽了冷却, 配额放宽原因)；无可用素材返回 null。 */
    private fun pickMaterial(
        seg: ProgramSegment, pool: MaterialPool, played: Set<String>, cursor: Map<String, Int>, now: Long, window: List<QuotaSlot>,
    ): Quad? {
        val all = pool.byCategory[seg.categoryId].orEmpty().filter { it.id !in seg.excludedMaterialIds && it.deletedAt == null }
        val fresh0 = all.filter { it.id !in played }
        val newRound = fresh0.isEmpty() && all.isNotEmpty()
        // 偏好记忆：连续被跳过的素材排除；排除后没得选则放宽
        val notDisliked = fresh0.filter { it.id !in pool.dislikedIds }
        val relaxedDislike = notDisliked.isEmpty() && fresh0.isNotEmpty()
        val ordered = (if (newRound) all else if (relaxedDislike) fresh0 else notDisliked).sortedWith(compareBy({ it.createdAt }, { it.id }))
        if (ordered.isEmpty()) return null
        // 1. 必播优先（素材 pinned 或段内固定）：覆盖新鲜度/冷却策略
        val must = ordered.filter { it.pinned || it.id in seg.pinnedMaterialIds }
        if (must.isNotEmpty()) return Quad(must.first(), cursor, false, null, newRound)
        // 2. 标签与经典栏目来源锁定
        val tagged = if (seg.tagFilter.isEmpty()) ordered else ordered.filter { it.tagList.any { t -> t in seg.tagFilter } }
        // 经典栏目（诗词）锁定非 AI 原文；但解读式播讲稿（AI 生成、已审核、tag「解读」）是用户要求的新主线，放行
        val sourced = if (seg.categoryId in pool.classicCategories) tagged.filter { it.origin != MaterialOrigin.AI || "解读" in it.tagList } else tagged
        if (sourced.isEmpty()) return null
        // 3. 冷却；全部在冷却中则放宽（库存不足优先真实性，不生成伪事实）
        val cooldownMs = pool.cooldownMsFor(seg.categoryId)
        val fresh = sourced.filter { it.lastPlayedAt == null || now - it.lastPlayedAt >= cooldownMs }
        val relaxed = fresh.isEmpty()
        var candidates = if (relaxed) sourced else fresh
        // 4. F-09 配额（循环模式按固定顺序不参与）
        var quotaReason: String? = null
        if (seg.orderMode != OrderMode.LOOP) {
            val target = QuotaTarget.resolve(seg, planOf(seg), pool.globalQuota)
            val quota = policy.quota(target)
            val bySlot = candidates.groupBy { slotOf(it, pool, now) }
            val wanted = policy.preferredSlot(window, quota, QuotaSlot.entries.toSet())
            val got = policy.preferredSlot(window, quota, bySlot.keys)
            val slot = got ?: run {
                // 窗口配额已满：按库存放宽，如实记录实际比例
                val actual = policy.actual(window)
                quotaReason = "滚动窗口配额已满（实际 新鲜 " + actual.freshness + "% / AI " + actual.aiRatio + "%），按库存放宽"
                null
            }
            if (slot != null) {
                if (wanted != null && wanted != slot) quotaReason = "库存不足：想要 " + label(wanted) + "，实际 " + label(slot)
                candidates = bySlot.getValue(slot)
            }
        }
        // 5. 顺序
        return when (seg.orderMode) {
            OrderMode.LOOP -> {
                val start = (cursor[seg.categoryId] ?: 0).mod(ordered.size)
                val idx = (0 until ordered.size).map { (start + it) % ordered.size }.firstOrNull { ordered[it] in candidates }
                    ?: return null
                Quad(ordered[idx], cursor + (seg.categoryId to idx + 1), relaxed, null, newRound)
            }
            OrderMode.RANDOM -> Quad(candidates.random(random), cursor, relaxed, quotaReason, newRound)
            OrderMode.SMART -> {
                // 最久未播优先：从未播过最先；同时间用预生成的随机键打散（比较器必须稳定）
                val key = candidates.associateWith { (it.lastPlayedAt ?: Long.MIN_VALUE) to random.nextLong() }
                Quad(candidates.sortedWith(compareBy({ key.getValue(it).first }, { key.getValue(it).second })).first(), cursor, relaxed, quotaReason, newRound)
            }
        }
    }

    private var currentPlan: ProgramPlan? = null
    private fun planOf(seg: ProgramSegment): ProgramPlan = currentPlan ?: error("plan not set")

    private fun label(s: QuotaSlot) = (if (s.ai) "AI" else "精选") + if (s.played) "已播" else "未播"

    private data class Quad(val material: Material, val cursor: Map<String, Int>, val relaxed: Boolean, val quotaReason: String?, val newRound: Boolean)
}