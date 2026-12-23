package com.yousheng.live.engine

import com.yousheng.live.core.model.AudioState
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.OrderMode
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.engine.scheduler.MaterialPool
import com.yousheng.live.engine.scheduler.ProgramScheduler
import com.yousheng.live.engine.scheduler.ScheduleEvent
import com.yousheng.live.engine.scheduler.ScheduleState
import com.yousheng.live.engine.scheduler.Step
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-08/F-09 调度规则：按条数推进、本场去重、跳过不计完成、栏目切换、方案循环、冷却放宽、必播优先。 */
class SchedulerTest {
    private val now = 1_700_000_000_000L
    private var seq = 0
    private val scheduler = ProgramScheduler(Random(42), { "q" + (++seq) })

    private fun mat(id: String, cat: String, createdAt: Long, lastPlayedAt: Long? = null, pinned: Boolean = false) = Material(
        id = id, title = id, displayText = id, speechText = id + " 的正文", categoryId = cat, normalizedHash = id,
        createdAt = createdAt, lastPlayedAt = lastPlayedAt, pinned = pinned,
    )

    private fun plan() = ProgramPlan(id = "p", name = "测试方案", segmentsJson = "", createdAt = 0, updatedAt = 0)
    private val segA2 = ProgramSegment(id = "a2", categoryId = "a", value = 2)
    private val segMusic = ProgramSegment(id = "m1", kind = SegmentKind.MUSIC, value = 1)
    private val segB1 = ProgramSegment(id = "b1", categoryId = "b", value = 1)

    @Test
    fun 按条数推进并在本场去重() {
        val a = listOf(mat("a1", "a", 1), mat("a2", "a", 2), mat("a3", "a", 3))
        val pool = MaterialPool(mapOf("a" to a, "b" to listOf(mat("b1", "b", 4))))
        val segs = listOf(segA2, segMusic, segB1)
        var st = ScheduleState.of(plan(), segs)

        val s1 = scheduler.next(st, pool, now, "s", 0) as Step.Next
        assertEquals(0, s1.item.segmentIndex); assertEquals(SegmentKind.SPEECH, s1.item.kind); assertEquals(AudioState.PENDING, s1.item.audioState)
        st = scheduler.onItemFinished(s1.state, skipped = false, item = s1.item, durationMs = 10_000)
        assertEquals(1, st.completedInSegment); assertTrue(st.playedThisSession.contains(s1.item.materialId))

        val s2 = scheduler.next(st, pool, now, "s", 1) as Step.Next
        assertNotEquals(s1.item.materialId, s2.item.materialId)
        st = scheduler.onItemFinished(s2.state, skipped = false, item = s2.item, durationMs = 10_000)
        assertEquals(0, st.segmentIndex); assertEquals(2, st.completedInSegment)

        val s3 = scheduler.next(st, pool, now, "s", 2) as Step.Next
        assertEquals(SegmentKind.MUSIC, s3.item.kind); assertEquals(60_000L, s3.item.plannedMs); assertEquals(AudioState.NOT_REQUIRED, s3.item.audioState)
        assertTrue(s3.events.contains(ScheduleEvent.SegmentChanged(0, 1)))
        st = scheduler.onItemFinished(s3.state, skipped = false, item = s3.item, durationMs = 60_000)

        val s4 = scheduler.next(st, pool, now, "s", 3) as Step.Next
        assertEquals(2, s4.item.segmentIndex); assertEquals("b1", s4.item.materialId)
        st = scheduler.onItemFinished(s4.state, skipped = false, item = s4.item, durationMs = 10_000)

        // 方案循环：回到第一段，a 栏目还剩 a3 未播
        val s5 = scheduler.next(st, pool, now, "s", 4) as Step.Next
        assertEquals(0, s5.item.segmentIndex); assertEquals(0, s5.state.completedInSegment)
        assertTrue(s5.events.contains(ScheduleEvent.SegmentChanged(2, 0)))
        assertEquals("a3", s5.item.materialId)
    }

    @Test
    fun 跳过不计完成但加入本场去重() {
        val a = listOf(mat("a1", "a", 1), mat("a2", "a", 2), mat("a3", "a", 3))
        val pool = MaterialPool(mapOf("a" to a))
        val s1 = scheduler.next(ScheduleState.of(plan(), listOf(segA2)), pool, now, "s", 0) as Step.Next
        val st = scheduler.onItemFinished(s1.state, skipped = true, item = s1.item, durationMs = 0)
        assertEquals(0, st.completedInSegment); assertTrue(st.playedThisSession.contains(s1.item.materialId))
        val s2 = scheduler.next(st, pool, now, "s", 1) as Step.Next
        assertNotEquals(s1.item.materialId, s2.item.materialId)
    }

    @Test
    fun 已有合成音频的素材优先() {
        val a = listOf(mat("a1", "a", 1), mat("a2", "a", 2), mat("a3", "a", 3))
        for (mode in listOf(OrderMode.SMART, OrderMode.RANDOM, OrderMode.LOOP)) {
            val pool = MaterialPool(mapOf("a" to a), readyAudio = setOf("a3"))
            val seg = ProgramSegment(id = "a4", categoryId = "a", value = 1, orderMode = mode)
            val s = scheduler.next(ScheduleState.of(plan(), listOf(seg)), pool, now, "s", 0) as Step.Next
            assertEquals("a3", s.item.materialId)
        }
        // 没有任何现成音频时行为不变：照常放出素材
        val plain = scheduler.next(ScheduleState.of(plan(), listOf(segA2)), MaterialPool(mapOf("a" to a)), now, "s", 0) as Step.Next
        assertTrue(plain.item.materialId in setOf("a1", "a2", "a3"))
    }

    @Test
    fun 前瞻预判逐条推进_现成的一条不会重复占满几步() {
        // a1 有音频、正在播；a2 / a3 还没有。旧前瞻不推进状态，每一步都把 a1 再挑一遍，得出「接下来都已有音频」，a2 / a3 到边界才现合成
        val a = listOf(mat("a1", "a", 1), mat("a2", "a", 2), mat("a3", "a", 3))
        val seg = ProgramSegment(id = "a9", categoryId = "a", value = 9, orderMode = OrderMode.LOOP)
        val pool = MaterialPool(mapOf("a" to a), readyAudio = setOf("a1"))
        val cur = scheduler.next(ScheduleState.of(plan(), listOf(seg)), pool, now, "s", 0) as Step.Next
        assertEquals("a1", cur.item.materialId)
        val ids = scheduler.lookahead(cur.state, pool, now, "s", 1, null, count = 4, maxSteps = 16, current = cur.item)
        assertEquals(setOf("a2", "a3"), ids.take(2).toSet())   // 先把缺音频的两条排进来
        assertEquals("a1", ids.last())                          // 一轮播完才回头播现成的
        assertEquals(3, ids.size)                               // 不重复
        // 音乐 / 留白段也占步数：步数不够时看不到后面的语音
        val segs = listOf(segMusic, ProgramSegment(id = "a1x", categoryId = "a", value = 1, orderMode = OrderMode.LOOP))
        assertTrue(scheduler.lookahead(ScheduleState.of(plan(), segs), pool, now, "s", 0, null, count = 4, maxSteps = 1).isEmpty())
        val ids2 = scheduler.lookahead(ScheduleState.of(plan(), segs), pool, now, "s", 0, null, count = 4, maxSteps = 16)
        assertEquals("a1", ids2.first())                         // 先播现成的
        assertTrue(ids2[1] in setOf("a2", "a3"))                  // 再排缺音频的
    }

    @Test
    fun 必播仍高于已合成音频() {
        val a = listOf(mat("a1", "a", 1), mat("a2", "a", 2, pinned = true), mat("a3", "a", 3))
        val pool = MaterialPool(mapOf("a" to a), readyAudio = setOf("a3"))
        val s = scheduler.next(ScheduleState.of(plan(), listOf(segA2)), pool, now, "s", 0) as Step.Next
        assertEquals("a2", s.item.materialId)
    }

    @Test
    fun 没音频的先用现成的顶替_合成好后补播() {
        // a1 现成音频（1 小时前播过，在冷却期内）、a2/a3 还没合成：选中 a2/a3 时先播 a1 顶替，下一条补播被顶替的那条
        val a = listOf(mat("a1", "a", 1, lastPlayedAt = now - 3_600_000), mat("a2", "a", 2), mat("a3", "a", 3))
        val seg = ProgramSegment(id = "s3", categoryId = "a", value = 3)
        val pool = MaterialPool(mapOf("a" to a), readyAudio = setOf("a1"))
        val s1 = scheduler.next(ScheduleState.of(plan(), listOf(seg)), pool, now, "s", 0) as Step.Next
        assertEquals("a1", s1.item.materialId)
        assertTrue(s1.events.any { it is ScheduleEvent.QuotaRelaxed && it.reason.startsWith("顶替") })
        val wanted = s1.state.wanted!!
        assertTrue(wanted in setOf("a2", "a3"))
        val st = scheduler.onItemFinished(s1.state, skipped = false, item = s1.item, durationMs = 10_000)
        assertEquals(listOf("a1"), st.recentIds)
        // 顶替的那条播了也不能把被顶替的记成「已播」
        assertTrue(!st.playedThisSession.contains(wanted))

        // 合成好了：下一条就是它，不再挑别的
        val ready = MaterialPool(mapOf("a" to a), readyAudio = setOf("a1", wanted))
        val s2 = scheduler.next(st, ready, now, "s", 1) as Step.Next
        assertEquals(wanted, s2.item.materialId)
        assertNull(s2.state.wanted)
        assertTrue(s2.events.any { it is ScheduleEvent.QuotaRelaxed && it.reason.contains("补播") })
    }

    @Test
    fun 顶替不重复刚播过的_两轮没合成好就放弃等待() {
        val a = listOf(mat("a1", "a", 1, lastPlayedAt = now - 3_600_000), mat("a2", "a", 2), mat("a3", "a", 3))
        val seg = ProgramSegment(id = "s3", categoryId = "a", value = 3)
        val pool = MaterialPool(mapOf("a" to a), readyAudio = setOf("a1"))
        val s1 = scheduler.next(ScheduleState.of(plan(), listOf(seg)), pool, now, "s", 0) as Step.Next
        assertEquals("a1", s1.item.materialId)
        val st1 = scheduler.onItemFinished(s1.state, skipped = false, item = s1.item, durationMs = 10_000)
        // 唯一现成的 a1 刚播过：不再拿它顶替，照常放出（服务当场合成）
        val s2 = scheduler.next(st1, pool, now, "s", 1) as Step.Next
        assertTrue(s2.item.materialId != "a1")
        assertTrue(s2.events.none { it is ScheduleEvent.QuotaRelaxed && it.reason.startsWith("顶替") })
        val st2 = scheduler.onItemFinished(s2.state, skipped = false, item = s2.item, durationMs = 10_000)
        val s3 = scheduler.next(st2, pool, now, "s", 2) as Step.Next
        assertTrue(s3.events.any { it is ScheduleEvent.QuotaRelaxed && it.reason.contains("放弃等待") })
    }

    @Test
    fun 全部在冷却期内则放宽并标记() {
        val day = 86_400_000L
        val a = listOf(mat("a1", "a", 1, lastPlayedAt = now - day), mat("a2", "a", 2, lastPlayedAt = now - day))
        val pool = MaterialPool(mapOf("a" to a), cooldownDays = mapOf("a" to 7))
        val s = scheduler.next(ScheduleState.of(plan(), listOf(segA2)), pool, now, "s", 0) as Step.Next
        // SMART 顺序在同为冷却的素材间随机，只断言确实放出了素材并记录放宽事件
        assertTrue(s.item.materialId in setOf("a1", "a2"))
        assertTrue(s.events.any { it is ScheduleEvent.CooldownRelaxed })
    }

    @Test
    fun 必播素材优先() {
        val a = listOf(mat("a1", "a", 1), mat("a2", "a", 2, pinned = true))
        val pool = MaterialPool(mapOf("a" to a))
        val s = scheduler.next(ScheduleState.of(plan(), listOf(segA2)), pool, now, "s", 0) as Step.Next
        assertEquals("a2", s.item.materialId)
    }

    @Test
    fun 无可用素材时返回Done并记录栏目耗尽() {
        val pool = MaterialPool(mapOf("a" to emptyList()))
        val st0 = ScheduleState.of(plan(), listOf(segA2))
        val done = scheduler.next(st0, pool, now, "s", 0) as Step.Done
        assertTrue(done.events.any { it is ScheduleEvent.SegmentExhausted })
    }

    @Test
    fun 本场全部播过后开始新一轮而不是停播() {
        val a = listOf(mat("a1", "a", 1, lastPlayedAt = now - 1000), mat("a2", "a", 2, lastPlayedAt = now - 5000))
        val st0 = ScheduleState.of(plan(), listOf(segA2), played = setOf("a1", "a2"))
        val next = scheduler.next(st0, MaterialPool(mapOf("a" to a)), now, "s", 0) as Step.Next
        val ev = next.events.filterIsInstance<ScheduleEvent.RoundRestarted>().single()
        assertEquals("a", ev.categoryId)
        assertEquals("a2", next.item.materialId) // 最久未播优先
        assertTrue(next.state.playedThisSession.isEmpty())
        assertTrue(next.events.none { it is ScheduleEvent.SegmentExhausted })
    }

    @Test
    fun 随机模式避开最近播过的_池子小也不连着重复() {
        val a = listOf(mat("a1", "a", 1, lastPlayedAt = now - 1000), mat("a2", "a", 2, lastPlayedAt = now - 2000), mat("a3", "a", 3, lastPlayedAt = now - 3000))
        val seg = ProgramSegment(id = "a9", categoryId = "a", value = 9, orderMode = OrderMode.RANDOM)
        val st0 = ScheduleState.of(plan(), listOf(seg), played = setOf("a1", "a2", "a3")).copy(recentIds = listOf("a1", "a2"))
        val next = scheduler.next(st0, MaterialPool(mapOf("a" to a)), now, "s", 0) as Step.Next
        assertEquals("a3", next.item.materialId)
    }

    @Test
    fun 经典栏目放行解读式AI稿() {
        val a = listOf(matX("ai", "poetry", 1, com.yousheng.live.core.model.MaterialOrigin.AI).copy(tags = "ai,解读"), matX("c", "poetry", 2))
        val pool = MaterialPool(mapOf("poetry" to a), classicCategories = setOf("poetry"))
        var st = ScheduleState.of(plan(), listOf(ProgramSegment(id = "p1", categoryId = "poetry", orderMode = com.yousheng.live.core.model.OrderMode.LOOP, value = 2)))
        val s1 = scheduler.next(st, pool, now, "s", 0) as Step.Next
        st = scheduler.onItemFinished(s1.state, skipped = false, item = s1.item, durationMs = 10_000)
        val s2 = scheduler.next(st, pool, now, "s", 1) as Step.Next
        assertEquals(setOf("ai", "c"), setOf(s1.item.materialId, s2.item.materialId))
    }

    // ---------------------------------------------------------------- F-09 新增

    private fun matX(id: String, cat: String, createdAt: Long, origin: com.yousheng.live.core.model.MaterialOrigin = com.yousheng.live.core.model.MaterialOrigin.CURATED) =
        mat(id, cat, createdAt).copy(origin = origin)

    @Test
    fun 经典栏目锁定原文_排除AI生成() {
        val a = listOf(matX("ai", "poetry", 1, com.yousheng.live.core.model.MaterialOrigin.AI), matX("c", "poetry", 2), matX("cmt", "poetry", 3, com.yousheng.live.core.model.MaterialOrigin.AI_COMMENTARY))
        val pool = MaterialPool(mapOf("poetry" to a), classicCategories = setOf("poetry"))
        val st = ScheduleState.of(plan(), listOf(ProgramSegment(id = "p1", categoryId = "poetry", orderMode = com.yousheng.live.core.model.OrderMode.LOOP, value = 2)))
        val step = scheduler.next(st, pool, now, "s", 0) as Step.Next
        assertTrue(step.item.materialId != "ai")
    }

    @Test
    fun 配额按滚动窗口选象限_库存不足记录原因() {
        // 只有精选未播库存：窗口被 CURATED_NEW 占满后必须放宽并给出原因
        val a = (1..3).map { matX("c$it", "a", it.toLong()) }
        val pool = MaterialPool(mapOf("a" to a))
        val st0 = ScheduleState.of(plan(), listOf(ProgramSegment(id = "a1", categoryId = "a", value = 3)))
            .copy(recentWindow = List(8) { com.yousheng.live.engine.scheduler.QuotaSlot.CURATED_NEW })
        val step = scheduler.next(st0, pool, now, "s", 0) as Step.Next
        val ev = step.events.filterIsInstance<ScheduleEvent.QuotaRelaxed>().first()
        assertTrue(ev.reason.contains("放宽"))
        assertTrue(ev.reason.contains("新鲜 100%"))
        // 播完后窗口追加该素材的象限
        val st1 = scheduler.onItemFinished(step.state, skipped = false, item = step.item, durationMs = 1000, pool = pool)
        assertEquals(com.yousheng.live.engine.scheduler.QuotaSlot.CURATED_NEW, st1.recentWindow.last())
        assertEquals(9, st1.recentWindow.size)
    }

    @Test
    fun 不在可用时间段则跳过栏目() {
        val a = listOf(matX("c1", "a", 1))
        val pool = MaterialPool(mapOf("a" to a))
        val segs = listOf(ProgramSegment(id = "a1", categoryId = "a", value = 1, allowedStartMinutes = 8 * 60, allowedEndMinutes = 9 * 60), segMusic)
        val st = ScheduleState.of(plan(), segs)
        val step = scheduler.next(st, pool, now, "s", 0, minuteOfDay = 12 * 60) as Step.Next
        assertEquals(SegmentKind.MUSIC, step.item.kind)
        assertTrue(step.events.any { it is ScheduleEvent.SegmentNotInWindow })
        val inWindow = scheduler.next(st, pool, now, "s", 0, minuteOfDay = 8 * 60 + 30) as Step.Next
        assertEquals("c1", inWindow.item.materialId)
    }

    @Test
    fun 偏好记忆_高跳过率栏目让位与dislike排除() {
        val a = listOf(mat("a1", "a", 1), mat("a2", "a", 2))
        val b = listOf(mat("b1", "b", 4))
        val segs = listOf(ProgramSegment(id = "a1", categoryId = "a", value = 1), ProgramSegment(id = "b1", categoryId = "b", value = 1))
        val st = ScheduleState.of(plan(), segs)
        // a 栏目跳过率 0.8：先让位给 b，并记录事件
        val pool = MaterialPool(mapOf("a" to a, "b" to b), skipRate = mapOf("a" to 0.8f))
        val s1 = scheduler.next(st, pool, now, "s", 0) as Step.Next
        assertEquals(1, s1.item.segmentIndex)
        assertTrue(s1.events.contains(ScheduleEvent.SegmentDeprioritized(0, "a", 0.8f)))
        // 所有未完成栏目都高跳过率：照常播放，不死循环
        val pool2 = MaterialPool(mapOf("a" to a, "b" to b), skipRate = mapOf("a" to 0.8f, "b" to 0.9f))
        val s2 = scheduler.next(st, pool2, now, "s", 0) as Step.Next
        assertEquals(0, s2.item.segmentIndex)
        // 被连续跳过的素材排除；全被排除则放宽
        val pool3 = MaterialPool(mapOf("a" to a, "b" to b), dislikedIds = setOf("a1"))
        val s3 = scheduler.next(st, pool3, now, "s", 0) as Step.Next
        assertEquals("a2", s3.item.materialId)
        val pool4 = MaterialPool(mapOf("a" to a, "b" to b), dislikedIds = setOf("a1", "a2"))
        val s4 = scheduler.next(st, pool4, now, "s", 0) as Step.Next
        assertTrue(s4.item.materialId in setOf("a1", "a2"))
    }

    @Test
    fun 偏好记忆_高跳过率栏目不让位给音乐段() {
        val a = listOf(mat("a1", "a", 1), mat("a2", "a", 2))
        val b = listOf(mat("b1", "b", 4))
        val segs = listOf(ProgramSegment(id = "a1", categoryId = "a", value = 1), ProgramSegment(id = "m", categoryId = "", kind = SegmentKind.MUSIC, value = 4))
        val st = ScheduleState.of(plan(), segs)
        // 体验走查 2026-12-19：点「开始」后 craft 因跳过率让位给 4 分钟音乐段，用户听到的是长时间没人说话
        val pool = MaterialPool(mapOf("a" to a), skipRate = mapOf("a" to 1.0f))
        val s = scheduler.next(st, pool, now, "s", 0) as Step.Next
        assertEquals(0, s.item.segmentIndex)
        assertTrue(s.item.materialId in setOf("a1", "a2"))
        // 让位时直接跳到让位对象（内容栏目），不先经过中间的音乐段
        val segs2 = listOf(ProgramSegment(id = "a1", categoryId = "a", value = 1), ProgramSegment(id = "m", categoryId = "", kind = SegmentKind.MUSIC, value = 4), ProgramSegment(id = "b1", categoryId = "b", value = 1))
        val s2 = scheduler.next(ScheduleState.of(plan(), segs2), MaterialPool(mapOf("a" to a, "b" to b), skipRate = mapOf("a" to 1.0f)), now, "s", 0) as Step.Next
        assertEquals(2, s2.item.segmentIndex)
        assertTrue(s2.events.contains(ScheduleEvent.SegmentChanged(0, 2)))
    }


    @Test
    fun 稿子时段与当前不符时排后_但不会停播() {
        val afternoon = mat("a1", "a", 1).copy(speechText = "下午三点多，外头下起了小雨，咱们慢慢聊。")
        val night = mat("a2", "a", 2).copy(speechText = "晚上好，灯先点上，今天说说竹篾。")
        val segs = listOf(ProgramSegment(id = "a1", categoryId = "a", value = 1))
        val st = ScheduleState.of(plan(), segs)
        val pool = MaterialPool(mapOf("a" to listOf(afternoon, night), "b" to listOf()))
        assertEquals("a2", (scheduler.next(st, pool, now, "s", 0, minuteOfDay = 22 * 60) as Step.Next).item.materialId)
        assertEquals("a1", (scheduler.next(st, pool, now, "s", 0, minuteOfDay = 15 * 60) as Step.Next).item.materialId)
        // 只有时段不符的稿子：照常播，缓存不动
        val only = MaterialPool(mapOf("a" to listOf(afternoon), "b" to listOf()))
        assertEquals("a1", (scheduler.next(st, only, now, "s", 0, minuteOfDay = 22 * 60) as Step.Next).item.materialId)
    }
}
