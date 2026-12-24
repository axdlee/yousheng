package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsFaultPolicyTest {
    @Test
    fun 冷却逐级升级_封顶10分钟() {
        assertEquals(45_000L, TtsFaultPolicy.cooldownMs(1))
        assertEquals(120_000L, TtsFaultPolicy.cooldownMs(2))
        assertEquals(300_000L, TtsFaultPolicy.cooldownMs(3))
        assertEquals(600_000L, TtsFaultPolicy.cooldownMs(4))
        assertEquals(600_000L, TtsFaultPolicy.cooldownMs(9))
        // 非法计数兜底为第一档
        assertEquals(45_000L, TtsFaultPolicy.cooldownMs(0))
    }

    @Test
    fun 内存不足直接5分钟起_且认得出各种文案() {
        assertEquals(300_000L, TtsFaultPolicy.cooldownMs(1, oom = true))
        assertEquals(300_000L, TtsFaultPolicy.cooldownMs(2, oom = true))
        assertEquals(600_000L, TtsFaultPolicy.cooldownMs(4, oom = true))
        assertTrue(TtsFaultPolicy.isOom("java.lang.OutOfMemoryError: ..."))
        assertTrue(TtsFaultPolicy.isOom("std::bad_alloc"))
        assertTrue(TtsFaultPolicy.isOom("可用内存不足（剩 800 MB）"))
        assertTrue(TtsFaultPolicy.isOom("Failed to allocate 1.2 GB"))
        assertFalse(TtsFaultPolicy.isOom("模型文件缺失"))
        assertFalse(TtsFaultPolicy.isOom(null))
    }

    @Test
    fun MOSS加载门槛_2200MiB() {
        assertTrue(TtsFaultPolicy.enoughForMoss(TtsFaultPolicy.MOSS_MIN_AVAIL_BYTES))
        assertFalse(TtsFaultPolicy.enoughForMoss(TtsFaultPolicy.MOSS_MIN_AVAIL_BYTES - 1))
    }

    @Test
    fun 连续失败按引擎分别计数_成功清零() {
        val t = TtsFaultTracker()
        assertEquals(45_000L, t.recordFailure("zipvoice", "boom"))
        assertEquals(120_000L, t.recordFailure("zipvoice", "boom"))
        assertEquals(2, t.consecutive("zipvoice"))
        assertEquals(0, t.consecutive("moss-nano"))
        assertEquals(45_000L, t.recordFailure("moss-nano", "boom"))
        assertEquals(1, t.consecutive("moss-nano"))
        // OOM 的文案直接 5 分钟起
        assertEquals(300_000L, t.recordFailure("matcha-baker", "std::bad_alloc"))
        t.recordSuccess("zipvoice")
        assertEquals(0, t.consecutive("zipvoice"))
        assertEquals(45_000L, t.recordFailure("zipvoice", "boom"))
        t.reset()
        assertEquals(0, t.consecutive("moss-nano"))
    }
}
