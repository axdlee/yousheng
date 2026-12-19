package com.yousheng.live.engine

import com.yousheng.live.engine.scheduler.FreshnessPolicy
import com.yousheng.live.engine.scheduler.QuotaSlot
import com.yousheng.live.engine.scheduler.QuotaTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-09：滚动 20 条最大余数配额、优先象限、实际比例。 */
class FreshnessPolicyTest {
    private val policy = FreshnessPolicy()

    @Test
    fun 配额总和恒为窗口大小() {
        for (t in listOf(QuotaTarget(70, 60), QuotaTarget(0, 0), QuotaTarget(100, 100), QuotaTarget(33, 17))) {
            val q = policy.quota(t)
            assertEquals(20, q.values.sum())
            assertTrue(q.values.all { it >= 0 })
        }
        // 默认 F=70 A=60：AI 12 条、精选 8 条；新鲜 14 条、已播 6 条（最大余数法：5.6/2.4/8.4/3.6 → 6/2/8/4）
        val q = policy.quota(QuotaTarget.DEFAULT)
        assertEquals(6, q[QuotaSlot.CURATED_NEW]); assertEquals(8, q[QuotaSlot.AI_NEW])
        assertEquals(2, q[QuotaSlot.CURATED_PLAYED]); assertEquals(4, q[QuotaSlot.AI_PLAYED])
        assertEquals(12, q[QuotaSlot.AI_NEW]!! + q[QuotaSlot.AI_PLAYED]!!); assertEquals(14, q[QuotaSlot.CURATED_NEW]!! + q[QuotaSlot.AI_NEW]!!)
    }

    @Test
    fun 优先补差值最大的象限_并列未播优先() {
        val quota = policy.quota(QuotaTarget(50, 50)) // 四象限各 5
        val empty = emptyList<QuotaSlot>()
        val first = policy.preferredSlot(empty, quota, QuotaSlot.entries.toSet())!!
        assertEquals(false, first.played)
        val all = QuotaSlot.entries.toSet()
        val window = List(5) { QuotaSlot.CURATED_NEW }
        assertEquals(false, policy.preferredSlot(window, quota, all)!!.played)
    }

    @Test
    fun 可用象限配额全满时返回null() {
        val quota = policy.quota(QuotaTarget(50, 50))
        val window = List(5) { QuotaSlot.CURATED_NEW }
        assertNull(policy.preferredSlot(window, quota, setOf(QuotaSlot.CURATED_NEW)))
        // 其它象限仍有差值
        assertEquals(QuotaSlot.AI_NEW, policy.preferredSlot(window, quota, setOf(QuotaSlot.CURATED_NEW, QuotaSlot.AI_NEW)))
    }

    @Test
    fun 实际比例按窗口统计() {
        val w = List(7) { QuotaSlot.CURATED_NEW } + List(3) { QuotaSlot.AI_PLAYED }
        assertEquals(QuotaTarget(70, 30), policy.actual(w))
        assertEquals(QuotaTarget(0, 0), policy.actual(emptyList()))
    }
}