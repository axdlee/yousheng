package com.yousheng.live.engine.playback

import com.yousheng.live.core.model.*
import com.yousheng.live.engine.command.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.*
import org.junit.Test

/** 推进与 AFTER_ITEM 边界闭环：慢合成不阻塞跳过、间隙跳过也消费排队指令、可撤销保留到真正推进前。 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayAdvanceGuardTest {

    private class Fake : PlaybackControl {
        var advancing = true
        var session = true
        val insertedBatches = mutableListOf<List<String>>()
        var ownMaterials = mutableMapOf<String, MutableList<Material>>()
        var typedMaterials = mutableMapOf<String, List<Material>>()
        var genericRescuePool = mutableListOf<Material>()

        override fun hasActiveSession() = session
        override fun playbackAdvancing() = advancing && session
        override suspend fun categoryName(id: String): String? = mapOf("jokes" to "笑话", "poetry" to "诗词")[id]
        override suspend fun pickMaterials(categoryId: String, n: Int): List<Material> = ownMaterials[categoryId].orEmpty().take(n)
        override suspend fun pickTypedRescue(categoryId: String, n: Int): List<Material> = typedMaterials[categoryId].orEmpty().take(n)
        override suspend fun pickRescueMaterials(n: Int): List<Material> = genericRescuePool.take(n)
        override suspend fun insertItems(materialIds: List<String>, now: Boolean): Int = insertItemsWithIds(materialIds, now).first
        val pendingInsertIds = mutableListOf<String>()
        override suspend fun insertItemsWithIds(materialIds: List<String>, now: Boolean): Pair<Int, List<String>> {
            insertedBatches += materialIds
            pendingInsertIds += materialIds
            return materialIds.size to materialIds.mapIndexed { i, _ -> "q-" + (insertedBatches.sumOf { it.size }) + "-" + i }
        }

        override suspend fun findPlan(query: String) = null
        override suspend fun findVoice(query: String): VoiceProfile? = null
        override suspend fun findVoiceByTags(gender: String?, tag: String?): VoiceProfile? = null
        override fun currentMaterialId(): String? = "cur"
        override fun volume(channel: VolumeChannel) = 0.8f
        override suspend fun pause() {}
        override suspend fun resume() {}
        override suspend fun skip() {}
        override suspend fun setPlan(id: String) {}
        override suspend fun setVoice(id: String) = "ok"
        override fun setVolume(channel: VolumeChannel, value: Float) {}
        override suspend fun musicOnly(minutes: Int) = true
        override suspend fun silence(minutes: Int) = true
        override suspend fun takeover() = true
        override suspend fun stop() {}
        override fun setAutogen(enabled: Boolean) = true
        override suspend fun refresh(mode: GenerationMode, categoryId: String?, theme: String?, count: Int) = true
        override suspend fun cancelRefresh() = true
        override fun setAiRatio(value: Float) = true
        override fun stageRule(key: String): StageRule? = null
        override suspend fun setStage(key: String) = true
        override suspend fun previewVoice(voiceId: String, text: String, force: Boolean) = CommandStatus.APPLIED to "ok"
        override fun aiRatio() = 0.5f
        override fun pttBegin() = true
        override suspend fun pttEnd(restore: Boolean) {}
        override fun setPttHold(held: Boolean) {}
        override suspend fun setFavorite(materialId: String, favorite: Boolean) = true
        override suspend fun blockMaterial(materialId: String) = true
        override suspend fun unblockMaterial(materialId: String) = true
        override suspend fun adjustPlan(action: String, minutes: Int, categoryId: String, delta: Int) = true
    }

    private fun mat(id: String, cat: String) = Material(
        id = id, title = id, displayText = "正文", speechText = "正文",
        categoryId = cat, normalizedHash = "h-" + id, createdAt = 1L,
    )

    private fun cmd(action: CommandAction, args: Map<String, String> = emptyMap(), mode: ApplyMode = ApplyMode.NOW) =
        Command(action, CommandSource.UI, mode, args)

    @Test fun skipDuringSlowSynthesisAdvancesImmediatelyWithoutWaitingOrLockDrop() = runTest {
        val guard = PlayAdvanceGuard()
        val mutex = Mutex()
        var currentItemId: String? = null
        var phase = SessionState.PLAYING
        val started = mutableListOf<String>()
        val spoke = mutableListOf<String>()
        var playJob: Job? = null
        var next = 0

        // 模拟锁外启动的按需合成：原生/HTTP 层不响应取消（NonCancellable），只有 playGen 代次能拦住它事后起播
        fun launchPlay(itemId: String, pg: Int) {
            playJob = launch {
                withContext(NonCancellable) { delay(600_000L) }
                if (guard.canStartSpeech(itemId, currentItemId, pg, true)) spoke += itemId
            }
        }
        val advance: suspend () -> Unit = {
            val picked = guard.selectAndClaim(
                mutex, { true }, { phase == SessionState.PLAYING }, { currentItemId },
                drainBoundary = {},
                choose = {
                    next++
                    val id = "m" + next
                    started += id
                    id
                },
                claimItem = { item, _ -> currentItemId = item },
            )
            if (picked != null) {
                playJob?.cancel()
                launchPlay(picked.first, picked.second)
            }
        }

        advance()
        runCurrent()
        assertEquals(listOf("m1"), started)
        assertEquals("m1", currentItemId)

        // 合成还在跑（600s 远未到）：用户跳过——旧实现 advanceMutex 被合成占着，这里会被吞掉
        currentItemId = null
        guard.invalidate()
        val oldJob = playJob
        advance()
        runCurrent()
        assertEquals("跳过后必须立刻开始下一条选条，而不是等被跳过条目的 600s 慢合成", listOf("m1", "m2"), started)
        assertEquals("m2", currentItemId)
        oldJob?.cancel()

        // 即便被跳过的 m1 在 NonCancellable 里最终跑完，也不能复活起播
        advanceTimeBy(600_100L)
        runCurrent()
        assertFalse("已跳过的 m1 绝不能复活起播", "m1" in spoke)
    }

    @Test fun advanceWhileCurrentItemPresentNeitherSelectsNorDrainsBoundary() = runTest {
        val guard = PlayAdvanceGuard()
        var drainCount = 0
        var chooseCount = 0
        val picked = guard.selectAndClaim(
            Mutex(), { true }, { true }, { "m1" },
            drainBoundary = { drainCount++ },
            choose = { chooseCount++; "m2" },
            claimItem = { _, _ -> },
        )
        assertNull(picked)
        assertEquals("条目还在播（或已被另一次推进占位）时，绝不能提前消费 AFTER_ITEM", 0, drainCount)
        assertEquals(0, chooseCount)
    }

    @Test fun phaseChangedDuringChooseDoesNotClaimOrStartPlay() = runTest {
        val guard = PlayAdvanceGuard()
        var phase = SessionState.PLAYING
        var currentItemId: String? = null
        var claimed = 0
        val job = launch {
            val r = guard.selectAndClaim(
                Mutex(), { true }, { phase == SessionState.PLAYING }, { currentItemId },
                drainBoundary = {},
                choose = {
                    // 选条读库挂起期间用户切了「只听音乐」或「暂停」
                    phase = SessionState.MUSIC_ONLY
                    currentItemId = "music-1"
                    "m2"
                },
                claimItem = { _, _ -> claimed++ },
            )
            assertNull(r)
        }
        job.join()
        assertEquals("选条期间状态被并发修改时不得覆盖占位", 0, claimed)
        assertEquals("music-1", currentItemId)
        assertFalse(guard.shouldSelect(true, phase == SessionState.PLAYING, currentItemId))
        assertTrue(guard.shouldSelect(true, true, null))
        assertFalse(guard.shouldSelect(true, false, null))
        assertFalse(guard.shouldSelect(false, true, null))
    }

    @Test fun afterItemDrainedBeforeSelectSoInsertWinsOverNormalSchedule() = runTest {
        val f = Fake()
        f.ownMaterials["jokes"] = mutableListOf(mat("j1", "jokes"), mat("j2", "jokes"))
        val d = CommandDispatcher(f)
        val q = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "2"), ApplyMode.AFTER_ITEM))
        assertEquals(CommandStatus.QUEUED, q.status)

        // 模拟 PlaybackService 推进：currentItem 已置空（自然播完或跳过），选条临界区内先 drain afterItem 再取 pendingInserts
        val guard = PlayAdvanceGuard()
        val mutex = Mutex()
        val results = mutableListOf<CommandResult>()
        val played = mutableListOf<String>()
        var scheduleNext = 0

        suspend fun stepAdvance(): String? {
            var localChosen: String? = null
            val picked = guard.selectAndClaim(
                mutex, { f.session }, { true }, { null },
                drainBoundary = { results += d.onItemBoundary() },
                choose = { f.pendingInsertIds.removeFirstOrNull() ?: ("poem-" + (++scheduleNext)) },
                claimItem = { item, _ -> localChosen = item; played += item },
            )
            return localChosen
        }

        val p1 = stepAdvance()
        assertEquals("边界消费后排队的笑话必须紧接成为下一条，不能先播普通下一条", "j1", p1)
        assertTrue("插队结果必须对外发出（含可撤销 token 与 APPLIED 状态）", results.any { it.status == CommandStatus.APPLIED })
        assertEquals(listOf(listOf("j1", "j2")), f.insertedBatches)

        val p2 = stepAdvance()
        val p3 = stepAdvance()
        assertEquals("j2", p2)
        assertEquals("插播全部播完后回到正常调度", "poem-1", p3)
        assertEquals(listOf("j1", "j2", "poem-1"), played)
    }

    @Test fun queuedAfterItemUndoDuringGapPreventsExecutionAtBoundary() = runTest {
        val f = Fake()
        f.ownMaterials["jokes"] = mutableListOf(mat("j1", "jokes"))
        val d = CommandDispatcher(f)
        val q = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "1"), ApplyMode.AFTER_ITEM))
        assertEquals(CommandStatus.QUEUED, q.status)

        // 间隙期间撤销：排队尚未消费，直接移除，不执行、也不报错
        val undoRes = d.undo(q.undoToken!!)
        assertNotNull(undoRes)
        assertEquals(CommandStatus.APPLIED, undoRes!!.status)
        assertTrue(undoRes.message.contains("已取消排队"))

        val guard = PlayAdvanceGuard()
        val results = mutableListOf<CommandResult>()
        val picked = guard.selectAndClaim(
            Mutex(), { f.session }, { true }, { null },
            drainBoundary = { results += d.onItemBoundary() },
            choose = { "poem-normal" },
            claimItem = { _, _ -> },
        )
        assertNotNull(picked)
        assertTrue(results.isEmpty())
        assertTrue(f.insertedBatches.isEmpty())
    }

    @Test fun outOfStockAfterItemInsertAtGapReportsHonestFailureAndNeverImpersonates() = runTest {
        val f = Fake()
        // 库里没有笑话栏目库存，但泛素材池里有诗：绝不能拿诗冒充笑话
        f.ownMaterials["jokes"] = mutableListOf()
        f.genericRescuePool = mutableListOf(mat("poem-x", "poetry"))
        val d = CommandDispatcher(f)
        val q = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "2"), ApplyMode.AFTER_ITEM))
        assertEquals(CommandStatus.QUEUED, q.status)

        val guard = PlayAdvanceGuard()
        val results = mutableListOf<CommandResult>()
        var chosen: String? = null
        guard.selectAndClaim(
            Mutex(), { f.session }, { true }, { null },
            drainBoundary = { results += d.onItemBoundary() },
            choose = { "poem-next" },
            claimItem = { item, _ -> chosen = item },
        )
        assertEquals("poem-next", chosen)
        assertTrue(f.insertedBatches.isEmpty())
        assertEquals(1, results.size)
        assertEquals(CommandStatus.FAILED, results[0].status)
        assertTrue(results[0].message.contains("没有拿其它主题冒充"))
    }
}
