package com.yousheng.live.engine.playback

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 播讲推进与按需合成的代次守卫（从 PlaybackService 抽出的纯逻辑，供 JVM 单测直接驱动）。
 *
 * 约束两条真机事故根因：
 * 1. advanceMutex 只包「检查可推进 → 消费 AFTER_ITEM → 选条 → 占位 currentItem」，绝不跨 TTS 按需合成持有；
 * 2. 被跳过/打断条目的在途合成协程必须立即取消，且即便外部不可取消 IO（如云端 HTTP）晚返回，也不能靠「currentItem 为空就顶上」复活已作废条目。
 */
class PlayAdvanceGuard {
    private val gen = AtomicInteger(0)

    fun currentGen(): Int = gen.get()

    fun shouldSelect(sessionActive: Boolean, phaseIsPlaying: Boolean, currentItemId: String?): Boolean =
        sessionActive && phaseIsPlaying && currentItemId == null

    fun canPlay(expectedItemId: String, currentItemId: String?, expectedGen: Int, coroutineActive: Boolean): Boolean =
        coroutineActive && currentItemId == expectedItemId && gen.get() == expectedGen

    fun canStartSpeech(expectedItemId: String, currentItemId: String?, expectedGen: Int, coroutineActive: Boolean): Boolean =
        canPlay(expectedItemId, currentItemId, expectedGen, coroutineActive)

    /** 条目结束/会话结束时调用：作废旧代次，使所有迟到的 startSpeech / 重试直接失效。 */
    fun invalidate() {
        gen.incrementAndGet()
    }

    /**
     * 在同一把推进锁内完成「复查可推进 → 消费 AFTER_ITEM → 复查 → 选条 → 再复查 → 递增代次并占位」，返回选中项与代次。
     * 选条前与选条后都复查，防 drainBoundary/choose 内挂起期间用户按了暂停、切了只听音乐或别路推进已占位。
     */
    suspend fun <T> selectAndClaim(
        mutex: Mutex,
        sessionActive: () -> Boolean,
        phaseIsPlaying: () -> Boolean,
        currentItemId: () -> String?,
        drainBoundary: suspend () -> Unit,
        choose: suspend () -> T?,
        claimItem: (T, Int) -> Unit,
    ): Pair<T, Int>? = mutex.withLock {
        if (!shouldSelect(sessionActive(), phaseIsPlaying(), currentItemId())) return@withLock null
        drainBoundary()
        if (!shouldSelect(sessionActive(), phaseIsPlaying(), currentItemId())) return@withLock null
        val chosen = choose() ?: return@withLock null
        if (!shouldSelect(sessionActive(), phaseIsPlaying(), currentItemId())) return@withLock null
        val g = gen.incrementAndGet()
        claimItem(chosen, g)
        chosen to g
    }
}
