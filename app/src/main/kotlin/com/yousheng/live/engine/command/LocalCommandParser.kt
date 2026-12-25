package com.yousheng.live.engine.command

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

import com.yousheng.live.core.data.SeedData
import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource

/**
 * 本地优先的语音指令引擎（V1.2 F-20）：词典 + 正则 + 数字解析，离线完成白名单命令的匹配与参数抽取。
 * 原则：否定形式先于肯定形式（「不要暂停」绝不能执行成暂停）；超界数值、未知方案/音色 → 需确认，不执行；
 * 多个分句 → PLAN_PATCH（当前条结束后整组应用）。解析不了交给上层走快捷操作 / 文字确认 / 云端。
 */
class LocalCommandParser private constructor(val lexicon: Lexicon, private val dynamicLexicon: Boolean) {
    constructor() : this(Lexicon.builtin(), true)
    constructor(lexicon: Lexicon) : this(lexicon, false)

    /** 词典：方案 / 栏目 / 音色，随用户新建内容动态更新（调用方负责传入最新列表）。 */
    class Lexicon(val presets: List<Term> = emptyList(), val categories: List<Term> = emptyList(), val voices: List<Term> = emptyList(), val stages: List<Term> = emptyList()) {
        data class Term(val id: String, val label: String, val aliases: List<String> = emptyList())

        companion object {
            private val planSyn = mapOf(
                "plan-calm" to listOf("安静", "安静一点", "慢一点", "舒缓", "静享", "安静时光"),
                "plan-life" to listOf("人间烟火", "烟火", "生活", "温暖"),
                "plan-joy" to listOf("开心", "热闹", "茶馆"),
                "plan-guofeng" to listOf("国风", "古风", "雅集"),
            )
            private val catSyn = mapOf(
                "jokes" to listOf("冷笑话", "段子"),
                "poetry" to listOf("古诗", "唐诗", "宋词", "诗"),
                "riddles" to listOf("谜语", "脑筋急转弯", "谜面"),
                "warm" to listOf("寄语", "温暖的话", "暖心话"),
                "thoughts" to listOf("感悟", "心灵鸡汤", "人生感悟"),
                "craft" to listOf("生活小知识", "小常识", "小窍门"),
                "history" to listOf("典故", "成语故事", "历史"),
                "aesthetics" to listOf("东方美学", "美学", "留白"),
                "dialogue" to listOf("对话", "聊天", "对答"),
                "nostalgia" to listOf("怀旧", "老物件", "旧时光"),
            )

            /** 从数据库刷新的方案/栏目词条（null = 还没刷新过，用随包示例兜底）。启动对账、回前台、栏目/方案改动后刷新。 */
            @Volatile private var dbPlans: List<com.yousheng.live.core.model.ProgramPlan>? = null
            @Volatile private var dbCats: List<com.yousheng.live.core.model.Category>? = null
            @Volatile private var dbVoices: List<com.yousheng.live.core.model.VoiceProfile>? = null
            suspend fun loadLexicon(db: com.yousheng.live.core.data.db.YouShengDatabase) {
                runCatching { dbPlans = db.planDao().all(); dbCats = db.categoryDao().all(); dbVoices = db.voiceProfileDao().allActive() }
            }
            fun refreshLexicon(db: com.yousheng.live.core.data.db.YouShengDatabase, scope: CoroutineScope) { scope.launch(Dispatchers.IO) { loadLexicon(db) } }
            /** 栏目显示名：数据库优先，其次随包示例，都没有返回 null（给非 suspend 的调度器/编排页用） */
            fun categoryNameOf(id: String): String? = dbCats?.firstOrNull { it.id == id }?.name ?: SeedData.categories.firstOrNull { it.id == id }?.name
            fun planNameOf(id: String): String? = dbPlans?.firstOrNull { it.id == id }?.name ?: SeedData.plans.firstOrNull { it.id == id }?.name
            /** 直播阶段词表来自当前主播档案（BroadcasterProfileRuntime），所以自定义阶段也能被语音指令命中 */
            fun builtin(): Lexicon = Lexicon(
                presets = (dbPlans ?: SeedData.plans).map { Term(it.id, it.name, planSyn[it.id].orEmpty()) },
                categories = (dbCats ?: SeedData.categories).map { Term(it.id, it.name, catSyn[it.id].orEmpty()) },
        // 语音指令认当前生效的阶段：档案自定义优先，没定义时是通用四阶段（ADR 0020）
        stages = com.yousheng.live.core.model.StageRules.of(com.yousheng.live.core.model.BroadcasterProfileRuntime.current).map { Term(it.key, it.label) }.distinctBy { it.id },
                voices = voiceTerms(),
            )

            private fun voiceTerms(): List<Term> {
                val rows = dbVoices ?: return emptyList()
                return rows.filter { !it.disabled }.mapNotNull { v ->
                    runCatching {
                        val meta = com.yousheng.live.engine.tts.VoiceCatalog.meta(v)
                        val aliases = listOfNotNull(meta.original, v.displayName).map { it.trim() }.filter { it.isNotEmpty() && it != meta.name }
                        Term(v.id, meta.name, aliases)
                    }.getOrNull()
                }.distinctBy { it.id }
            }
        }
    }

    data class Outcome(
        /** 解析出的命令；多意图时只有一条 PLAN_PATCH，子命令序列化在 args["commands"] */
        val commands: List<Command>,
        /** 需用户确认（歧义 / 超界 / 未知对象），此时 commands 为空 */
        val needsConfirm: Boolean = false,
        /** 浮窗反馈文字 */
        val message: String = "",
        /** 0–1，供日志与评测使用 */
        val confidence: Float = 0f,
    )

    private val clauseSplit = Regex("[，,。；;、]|然后|接着|再加上|加上|再来|(?<![别要不])再")
    /** 可组合进 PLAN_PATCH 的动作；其余控制类命令整句优先。 */
    /** 无分隔符多句切分时，右半允许的开头字 */
    private val RIGHT_STARTERS = "讲说来做播插加换多少音人暂继下跳收再在然关闭停要不切进第静安开"

    /** 「换成 X」里 X 是这些泛词时不是音色名 */
    private val GENERIC_WORDS = listOf("方案", "风格", "话题", "主题", "内容", "节目", "电台", "模式", "阶段", "栏目", "声音", "音色")

    private val RESUME_PHRASES = setOf("继续", "接着说", "接着播", "接着讲", "恢复播放", "恢复", "播放", "继续播放", "继续讲", "接着讲下去", "开始", "开始播放", "开始播", "开始播讲", "开播", "起播", "重新开始")

    private val composable = setOf(CommandAction.INSERT_SEGMENT, CommandAction.ADJUST_PLAN, CommandAction.SET_VOICE, CommandAction.SET_PRESET, CommandAction.SET_VOLUME)

    fun parse(text: String, source: CommandSource = CommandSource.VOICE): Outcome {
        val s = normalize(text)
        if (s.isEmpty()) return Outcome(emptyList(), message = "没有听到内容")
        val parts = s.split(clauseSplit).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            // 整句是控制类命令（如「换话题」），但若说了多句（「换话题，音乐小一点」），每句都能解析就按顺序立即执行
            val now = parts.map { single(it, source) }
            if (now.all { it != null && !it.needsConfirm }) {
                val cmds = now.flatMap { it!!.commands }
                if (cmds.any { it.action !in composable } || cmds.all { it.action == CommandAction.SET_VOLUME }) return Outcome(cmds, message = "按顺序执行：" + now.joinToString("；") { it!!.message }, confidence = 0.85f)
            }
        }
        val whole = single(s, source)
        if (whole?.needsConfirm == true) return whole
        if (parts.size >= 2) {
            val subs = ArrayList<Command>()
            for (p in parts) {
                val o = single(p, source, ApplyMode.AFTER_ITEM)
                if (o == null || o.needsConfirm) return Outcome(emptyList(), needsConfirm = true, message = "「$p」这句没听懂，整组都没执行；请把这句说简单些，或分两次说", confidence = 0.2f)
                subs += o.commands
            }
            val json = subs.joinToString(",", "[", "]") { c -> commandJson(c) }
            return Outcome(listOf(Command(CommandAction.PLAN_PATCH, source, ApplyMode.AFTER_ITEM, mapOf("commands" to json))),
                message = "当前条结束后：" + subs.joinToString("；") { describe(it) }, confidence = 0.85f)
        }
        // 没有分隔符的多句（ASR 丢了标点：「换话题音乐小一点」「少讲一点诗词多讲一些葫芦知识」）：找一个切点让两半都能解析
        val split = splitAtBoundary(s, source, whole)
        if (split != null) return split
        return whole ?: Outcome(emptyList(), message = "没听懂，可以试试「暂停」「下一条」「音乐小一点」", confidence = 0f)
    }

    /** 两半都能解析且无需确认才算；整句已是多条（PLAN_PATCH）时不试。返回 null 表示找不到。 */
    private fun splitAtBoundary(s: String, source: CommandSource, whole: Outcome?): Outcome? {
        if (s.length < 6 || whole?.commands?.size?.let { it > 1 } == true) return null
        for (i in 3..s.length - 2) {
            // 左半至少 3 字：裸「音乐」「安静」两字太弱，不该把「音乐音量小一点」切成两条
            val l = single(s.substring(0, i), source) ?: continue
            if (l.needsConfirm || l.commands.any { it.action == CommandAction.PLAN_PATCH }) continue
            // 右半必须以一个指令开头词起头（「音乐小一点」「多讲一些…」「来两条谜语」），避免把「换成温柔的女声」切成两条音色命令
            val right = s.substring(i)
            if (right.first() !in RIGHT_STARTERS) continue
            val r = single(right, source) ?: continue
            if (r.needsConfirm || r.commands.any { it.action == CommandAction.PLAN_PATCH }) continue
            val cmds = l.commands + r.commands
            return if (cmds.all { it.action in composable } && !cmds.all { it.action == CommandAction.SET_VOLUME }) patchOutcome(cmds, source, cmds.joinToString("；") { describe(it) })
            else Outcome(cmds, message = "按顺序执行：" + l.message + "；" + r.message, confidence = 0.8f)
        }
        return null
    }

    private fun patchOutcome(cmds: List<Command>, source: CommandSource, msg: String): Outcome {
        val json = cmds.joinToString(",", "[", "]") { c -> commandJson(c) }
        return Outcome(listOf(Command(CommandAction.PLAN_PATCH, source, ApplyMode.AFTER_ITEM, mapOf("commands" to json))), message = "当前条结束后：" + msg, confidence = 0.8f)
    }

    /**
     * 无参构造（生产路径）每次解析都读最新词表：数据库刷新的方案/栏目/音色 + 当前主播档案的直播阶段；
     * 传自定义 Lexicon 的构造（单元测试）严格使用传入词表，不混入全局状态。
     */
    private fun currentLexicon(): Lexicon = if (dynamicLexicon) Lexicon.builtin() else lexicon

    /** 单分句：null 表示这条完全不匹配任何规则。 */
    private fun single(s: String, source: CommandSource, mode: ApplyMode = ApplyMode.NOW): Outcome? {
        val lx = currentLexicon()
        fun ok(a: CommandAction, msg: String, vararg args: Pair<String, String>, conf: Float = 0.95f, apply: ApplyMode = mode) =
            Outcome(listOf(Command(a, source, apply, args.toMap())), message = msg, confidence = conf)
        fun confirm(msg: String, conf: Float = 0.5f) = Outcome(emptyList(), true, msg, conf)

        // —— 否定形式（先于肯定形式）——
        if (s.matches(Regex("(不要|别|不用|不需要|无需|不再)(再)?(自动)?(生成|补货)(了|啦)?")) || s.matches(Regex("(停止|关闭)(自动)?(生成|补货)"))) {
            return ok(CommandAction.SET_AUTOGEN, "已关闭自动生成，缓存内容照常播放", "enabled" to "false")
        }
        if (s.matches(Regex("(开启|打开|恢复|继续|重新)(了)?(自动)?(生成|补货)(功能)?")) || s.matches(Regex("(自动)?(生成|补货)(功能)"))) {
            return ok(CommandAction.SET_AUTOGEN, "已开启自动生成与补货", "enabled" to "true")
        }
        if (s.matches(Regex("(不要|别|不用|不需要)(暂停|停|停一下|停下|停了|暂停一下)"))) return ok(CommandAction.RESUME, "好，继续播放", conf = 0.8f)
        if (s.matches(Regex("(别|不要|不用)(再)?(讲|播|说)(这|这个|这1条|这条)(了|啦)?")) || s.matches(Regex("(这|这个|这1条|这条)(别|不要|不用)(再)?(讲|播|说)(了|啦)?")) || s.matches(Regex("(屏蔽|拉黑|禁播)(这|这个|这1条|这条)?"))) {
            return ok(CommandAction.BLOCK_CURRENT, "好的，这条以后不再讲了")
        }
        if (Regex("(这|这个|这条|这首)(不再播放|不要播|别播|别再播|不想听|跳过)").matches(s)) return ok(CommandAction.BLOCK_CURRENT, "好的，这条以后不再讲了")
        if (Regex("(不要|别|不用|不需要|无需)(再)?(换|改|调|插播|讲|来|收藏|关闭|停止|打开|开启|跳过|切|暂停).*").matches(s)) return confirm("没有做任何更改", 0.6f)

        // —— 播放控制 ——
        // 首页快捷胶囊叫「我要说话」、媒体卡片叫「接管」：文字/语音说法要和按钮文案对得上（第五轮审计实测「我要说话」「接管」都听不懂）
        if (Regex("(我|让我)(来说|讲|说)(2句|几句|一下|话)?").containsMatchIn(s) || Regex("(我来说|让我说|我讲两句|我说|我要说话|我来接管|人工接管|接管|换我说)").containsMatchIn(s)) return ok(CommandAction.HUMAN_TAKEOVER, "好，你来说，我先把音乐压低")
        if (Regex("^(暂停|停1下|停会儿|停下|停下来|停$|歇1下|歇会儿|暂停1下|休息1下|休息会儿)").containsMatchIn(s) || Regex("^(听1下|听会儿|听下)(吧|呢|啊|呀)?$").matches(s)) return ok(CommandAction.PAUSE, "已暂停", conf = if (s.startsWith("听")) 0.7f else 0.95f)
        if (Regex("(停止陪伴|别播了|不播了|停止播放|关闭陪伴|今天到这|关掉陪伴|停止播讲|停止(?![捕补自])|停播|结束播讲|关闭播讲)").containsMatchIn(s)) return ok(CommandAction.STOP, "好的，今天就到这里")
        // 「接着讲」只在后面没有别的内容时才算继续播放；「接着讲三条冷笑话」是「然后再讲三条」
        if (s.replace(Regex("(下去|吧|呢|啊|呀|哈)+$"), "") in RESUME_PHRASES) return ok(CommandAction.RESUME, "继续播放")
        if (listOf("声音", "音色").none { s.contains(it) } && Regex("(下1条|下1个|下1首|换1条|换1个|换1首|换1个话题|换话题|换个话题|跳过)").containsMatchIn(s)) return ok(CommandAction.SKIP_ITEM, "好的，换下一条")
        if (Regex("^(收藏|把这个收藏|把.{1,8}收藏|收藏这1条|收藏一?下|喜欢这(条|首|个|篇)|点赞)").containsMatchIn(s)) return ok(CommandAction.FAVORITE_CURRENT, "已收藏这条")

        // —— 时长类 ——
        if (Regex("(只|就)?(放|听|播)?音乐(\\d+分钟)?").matches(s) || s.contains("只放音乐") || s.contains("只听音乐") ||
            Regex("^(我)?(想|要)?(听|放|播)(点|些|一首|1首|首|会儿|一会|一会儿)?(轻)?音乐(吧|呢|啊|呀)?$").matches(s) ||
            Regex("^(我)?(想|要)?来(点|些|首|一首|1首)?(轻)?音乐(吧|呢|啊|呀)?$").matches(s) ||
            Regex("^(放|听|播)(\\d+分钟)(的)?(轻)?音乐(吧|呢|啊|呀)?$").matches(s) || s == "轻音乐") {
            val minutes = minutesOf(s) ?: 5
            return if (minutes !in 1..180) confirm("只听音乐 $minutes 分钟超出范围（1–180）") else ok(CommandAction.MUSIC_ONLY, "只听音乐 $minutes 分钟", "minutes" to minutes.toString())
        }
        // 「换个主题」：指明栏目走 THEME 焕新；没指明时给示例提示，绝不落到「换成名为主题的音色」
        if (Regex("^(换个|换一个)主题").containsMatchIn(s)) {
            val cat = matchTerm(s, lx.categories)
            if (cat != null && Regex("(讲|说|来|点)").containsMatchIn(s)) {
                return ok(CommandAction.REFRESH, "好的，换个「" + cat.label + "」主题", "mode" to "theme", "categoryId" to cat.id, "theme" to cat.label)
            }
            val topic = Regex("(讲点|讲些|说点|说些|来点|来些|多讲点|多讲些|聊聊)([^，。]{1,20})").find(s)?.groupValues?.get(2)?.trim()?.trimEnd('的')
            if (!topic.isNullOrBlank()) {
                return ok(CommandAction.REFRESH, "好的，换个「" + topic + "」主题", "mode" to "theme", "theme" to topic)
            }
            return confirm("想换个什么主题？可以说「换个主题，讲点冷笑话」，或到首页「焕新」里选「换主题」", 0.6f)
        }
        // 「换成/切到/切换到 ××」且 ×× 命中方案（如内置方案「安静时光」）：先判切方案，不能被「安静/留白/古风」抢成静音或插播
        if (Regex("^(换成|换个|切换到|切换成|切换|切到|换到)(方案)?").containsMatchIn(s) && !s.contains("声音") && !s.contains("音色")) {
            matchTerm(s, lx.presets)?.let { t -> return ok(CommandAction.SET_PRESET, "好的，换成「" + t.label + "」", "id" to t.id, conf = 0.95f) }
        }
        if (listOf("安静", "静音", "别说话", "留白").any { s.contains(it) } && !s.contains("点") && !s.contains("方案") && !s.contains("计划") && !s.contains("安静时光") && matchTerm(s, lx.presets)?.let { it.label in s && it.label.length >= 3 } != true) {
            val minutes = minutesOf(s) ?: 2
            return if (minutes !in 1..60) confirm("留白 $minutes 分钟超出范围（1–60）") else ok(CommandAction.SILENCE, "好的，安静 $minutes 分钟", "minutes" to minutes.toString())
        }

        // —— 音量 ——
        volumeOf(s)?.let { (ch, args, msg) -> return ok(CommandAction.SET_VOLUME, msg, *args, conf = 0.9f) }
        if (listOf("音量", "音乐", "人声", "播讲", "声音").any { s.contains(it) } && Regex("(调到|设到|设为|到|设置为|调成)\\d+").containsMatchIn(s)) {
            return confirm("音量要在 0–100 之间", 0.5f)
        }

        // —— 内容刷新 / 原创比例 ——
        if (Regex("(今天)?(内容|节目)?(换1批|换个内容|刷新|换新)").containsMatchIn(s)) return ok(CommandAction.REFRESH, "好的，后面的内容换一批", "mode" to "fresh")
        Regex("(原创|AI|ai|自己写的|生成)(的)?(内容)?(多1点|多1些|多点儿|少1点|少1些|少点|多点)").find(s)?.let {
            val delta = if (it.value.contains("少")) "-0.1" else "+0.1"
            return ok(CommandAction.SET_AI_RATIO, if (delta.startsWith("-")) "好的，原创少一点" else "好的，原创多一点", "delta" to delta, conf = 0.9f)
        }

        // —— 直播阶段（「切到制作阶段」「进入展示」）：标签来自主播档案；先于栏目插播判断，避免自定义阶段名含「笑话/读诗」时被当成插播栏目 ——
        if (lx.stages.isNotEmpty()) {
            val labels = lx.stages.map { it.label }.sortedByDescending { it.length }.map { Regex.escape(it) }.joinToString("|")
            Regex("^(现在|这会儿|接下来|等下|待会儿|马上|先)?(进入|切到|切换到|切换成|换成|转到|回到|返回|开始)($labels)(阶段|环节|模式)?").find(s)?.let { m ->
                val stage = lx.stages.firstOrNull { st -> st.label == m.groupValues[3] } ?: return@let
                return ok(CommandAction.SET_STAGE, "好的，进入" + stage.label + "阶段", "stage" to stage.id)
            }
        }
        // —— 插播 / 调整比例（先于方案，避免「冷笑话」被当成方案别名）——
        insertOrAdjust(s, source, mode)?.let { return it }

        // —— 栏目名单独出现（「来个冷笑话」/「冷笑话」/「今天的葫芦知识」）→ 当前条后插一条 ——
        // 去掉口语填充词后剩下的正好是栏目名或别名才算，避免把整句话误判成栏目。
        val core = s.replace(Regex("^(今天|现在|等下|待会儿|接下来)?(想|要|来|给我|帮我|请)?(听|讲|说|播|放|插播|加)?(1个|一个|个|条|点|些|一段|几条|1首|首|篇|1篇|段)?(的)?"), "").replace(Regex("(吧|呢|啊|呀|一下|好了)$"), "")
        // 「换成/切换」开头的留给方案规则（「换成葫芦知识」是方案别名，「今天的葫芦知识」是栏目插播）。
        if (!Regex("(换成|换个|切换|切到|进入|转到|回到|阶段|环节|方案)").containsMatchIn(s)) matchTerm(core, lx.categories)?.let { t -> return ok(CommandAction.INSERT_SEGMENT, "好的，等这条讲完来一条" + t.label, "categoryId" to t.id, "count" to "1", conf = 0.7f, apply = ApplyMode.AFTER_ITEM) }
        // 方案名单独出现（「人间烟火」）→ 切方案；含「换成/切换」的交给下方方案规则给出更明确的反馈
        if (!Regex("(换成|换个|切换|方案)").containsMatchIn(s)) matchTerm(core, lx.presets)?.let { t -> return ok(CommandAction.SET_PRESET, "好的，换成「" + t.label + "」", "id" to t.id, conf = 0.7f) }
        // —— 救场（「救场一下」「说个笑话」「来句救场的」）：插一条笑话/谜语/寄语 ——
        if (Regex("(救场|救急|接不住|冷场|缓和)").containsMatchIn(s) || Regex("^(说|来|讲|插播)(1个|一个|个|条)?(笑话|段子|谜语)").containsMatchIn(s)) {
            val cat = when { s.contains("谜语") -> "riddles"; s.contains("寄语") || s.contains("暖心") -> "warm"; else -> "jokes" }
            // 没点名的泛救场（「救场一下」「冷场了」）允许跨栏目找轻松/可播内容救急；点名笑话/谜语的绝不拿别的主题冒充
            val generic = Regex("(救场|救急|接不住|冷场|缓和)").containsMatchIn(s) && !Regex("笑话|段子|谜语|寄语|暖心").containsMatchIn(s)
            if (generic) return ok(CommandAction.INSERT_SEGMENT, "好的，插一条救场内容", "categoryId" to cat, "count" to "1", "rescue" to "true", conf = 0.9f)
            return ok(CommandAction.INSERT_SEGMENT, "好的，插一条救场内容", "categoryId" to cat, "count" to "1", conf = 0.9f)
        }
        // —— 方案 ——
        if (s.contains("语速") || s.contains("讲快") || s.contains("讲慢")) return confirm("语速要在页面上调：改整体快慢去「方案 → 编辑 → 语速」，改某个声音去「音色管理 → 编辑 → 语速」", 0.5f)
        if (listOf("换成", "换个", "切换", "风格", "方案", "安静1点", "开心1点", "热闹", "慢1点").any { s.contains(it) } && !s.contains("声音") && !s.contains("女声") && !s.contains("男声")) {
            matchTerm(s, lx.presets)?.let { t -> return ok(CommandAction.SET_PRESET, "好的，换成「" + t.label + "」", "id" to t.id, conf = if (s.contains(t.label)) 0.95f else 0.75f) }
            val name = Regex("(换成|换个|切换到|切换|要|来)(1个|一个)?(.+)").find(s)?.groupValues?.get(3)?.trim()
            if (name != null && name.length in 2..12) {
                // 「换成小雅」：不是方案名，就当音色名交给服务按名字找（找不到时服务会列出可选项）
                if (Regex("^(换成|换个|切换到|切换)").containsMatchIn(s)) {
                    // 「切换方案」「换成深夜电台」：说的是方案/风格，不是某个音色 → 需确认，不执行
                    if (GENERIC_WORDS.any { name.contains(it) }) return confirm("没有找到方案「$name」，要打开方案列表吗？", 0.4f)
                    return ok(CommandAction.SET_VOICE, "好的，下一条换成「$name」", "query" to name, conf = 0.5f)
                }
                return confirm("没有找到方案「$name」，要打开方案列表吗？", 0.4f)
            }
        }

        // 「用知夏的声音」「用知夏的音色」：按名字换音色（性别词交给下方音色规则）
        Regex("^(?:用|换用)(.+?)(?:的)?(?:声音|音色)$").find(s)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty() && q.length <= 12 && !q.contains("女") && !q.contains("男")) {
                matchTerm(q, lx.voices)?.let { t -> return ok(CommandAction.SET_VOICE, "好的，下一条换成「" + t.label + "」", "id" to t.id) }
                return ok(CommandAction.SET_VOICE, "好的，下一条换成「$q」", "query" to q, conf = 0.7f)
            }
        }
        // —— 音色 ——
        if (listOf("女声", "男声", "音色", "温柔", "甜", "磁性", "沉稳").any { s.contains(it) } || (s.contains("声音") && listOf("换", "改", "调").any { s.contains(it) }) || (listOf("女", "男").any { s.contains(it) } && listOf("换", "改", "调", "切").any { s.contains(it) })) {
            matchTerm(s, lx.voices)?.let { t -> return ok(CommandAction.SET_VOICE, "好的，下一条换成「" + t.label + "」", "id" to t.id) }
            val gender = when { s.contains("女") -> "female"; s.contains("男") -> "male"; else -> null }
            val tag = listOf("温柔", "甜", "磁性", "沉稳", "活泼", "开心", "欢快", "清亮", "年轻", "成熟", "沙哑").firstOrNull { s.contains(it) }
            if (gender != null || tag != null) {
                val args = ArrayList<Pair<String, String>>()
                gender?.let { args += "gender" to it }
                tag?.let { args += "tag" to it }
                val label = (if (gender == "female") "女声" else if (gender == "male") "男声" else "声音") + (tag?.let { "（$it）" } ?: "")
                return ok(CommandAction.SET_VOICE, "好的，下一条换成$label", *args.toTypedArray(), conf = 0.85f)
            }
            if (s.contains("声音") || s.contains("音色")) return confirm("想换成什么样的声音？可以到「更多 → 音色管理」选择", 0.4f)
        }


        return null
    }

    private fun insertOrAdjust(s: String, source: CommandSource, mode: ApplyMode): Outcome? {
        val lx = currentLexicon()
        val more = Regex("(多讲|多说|多来|多播|多放|多1点|多1些|多点儿|加1点|加些)").containsMatchIn(s)
        val less = Regex("(少讲|少说|少来|少播|少1点|少1些|减些)").containsMatchIn(s)
        val cat = matchTerm(s, lx.categories)
        if ((more || less) && cat != null) {
            val delta = if (more) "+1" else "-1"
            return Outcome(listOf(Command(CommandAction.ADJUST_PLAN, source, mode, mapOf("action" to "weights", "categoryId" to cat.id, "delta" to delta))),
                message = "好的，" + (if (more) "多讲一些" else "少一点") + cat.label, confidence = 0.85f)
        }
        val m = Regex("""^(接下来|等这条讲完|待会儿|先|接着|然后|再|在|我想)?(讲|说|来|播|放|听|插播|加|插|安排)?(\d+|几)(个|条|段|分钟|首|篇)?(的)?(.+)""").find(s) ?: return null
        // 插播总是当前条结束后生效，可撤销
        val mode = ApplyMode.AFTER_ITEM
        val n = if (m.groupValues[3] == "几") 3 else m.groupValues[3].toInt()
        val unit = m.groupValues[4]
        val t = matchTerm(m.groupValues[6], lx.categories) ?: when {
            Regex("(笑话|段子)").containsMatchIn(m.groupValues[6]) -> Lexicon.Term("jokes", "笑话")
            Regex("谜语").containsMatchIn(m.groupValues[6]) -> Lexicon.Term("riddles", "谜语")
            else -> return null
        }
        return when (unit) {
            "分钟" -> if (n !in 1..60) Outcome(emptyList(), true, "插播 " + n + " 分钟超出范围（1–60）", 0.5f)
            else Outcome(listOf(Command(CommandAction.INSERT_SEGMENT, source, mode, mapOf("categoryId" to t.id, "minutes" to n.toString()))), message = "好的，" + n + " 分钟" + t.label, confidence = 0.85f)
            else -> if (n !in 1..20) Outcome(emptyList(), true, "一次最多插播 20 条", 0.5f)
            else Outcome(listOf(Command(CommandAction.INSERT_SEGMENT, source, mode, mapOf("categoryId" to t.id, "count" to n.toString()))), message = "好的，等这条讲完来 " + n + " 条" + t.label + "，好吗", confidence = 0.9f)
        }
    }

    private fun volumeOf(s: String): Triple<VolumeChannel, Array<Pair<String, String>>, String>? {
        val channel = when { s.contains("音乐") -> VolumeChannel.MUSIC; listOf("人声", "播讲", "声音", "音量").any { s.contains(it) } -> VolumeChannel.VOICE; Regex("^(小|大|轻|响|低|高)").containsMatchIn(s) -> VolumeChannel.VOICE; else -> null } ?: return null
        Regex("(调到|设到|设为|设置为|调成|到)(\\d+)").find(s)?.let { m ->
            val v = m.groupValues[2].toInt()
            if (v !in 0..100) return null
            return Triple(channel, arrayOf("channel" to channel.key, "value" to v.toString()), channel.label + "音量 $v")
        }
        if (Regex("(小1点|小点|小点儿|小1些|轻1点|低1点|小声)").containsMatchIn(s)) return Triple(channel, arrayOf("channel" to channel.key, "delta" to "-10"), channel.label + "小一点")
        if (Regex("(大1点|大点|大点儿|大1些|响1点|高1点|大声)").containsMatchIn(s)) return Triple(channel, arrayOf("channel" to channel.key, "delta" to "+10"), channel.label + "大一点")
        return null
    }

    private fun minutesOf(s: String): Int? = Regex("(\\d+)分钟").find(s)?.groupValues?.get(1)?.toIntOrNull()

    /** 精确（名称或别名）→ 包含 → 编辑距离容错（「胡说八道」→「葫说八道」）。 */
    private fun matchTerm(s: String, terms: List<Lexicon.Term>): Lexicon.Term? {
        terms.firstOrNull { t -> s == t.label || t.aliases.any { s == it } }?.let { return it }
        terms.firstOrNull { t -> s.contains(t.label) || t.aliases.any { s.contains(it) } }?.let { return it }
        return terms.firstOrNull { t -> (listOf(t.label) + t.aliases).any { a -> a.length >= 3 && fuzzyContains(s, a) } }
    }

    private fun fuzzyContains(s: String, a: String): Boolean {
        if (s.length < a.length) return false
        val tol = if (a.length >= 6) 2 else 1
        return (0..s.length - a.length).any { i -> levenshtein(s.substring(i, i + a.length), a, tol) <= tol }
    }

    private fun levenshtein(a: String, b: String, max: Int): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            if (cur.min() > max) return max + 1
            prev = cur
        }
        return prev[b.length]
    }

    private fun jsonEsc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun commandJson(c: Command): String =
        "{\"action\":\"" + c.action.name + "\",\"args\":{" + c.args.entries.joinToString(",") { (k, v) -> "\"" + jsonEsc(k) + "\":\"" + jsonEsc(v) + "\"" } + "}}"

    private fun describe(c: Command): String {
        val lx = currentLexicon()
        val cat = lx.categories.firstOrNull { it.id == c.args["categoryId"] }?.label ?: mapOf("jokes" to "笑话", "riddles" to "谜语", "warm" to "温暖寄语")[c.args["categoryId"]].orEmpty()
        return when (c.action) {
            CommandAction.INSERT_SEGMENT -> "插播 " + (c.args["count"]?.let { "$it 条" } ?: c.args["minutes"]?.let { "$it 分钟" } ?: "1 条") + cat
            CommandAction.ADJUST_PLAN -> (if (c.args["delta"]?.startsWith("-") == true) "少一点" else "多讲一些") + cat
            CommandAction.SET_VOICE -> when {
                c.args["tag"] != null || c.args["gender"] != null -> "换" + (c.args["tag"] ?: "") + (if (c.args["gender"] == "female") "女声" else if (c.args["gender"] == "male") "男声" else "")
                else -> {
                    val q = c.args["query"] ?: lx.voices.firstOrNull { it.id == c.args["id"] }?.label ?: c.args["id"].orEmpty()
                    if (q.isNotEmpty()) "换成「$q」" else "换音色"
                }
            }
            CommandAction.SET_PRESET -> {
                val name = lx.presets.firstOrNull { it.id == c.args["id"] }?.label ?: c.args["id"].orEmpty()
                if (name.isNotEmpty()) "切到「$name」" else "切方案"
            }
            CommandAction.SET_VOLUME -> {
                val ch = if (c.args["channel"] == "music") "音乐" else "人声"
                when {
                    c.args["value"] != null -> ch + "调到 " + c.args["value"] + "%"
                    c.args["delta"]?.startsWith("-") == true -> ch + "小一点"
                    else -> ch + "大一点"
                }
            }
            else -> c.action.name
        }
    }

    companion object {
        suspend fun loadLexicon(db: com.yousheng.live.core.data.db.YouShengDatabase) = Lexicon.loadLexicon(db)
        fun refreshLexicon(db: com.yousheng.live.core.data.db.YouShengDatabase, scope: CoroutineScope) = Lexicon.refreshLexicon(db, scope)
        fun categoryNameOf(id: String): String? = Lexicon.categoryNameOf(id)
        fun planNameOf(id: String): String? = Lexicon.planNameOf(id)
        private val digitWords = mapOf('零' to 0, '一' to 1, '二' to 2, '两' to 2, '俩' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
        private val unitWords = mapOf('十' to 10, '百' to 100)
        private val unitSuffix = setOf('个', '条', '点', '些', '句', '段', '批', '下', '位', '首', '篇', '分', '秒', '倍', '成', '期', '轮')
        private val valuePrefix = setOf('到', '为', '成', '是')

        /** 简单中文数字：十/十五/二十/二十五/一百/一百二十；不支持小数与「仟」。 */
        fun cnNumber(run: String): Int? {
            var total = 0
            var cur = 0
            for (ch in run) {
                val d = digitWords[ch]
                if (d != null) { cur = if (cur == 0 && ch != '零') d else cur * 10 + d } else {
                    val u = unitWords[ch] ?: return null
                    total += (if (cur == 0) 1 else cur) * u
                    cur = 0
                }
            }
            return total + cur
        }

        /** 同音纠错表（只收真机实测出现过的误听，不做泛化猜测）。 */
        private val ASR_FIX = listOf(
            "别插不" to "别插播", "憋簸了" to "别播了", "知放" to "只放", "置放" to "只放", "支放" to "只放", "知听" to "只听", "置听" to "只听",
            "就场" to "救场", "捕货" to "补货", "改称" to "改成", "男生" to "男声", "女生" to "女声",
        )

        /** 去空白、全角数字转半角、中文数字转阿拉伯数字（「三分钟」→「3分钟」），标点保留给分句切分。 */
        fun normalize(text: String): String {
            val t = text.filterNot { it.isWhitespace() }.map { c -> if (c in '０'..'９') '0' + (c - '０') else c }.joinToString("")
            val sb = StringBuilder()
            var i = 0
            while (i < t.length) {
                val c = t[i]
                if (c in digitWords || c in unitWords) {
                    var j = i
                    while (j < t.length && (t[j] in digitWords || t[j] in unitWords)) j++
                    val n = cnNumber(t.substring(i, j))
                    // 仅当后接量词或前接「到/为/成/是」才转换，避免「胡说八道」被转成「胡说8道」
                    val followed = j < t.length && t[j] in unitSuffix
                    val preceded = i > 0 && t[i - 1] in valuePrefix
                    if (n != null && (followed || preceded)) sb.append(n) else sb.append(t, i, j)
                    i = j
                } else { sb.append(c); i++ }
            }
            // ASR 常在句尾带「。」（SenseVoice 每句都加），整句 matches 规则会因此失配；只去首尾标点，句中标点留给分句
            var r = sb.toString().trim { it in "。！？!?．.,，、；;:：" }
            // 真机 POC-08（Paraformer 135 条）里的高频同音误听：纠错后规则才能命中
            for ((bad, good) in ASR_FIX) r = r.replace(bad, good)
            r = Regex("(?<=[0-9])调").replace(r, "条") // 「三条」被听成「三调」
            r = Regex("人生(?=小|大|调|掉|轻|响|低|高|音量|声音)").replace(r, "人声")
            return r
        }
    }
}
