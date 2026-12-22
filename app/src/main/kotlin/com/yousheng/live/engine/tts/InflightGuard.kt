package com.yousheng.live.engine.tts


/**
 * 「在途合成」守卫。ZipVoice / Matcha 直接调 sherpa 对象，没有 Suxin / MOSS 那样的原生串行锁：
 * release() 撞上试听或预合成，就是对正在生成的对象 free()（use-after-free）。
 * [enter] 先登记再读实例、[quiesce] 先摘实例再等在途退出，两者共用一把锁，所以合成拿不到已释放的对象。
 */
internal class InflightGuard {
    private val lock = Any()
    private var count = 0

    fun <T> enter(block: () -> T): T {
        synchronized(lock) { count++ }
        try {
            return block()
        } finally {
            synchronized(lock) { count--; (lock as java.lang.Object).notifyAll() }
        }
    }

    /**
     * 释放用：[detach] 在锁内把实例摘掉并返回旧实例（之后的合成直接报「未加载」），[cancel] 让在途合成尽快退出原生调用，
     * 最多等 [maxMs]；到点无论在途与否都返回旧实例，由调用方 free。
     */
    fun <T> quiesce(maxMs: Long, cancel: () -> Unit, detach: () -> T?): T? {
        val old = synchronized(lock) { detach() }
        cancel()
        val deadline = System.nanoTime() + maxMs * 1_000_000
        while (true) {
            val idle = synchronized(lock) { if (count == 0) true else { (lock as java.lang.Object).wait(20); false } }
            if (idle || System.nanoTime() >= deadline) return old
        }
    }
}
