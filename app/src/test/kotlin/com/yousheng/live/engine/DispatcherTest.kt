package com.yousheng.live.engine

import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.GenerationMode
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.CommandDispatcher
import com.yousheng.live.engine.command.PlaybackControl
import com.yousheng.live.engine.command.VolumeChannel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-20 命令契约：去重、后续阶段命令如实返回 FAILED、AFTER_ITEM 排队与边界执行、撤销。 */
class DispatcherTest {
    private class FakeControl : PlaybackControl {
        val calls = ArrayList<String>()
        var paused = false
        var volume = mapOf(VolumeChannel.VOICE to 0.75f, VolumeChannel.MUSIC to 0.2f)
        override suspend fun findPlan(query: String): ProgramPlan? =
            if (query == "p1" || query == "静享手作") ProgramPlan("p1", "静享手作", segmentsJson = "", createdAt = 0, updatedAt = 0) else if (query == "p0") ProgramPlan("p0", "旧方案", segmentsJson = "", createdAt = 0, updatedAt = 0) else null
        override suspend fun findVoice(query: String): VoiceProfile? =
            if (query == "v1") VoiceProfile("v1", "kokoro", "1", 3, "小葫芦", "zh", 1f, true) else null
        override fun currentMaterialId(): String? = null
        override fun volume(channel: VolumeChannel): Float = volume.getValue(channel)
        override suspend fun pause() { paused = true; calls += "pause" }
        override suspend fun resume() { paused = false; calls += "resume" }
        override suspend fun skip() { calls += "skip" }
        override suspend fun setPlan(id: String) { calls += "plan:" + id }
        override suspend fun setVoice(id: String): String { calls += "voice:" + id; return "已切换音色" }
        override fun setVolume(channel: VolumeChannel, value: Float) { calls += "vol:" + channel.key + "=" + value; volume = volume + (channel to value) }
        override suspend fun musicOnly(minutes: Int): Boolean = true
        override suspend fun silence(minutes: Int): Boolean = true
        override suspend fun takeover(): Boolean = true
        override suspend fun stop() { calls += "stop" }
        override fun setAutogen(enabled: Boolean): Boolean = true
    var lastRefresh: GenerationMode? = null
    var ratio = 0.5f
    override suspend fun refresh(mode: GenerationMode, categoryId: String?, theme: String?, count: Int): Boolean { lastRefresh = mode; return true }
    override suspend fun cancelRefresh(): Boolean = true
    override fun setAiRatio(value: Float): Boolean { ratio = value; return true }
    var lastStage: String? = null
    override fun stageRule(key: String) = com.yousheng.live.core.model.StageRules.resolve(com.yousheng.live.core.model.BroadcasterProfile.DEFAULT, key)
    override suspend fun previewVoice(voiceId: String, text: String, force: Boolean) = com.yousheng.live.core.model.CommandStatus.APPLIED to "ok"
    var stage = "open"
    override suspend fun setStage(key: String): Boolean { lastStage = key; stage = key; return true }
    override fun currentStageKey(): String = stage
    override fun currentPlanId(): String = "p0"
    override fun aiRatio(): Float = ratio
    var pttHeld = false
    override fun pttBegin(): Boolean { pttHeld = true; return playing }
    override suspend fun pttEnd(restore: Boolean) { pttHeld = false; if (restore) playing = true }
    override fun setPttHold(held: Boolean) { pttHeld = held }
        override suspend fun setFavorite(materialId: String, favorite: Boolean): Boolean = true
        override suspend fun blockMaterial(materialId: String): Boolean = true
        override suspend fun unblockMaterial(materialId: String): Boolean = true
        var playing = true
        override suspend fun pickMaterials(categoryId: String, n: Int): List<Material> =
            (1..n).map { Material("m$it", "素材$it", "素材$it", "正文", categoryId, normalizedHash = "h$it", createdAt = 0) }
        override suspend fun insertItems(materialIds: List<String>, now: Boolean): Int { if (!playing) return 0; calls += "insert:" + materialIds.joinToString("+") + (if (now) ":now" else ""); return materialIds.size }
        override suspend fun preSynthesize(ids: List<String>, force: Boolean): Pair<CommandStatus, String> { calls += "synth:" + ids.joinToString("+") + (if (force) ":force" else ""); return CommandStatus.QUEUED to "ok" }
        override suspend fun playMaterials(materialIds: List<String>): Pair<CommandStatus, String> { calls += "play:" + materialIds.joinToString("+"); return if (materialIds.isEmpty()) CommandStatus.FAILED to "no ids" else CommandStatus.APPLIED to "ok" }
        override suspend fun adjustPlan(action: String, minutes: Int, categoryId: String, delta: Int): Boolean { if (!playing) return false; calls += "adjust:" + action + ":" + minutes + (if (categoryId.isNotBlank()) ":" + categoryId + ":" + delta else ""); return categoryId != "nope" }
        override suspend fun findVoiceByTags(gender: String?, tag: String?): VoiceProfile? =
            if (gender == "female") VoiceProfile("vf", "kokoro", "1", 3, "温柔女声", "zh,female", 1f, true) else null
    }

    /** 闭环审计 B⑨：只有带逆命令的结果才给 undoToken；切阶段/切方案可撤销回原值。 */
    @Test
    fun 撤销令牌只给有逆命令的结果且切阶段切方案可撤销() = runBlocking {
        val ctl = FakeControl()
        val d = CommandDispatcher(ctl)
        val stage = d.dispatch(Command(CommandAction.SET_STAGE, CommandSource.UI, args = mapOf("stage" to "chat")))
        assertEquals(CommandStatus.APPLIED, stage.status); assertEquals("chat", ctl.lastStage)
        assertTrue(stage.undoToken != null)
        val back = d.undo(stage.undoToken!!)
        assertEquals(CommandStatus.APPLIED, back?.status); assertEquals("open", ctl.lastStage)
        val plan = d.dispatch(Command(CommandAction.SET_PRESET, CommandSource.UI, args = mapOf("id" to "p1")))
        assertEquals("plan:p1", ctl.calls.last()); assertTrue(plan.undoToken != null)
        d.undo(plan.undoToken!!); assertEquals("plan:p0", ctl.calls.last())
        val ratio = d.dispatch(Command(CommandAction.SET_AI_RATIO, CommandSource.UI, args = mapOf("value" to "60")))
        assertEquals(CommandStatus.APPLIED, ratio.status); assertEquals(null, ratio.undoToken)
        assertEquals(null, d.undo("never-existed"))
    }

    @Test
    fun 预合成可强制重合成且点播走素材ids() = runBlocking {
        val ctl = FakeControl()
        val d = CommandDispatcher(ctl)
        val a = d.dispatch(Command(CommandAction.PRE_SYNTH, CommandSource.UI, args = mapOf("ids" to "m1,m2")))
        assertEquals(CommandStatus.QUEUED, a.status); assertEquals("synth:m1+m2", ctl.calls.last())
        val b = d.dispatch(Command(CommandAction.PRE_SYNTH, CommandSource.UI, args = mapOf("ids" to "m3", "force" to "true")))
        assertEquals(CommandStatus.QUEUED, b.status); assertEquals("synth:m3:force", ctl.calls.last())
        val c = d.dispatch(Command(CommandAction.PLAY_MATERIALS, CommandSource.UI, args = mapOf("ids" to "m4,m5")))
        assertEquals(CommandStatus.APPLIED, c.status); assertEquals("play:m4+m5", ctl.calls.last())
        val e = d.dispatch(Command(CommandAction.PLAY_MATERIALS, CommandSource.UI, args = emptyMap()))
        assertEquals(CommandStatus.FAILED, e.status)
    }

    @Test
    fun 插播与临时调整已实现() = runBlocking {
        val ctl = FakeControl()
        val d = CommandDispatcher(ctl)
        val r = d.dispatch(Command(CommandAction.INSERT_SEGMENT, CommandSource.UI, args = mapOf("categoryId" to "jokes", "count" to "2", "when" to "now")))
        assertEquals(CommandStatus.APPLIED, r.status); assertEquals("insert:m1+m2:now", ctl.calls.last())
        val q = d.dispatch(Command(CommandAction.INSERT_SEGMENT, CommandSource.VOICE, ApplyMode.AFTER_ITEM, args = mapOf("materialId" to "m9")))
        assertEquals(CommandStatus.QUEUED, q.status)
        assertEquals(1, d.onItemBoundary().size)
        val a = d.dispatch(Command(CommandAction.ADJUST_PLAN, CommandSource.OVERLAY, args = mapOf("action" to "add_music", "minutes" to "3")))
        assertEquals(CommandStatus.APPLIED, a.status); assertEquals("adjust:add_music:3", ctl.calls.last())
        ctl.playing = false
        assertEquals(CommandStatus.FAILED, d.dispatch(Command(CommandAction.INSERT_SEGMENT, CommandSource.UI, args = mapOf("materialId" to "m1"))).status)
    }

    @Test
    fun 重复命令被忽略() = runBlocking {
        val d = CommandDispatcher(FakeControl())
        val c = Command(CommandAction.PAUSE, CommandSource.UI)
        assertEquals(CommandStatus.APPLIED, d.dispatch(c).status)
        val dup = d.dispatch(c.copy())
        assertEquals(CommandStatus.FAILED, dup.status); assertTrue(dup.message.contains("重复"))
        // F-20 白名单 18 个动作已全部实现（阶段 03 焕新也已接入），不再有「后续阶段」占位
        val refresh = d.dispatch(Command(CommandAction.REFRESH, CommandSource.VOICE))
        assertEquals(CommandStatus.APPLIED, refresh.status)
    }

    @Test
    fun 排队命令在条目边界执行() = runBlocking {
        val ctl = FakeControl()
        val d = CommandDispatcher(ctl)
        val r = d.dispatch(Command(CommandAction.SET_PRESET, CommandSource.UI, ApplyMode.AFTER_ITEM, mapOf("id" to "p1")))
        assertEquals(CommandStatus.QUEUED, r.status)
        assertTrue(ctl.calls.isEmpty())
        val results = d.onItemBoundary()
        assertEquals(1, results.size); assertEquals(CommandStatus.APPLIED, results[0].status)
        assertEquals(listOf("plan:p1"), ctl.calls)
        assertTrue(d.onItemBoundary().isEmpty())
    }

    @Test
    fun 排队的同类命令只留最新_立即执行顶掉排队的() = runBlocking {
        val ctl = FakeControl()
        val d = CommandDispatcher(ctl)
        // 先点「播完后切 p1」又改点 p0：边界时只切最后一次点的（第十轮审计）
        d.dispatch(Command(CommandAction.SET_PRESET, CommandSource.UI, ApplyMode.AFTER_ITEM, mapOf("id" to "p1")))
        d.dispatch(Command(CommandAction.SET_PRESET, CommandSource.UI, ApplyMode.AFTER_ITEM, mapOf("id" to "p0")))
        assertEquals(1, d.onItemBoundary().size)
        assertEquals("plan:p0", ctl.calls.last())
        // 排队后又从回执点「立即切换」：立即执行并顶掉排队的那条，边界不再重复切
        d.dispatch(Command(CommandAction.SET_PRESET, CommandSource.UI, ApplyMode.AFTER_ITEM, mapOf("id" to "p1")))
        val now = d.dispatch(Command(CommandAction.SET_PRESET, CommandSource.UI, ApplyMode.NOW, mapOf("id" to "p1")))
        assertEquals(CommandStatus.APPLIED, now.status); assertEquals("plan:p1", ctl.calls.last())
        assertTrue(d.onItemBoundary().isEmpty())
    }

    @Test
    fun 找不到方案返回FAILED且不改状态() = runBlocking {
        val ctl = FakeControl()
        val d = CommandDispatcher(ctl)
        val r = d.dispatch(Command(CommandAction.SET_PRESET, CommandSource.VOICE, args = mapOf("query" to "不存在的方案")))
        assertEquals(CommandStatus.FAILED, r.status); assertTrue(ctl.calls.isEmpty())
    }

    @Test
    fun 暂停与音量可撤销() = runBlocking {
        val ctl = FakeControl()
        val d = CommandDispatcher(ctl)
        val p = d.dispatch(Command(CommandAction.PAUSE, CommandSource.NOTIFICATION))
        assertTrue(ctl.paused)
        d.undo(p.undoToken!!)
        assertFalse(ctl.paused)
        val v = d.dispatch(Command(CommandAction.SET_VOLUME, CommandSource.UI, args = mapOf("channel" to "music", "value" to "50")))
        assertEquals(CommandStatus.APPLIED, v.status)
        assertEquals(0.5f, ctl.volume.getValue(VolumeChannel.MUSIC))
        d.undo(v.undoToken!!)
        assertEquals(0.2f, ctl.volume.getValue(VolumeChannel.MUSIC))
        val bad = d.dispatch(Command(CommandAction.SET_VOLUME, CommandSource.UI, args = mapOf("channel" to "music", "value" to "150")))
        assertEquals(CommandStatus.FAILED, bad.status)
    }

    @Test
    fun 语音音色标签_栏目比重_PLAN_PATCH() = runBlocking {
        val ctl = FakeControl()
        val d = CommandDispatcher(ctl)
        // 音色切换改为立即生效：即使要求 AFTER_ITEM 也不排队（之前排队后要等整段音乐/留白结束才生效）
        val voice = d.dispatch(Command(CommandAction.SET_VOICE, CommandSource.VOICE, ApplyMode.AFTER_ITEM, args = mapOf("gender" to "female", "tag" to "温柔")))
        assertEquals(CommandStatus.APPLIED, voice.status)
        assertEquals("voice:vf", ctl.calls.last())
        val noMale = d.dispatch(Command(CommandAction.SET_VOICE, CommandSource.VOICE, args = mapOf("gender" to "male")))
        assertEquals(CommandStatus.FAILED, noMale.status)
        assertTrue(noMale.message, noMale.message.contains("男声"))

        val w = d.dispatch(Command(CommandAction.ADJUST_PLAN, CommandSource.VOICE, args = mapOf("action" to "weights", "categoryId" to "jokes", "delta" to "+1")))
        assertEquals(CommandStatus.APPLIED, w.status)
        assertEquals("adjust:weights:2:jokes:1", ctl.calls.last())
        val miss = d.dispatch(Command(CommandAction.ADJUST_PLAN, CommandSource.VOICE, args = mapOf("action" to "weights", "categoryId" to "nope", "delta" to "-1")))
        assertEquals(CommandStatus.FAILED, miss.status)

        // 本地引擎产出的整组子命令：排到条目结束后依次执行
        val patch = Command(CommandAction.PLAN_PATCH, CommandSource.VOICE, ApplyMode.AFTER_ITEM,
            args = mapOf("commands" to """[{"action":"INSERT_SEGMENT","args":{"categoryId":"jokes","count":"2"}},{"action":"SET_VOICE","args":{"gender":"female","tag":"温柔"}}]"""))
        val q = d.dispatch(patch)
        assertEquals(CommandStatus.QUEUED, q.status)
        ctl.calls.clear()
        val rs = d.onItemBoundary()
        assertEquals(1, rs.size)
        assertEquals(CommandStatus.APPLIED, rs[0].status)
        assertEquals(listOf("insert:m1+m2", "voice:vf"), ctl.calls)
        // LLM 契约形式：{"commands":[...]}；其中一项失败则部分应用
        val half = d.dispatch(Command(CommandAction.PLAN_PATCH, CommandSource.VOICE, args = mapOf("commands" to """{"commands":[{"action":"ADJUST_PLAN","args":{"action":"weights","categoryId":"nope","delta":1}},{"action":"SET_VOICE","args":{"gender":"female"}}]}""")))
        assertEquals(CommandStatus.APPLIED, half.status)
        assertTrue(half.message, half.message.contains("1/2"))
        val bad = d.dispatch(Command(CommandAction.PLAN_PATCH, CommandSource.UI, args = mapOf("commands" to "not json")))
        assertEquals(CommandStatus.FAILED, bad.status)
    }

    @Test fun refreshMapsModeAndTheme() = runBlocking {
        val f = FakeControl(); val c = CommandDispatcher(f)
        val r1 = c.dispatch(Command(CommandAction.REFRESH, CommandSource.VOICE, ApplyMode.NOW, mapOf("mode" to "theme", "theme" to "葫芦", "count" to "2")))
        assertEquals(r1.message, CommandStatus.APPLIED, r1.status)
        val r2 = c.dispatch(Command(CommandAction.REFRESH, CommandSource.VOICE, ApplyMode.NOW, emptyMap()))
        assertEquals(CommandStatus.APPLIED, r2.status)
        assertEquals("正在准备新内容…", r2.message)
        val r3 = c.dispatch(Command(CommandAction.REFRESH, CommandSource.VOICE, ApplyMode.NOW, mapOf("mode" to "theme")))
        assertEquals(CommandStatus.FAILED, r3.status)
    }

    @Test fun aiRatioDeltaClampsAndReports() = runBlocking {
        val f = FakeControl()
        val c = CommandDispatcher(f)
        val up = c.dispatch(Command(CommandAction.SET_AI_RATIO, CommandSource.VOICE, ApplyMode.NOW, mapOf("delta" to "0.1")))
        assertEquals(up.message, CommandStatus.APPLIED, up.status)
        assertEquals(0.6f, f.ratio, 0.001f)
        val over = c.dispatch(Command(CommandAction.SET_AI_RATIO, CommandSource.VOICE, ApplyMode.NOW, mapOf("value" to "100")))
        assertEquals("已把原创比例调到 100%", over.message)
        val bad = c.dispatch(Command(CommandAction.SET_AI_RATIO, CommandSource.VOICE, ApplyMode.NOW, emptyMap()))
        assertEquals(CommandStatus.FAILED, bad.status)
    }
}