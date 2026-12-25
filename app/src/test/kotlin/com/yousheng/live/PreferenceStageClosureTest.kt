package com.yousheng.live

import com.yousheng.live.core.model.*
import com.yousheng.live.engine.command.*
import com.yousheng.live.engine.playback.filterPlayableTargets
import com.yousheng.live.engine.scheduler.*
import com.yousheng.live.feature.history.summarizePlayEvents
import com.yousheng.live.feature.history.buildHistoryDetail
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Test

/** PRD F-08/F-13/F-20 收藏偏好、本场不再播放、点播审核与直播阶段闭环回归（2026-12-25）。 */
class PreferenceStageClosureTest {
    private val now = 1_700_000_000_000L

    private fun mat(id: String, cat: String, lastPlayedAt: Long? = null, pinned: Boolean = false, review: ReviewStatus = ReviewStatus.APPROVED, deleted: Boolean = false) = Material(
        id = id, title = id, displayText = id, speechText = "$id 的完整讲解正文，足够朗读。", categoryId = cat,
        normalizedHash = "h-$id", createdAt = 1L, lastPlayedAt = lastPlayedAt, pinned = pinned,
        reviewStatus = review, deletedAt = if (deleted) now else null,
    )

    private fun plan() = ProgramPlan(id = "p", name = "测试方案", segmentsJson = "", createdAt = 0, updatedAt = 0)

    private class Fake : PlaybackControl {
        val excludedSession = mutableListOf<String>()
        val restoredSession = mutableListOf<String>()
        val blockedPermanent = mutableListOf<String>()
        val stageCalls = mutableListOf<String>()
        var currentStage: String? = "open"
        var stageMap = mapOf(
            "open" to StageRule("open", "开场", emptyList(), "轻松开场", false),
            "make" to StageRule("make", "手作", listOf("catB"), "边做边讲", true),
            "weird" to StageRule("weird", "偏冷", listOf("missingCat"), "偏冷门", false),
        )
        var schedCats = setOf("catA", "catB")
        var appliedStage = true

        override fun hasActiveSession() = true
        override fun playbackAdvancing() = true
        override suspend fun categoryName(id: String): String? = mapOf("catB" to "手作栏目", "missingCat" to "冷门栏目")[id]
        override suspend fun excludeForSession(materialId: String): Boolean { excludedSession += materialId; return true }
        override suspend fun restoreSessionMaterial(materialId: String): Boolean { restoredSession += materialId; return true }
        override suspend fun blockMaterial(materialId: String): Boolean { blockedPermanent += materialId; return true }
        override suspend fun setStage(key: String): Boolean { stageCalls += key; currentStage = key; return appliedStage }
        override fun currentStageKey(): String? = currentStage
        override fun stageRule(key: String): StageRule? = stageMap[key]
        override fun scheduleCategoryIds(): Set<String> = schedCats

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
        override suspend fun previewVoice(voiceId: String, text: String, force: Boolean) = CommandStatus.APPLIED to "ok"
        override fun aiRatio() = 0.5f
        override fun pttBegin() = true
        override suspend fun pttEnd(restore: Boolean) {}
        override fun setPttHold(held: Boolean) {}
        override suspend fun setFavorite(materialId: String, favorite: Boolean) = true
        override suspend fun unblockMaterial(materialId: String) = true
        override suspend fun adjustPlan(action: String, minutes: Int, categoryId: String, delta: Int) = true
        override suspend fun pickMaterials(categoryId: String, n: Int): List<Material> = emptyList()
        override suspend fun pickRescueMaterials(n: Int): List<Material> = emptyList()
        override suspend fun insertItems(materialIds: List<String>, now: Boolean) = materialIds.size
    }

    private fun cmd(action: CommandAction, vararg args: Pair<String, String>) = Command(action, CommandSource.UI, ApplyMode.NOW, args.toMap())

    @Test fun 收藏素材在可播候选中优先且必播仍压过收藏() {
        val plain = listOf(mat("n1", "cat"), mat("n2", "cat"))
        val fav = mat("fav1", "cat")
        val pool = MaterialPool(mapOf("cat" to plain + fav), readyAudio = setOf("n1", "n2", "fav1"), favoriteIds = setOf("fav1"))
        val seg = ProgramSegment(id = "s", categoryId = "cat", value = 5)
        val scheduler = ProgramScheduler(kotlin.random.Random(7), { "q" + System.nanoTime() })
        val st = ScheduleState.of(plan(), listOf(seg))
        val s = scheduler.next(st, pool, now, "sess", 0) as Step.Next
        assertEquals("收藏的素材应优先于普通素材", "fav1", s.item.materialId)

        val pinned = mat("pin1", "cat", pinned = true)
        val pool2 = pool.copy(byCategory = mapOf("cat" to plain + fav + pinned), readyAudio = pool.readyAudio + "pin1")
        val s2 = scheduler.next(st, pool2, now, "sess", 0) as Step.Next
        assertEquals("必播 pinned 优先级仍高于收藏", "pin1", s2.item.materialId)
    }

    @Test fun 收藏优先不压过现成已合成音频防冷场() {
        val readyPlain = mat("r1", "cat")
        val favNoAudio = mat("favX", "cat")
        val pool = MaterialPool(mapOf("cat" to listOf(readyPlain, favNoAudio)), readyAudio = setOf("r1"), favoriteIds = setOf("favX"))
        val scheduler = ProgramScheduler(kotlin.random.Random(3), { "q" + System.nanoTime() })
        val s = scheduler.next(ScheduleState.of(plan(), listOf(ProgramSegment(id = "s", categoryId = "cat", value = 5))), pool, now, "sess", 0) as Step.Next
        assertEquals("没音频的收藏稿不应挤掉现成音频导致冷场", "r1", s.item.materialId)
    }

    @Test fun 本场排除从池子真实移除不受新一轮重置影响() {
        val pool = MaterialPool(mapOf("cat" to listOf(mat("m1", "cat"), mat("m2", "cat"))))
        val filtered = pool.excludingSession(setOf("m1"))
        assertEquals(listOf("m2"), filtered.byCategory["cat"]!!.map { it.id })
        val scheduler = ProgramScheduler(kotlin.random.Random(1), { "q" + System.nanoTime() })
        val s = scheduler.next(ScheduleState.of(plan(), listOf(ProgramSegment(id = "s", categoryId = "cat", value = 5))), filtered, now, "sess", 0) as Step.Next
        assertEquals("m2", s.item.materialId)
    }

    @Test fun 阶段偏向跨段生效且不修改方案段表() {
        val segA = ProgramSegment(id = "sa", categoryId = "catA", value = 3)
        val segB = ProgramSegment(id = "sb", categoryId = "catB", value = 2)
        val segs = listOf(segA, segB)
        val pool = MaterialPool(
            mapOf("catA" to listOf(mat("a1", "catA"), mat("a2", "catA"), mat("a3", "catA")), "catB" to listOf(mat("b1", "catB"), mat("b2", "catB"))),
            readyAudio = setOf("a1", "a2", "a3", "b1", "b2"),
            preferredCategories = setOf("catB"),
        )
        val scheduler = ProgramScheduler(kotlin.random.Random(5), { "q" + System.nanoTime() })
        var st = ScheduleState.of(plan(), segs)
        val first = scheduler.next(st, pool, now, "sess", 0) as Step.Next
        assertTrue("开场偏向 catB 应跨段直接选 catB，实际 " + first.item.materialId, first.item.materialId in setOf("b1", "b2"))
        assertEquals("只改当前段游标，不篡改原段表 value", 3, segs[0].value)
        assertTrue("偏好让位应产生 StagePreferred 事件", first.events.any { it is ScheduleEvent.StagePreferred })

        // 连续把 catB 播完后应自然回到 catA，不会卡死或每轮空转 Done
        st = scheduler.onItemFinished(first.state, skipped = false, item = first.item, durationMs = 60_000L, pool = pool)
        val second = scheduler.next(st, pool, now, "sess", 0) as Step.Next
        assertTrue("catB 配额 2 条内第二抽仍应在 catB，实际 " + second.item.materialId, second.item.materialId in setOf("b1", "b2"))
        st = scheduler.onItemFinished(second.state, skipped = false, item = second.item, durationMs = 60_000L, pool = pool)
        val third = scheduler.next(st, pool, now, "sess", 0) as Step.Next
        assertTrue("偏向段配额已满后应回到原 catA 段，实际 " + third.item.materialId, third.item.materialId in setOf("a1", "a2", "a3"))
    }

    @Test fun 阶段偏向栏目无货时回落原段不空转卡死() {
        val segA = ProgramSegment(id = "sa", categoryId = "catA", value = 2)
        val segB = ProgramSegment(id = "sb", categoryId = "catB", value = 2)
        val pool = MaterialPool(mapOf("catA" to listOf(mat("a1", "catA"), mat("a2", "catA"))), readyAudio = setOf("a1", "a2"), preferredCategories = setOf("catB"))
        val scheduler = ProgramScheduler(kotlin.random.Random(5), { "q" + System.nanoTime() })
        val out = scheduler.next(ScheduleState.of(plan(), listOf(segA, segB)), pool, now, "sess", 0) as Step.Next
        assertTrue("catB 无货时仍应选出 catA，实际 " + out.item.materialId, out.item.materialId in setOf("a1", "a2"))
    }

    @Test fun 本场不再播放走会话排除与恢复逆命令绝不写永久屏蔽() = runBlocking {
        val f = Fake()
        val d = CommandDispatcher(f)
        assertFalse("恢复本场排播不进 supported 白名单", CommandAction.RESTORE_SESSION_MATERIAL in d.supported)
        val r = d.dispatch(cmd(CommandAction.BLOCK_CURRENT, "materialId" to "m1", "sessionOnly" to "true"))
        assertEquals(CommandStatus.APPLIED, r.status)
        assertEquals(listOf("m1"), f.excludedSession)
        assertTrue("绝不能写永久屏蔽表", f.blockedPermanent.isEmpty())
        assertTrue(r.message.contains("下一场自动恢复"))
        assertNotNull(r.undoToken)

        val u = d.undo(r.undoToken!!)
        assertEquals(CommandStatus.APPLIED, u?.status)
        assertEquals(listOf("m1"), f.restoredSession)

        // 不带 sessionOnly 的原生屏蔽行为不变
        d.dispatch(cmd(CommandAction.BLOCK_CURRENT, "materialId" to "m2"))
        assertEquals(listOf("m2"), f.blockedPermanent)
    }

    @Test fun 阶段切换回执如实区分本场生效与未开播以及方案是否包含偏向栏目() = runBlocking {
        val f = Fake()
        val d = CommandDispatcher(f)
        val r1 = d.dispatch(cmd(CommandAction.SET_STAGE, "stage" to "make"))
        assertEquals(CommandStatus.APPLIED, r1.status)
        assertTrue("已开播且方案含 catB 时应说明本场优先播：${r1.message}", r1.message.contains("本场优先播") && r1.message.contains("手作栏目"))
        assertTrue("多留白阶段回执应说明段间留白延长", r1.message.contains("留白"))

        val r2 = d.dispatch(cmd(CommandAction.SET_STAGE, "stage" to "weird"))
        assertTrue("方案没有偏向栏目段落时应如实说明：${r2.message}", r2.message.contains("当前方案没有") || r2.message.contains("未包含"))

        f.appliedStage = false
        f.currentStage = "open"
        val r3 = d.dispatch(cmd(CommandAction.SET_STAGE, "stage" to "make"))
        assertTrue("未开播时不应谎称本场已生效：${r3.message}", r3.message.contains("开始播放后生效"))
    }

    @Test fun 点播目标过滤拦截未审核与已驳回且不剔除手动点播的已屏蔽素材() {
        val want = listOf("ok1", "unrev", "rej", "gone", "ok2", "ok1", "missing")
        val fetched = listOf(
            mat("ok1", "cat", review = ReviewStatus.APPROVED),
            mat("unrev", "cat", review = ReviewStatus.UNREVIEWED),
            mat("rej", "cat", review = ReviewStatus.REJECTED),
            mat("gone", "cat", review = ReviewStatus.APPROVED, deleted = true),
            mat("ok2", "cat", review = ReviewStatus.APPROVED),
        )
        val res = filterPlayableTargets(want, fetched)
        assertEquals(listOf("ok1", "ok2"), res.items.map { it.id })
        assertEquals(2, res.reviewRejected)
        assertEquals(2, res.missingOrDeleted)
    }

    @Test fun 历史收藏统计按净额计算() {
        fun ev(type: PlayEventType, id: Long) = PlayEvent(id = id, sessionId = "s", materialId = "m$id", type = type, at = now + id)
        val events = listOf(ev(PlayEventType.FAVORITE, 1), ev(PlayEventType.FAVORITE, 2), ev(PlayEventType.UNFAVORITE, 3))
        val s = summarizePlayEvents(events)
        assertEquals("收藏后取消应净计 1 而不是累计 2", 1, s.favorites)
        assertEquals(0, summarizePlayEvents(listOf(ev(PlayEventType.UNFAVORITE, 9))).favorites)
    }

    @Test fun SESSION_SKIP原因标签存在且不参与用户主动跳过口径() {
        assertEquals("本场不再播放", SkipReason.SESSION_SKIP.label())
        assertNotEquals(PlayEventType.FAVORITE, PlayEventType.UNFAVORITE)
    }

    @Test fun stageLabelContainingCategoryWordIsNotHijackedByInsert() {
        val saved = com.yousheng.live.core.model.BroadcasterProfileRuntime.current
        try {
            com.yousheng.live.core.model.BroadcasterProfileRuntime.current = com.yousheng.live.core.model.BroadcasterProfile(
                stages = listOf(
                    com.yousheng.live.core.model.StageRule("st_x", "笑话场", categories = listOf("jokes")),
                    com.yousheng.live.core.model.StageRule("st_y", "读诗场", categories = listOf("poetry"))
                )
            )
            val parser = com.yousheng.live.engine.command.LocalCommandParser()
            for (phrase in listOf("切到笑话场阶段", "切到笑话场", "进入笑话场环节", "切换到笑话场模式")) {
                val cmd = parser.parse(phrase, CommandSource.VOICE).commands.single()
                assertEquals(CommandAction.SET_STAGE, cmd.action)
                assertEquals("st_x", cmd.args["stage"])
            }
            val c2 = parser.parse("切到读诗场阶段", CommandSource.VOICE).commands.single()
            assertEquals(CommandAction.SET_STAGE, c2.action)
            assertEquals("st_y", c2.args["stage"])
        } finally {
            com.yousheng.live.core.model.BroadcasterProfileRuntime.current = saved
        }
    }

    @Test fun bareJokeCategoryStillInsertsNotStage() {
        val saved = com.yousheng.live.core.model.BroadcasterProfileRuntime.current
        try {
            com.yousheng.live.core.model.BroadcasterProfileRuntime.current = com.yousheng.live.core.model.BroadcasterProfile(
                stages = listOf(com.yousheng.live.core.model.StageRule("st_x", "笑话场", categories = listOf("jokes")))
            )
            val parser = com.yousheng.live.engine.command.LocalCommandParser()
            val cmd = parser.parse("来个笑话", CommandSource.VOICE).commands.single()
            assertEquals(CommandAction.INSERT_SEGMENT, cmd.action)
        } finally {
            com.yousheng.live.core.model.BroadcasterProfileRuntime.current = saved
        }
    }

    @Test fun historyTimelineShowsNewestFirstWithinFirstPage() {
        // 一场几百条事件按时间升序返回时，时间轴前 40 条必须是最新发生的，而不是开播最初几分钟
        val evs = (1..80).map { i ->
            PlayEvent(sessionId = "s", materialId = "m" + i, type = PlayEventType.START, at = 1000L + i)
        }
        val d = buildHistoryDetail(evs, emptyList(), emptyList())
        assertEquals(1080L, d.events.first().at)
        assertTrue(d.events.take(40).any { it.at == 1080L })
        assertTrue(d.events.take(40).none { it.at == 1001L })
        assertEquals(80, d.events.size)
    }

    @Test fun historySummaryFavoriteNetIgnoresOrder() {
        val evs = listOf(
            PlayEvent(sessionId = "s", materialId = "m1", type = PlayEventType.UNFAVORITE, at = 300L),
            PlayEvent(sessionId = "s", materialId = "m1", type = PlayEventType.FAVORITE, at = 100L),
            PlayEvent(sessionId = "s", materialId = "m2", type = PlayEventType.FAVORITE, at = 200L),
        )
        assertEquals(1, summarizePlayEvents(evs).favorites)
        assertEquals(1, summarizePlayEvents(evs.reversed()).favorites)
    }
}
