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
import kotlin.math.roundToInt

/**
 * 命令分发器（F-20）：校验 → 去重 → 立即执行或排到当前条目结束后 → 返回结构化结果。
 * 所有入口（UI/通知/浮窗/语音/adb）只构造 Command，不直接操作播放器。
 */
class CommandDispatcher(private val control: PlaybackControl) {

    /** 尚未实现的动作（按 PRD 属于后续阶段）返回 FAILED 并说明，而不是假装成功。 */
    private val laterStage: Map<CommandAction, String> = mapOf(
    )
    private val internal = setOf(CommandAction.CANCEL_INSERT, CommandAction.RESTORE_SESSION_MATERIAL, CommandAction.SET_FAVORITE, CommandAction.UNBLOCK, CommandAction.PREVIEW, CommandAction.PRE_SYNTH, CommandAction.PLAY_MATERIALS, CommandAction.REMOVE_QUEUE)
    val supported: Set<CommandAction> = CommandAction.entries.toSet() - laterStage.keys - internal
    private val afterItemAllowed = setOf(
        CommandAction.SET_PRESET, CommandAction.INSERT_SEGMENT, CommandAction.ADJUST_PLAN, CommandAction.PLAN_PATCH,
    )

    private val mutex = Mutex()
    private val seen = LinkedHashMap<String, Long>()
    private val afterItem = LinkedHashMap<String, Command>()
    private val undoable = LinkedHashMap<String, Command>()
    /** 在 undo() / PLAN_PATCH 子命令执行期间置 false：撤销本身不再产生「撤销的撤销」，子命令也不写孤儿撤销键 */
    private var recordUndo = true

    /** 只允许出现在 PLAN_PATCH 里的子动作 */
    private val patchAllowed = setOf(
        CommandAction.INSERT_SEGMENT, CommandAction.ADJUST_PLAN, CommandAction.SET_VOICE,
        CommandAction.SET_PRESET, CommandAction.SET_VOLUME,
    )

    /** 音色管理页克隆 / 删除云端音色后调用：只置标记，不进命令队列（没有对应的 CommandAction） */
    suspend fun invalidateCloudVoices() = control.invalidateCloudVoices()
    suspend fun refreshTtsEngines() = control.refreshTtsEngines()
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
        // 排队去重：切方案只保留最新目标方案；插播/组合调整内容不同不能互顶，只去掉完全相同的连点重复
        if (command.action == CommandAction.SET_PRESET) {
            afterItem.values.filter { it.action == CommandAction.SET_PRESET }.forEach { afterItem.remove(it.id) }
        } else {
            afterItem.values.filter { it.action == command.action && it.args == command.args }.forEach { afterItem.remove(it.id) }
        }
        if (command.applyMode == ApplyMode.AFTER_ITEM && command.action in afterItemAllowed) {
            if (!control.playbackAdvancing()) {
                // 未开播、已暂停或人工接管时「当前条结束」都不会到：切方案立即切库生效，其余如实告知，不挂进队列石沉大海
                if (command.action == CommandAction.SET_PRESET) return runNow(command.copy(applyMode = ApplyMode.NOW))
                val why = if (!control.hasActiveSession()) "现在还没有开播" else "当前已暂停或人工接管中"
                return fail(command, why + "，等不到「当前条结束」：请先点「开始/继续」恢复播讲后再说一次")
            }
            afterItem[command.id] = command
            control.afterItemQueued()
            // 排队中的 AFTER_ITEM 也允许撤销（PRD：当前条完成后插入，可撤销）：undoToken 即命令 id，撤销时直接从 afterItem 移除
            return CommandResult(command.id, CommandStatus.QUEUED, "将在当前内容播完后执行：${describe(command)}（可撤销）", undoToken = command.id)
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
        val queued = afterItem.remove(token)
        if (queued != null) return@withLock CommandResult(token, CommandStatus.APPLIED, "已取消排队的「${describe(queued)}」，当前内容播完后按原编排继续")
        val inverse = undoable.remove(token) ?: return@withLock null
        val prev = recordUndo
        recordUndo = false
        try { runNow(inverse) } finally { recordUndo = prev }
    }

    /** 会话结束 / 停止时清掉未执行的 AFTER_ITEM 排队，避免下一场莫名生效。 */
    suspend fun clearQueued() = mutex.withLock { afterItem.clear() }

    private suspend fun runNow(c: Command): CommandResult = try {
        when (c.action) {
            CommandAction.PAUSE -> { control.pause(); ok(c, "已暂停", c.inverse(CommandAction.RESUME)) }
            CommandAction.RESUME -> { control.resume(); ok(c, "已继续播放") }
            CommandAction.SKIP_ITEM -> { control.skip(); ok(c, "已跳到下一条") }
            CommandAction.STOP -> { afterItem.clear(); undoable.clear(); control.stop(); ok(c, "已停止") }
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
                val base = (control.volume(channel).coerceIn(0f, 1f) * 100f).roundToInt().coerceIn(0, 100)
                val rawValue = c.args["value"]
                val absolute = if (rawValue != null) parseVolume(rawValue) ?: return fail(c, "音量要在 0–100 之间（收到「$rawValue」）") else null
                // 相对调小夹到最低 10%，防止连说几次「小一点」把直播底乐/人声静默到 0；明确要 0 需说「音量调到 0」
                val delta = c.args["delta"]?.trim()?.removePrefix("+")?.toIntOrNull()
                val value = absolute ?: delta?.let { d -> (base + d).coerceIn(if (d < 0) 10 else 0, 100) }
                    ?: return fail(c, "需要 value(0–100) 或 delta(±整数)")
                if (!(absolute == null && value == base)) control.setVolume(channel, value / 100f)
                val reply = when {
                    absolute == null && value == base -> channel.label + (if (base <= 10) "已经是最小档位了（10%）；要完全静音可以说「音量调到 0」" else "已经是最大了（100%）")
                    absolute == null && base > 10 && value == 10 && (delta ?: 0) < 0 -> "${channel.label}音量已设为 10%（再小容易听不见；要静音请说「音量调到 0」）"
                    else -> "${channel.label}音量已设为 $value%"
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
                val now = c.args["when"] == "now" || c.args["now"] == "true"
                val catId = c.args["categoryId"]?.takeIf { it.isNotBlank() }
                val genericRescue = c.args["rescue"] == "true"
                val typedId = catId in setOf("jokes", "riddles", "warm")
                val materialIds: List<String>? = c.args["materialIds"]?.takeIf { it.isNotBlank() }?.let { s -> s.split(',').map { it.trim() }.filter { it.isNotEmpty() } }
                    ?: c.args["materialId"]?.takeIf { it.isNotBlank() }?.let { listOf(it) }
                var usedFallback = false
                var wantCount: Int? = null
                var ids: List<String> = if (materialIds != null) materialIds else if (catId == null && c.args["minutes"] == null && c.args["count"] == null) {
                    // 明确按栏目/分钟/条数之外的调用仍要求有目标
                    return fail(c, "需要 materialId、categoryId 或 minutes")
                } else if (c.args["minutes"] != null) {
                    val m = c.args["minutes"]!!.toIntOrNull()
                    if (m == null || m !in 1..60) return fail(c, "插播时长需在 1–60 分钟（收到「${c.args["minutes"]}」）")
                    val byMin = control.pickMaterialsForMinutes(catId, m).map { it.id }
                    if (byMin.isNotEmpty()) byMin
                    else if (typedId) control.pickTypedRescue(catId!!, (m * 60 / 75).coerceIn(1, 20)).map { it.id }
                    else emptyList()
                } else {
                    val cnt = c.args["count"]?.toIntOrNull() ?: 1
                    if (cnt !in 1..30) return fail(c, "一次插播条数需在 1–30 之间（收到 $cnt）")
                    wantCount = cnt
                    if (catId != null) {
                        val own = control.pickMaterials(catId, cnt).map { it.id }
                        if (own.isNotEmpty()) own
                        else if (typedId) {
                            val typedAlt = control.pickTypedRescue(catId, cnt).map { it.id }
                            // 泛救场（「救场一下」）在同名/近义栏目也没有时允许跨栏目救急；点名冷笑话的到此为止，绝不拿诗词冒充
                            if (typedAlt.isNotEmpty()) typedAlt
                            else if (genericRescue) control.pickRescueMaterials(cnt).ifEmpty { control.pickMaterials("", cnt) }.map { it.id }.also { if (it.isNotEmpty()) usedFallback = true }
                            else emptyList()
                        } else emptyList()
                    } else control.pickRescueMaterials(cnt).ifEmpty { control.pickMaterials("", cnt) }.map { it.id }
                }
                if (ids.isEmpty()) {
                    val catLabel = catId?.let { categoryLabel(it) }
                    return fail(c, if (catLabel != null) "库里还没有「$catLabel」类可插播的已审核素材（或都被屏蔽了）：先到「素材」页建一个「$catLabel」栏目，用「AI 写新内容」写几条再插播（这次没有拿其它主题冒充）"
                        else "暂时没有可插播的已审核素材，先到素材库补充")
                }
                val (n, queueIds) = control.insertItemsWithIds(ids, now)
                if (n <= 0) return fail(c, "现在没有在播讲，插播不了：先到首页点「开始」")
                val label = if (usedFallback) "" else catId?.let { categoryLabel(it) }?.let { "「$it」" }.orEmpty()
                val head = when {
                    now -> "已打断当前条，立即插播"
                    c.applyMode == ApplyMode.AFTER_ITEM -> "当前条已结束，接下来插播"
                    else -> "已排在当前内容之后插播"
                }
                val body = if (label.isEmpty()) "$n 条" else "$n 条$label"
                val extra = buildString {
                    if (usedFallback) append("（库里笑话类暂无现货，用其它可播内容救场）")
                    if (!usedFallback && materialIds == null && c.args["minutes"] == null && wantCount != null && n < wantCount!!) {
                        append("（该类目前可播的只有 $n 条，已全插，没拿其它主题凑数）")
                    }
                }
                val inverse = if (queueIds.isNotEmpty()) Command(CommandAction.CANCEL_INSERT, c.source, ApplyMode.NOW, mapOf("queueIds" to queueIds.joinToString(","))) else null
                ok(c, "$head：$body$extra", inverse)
            }
            CommandAction.ADJUST_PLAN -> {
                val action = c.args["action"]?.trim() ?: return fail(c, "需要 action（weights / skip_segment / add_music / add_silence）")
                if (action !in setOf("weights", "skip_segment", "add_music", "add_silence")) return fail(c, "不支持的调整方式：$action")
                if (!control.hasActiveSession()) return fail(c, "当前没有在播放，临时调整比重或加音乐要先开播；想换方案可以直接说「切到××方案」")
                val minutes = c.args["minutes"]?.toIntOrNull() ?: 2
                val categoryId = c.args["categoryId"]?.trim().orEmpty()
                val delta = c.args["delta"]?.trim()?.removePrefix("+")?.toIntOrNull() ?: 0
                if (action == "weights") {
                    if (categoryId.isBlank()) return fail(c, "调整比重需要指定栏目")
                    if (delta == 0) return fail(c, "调整栏目比重需要非零 delta（多讲 +1 / 少讲 -1）")
                    if (delta !in -10..10) return fail(c, "单次比重调整幅度需在 -10～10 之间")
                }
                if ((action == "add_music" || action == "add_silence") && minutes !in 1..60) {
                    return fail(c, (if (action == "add_music") "临时音乐" else "临时留白") + "时长需在 1–60 分钟")
                }
                val applied = control.adjustPlan(action, minutes, categoryId, delta)
                val catLabel = if (categoryId.isNotBlank()) categoryLabel(categoryId) ?: "该栏目" else ""
                if (applied) ok(c, when (action) {
                    "skip_segment" -> "已结束当前栏目"; "add_music" -> "已临时加一段音乐 $minutes 分钟"; "add_silence" -> "已临时加一段留白 $minutes 分钟"
                    else -> "已调整「$catLabel」比重 " + (if (delta > 0) "+$delta" else "$delta")
                })
                else fail(c, if (action == "weights") "当前方案里没有栏目「$catLabel」，无法调整" else "当前栏目段已结束，未能调整")
            }
            CommandAction.PLAN_PATCH -> {
                // 整组子命令（本地引擎或 LLM 白名单 JSON），到条目边界后依次立即执行
                val sub = parseSubCommands(c) ?: return fail(c, "commands 需要是 [{action,args}] JSON 数组")
                if (sub.isEmpty()) return fail(c, "commands 为空")
                val prevRecord = recordUndo
                recordUndo = false
                val results = try {
                    sub.mapIndexed { i, sc -> runNow(sc.copy(id = c.id + ":" + i, source = c.source, applyMode = ApplyMode.NOW)) }
                } finally { recordUndo = prevRecord }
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
                val extra = mutableListOf<String>()
                if (rule.categories.isNotEmpty()) {
                    val catIds = control.scheduleCategoryIds()
                    val matched = rule.categories.filter { it in catIds }
                    if (applied && matched.isNotEmpty()) extra += "本场优先播：" + matched.mapNotNull { categoryLabel(it) }.joinToString("、")
                    else if (applied) extra += "当前方案没有偏向栏目的段落，选条顺序不变"
                    else if (matched.isNotEmpty()) extra += "开播后优先播：" + matched.mapNotNull { categoryLabel(it) }.joinToString("、")
                    else extra += "当前方案没有偏向栏目的段落"
                }
                if (com.yousheng.live.core.model.StageRules.isMaking(rule)) extra += "段间留白延长"
                val extraTxt = if (extra.isEmpty()) "" else "（" + extra.joinToString("，") + "）"
                val noteTxt = if (rule.note.isBlank()) "" else "：" + rule.note
                if (applied) ok(c, "已切到「" + rule.label + "」阶段" + extraTxt + noteTxt, back) else ok(c, "已记住「" + rule.label + "」阶段，开始播放后生效" + extraTxt + noteTxt, back)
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
        CommandAction.RESTORE_SESSION_MATERIAL -> {
            val id = c.args["materialId"]?.takeIf { it.isNotBlank() } ?: return fail(c, "缺少 materialId")
            if (!control.restoreSessionMaterial(id)) return fail(c, "恢复本场排播失败")
            ok(c, "已恢复这条内容在本场的排播")
        }
        CommandAction.CANCEL_INSERT -> {
            val qids = c.args["queueIds"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (qids.isEmpty()) return fail(c, "没有可撤回的插播条目")
            var removed = 0
            for (qid in qids) if (control.removeQueueItem(qid)) removed++
            when {
                removed == qids.size -> ok(c, "已撤回插播（取消 $removed 条，接着按原编排播）")
                removed > 0 -> ok(c, "已撤回还没播的 $removed 条插播；另外 ${qids.size - removed} 条已开始播或已结束（想跳过当前这条可说「下一条」）")
                else -> fail(c, "这几条插播已经开始播放或已结束，不在队列里了；想跳过当前这条请说「下一条」")
            }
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
                } else if (c.args["sessionOnly"] == "true") {
                    if (!control.excludeForSession(id)) return fail(c, "找不到这条素材，未能设置本场不播")
                    ok(c, "已设为「本场不再播放」" + (if (explicitId == null) "" else scope) + "（下一场自动恢复）", c.inverse(CommandAction.RESTORE_SESSION_MATERIAL, "materialId" to id))
                } else {
                    if (!control.blockMaterial(id)) return fail(c, "找不到这条素材，屏蔽未生效")
                    ok(c, "已屏蔽" + scope + "，后续不再播放（可在素材库解除屏蔽）", c.inverse(CommandAction.UNBLOCK, "materialId" to id))
                }
            }
            CommandAction.SET_FAVORITE -> {
                val id = c.args["materialId"]?.takeIf { it.isNotBlank() } ?: return fail(c, "缺少 materialId")
                val on = c.args["value"] == "true"
                if (!control.setFavorite(id, on)) return fail(c, "找不到该素材，操作未生效")
                ok(c, if (on) "已收藏" else "已取消收藏")
            }
            CommandAction.UNBLOCK -> {
                val id = c.args["materialId"]?.takeIf { it.isNotBlank() } ?: return fail(c, "缺少 materialId")
                if (!control.unblockMaterial(id)) return fail(c, "解除屏蔽失败")
                ok(c, "已取消屏蔽")
            }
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
                } else fail(c, control.lastFailureReason ?: "当前没有在播放，无法焕新；或尚未配置 AI 服务")
            }
            CommandAction.SET_AI_RATIO -> {
                val deltaRaw = c.args["delta"]
                val valueRaw = c.args["value"]
                val delta = deltaRaw?.toDoubleOrNull()?.takeIf { it.isFinite() }
                val target = valueRaw?.let { raw -> parseVolume(raw)?.div(100f) }
                if ((deltaRaw != null && delta == null) || (valueRaw != null && target == null) || (delta == null && target == null)) {
                    return fail(c, "原创比例需要在 0–100 之间（或给出有效增减幅度）")
                }
                val next = (target ?: (control.aiRatio() + delta!!.toFloat())).coerceIn(0f, 1f)
                if (!next.isFinite()) return fail(c, "原创比例数值无效")
                control.setAiRatio(next)
                ok(c, "已把原创比例调到 " + "%.0f".format(next * 100) + "%")
            }
            else -> fail(c, "「${describe(c)}」尚未实现")
        }
    } catch (e: Exception) {
        fail(c, "执行失败：${e.message ?: e.javaClass.simpleName}")
    }

    private fun Command.inverse(action: CommandAction, vararg args: Pair<String, String>) =
        copy(id = "$id:undo:$action", action = action, args = args.toMap(), applyMode = ApplyMode.NOW)

    private fun ok(c: Command, message: String, inverse: Command? = null): CommandResult {
        val canUndo = inverse != null && recordUndo
        if (canUndo) {
            undoable[c.id] = inverse!!
            while (undoable.size > 64) undoable.remove(undoable.keys.first())
        }
        // 没有逆命令（或正处于撤销内部）就不给 undoToken，避免亮出点了没反应的「撤销」
        return CommandResult(c.id, CommandStatus.APPLIED, message, undoToken = if (canUndo) c.id else null)
    }
    private suspend fun categoryLabel(id: String): String? = LocalCommandParser.categoryNameOf(id) ?: control.categoryName(id)
    private fun fail(c: Command, message: String) = CommandResult(c.id, CommandStatus.FAILED, message)
    /** 给用户看的命令说明（排队 / 去重 / 未实现提示用），不暴露枚举名 */
    private fun describe(c: Command): String {
        val cat = c.args["categoryId"]?.let { id -> LocalCommandParser.categoryNameOf(id) } ?: ""
        return when (c.action) {
            CommandAction.INSERT_SEGMENT -> "插播 " + (c.args["count"]?.let { "$it 条" } ?: c.args["minutes"]?.let { "$it 分钟" } ?: "1 条") + cat
            CommandAction.ADJUST_PLAN -> (if (c.args["delta"]?.startsWith("-") == true) "少一点" else "多讲一些") + cat
            CommandAction.SET_VOICE -> {
                val tag = c.args["tag"].orEmpty()
                val g = if (c.args["gender"] == "female") "女声" else if (c.args["gender"] == "male") "男声" else ""
                val q = c.args["query"] ?: c.args["name"]
                when {
                    tag.isNotEmpty() || g.isNotEmpty() -> "换" + tag + g
                    !q.isNullOrBlank() -> "换音色为「" + q + "」"
                    else -> "换音色"
                }
            }
            CommandAction.SET_PRESET -> (c.args["name"] ?: c.args["query"] ?: c.args["id"]?.let { LocalCommandParser.planNameOf(it) })?.let { "切到「" + it + "」" } ?: "切换方案"
            CommandAction.PLAN_PATCH -> parseSubCommands(c)?.take(4)?.joinToString("、") { describe(it) }?.takeIf { it.isNotBlank() } ?: "组合调整"
            else -> when (c.action) { CommandAction.PAUSE -> "暂停"; CommandAction.RESUME -> "继续"; CommandAction.STOP -> "停止陪伴"; CommandAction.SKIP_ITEM -> "下一条"; CommandAction.MUSIC_ONLY -> "只听音乐"; CommandAction.SILENCE -> "留白"; CommandAction.HUMAN_TAKEOVER -> "人工接管"; CommandAction.FAVORITE_CURRENT -> "收藏"; CommandAction.BLOCK_CURRENT -> "不再播放"; CommandAction.SET_VOLUME -> c.args["value"]?.let { "音量调到 " + it + "%" } ?: (if (c.args["delta"]?.startsWith("-") == true) "音量调小" else "音量调大"); CommandAction.REFRESH -> "换一批内容"; CommandAction.SET_AUTOGEN -> "自动补货开关"; CommandAction.SET_STAGE -> "切换阶段"; else -> "其他调整" }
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
            val action = runCatching { CommandAction.valueOf((o["action"] as? JsonPrimitive)?.content ?: return null) }.getOrNull() ?: return null
            if (action !in patchAllowed) return null
            val args = (o["args"] as? JsonObject)?.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() } ?: emptyMap()
            Command(action, c.source, ApplyMode.NOW, args)
        }
    }

    private fun parseVolume(raw: String): Int? = raw.trim().let {
        it.toIntOrNull()?.takeIf { v -> v in 0..100 } ?: it.toFloatOrNull()?.takeIf { v -> v.isFinite() && v in 0f..1f }?.let { v -> (v * 100f).roundToInt() }
    }

    private fun parseBoolean(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
        null -> null
        "true", "1", "on", "开", "开启", "是" -> true
        "false", "0", "off", "关", "关闭", "否" -> false
        else -> null
    }
}