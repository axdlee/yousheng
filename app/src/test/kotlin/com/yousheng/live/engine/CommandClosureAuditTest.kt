package com.yousheng.live.engine

import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.Category
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.core.model.GenerationMode
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.StageRule
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.CommandDispatcher
import com.yousheng.live.engine.command.LocalCommandParser
import com.yousheng.live.engine.command.PlaybackControl
import com.yousheng.live.engine.command.VolumeChannel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页陪伴播放与指令执行闭环审计回归测试（2026-12-25）。
 * 覆盖：撤销幂等与容量、原创比例回执竞态/非有限值、音量精度与文案、分钟数插播、
 * AFTER_ITEM 队列隔离与 STOP 清空、栏目比重文案与参数校验、解析器组合句与 JSON 转义。
 */
class CommandClosureAuditTest {
    private class Fake : PlaybackControl {
        val volumeMap = mutableMapOf(VolumeChannel.VOICE to 0.5f, VolumeChannel.MUSIC to 0.4f)
        var ratio = 0.5f
        var playing = true
        var hasSession = true
        val inserted = ArrayList<Pair<List<String>, Boolean>>()
        var requestedCounts = ArrayList<Int>()
        var stopped = 0
        var lastPlan: String? = null
        var blockOk = true
        override fun hasActiveSession(): Boolean = hasSession

        override suspend fun findPlan(query: String): ProgramPlan? = if (query.isBlank()) null else ProgramPlan(id = query, name = query, segmentsJson = "[]", createdAt = 0, updatedAt = 0)
        override suspend fun findVoice(query: String): VoiceProfile? = null
        override suspend fun findVoiceByTags(gender: String?, tag: String?): VoiceProfile? = null
        override fun currentMaterialId(): String? = "cur-1"
        override fun volume(channel: VolumeChannel): Float = volumeMap[channel] ?: 0.5f
        override suspend fun pause() {}
        override suspend fun resume() {}
        override suspend fun skip() {}
        override suspend fun setPlan(id: String) { lastPlan = id }
        override suspend fun setVoice(id: String): String = "ok"
        override fun setVolume(channel: VolumeChannel, value: Float) { volumeMap[channel] = value }
        override suspend fun musicOnly(minutes: Int): Boolean = true
        override suspend fun silence(minutes: Int): Boolean = true
        override suspend fun takeover(): Boolean = true
        override suspend fun stop() { stopped++; playing = false; hasSession = false }
        override fun setAutogen(enabled: Boolean): Boolean = true
        override suspend fun refresh(mode: GenerationMode, categoryId: String?, theme: String?, count: Int): Boolean = true
        override suspend fun cancelRefresh(): Boolean = true
        override fun setAiRatio(value: Float): Boolean { ratio = value; return true }
        override fun stageRule(key: String): StageRule? = StageRule(key, key)
        override suspend fun setStage(key: String): Boolean = true
        override suspend fun previewVoice(voiceId: String, text: String, force: Boolean): Pair<CommandStatus, String> = CommandStatus.APPLIED to "ok"
        override fun aiRatio(): Float = ratio
        override fun pttBegin(): Boolean = true
        override suspend fun pttEnd(restore: Boolean) {}
        override fun setPttHold(held: Boolean) {}
        override suspend fun setFavorite(materialId: String, favorite: Boolean): Boolean = true
        override suspend fun blockMaterial(materialId: String): Boolean = blockOk
        override suspend fun unblockMaterial(materialId: String): Boolean = true
        override suspend fun pickMaterials(categoryId: String, n: Int): List<Material> {
            requestedCounts += n
            return (1..n).map { mat("$categoryId-$it") }
        }
        override suspend fun insertItems(materialIds: List<String>, now: Boolean): Int {
            if (!hasSession) return 0
            inserted += (materialIds to now)
            return materialIds.size
        }
        override suspend fun adjustPlan(action: String, minutes: Int, categoryId: String, delta: Int): Boolean = hasSession
    }

    private companion object {
        fun mat(id: String) = Material(
            id = id, title = id, displayText = "正文", speechText = "正文",
            categoryId = "jokes", normalizedHash = "h-$id", createdAt = 1L,
        )
    }

    private fun cmd(action: CommandAction, args: Map<String, String> = emptyMap(), mode: ApplyMode = ApplyMode.NOW) =
        Command(action, CommandSource.UI, mode, args)

    @Test fun aiRatioDelta回执百分比与实际一致() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        val r = d.dispatch(cmd(CommandAction.SET_AI_RATIO, mapOf("delta" to "0.1")))
        assertEquals(CommandStatus.APPLIED, r.status)
        assertEquals(0.6f, f.ratio, 0.001f)
        assertTrue("回执应报实际值 60%，实际：${r.message}", r.message.contains("60%"))
    }

    @Test fun aiRatio拒绝NaN和Infinity() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        for (bad in listOf("NaN", "Infinity", "-Infinity")) {
            val r = d.dispatch(cmd(CommandAction.SET_AI_RATIO, mapOf("delta" to bad)))
            assertEquals("应拒绝 $bad", CommandStatus.FAILED, r.status)
            assertEquals(0.5f, f.ratio, 0.0001f)
        }
    }

    @Test fun 撤销一次后结果不再带撤销按钮() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        val r1 = d.dispatch(cmd(CommandAction.SET_VOLUME, mapOf("channel" to "voice", "value" to "70")))
        assertNotNull(r1.undoToken)
        val r2 = d.undo(r1.undoToken!!)
        assertNotNull(r2)
        assertNull("撤销操作本身不应再生成新撤销令牌", r2!!.undoToken)
        assertEquals(0.5f, f.volume(VolumeChannel.VOICE), 0.001f)
    }

    @Test fun 音量53百分比基数不被toInt截断() = runBlocking {
        val f = Fake(); f.volumeMap[VolumeChannel.VOICE] = 53f / 100f
        val d = CommandDispatcher(f)
        val r1 = d.dispatch(cmd(CommandAction.SET_VOLUME, mapOf("channel" to "voice", "delta" to "-10")))
        d.undo(r1.undoToken!!)
        assertEquals(53f / 100f, f.volume(VolumeChannel.VOICE), 0.002f)
    }

    @Test fun 音量超界文案给出具体数值与范围() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        val r = d.dispatch(cmd(CommandAction.SET_VOLUME, mapOf("channel" to "voice", "value" to "150")))
        assertEquals(CommandStatus.FAILED, r.status)
        assertTrue("文案应指出 150 与 0–100 范围，实际：${r.message}", r.message.contains("150") && r.message.contains("100"))
    }

    @Test fun 按分钟插播不会只插一条() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        val r = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("categoryId" to "jokes", "minutes" to "10")))
        assertEquals(CommandStatus.APPLIED, r.status)
        val got = f.inserted.last().first.size
        assertTrue("10 分钟插播应换算为多条的量，实际只插 $got 条", got >= 2)
    }

    @Test fun 排队的不同插播不互相顶掉而切方案只留最新() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("materialIds" to "m1"), ApplyMode.AFTER_ITEM))
        d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("materialIds" to "m2"), ApplyMode.AFTER_ITEM))
        d.dispatch(cmd(CommandAction.SET_PRESET, mapOf("id" to "p1"), ApplyMode.AFTER_ITEM))
        d.dispatch(cmd(CommandAction.SET_PRESET, mapOf("id" to "p2"), ApplyMode.AFTER_ITEM))
        val res = d.onItemBoundary()
        assertEquals("2 条插播 + 最新 1 次切方案应在边界执行 3 项，实际 ${res.size}: $res", 3, res.size)
    }

    @Test fun 停止陪伴后排队命令不再残留执行() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("materialIds" to "m1"), ApplyMode.AFTER_ITEM))
        d.dispatch(cmd(CommandAction.SET_PRESET, mapOf("id" to "p1"), ApplyMode.AFTER_ITEM))
        d.dispatch(cmd(CommandAction.STOP))
        assertTrue("STOP 后清空 afterItem 队列", d.onItemBoundary().isEmpty())
        assertEquals("STOP 时未开播会话不应硬插", 0, f.inserted.size)
    }

    @Test fun 栏目比重文案不含原始ID且校验非法参数() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        val okR = d.dispatch(cmd(CommandAction.ADJUST_PLAN, mapOf("action" to "weights", "categoryId" to "cat-9f8e7d", "delta" to "+1")))
        assertEquals(CommandStatus.APPLIED, okR.status)
        assertFalse("回执不应暴露原始栏目 ID：${okR.message}", okR.message.contains("cat-9f8e7d"))
        val badMin = d.dispatch(cmd(CommandAction.ADJUST_PLAN, mapOf("action" to "add_silence", "minutes" to "-5")))
        assertEquals("负数分钟必须拒绝", CommandStatus.FAILED, badMin.status)
        val zeroDelta = d.dispatch(cmd(CommandAction.ADJUST_PLAN, mapOf("action" to "weights", "categoryId" to "jokes", "delta" to "0")))
        assertEquals("delta=0 是无效操作", CommandStatus.FAILED, zeroDelta.status)
    }

    @Test fun PLAN_PATCH子命令不写入孤儿撤销键() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        val json = """[{"action":"SET_VOLUME","args":{"channel":"voice","value":"80"}}]"""
        d.dispatch(cmd(CommandAction.PLAN_PATCH, mapOf("commands" to json)))
        assertNull("子命令内部 key 不应被外部当作撤销令牌使用", d.undo("x"))
        // 用真实子命令 id 验证内部 key 不暴露在 undoable
        val c = cmd(CommandAction.PLAN_PATCH, mapOf("commands" to json))
        d.dispatch(c)
        assertNull(d.undo("${'$'}{c.id}:0"))
    }

    private fun LocalCommandParser() = LocalCommandParser(
        LocalCommandParser.Lexicon(
            presets = listOf(LocalCommandParser.Lexicon.Term("plan-x", "安静方案")),
            categories = listOf(
                LocalCommandParser.Lexicon.Term("jokes", "冷笑话", listOf("笑话")),
                LocalCommandParser.Lexicon.Term("story", "睡前故事", listOf("故事")),
            ),
        )
    )

    @Test fun 标点分隔的全composable组合不漏后半句() {
        val out = LocalCommandParser().parse("多讲一点冷笑话，换成安静方案", CommandSource.UI)
        val flat = out.commands.map { c ->
            if (c.action == CommandAction.PLAN_PATCH) c.args["commands"].orEmpty() else c.action.name + c.args.values.joinToString()
        }
        assertTrue("后半句切方案被静默丢弃：${out.message} / ${out.commands}", flat.joinToString("|") .contains("plan-x"))
    }

    @Test fun 无标点组合回执无双前缀也不漏英文枚举名() {
        val a = LocalCommandParser().parse("少讲一点冷笑话多讲一些睡前故事", CommandSource.UI)
        assertFalse("出现双前缀：${a.message}", a.message.contains("当前条结束后：当前条结束后"))
        val b = LocalCommandParser().parse("讲1条冷笑话换成安静方案", CommandSource.UI)
        assertFalse("回执不应含英文枚举名 SET_PRESET：${b.message}", b.message.contains("SET_"))
    }

    @Test fun PLAN_PATCH的JSON对引号转义合法() {
        val out = LocalCommandParser().parse("多讲一点冷笑话换成\"小雅\"呀", CommandSource.UI)
        val patch = out.commands.first { it.action == CommandAction.PLAN_PATCH }
        val arr = Json.parseToJsonElement(patch.args["commands"]!!).jsonArray
        assertTrue(arr.size >= 2)
        val subArgs = arr[1].jsonObject["args"]!!.jsonObject
        assertTrue(subArgs["query"]!!.jsonPrimitive.content.contains("小雅"))
    }

    @Test fun 换安静方案不被静音留白抢匹配() {
        val out = LocalCommandParser().parse("换成安静方案", CommandSource.UI)
        val c = out.commands.singleOrNull()
        assertTrue("「换成安静方案」应是切方案而不是留白静音，实际：$out", c != null && c.action == CommandAction.SET_PRESET && c.args["id"] == "plan-x" && !out.needsConfirm)
    }

    @Test fun 否定副词再不被当成多句分隔符() {
        val p = LocalCommandParser()
        val b = p.parse("别再讲这一条了", CommandSource.VOICE)
        assertEquals(CommandAction.BLOCK_CURRENT, b.commands.singleOrNull()?.action)
        assertFalse(b.needsConfirm)
        val g = p.parse("不要再生成了", CommandSource.VOICE)
        assertEquals(CommandAction.SET_AUTOGEN, g.commands.singleOrNull()?.action)
        assertEquals("false", g.commands.singleOrNull()?.args?.get("enabled"))
        val r = p.parse("不要暂停", CommandSource.VOICE)
        assertEquals(CommandAction.RESUME, r.commands.singleOrNull()?.action)
    }

    @Test fun 换主题缺主题参数在分发层拒绝但给栏目可执行() = runBlocking {
        val f = Fake(); val d = CommandDispatcher(f)
        val bad = d.dispatch(cmd(CommandAction.REFRESH, mapOf("mode" to "theme")))
        assertEquals(CommandStatus.FAILED, bad.status)
        assertTrue(bad.message.contains("主题"))
        val okR = d.dispatch(cmd(CommandAction.REFRESH, mapOf("mode" to "theme", "categoryId" to "cat-1", "theme" to "手艺")))
        assertEquals(CommandStatus.APPLIED, okR.status)
    }

    @Test fun 未开播切方案立即执行而插播如实报失败() = runBlocking {
        val f = Fake(); f.hasSession = false
        val d = CommandDispatcher(f)
        val sp = d.dispatch(cmd(CommandAction.SET_PRESET, mapOf("id" to "plan-2"), ApplyMode.AFTER_ITEM))
        assertEquals(CommandStatus.APPLIED, sp.status)
        assertEquals("plan-2", f.lastPlan)
        val ins = d.dispatch(cmd(CommandAction.INSERT_SEGMENT, mapOf("materialIds" to "m9"), ApplyMode.AFTER_ITEM))
        assertEquals(CommandStatus.FAILED, ins.status)
        assertTrue(f.inserted.isEmpty())
    }

    @Test fun 屏蔽底层失败时不谎报成功() = runBlocking {
        val f = Fake(); f.blockOk = false
        val d = CommandDispatcher(f)
        val r = d.dispatch(cmd(CommandAction.BLOCK_CURRENT))
        assertEquals(CommandStatus.FAILED, r.status)
    }

    @Test fun `已暂停会话不把插播命令挂进永不触发的边界队列`() = runBlocking {

        // 默认 playbackAdvancing 回退 hasActiveSession，子类覆写为 false 模拟暂停
        val base = Fake().apply { hasSession = true }
        val paused = object : PlaybackControl by base {
            override fun playbackAdvancing(): Boolean = false
        }
        val d2 = CommandDispatcher(paused)
        val r = d2.dispatch(Command(CommandAction.INSERT_SEGMENT, CommandSource.OVERLAY, ApplyMode.AFTER_ITEM, mapOf("categoryId" to "poetry", "count" to "2")))
        assertEquals(CommandStatus.FAILED, r.status)
        assertTrue(r.message.contains("开始/继续"))
    }

    @Test fun `开启自动生成等肯定短语不被继续抢成恢复播放`() {
        val p = LocalCommandParser()
        for (s in listOf("开启自动生成", "恢复自动补货", "打开补货", "继续生成", "重新生成")) {
            val o = p.parse(s, CommandSource.UI)
            assertEquals(s, CommandAction.SET_AUTOGEN, o.commands.singleOrNull()?.action)
            assertEquals(s, "true", o.commands.first().args["enabled"])
        }
    }

    @Test fun `方案名含安静留白等词时切方案优先于静音与插播`() {
        val p = LocalCommandParser(
            LocalCommandParser.Lexicon(
                presets = listOf(LocalCommandParser.Lexicon.Term("plan-calm", "安静时光"), LocalCommandParser.Lexicon.Term("plan-y", "留白时光"))
            )
        )
        for (s in listOf("换成安静时光", "切换到安静时光", "切到安静时光", "安静时光")) {
            val o = p.parse(s, CommandSource.UI)
            assertEquals(s, CommandAction.SET_PRESET, o.commands.singleOrNull()?.action)
            assertEquals(s, "plan-calm", o.commands.first().args["id"])
        }
        assertEquals(CommandAction.SET_PRESET, p.parse("换成留白时光", CommandSource.UI).commands.single().action)
        // 真静音不受影响
        assertEquals(CommandAction.SILENCE, p.parse("安静两分钟", CommandSource.UI).commands.single().action)
        assertEquals(CommandAction.SILENCE, p.parse("安静", CommandSource.UI).commands.single().action)
    }
    @Test fun `换个主题不误判成换音色且能给栏目时焕新`() {
        val o1 = LocalCommandParser().parse("换个主题", CommandSource.UI)
        assertTrue(o1.needsConfirm)
        assertTrue(o1.commands.none { it.action == CommandAction.SET_VOICE })
        val o2 = LocalCommandParser().parse("换个主题讲点冷笑话", CommandSource.UI)
        assertEquals(CommandAction.REFRESH, o2.commands.single().action)
        assertEquals("theme", o2.commands.single().args["mode"])
        assertEquals("jokes", o2.commands.single().args["categoryId"])
    }
    @Test fun `常见听音与收藏与按名换音色与回阶段说法`() {
        val p = LocalCommandParser(LocalCommandParser.Lexicon(
            categories = listOf(LocalCommandParser.Lexicon.Term("jokes", "冷笑话", listOf("笑话"))),
            stages = listOf(LocalCommandParser.Lexicon.Term("s-open", "开场")),
            voices = listOf(LocalCommandParser.Lexicon.Term("v1", "知夏"))
        ))
        for (s in listOf("来点音乐", "听点音乐", "我想听音乐", "放5分钟音乐", "放一首轻音乐")) {
            assertEquals(s, CommandAction.MUSIC_ONLY, p.parse(s, CommandSource.UI).commands.singleOrNull()?.action)
        }
        assertEquals("5", p.parse("放5分钟音乐", CommandSource.UI).commands.single().args["minutes"])
        assertEquals(CommandAction.SET_VOLUME, p.parse("音乐小一点", CommandSource.UI).commands.single().action)
        for (s in listOf("把这首诗收藏一下", "喜欢这首")) {
            assertEquals(s, CommandAction.FAVORITE_CURRENT, p.parse(s, CommandSource.UI).commands.singleOrNull()?.action)
        }
        assertEquals("v1", p.parse("声音换成知夏", CommandSource.UI).commands.single().args["id"])
        assertEquals("v1", p.parse("用知夏的声音", CommandSource.UI).commands.single().args["id"])
        assertEquals("s-open", p.parse("回到开场", CommandSource.UI).commands.single().args["stage"])
    }
    @Test fun `纯调音量组合立即执行混合组合结束当前条后执行`() {
        val p = LocalCommandParser()
        val pure = p.parse("音乐小一点，人声小一点", CommandSource.UI)
        assertTrue(pure.commands.isNotEmpty())
        assertTrue(pure.commands.all { it.action == CommandAction.SET_VOLUME && it.applyMode == ApplyMode.NOW })
        val mix = p.parse("插播三条冷笑话然后音乐小一点", CommandSource.UI)
        assertEquals(CommandAction.PLAN_PATCH, mix.commands.single().action)
        assertEquals(ApplyMode.AFTER_ITEM, mix.commands.single().applyMode)
        assertEquals("当前条结束后：插播 3 条冷笑话；音乐小一点", mix.message)
    }
    @Test fun rescueFallbackWorksWhenNoBuiltinCategories() {
        val p = LocalCommandParser(LocalCommandParser.Lexicon(categories = listOf(LocalCommandParser.Lexicon.Term("cat-a", "灯下读诗"))))
        val ins = p.parse("插播3条冷笑话", CommandSource.UI)
        val c = ins.commands.singleOrNull()
        assertTrue("$ins", c != null && c.action == CommandAction.INSERT_SEGMENT && c.args["categoryId"] == "jokes" && c.args["count"] == "3" && !ins.needsConfirm)
        val th = p.parse("换个主题讲点冷笑话", CommandSource.UI)
        val r = th.commands.singleOrNull()
        assertTrue("$th", r != null && r.action == CommandAction.REFRESH && r.args["mode"] == "theme" && r.args["theme"] == "冷笑话" && r.args["categoryId"] == null && !th.needsConfirm)
    }
    @Test fun relativeVolumeDecreaseNeverSilencesToZero() = runBlocking {
        val f = Fake(); f.volumeMap[VolumeChannel.MUSIC] = 0.15f
        val d = CommandDispatcher(f)
        val r1 = d.dispatch(cmd(CommandAction.SET_VOLUME, mapOf("channel" to "music", "delta" to "-10")))
        assertEquals(CommandStatus.APPLIED, r1.status)
        assertEquals(0.10f, f.volume(VolumeChannel.MUSIC), 0.001f)
        assertTrue(r1.message.contains("10%"))
        val r2 = d.dispatch(cmd(CommandAction.SET_VOLUME, mapOf("channel" to "music", "delta" to "-10")))
        assertEquals(CommandStatus.APPLIED, r2.status)
        assertEquals(0.10f, f.volume(VolumeChannel.MUSIC), 0.001f)
        assertTrue(r2.message.contains("音量调到 0"))
        val r3 = d.dispatch(cmd(CommandAction.SET_VOLUME, mapOf("channel" to "music", "value" to "0")))
        assertEquals(CommandStatus.APPLIED, r3.status)
        assertEquals(0f, f.volume(VolumeChannel.MUSIC), 0.001f)
    }
}
