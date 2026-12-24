package com.yousheng.live.engine.command

import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.GenerationMode
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.core.data.SeedData
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.sync.withLock

/**
 * 命令分发器（F-20）：校验 → 去重 → 立即执行或排到当前条目结束后 → 返回结构化结果。
 * 所有入口（UI/通知/浮窗/语音/adb）只构造 Command，不直接操作播放器。
 */
class CommandDispatcher(private val control: PlaybackControl) {

    /** 尚未实现的动作（按 PRD 属于后续阶段）返回 FAILED 并说明，而不是假装成功。 */
    private val laterStage: Map<CommandAction, String> = mapOf(
    )
    private val internal = setOf(CommandAction.SET_FAVORITE, CommandAction.UNBLOCK, CommandAction.PREVIEW, CommandAction.PRE_SYNTH, CommandAction.PLAY_MATERIALS, CommandAction.REMOVE_QUEUE)
    val supported: Set<CommandAction> = CommandAction.entries.toSet() - laterStage.keys - internal
    private val afterItemAllowed = setOf(
        CommandAction.SET_PRESET, CommandAction.INSERT_SEGMENT, CommandAction.ADJUST_PLAN, CommandAction.PLAN_PATCH,
    )

    private val mutex = Mutex()
    private val seen = LinkedHashMap<String, Long>()
    private val afterItem = LinkedHashMap<String, Command>()
    private val undoable = HashMap<String, Command>()

    /** 音色管理页克隆 / 删除云端音色后调用：只置标记，不进命令队列（没有对应的 CommandAction） */
    suspend fun invalidateCloudVoices() = control.invalidateCloudVoices()
    suspend fun previewCloudVoice(cfg: com.yousheng.live.engine.tts.CloudTtsConfig, voiceRef: String, voiceModel: String?, label: String, text: String) = control.previewCloudVoice(cfg, voiceRef, voiceModel, label, text)
    fun stopCloudPreview() = control.stopCloudPreview()

    suspend fun dispatch(command: Command): CommandResult = mutex.withLock {
        if (seen.put(command.id, command.at) != null) {
            return CommandResult(command.id, CommandStatus.FAILED, "重复命令已忽略：${describe(command)}")
        }
        while (seen.size > 256) seen.remove(seen.keys.first())
        laterStage[command.action]?.let { stage ->
            return CommandResult(command.id, CommandStatus.FAILED, "「${describe(command)}」将在阶段 $stage 实现")
        }
        // 同一动作只留最新一条（第十轮审计）：先点了「播完后切方案 A」又排队切方案 B，边界时不该连切两次；
        // 立即执行的同类命令同样顶掉排队中的（用户从回执点了「立即切换」）
        afterItem.values.filter { it.action == command.action }.forEach { afterItem.remove(it.id) }
        if (command.applyMode == ApplyMode.AFTER_ITEM && command.action in afterItemAllowed) {
            afterItem[command.id] = command
            control.afterItemQueued()
            return CommandResult(command.id, CommandStatus.QUEUED, "将在当前内容播完后执行：${describe(command)}")
        }
        runNow(command)
    }

    /** 条目边界：服务在一条播完/跳过后调用，按顺序执行排队的 AFTER_ITEM 命令。 */
    suspend fun onItemBoundary(): List<CommandResult> = mutex.withLock {
        val pending = afterItem.values.toList()
        afterItem.clear()
        pending.map { runNow(it) }
    }

    suspend fun undo(token: String): CommandResult? = mutex.withLock {
        val inverse = undoable.remove(token) ?: return@withLock null
        runNow(inverse)
    }

    private suspend fun runNow(c: Command): CommandResult = try {
        when (c.action) {
            CommandAction.PAUSE -> { control.pause(); ok(c, "已暂停", c.inverse(CommandAction.RESUME)) }
            CommandAction.RESUME -> { control.resume(); ok(c, "已继续播放") }
            CommandAction.SKIP_ITEM -> { control.skip(); ok(c, "已跳到下一条") }
            CommandAction.STOP -> { control.stop(); ok(c, "已停止") }
            CommandAction.HUMAN_TAKEOVER -> {
                if (control.takeover()) ok(c, "已进入真人接管，恢复后接着播") else fail(c, "当前没有在播放，无需接管")
            }
            CommandAction.SET_PRESET -> {
                val q = c.args["id"] ?: c.args["planId"] ?: c.args["query"] ?: c.args["name"] ?: ""
                val plan = control.findPlan(q) ?: return fail(c, "找不到方案「$q」")
                val prev = control.currentPlanId()
                control.setPlan(plan.id)
                ok(c, "已切换方案「${plan.name}」", if (prev != null && prev != plan.id) c.inverse(CommandAction.SET_PRESET, "id" to prev) else null)
            }
            CommandAction.SET_VOICE -> {
                val gender = c.args["gender"]?.takeIf { it.isNotBlank() }
                val tag = c.args["tag"]?.takeIf { it.isNotBlank() }
                val voice = if (gender != null || tag != null) {
                    control.findVoiceByTags(gender, tag) ?: return fail(c, "没有找到" + (if (gender == "female") "女声" else if (gender == "male") "男声" else "音色") + (tag?.let { "（$it）" } ?: "") + "。现有音色：" + control.listVoiceNames().take(8).joinToString("、").ifEmpty { "（还没有）" } + "，可以到「更多 → 音色管理」试听后选用")
                } else {
                    val q = c.args["id"] ?: c.args["profileId"] ?: c.args["voiceId"] ?: c.args["query"] ?: c.args["name"] ?: ""
                    if (q.isBlank() && c.args["role"] == "duo") return ok(c, control.setDuoVoice(""))
                    control.findVoice(q) ?: return fail(c, "没有找到叫「$q」的音色或方案。现有音色：" + control.listVoiceNames().take(8).joinToString("、").ifEmpty { "（还没有）" })
                }
                if (c.args["role"] == "duo") {
                    if (voice.id.isBlank()) return ok(c, control.setDuoVoice(""))
                    try { ok(c, control.setDuoVoice(voice.id)) } catch (e: VoiceRejectedException) { fail(c, e.message ?: "音色不可用") }
                } else try {
                    val prevVoice = control.currentVoiceId()
                    ok(c, control.setVoice(voice.id), if (!prevVoice.isNullOrBlank() && prevVoice != voice.id) c.inverse(CommandAction.SET_VOICE, "id" to prevVoice) else null)
                } catch (e: VoiceRejectedException) { fail(c, e.message ?: "音色不可用") }
            }
            CommandAction.SET_VOLUME -> {
                val channel = c.args["channel"]?.let { k -> VolumeChannel.entries.firstOrNull { it.key == k } }
                    ?: return fail(c, "音量通道必须是 voice 或 music")
                val previous = control.volume(channel)
                val base = (previous * 100).toInt()
                val absolute = c.args["value"]?.let { parseVolume(it) }
                // 相对调节（「小一点」）夹到 0–100：已经 0% 再小一点不该报错，而是告诉用户已经到底
                val value = absolute ?: c.args["delta"]?.trim()?.removePrefix("+")?.toIntOrNull()?.let { d -> (base + d).coerceIn(0, 100) }
                    ?: return fail(c, "需要 value(0–100) 或 delta(±整数)")
                control.setVolume(channel, value / 100f)
                val reply = when {
                    absolute != null && value !in 0..100 -> return fail(c, "音量超出范围：$value")
                    absolute == null && value == base -> channel.label + if (base == 0) "已经是最小了（0%）" else "已经是最大了（100%）"
                    else -> "${channel.label}音量已设为 $value"
                }
                ok(c, reply, c.inverse(CommandAction.SET_VOLUME, "channel" to channel.key, "value" to base.toString()))
            }
            CommandAction.MUSIC_ONLY -> {
                val minutes = c.args["minutes"]?.toIntOrNull() ?: 5
                if (minutes !in 1..180) return fail(c, "只听音乐时长需在 1–180 分钟")
                control.musicOnly(minutes); ok(c, "只听音乐 $minutes 分钟")
            }
            CommandAction.SILENCE -> {
                val minutes = c.args["minutes"]?.toIntOrNull() ?: 2
                if (minutes !in 1..60) return fail(c, "留白时长需在 1–60 分钟")
                control.silence(minutes); ok(c, "留白 $minutes 分钟")
            }
            CommandAction.INSERT_SEGMENT -> {
                val materialIds = c.args["materialIds"]?.takeIf { it.isNotBlank() }?.let { s -> s.split(',').map { it.trim() }.filter { it.isNotEmpty() } }
                    ?: c.args["materialId"]?.takeIf { it.isNotBlank() }?.let { listOf(it) }
                    ?: c.args["categoryId"]?.takeIf { it.isNotBlank() }?.let { cat -> control.pickMaterials(cat, c.args["count"]?.toIntOrNull() ?: 1).map { it.id } }
                    ?: return fail(c, "需要 materialId 或 categoryId")
                val now = c.args["when"] == "now" || c.args["now"] == "true"
                if (materialIds.isEmpty()) return fail(c, "栏目「" + (LocalCommandParser.categoryNameOf(c.args["categoryId"] ?: "") ?: c.args["categoryId"]) + "」还没有可用素材，先到素材库或创作室添加")
                val n = control.insertItems(materialIds, now)
                if (n <= 0) fail(c, "现在没有在播讲，插播不了：先到首页点「开始」") else ok(c, if (now) "已插播 " + n + " 条" else "已排在当前内容之后：" + n + " 条")
            }
            CommandAction.ADJUST_PLAN -> {
                val action = c.args["action"]?.trim() ?: return fail(c, "需要 action（skip_segment / add_music / add_silence）")
                val minutes = c.args["minutes"]?.toIntOrNull() ?: 2
                val categoryId = c.args["categoryId"]?.trim().orEmpty()
                val delta = c.args["delta"]?.trim()?.removePrefix("+")?.toIntOrNull() ?: 0
                val applied = control.adjustPlan(action, minutes, categoryId, delta)
                if (applied) ok(c, when (action) {
                    "skip_segment" -> "已结束当前栏目"; "add_music" -> "已临时加一段音乐 $minutes 分钟"; "add_silence" -> "已临时加一段留白 $minutes 分钟"
                    else -> "已调整栏目比重：" + categoryId + " " + (if (delta >= 0) "+" else "") + delta
                })
                else fail(c, if (action == "weights") "当前方案里没有栏目「" + categoryId + "」，无法调整" else "当前没有在播放，无法调整")
            }
            CommandAction.PLAN_PATCH -> {
                // 整组子命令（本地引擎或 LLM 白名单 JSON），到条目边界后依次立即执行
                val sub = parseSubCommands(c) ?: return fail(c, "commands 需要是 [{action,args}] JSON 数组")
                if (sub.isEmpty()) return fail(c, "commands 为空")
                val results = sub.mapIndexed { i, sc -> runNow(sc.copy(id = c.id + ":" + i, source = c.source, applyMode = ApplyMode.NOW)) }
                val applied = results.count { it.status == CommandStatus.APPLIED }
                val detail = results.joinToString("；") { r -> r.message }
                when {
                    applied == results.size -> ok(c, "已应用 " + applied + " 项：" + detail)
                    applied > 0 -> ok(c, "应用了 " + applied + "/" + results.size + " 项：" + detail)
                    else -> fail(c, "整组未执行：" + detail)
                }
            }
            CommandAction.PTT_BEGIN -> {
            val was = control.pttBegin()
            ok(c, if (was) "播讲已暂停，请说" else "请说")
        }
        CommandAction.PTT_END -> {
            val restore = c.args["restore"] != "false"
            control.pttEnd(restore)
            ok(c, if (restore) "已恢复" else "已结束")
        }
        CommandAction.SET_STAGE -> {
            val key = c.args["stage"] ?: com.yousheng.live.core.model.StageRules.DEFAULT_KEY
            val rule = control.stageRule(key)
            if (rule == null) fail(c, "没有「" + key + "」这个直播阶段") else {
                val prev = control.currentStageKey()
                val applied = control.setStage(key)
                val back = if (prev != null && prev != key) c.inverse(CommandAction.SET_STAGE, "stage" to prev) else null
                if (applied) ok(c, "已切到「" + rule.label + "」阶段：" + rule.note, back) else ok(c, "已记住「" + rule.label + "」阶段，开始播放后生效：" + rule.note, back)
            }
        }
        CommandAction.PRE_SYNTH -> {
            val ids = (c.args["ids"] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (ids.isEmpty()) return fail(c, "预合成需要素材 ids")
            val (status, msg) = control.preSynthesize(ids, c.args["force"] == "true")
            CommandResult(c.id, status, msg)
        }
        CommandAction.PLAY_MATERIALS -> {
            val ids = (c.args["ids"] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(60)
            if (ids.isEmpty()) return fail(c, "点播需要素材 ids")
            val (status, msg) = control.playMaterials(ids)
            CommandResult(c.id, status, msg)
        }
        CommandAction.REMOVE_QUEUE -> {
            val itemId = c.args["itemId"]?.takeIf { it.isNotBlank() } ?: return fail(c, "移除队列需要 itemId")
            if (control.removeQueueItem(itemId)) CommandResult(c.id, CommandStatus.APPLIED, "已从队列移除")
            else CommandResult(c.id, CommandStatus.FAILED, "这条已经开播或不在队列里了")
        }
        CommandAction.PREVIEW -> {
            c.args["materialId"]?.takeIf { it.isNotBlank() }?.let { id ->
                val (status, msg) = control.previewMaterial(id)
                return CommandResult(c.id, status, msg)
            }
            val voiceId = c.args["voiceId"] ?: return fail(c, "试听需要 voiceId 或 materialId")
            val text = c.args["text"]?.trim().orEmpty()
            if (text.isEmpty()) return fail(c, "试听文本为空")
            val (status, msg) = control.previewVoice(voiceId, text, c.args["force"] == "true")
            CommandResult(c.id, status, msg)
        }
        CommandAction.CANCEL_REFRESH -> {            // UI 专用：取消进行中的焕新/补货，旧队列保持不变
            val ok = control.cancelRefresh()
            if (ok) ok(c, "已取消准备新内容，继续按原内容播放") else fail(c, "当前没有正在准备的内容")
        }
        CommandAction.SET_AUTOGEN -> {                // 参数名兼容 enabled / value：首页开关、遥控网页、本地指令三处历史写法不一（闭环审计第三轮）
                val enabled = parseBoolean(c.args["enabled"] ?: c.args["value"]) ?: return fail(c, "自动补货开关需要 true/false")
                if (control.setAutogen(enabled)) ok(c, if (enabled) "已开启自动补货" else "已关闭自动补货") else fail(c, "自动补货当前不可用：TTS 引擎未就绪")
            }
            CommandAction.FAVORITE_CURRENT, CommandAction.BLOCK_CURRENT -> {
                // 带 materialId 时针对指定素材（播放历史时间轴的收藏/屏蔽），否则作用于当前条目
                val explicitId = c.args["materialId"]?.takeIf { it.isNotBlank() }
                val id = explicitId ?: control.currentMaterialId() ?: return fail(c, "现在没有正在播讲的条目（可能在放音乐或留白），等讲到内容时再说一次")
                val scope = if (explicitId == null) "当前内容" else "这条内容"
                if (c.action == CommandAction.FAVORITE_CURRENT) {
                    // 「收藏当前」按 value 决定加还是撤（首页胶囊「取消收藏」、媒体通知、遥控都靠它；没传 value 视为收藏）
                    val want = c.args["value"]?.let { parseBoolean(it) } ?: true
                    control.setFavorite(id, want)
                    ok(c, if (want) "已收藏" + scope else "已取消收藏" + scope,
                        c.inverse(CommandAction.SET_FAVORITE, "materialId" to id, "value" to (!want).toString()))
                } else {
                    control.blockMaterial(id)
                    ok(c, "已屏蔽" + scope + "，本场不再出现", c.inverse(CommandAction.UNBLOCK, "materialId" to id))
                }
            }
            CommandAction.SET_FAVORITE -> { val on = c.args["value"] == "true"; control.setFavorite(c.args["materialId"]!!, on); ok(c, if (on) "已收藏" else "已取消收藏") }
            CommandAction.UNBLOCK -> { control.unblockMaterial(c.args["materialId"]!!); ok(c, "已取消屏蔽") }
            // F-13 焕新：轻量焕新（当前栏目补几条）/ 今日全新（整个方案）/ 换个主题（指定栏目或主题词）
            CommandAction.REFRESH -> {
                val mode = when (c.args["mode"]?.lowercase()) {
                    "fresh", "all", "today" -> GenerationMode.FRESH
                    "theme" -> GenerationMode.THEME
                    else -> GenerationMode.LIGHT
                }
                val theme = c.args["theme"] ?: c.args["query"] ?: c.args["name"]
                val count = c.args["count"]?.toIntOrNull()?.coerceIn(1, 10) ?: 3
                if (mode == GenerationMode.THEME && theme.isNullOrBlank() && c.args["categoryId"] == null) return fail(c, "换个主题需要说明主题，例如「换个主题，讲点选材的经验」")
                if (control.refresh(mode, c.args["categoryId"], theme, count)) {
                    ok(c, if (mode == GenerationMode.THEME) "正在准备新主题内容…" else if (mode == GenerationMode.FRESH) "正在准备今天的全新内容…" else "正在准备新内容…")
                } else fail(c, "当前没有在播放，无法焕新；或尚未配置 AI 服务")
            }
            CommandAction.SET_AI_RATIO -> {
                val delta = c.args["delta"]?.toDoubleOrNull()
                val target = c.args["value"]?.let { parseVolume(it)?.div(100f) }
                if (delta == null && target == null) return fail(c, "原创比例需要 0–100 或 delta")
                control.setAiRatio(target ?: (control.aiRatio() + delta!!.toFloat()).coerceIn(0f, 1f))
                ok(c, "已把原创比例调到 " + "%.0f".format((target ?: (control.aiRatio() + delta!!.toFloat())).coerceIn(0f, 1f) * 100) + "%")
            }
            else -> fail(c, "「${describe(c)}」尚未实现")
        }
    } catch (e: Exception) {
        fail(c, "执行失败：${e.message ?: e.javaClass.simpleName}")
    }

    private fun Command.inverse(action: CommandAction, vararg args: Pair<String, String>) =
        copy(id = "$id:undo:$action", action = action, args = args.toMap(), applyMode = ApplyMode.NOW)

    private fun ok(c: Command, message: String, inverse: Command? = null): CommandResult {
        if (inverse != null) undoable[c.id] = inverse
        // 没有逆命令就别给 undoToken，否则首页/遥控会亮出「撤销」，点了却提示「不能撤销了」（闭环审计 B⑨）
        return CommandResult(c.id, CommandStatus.APPLIED, message, undoToken = if (inverse != null) c.id else null)
    }
    private fun fail(c: Command, message: String) = CommandResult(c.id, CommandStatus.FAILED, message)
    /** 给用户看的命令说明（排队 / 去重 / 未实现提示用），不暴露枚举名 */
    private fun describe(c: Command): String {
        val cat = c.args["categoryId"]?.let { id -> LocalCommandParser.categoryNameOf(id) } ?: ""
        return when (c.action) {
            CommandAction.INSERT_SEGMENT -> "插播 " + (c.args["count"]?.let { "$it 条" } ?: c.args["minutes"]?.let { "$it 分钟" } ?: "1 条") + cat
            CommandAction.ADJUST_PLAN -> (if (c.args["delta"]?.startsWith("-") == true) "少一点" else "多讲一些") + cat
            CommandAction.SET_VOICE -> "换音色"; CommandAction.SET_PRESET -> "切换方案"; CommandAction.PLAN_PATCH -> "组合调整"
            else -> when (c.action) { CommandAction.PAUSE -> "暂停"; CommandAction.RESUME -> "继续"; CommandAction.STOP -> "停止陪伴"; CommandAction.SKIP_ITEM -> "下一条"; CommandAction.MUSIC_ONLY -> "只听音乐"; CommandAction.SILENCE -> "留白"; CommandAction.HUMAN_TAKEOVER -> "人工接管"; CommandAction.FAVORITE_CURRENT -> "收藏"; CommandAction.BLOCK_CURRENT -> "不再播放"; CommandAction.SET_VOLUME -> "调音量"; CommandAction.REFRESH -> "换一批内容"; CommandAction.SET_AUTOGEN -> "自动补货开关"; CommandAction.SET_STAGE -> "切换阶段"; else -> "其他调整" }
        }
    }
    private fun label(a: CommandAction) = a.name.lowercase().replace('_', ' ')

    /** 解析 PLAN_PATCH 的子命令：接受 [{action,args}] 或 {"commands":[...]}，args 值一律转字符串。 */
    private fun parseSubCommands(c: Command): List<Command>? {
        val raw = c.args["commands"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val element = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return null
        val array = (element as? JsonArray) ?: ((element as? JsonObject)?.get("commands") as? JsonArray) ?: return null
        return array.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val action = runCatching { CommandAction.valueOf((o["action"] as? JsonPrimitive)?.content ?: return@mapNotNull null) }.getOrNull() ?: return@mapNotNull null
            val args = (o["args"] as? JsonObject)?.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() } ?: emptyMap()
            Command(action, c.source, ApplyMode.NOW, args)
        }
    }

    private fun parseVolume(raw: String): Int? = raw.trim().let {
        it.toIntOrNull()?.takeIf { v -> v in 0..100 } ?: it.toFloatOrNull()?.let { v -> if (v in 0f..1f) (v * 100).toInt() else null }
    }

    private fun parseBoolean(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
        null -> null
        "true", "1", "on", "开", "开启", "是" -> true
        "false", "0", "off", "关", "关闭", "否" -> false
        else -> null
    }
}