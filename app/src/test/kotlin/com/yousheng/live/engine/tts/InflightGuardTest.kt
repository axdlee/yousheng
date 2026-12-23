package com.yousheng.live.engine.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class InflightGuardTest {
    @Test fun 释放先摘实例并等在途退出() {
        val g = InflightGuard()
        val entered = CountDownLatch(1); val finish = CountDownLatch(1)
        val worker = thread { g.enter { entered.countDown(); finish.await(5, TimeUnit.SECONDS) } }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val cancelled = AtomicBoolean(false)
        val returned = AtomicBoolean(false)
        val old = Any()
        val releaser = thread { g.quiesce<Any>(5_000, { cancelled.set(true) }) { old }.also { returned.set(true) } }
        Thread.sleep(150)
        assertTrue("取消要先发出", cancelled.get())
        assertFalse("在途没退出时释放不能返回", returned.get())
        finish.countDown()
        worker.join(5_000); releaser.join(5_000)
        assertTrue(returned.get())
    }

    @Test fun 在途超过上限时不交出旧实例_告知调用方_计数最终归零() {
        val g = InflightGuard()
        val entered = CountDownLatch(1); val finish = CountDownLatch(1)
        val worker = thread { g.enter { entered.countDown(); finish.await(5, TimeUnit.SECONDS) } }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val t0 = System.nanoTime()
        val old = "obj"
        val stuck = java.util.concurrent.atomic.AtomicReference<String?>(null)
        assertEquals("到点仍在途：旧实例不能交给调用方 free", null, g.quiesce<String>(200, {}, { stuck.set(it) }) { old })
        assertTrue("到点才返回", System.nanoTime() - t0 >= 150_000_000L)
        assertEquals("要把没释放的旧实例告知调用方", old, stuck.get())
        assertFalse("在途没退出时不能当成空闲", g.awaitIdle(20))
        finish.countDown(); worker.join(5_000)
        // 在途退出后计数归零：再释放立即返回，等在途也立即返回
        assertEquals(null, g.quiesce<String>(1_000, {}) { null })
        assertTrue(g.awaitIdle(1_000))
    }
}
