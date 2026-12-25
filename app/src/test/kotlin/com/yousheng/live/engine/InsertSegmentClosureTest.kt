package com.yousheng.live.engine

import com.yousheng.live.core.model.*
import com.yousheng.live.engine.command.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** PRD F-19/F-20 插播闭环：「讲几个冷笑话」解析、边界前可撤销、入队后可撤回、点名笑话绝不拿读诗冒充、条数不足如实说明。 */
class InsertSegmentClosureTest {

    private class Fake : PlaybackControl {
        var advancing = true
        var session = true
        val queuedInOrder = LinkedHashMap<String, List<String>>()
        private val queueCounter = mutableMapOf<String, Int>()
        val removed = mutableListOf<String>()
        var removeSucceeds = true
        var ownMaterials = mutableMapOf<String, MutableList<Material>>()
        var typedMaterials = mutableMapOf<String, List<Material>>()
        var genericRescuePool = mutableListOf<Material>()

        override fun hasActiveSession() = session
        override fun playbackAdvancing() = advancing && session
        override suspend fun categoryName(id: String): String? = mapOf("jokes" to "笑话", "riddles" to "谜语", "warm" to "寄语", "poetry" to "诗词")[id]
        override suspend fun pickMaterials(categoryId: String, n: Int): List<Material> = ownMaterials[categoryId].orEmpty().take(n)
        override suspend fun pickTypedRescue(categoryId: String, n: Int): List<Material> = typedMaterials[categoryId].orEmpty().take(n)
        override suspend fun pickRescueMaterials(n: Int): List<Material> = genericRescuePool.take(n)
        override suspend fun removeQueueItem(itemId: String): Boolean {
            if (!removeSucceeds) return false
            removed += itemId
            return true
        }
        override suspend fun insertItems(materialIds: List<String>, now: Boolean): Int = materialIds.size
        override suspend fun insertItemsWithIds(materialIds: List<String>, now: Boolean): Pair<Int, List<String>> {
            if (!session) return 0 to emptyList()
            // 模拟 PlaybackService：每次入队生成独立 QueueItem.id（即便 materialId 相同也不撞键）
            val seq = (queueCounter["n"] ?: 0) + 1
            queueCounter["n"] = seq
            val qids = materialIds.mapIndexed { i, _ -> "q-$seq-$i" }
            materialIds.forEachIndexed { i, _ -> queuedInOrder[qids[i]] = listOf(materialIds[i]) }
            return materialIds.size to qids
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
        categoryId = cat, normalizedHash = "h-$id", createdAt = 1L,
    )

    private fun cmd(action: CommandAction, args: Map<String, String> = emptyMap(), mode: ApplyMode = ApplyMode.NOW) =
        Command(action, CommandSource.UI, mode, args)

    @Test fun PRD原例_讲几个冷笑话解析为插播3条笑话() {
        val p = LocalCommandParser()
        for (s in listOf("讲几个冷笑话", "讲几个笑话")) {
            val c = p.parse(s, CommandSource.VOICE).commands.singleOrNull()
            assertNotNull("$s 应解析成功，实际 $p", c)
            assertEquals(CommandAction.INSERT_SEGMENT, c!!.action)
            assertEquals("jokes", c.args["categoryId"])
            assertEquals("3", c.args["count"])
            assertEquals(ApplyMode.AFTER_ITEM, c.applyMode)
            assertNull("点名笑话不应带泛救场标记", c.args["rescue"])
        }
    }

    @Test fun 泛救场与点名笑话解析区分() {
        val p = LocalCommandParser()
        val r = p.parse("救场一下", CommandSource.VOICE).commands.single()
        assertEquals("true", r.args["rescue"])
        val cold = p.parse("冷场了", CommandSource.VOICE).commands.single()
        assertEquals("true", cold.args["rescue"])
        val named = p.parse("说个笑话", CommandSource.VOICE).commands.single()
        assertEquals("jokes", named.args["categoryId"])
        assertNull(named.args["rescue"])
    }

    @Test fun 排队中的插播与切方案在边界前可撤销() = runBlocking {
        val f = Fake()
        val d = CommandDispatcher(f)
        val q = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "3"), ApplyMode.AFTER_ITEM))
        assertEquals(CommandStatus.QUEUED, q.status)
        assertNotNull("PRD 要求插播可撤销，QUEUED 也必须有 undoToken", q.undoToken)
        assertTrue(q.message.contains("可撤销"))
        val u = d.undo(q.undoToken!!)
        assertEquals(CommandStatus.APPLIED, u?.status)
        assertTrue(u!!.message.contains("已取消排队"))
        assertTrue(d.onItemBoundary().isEmpty())
        assertTrue(f.queuedInOrder.isEmpty())
        // 不能撤第二次
        assertNull(d.undo(q.undoToken))
    }

    @Test fun 入队后的插播可撤回未播条目() = runBlocking {
        val f = Fake()
        f.ownMaterials["jokes"] = mutableListOf(mat("j1", "jokes"), mat("j2", "jokes"), mat("j3", "jokes"))
        val d = CommandDispatcher(f)
        val r = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "3"), ApplyMode.NOW))
        assertEquals(CommandStatus.APPLIED, r.status)
        assertNotNull(r.undoToken)
        assertTrue(r.message.contains("已排在当前内容之后插播：3 条"))
        val u = d.undo(r.undoToken!!)
        assertEquals(CommandStatus.APPLIED, u?.status)
        assertEquals(3, f.removed.size)
        assertTrue(u!!.message.contains("已撤回插播"))
        // 撤销本身不生成新的撤销键
        assertNull(u.undoToken)
    }

    @Test fun 插播已开始播或已结束时撤销如实回报不谎报() = runBlocking {
        val f = Fake()
        f.ownMaterials["jokes"] = mutableListOf(mat("j1", "jokes"))
        val d = CommandDispatcher(f)
        val r = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "1")))
        f.removeSucceeds = false
        val u = d.undo(r.undoToken!!)
        assertEquals(CommandStatus.FAILED, u?.status)
        assertTrue(u!!.message.contains("下一条"))
    }

    @Test fun 点名冷笑话缺货时绝不拿读诗或其它主题冒充() = runBlocking {
        val f = Fake()
        // 库里有读诗/夜话，但 jokes 与 typedRescue 都为空
        f.genericRescuePool = mutableListOf(mat("poem1", "cat-poem"))
        val d = CommandDispatcher(f)
        val r = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "3"), ApplyMode.AFTER_ITEM))
        // 开播中 AFTER_ITEM 先排队，边界消费时执行
        assertEquals(CommandStatus.QUEUED, r.status)
        val boundary = d.onItemBoundary()
        assertEquals(1, boundary.size)
        assertEquals(CommandStatus.FAILED, boundary[0].status)
        assertTrue("回执应说明缺货与出路：${boundary[0].message}", boundary[0].message.contains("素材") && boundary[0].message.contains("冒充"))
        assertTrue(f.queuedInOrder.isEmpty())
        // 立即插播同样拒绝冒充
        val now = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "3", "when" to "now")))
        assertEquals(CommandStatus.FAILED, now.status)
        assertTrue(f.queuedInOrder.isEmpty())
    }

    @Test fun 点名冷笑话可从近义栏目补缺() = runBlocking {
        val f = Fake()
        f.typedMaterials["jokes"] = listOf(mat("t1", "cat-daily-laugh"), mat("t2", "cat-daily-laugh"))
        val d = CommandDispatcher(f)
        val r = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "3", "when" to "now")))
        assertEquals(CommandStatus.APPLIED, r.status)
        assertEquals(2, f.queuedInOrder.size)
        assertTrue("应提示实际可播条数、不拿其它主题凑数：${r.message}", r.message.contains("没拿其它主题凑数"))
    }

    @Test fun 泛救场允许跨栏目兜底且回执坦白说明() = runBlocking {
        val f = Fake()
        f.genericRescuePool = mutableListOf(mat("rescue-poem", "cat-poem"))
        val d = CommandDispatcher(f)
        val r = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "1", "rescue" to "true", "when" to "now")))
        assertEquals(CommandStatus.APPLIED, r.status)
        assertEquals(1, f.queuedInOrder.size)
        assertTrue("泛救场兜底必须明示：${r.message}", r.message.contains("救场"))
    }

    @Test fun 边界消费回执文案与实际时机一致且立即插播文案准确() = runBlocking {
        val f = Fake()
        f.ownMaterials["jokes"] = mutableListOf(mat("j1", "jokes"))
        val d = CommandDispatcher(f)
        d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "1"), ApplyMode.AFTER_ITEM))
        val b = d.onItemBoundary().single()
        assertEquals(CommandStatus.APPLIED, b.status)
        assertTrue("边界后即将开插，不能再说排在当前内容之后：${b.message}", b.message.contains("当前条已结束，接下来插播"))
        val imm = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "count" to "1", "when" to "now")))
        assertTrue(imm.message.contains("立即插播"))
    }
}