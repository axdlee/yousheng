package com.yousheng.live.engine.ai

import com.yousheng.live.core.data.PlanCodec
import com.yousheng.live.core.data.TextNormalizer
import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.GeneratedItem
import com.yousheng.live.core.model.GeneratedSegment
import com.yousheng.live.core.model.GenerationRequest
import com.yousheng.live.core.model.GenerationResponse
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.MaterialSegment
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.core.model.SoundDelivery
import com.yousheng.live.core.model.SoundScript
import com.yousheng.live.core.model.SoundScriptSegment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/** 栏目表演策略 + 生成约束（PRD F-12 V1.2 两张表）。 */
data class CategoryDirection(
    val label: String,
    val delivery: SoundDelivery,
    val technique: String,
    val constraintGroup: String,
)

object CategoryDirections {
    private fun dir(label: String, emotion: String, pace: Float, style: String, technique: String, group: String) =
        CategoryDirection(label, SoundDelivery(emotion, 0.6f, style, pace), technique, group)

    const val POETRY = "古诗与名句"
    const val JOKE = "笑话与谜题"
    const val FACT = "历史 / 工艺 / 商品"
    const val STORY = "故事 / 感悟 / 双人对话"

    val byCategory: Map<String, CategoryDirection> = mapOf(
        "poetry" to dir("古典诗词", "典雅沉静", 0.9f, "舒缓", "韵律断句、留白；原文锁定不改，AI 仅赏析", POETRY),
        "thoughts" to dir("人生哲理", "真诚感慨", 1.0f, "中慢", "重音与余韵", STORY),
        "jokes" to dir("冷笑话", "一本正经俏皮", 1.05f, "先慢后快", "包袱前停顿、反转重读", JOKE),
        "nostalgia" to dir("怀旧故事", "怀念感慨", 0.95f, "中慢", "情绪递进", STORY),
        "work-story" to dir("怀旧故事", "怀念感慨", 0.95f, "中慢", "情绪递进", STORY),
        "warm" to dir("温暖治愈", "温柔亲切", 0.95f, "舒缓", "轻声、自然呼吸", STORY),
        "riddles" to dir("猜谜", "调皮神秘", 1.0f, "分段", "揭晓前等待", JOKE),
        "dialogue" to dir("双人对话", "动态", 1.0f, "自然交替", "接话、反问、笑声", STORY),
        "aesthetics" to dir("东方美学", "从容典雅", 0.9f, "慢", "诗意留白", STORY),
        "gourd-craft" to dir("产品 / 工艺知识", "自然热情", 1.0f, "中速", "聊天感、关键词强调", FACT),
        "craft" to dir("产品 / 工艺知识", "自然热情", 1.0f, "中速", "聊天感、关键词强调", FACT),
        "gourd-culture" to dir("产品 / 工艺知识", "真诚感慨", 0.95f, "中速", "寓意层层递进", FACT),
        "history" to dir("悬念故事", "好奇讲述", 0.95f, "渐变", "停顿、压低声音", FACT),
    )

    val constraints: Map<String, String> = mapOf(
        POETRY to "从原文库检索、保留作者出处；AI 赏析独立字段；原创仿古明确标注。",
        JOKE to "短、自然、有反转；家庭友好，避免人身攻击、重复梗；谜面答案逻辑一致。",
        FACT to "引用已确认事实；来源不足就拒绝该条或生成非事实型内容，不虚构商品承诺。",
        STORY to "节奏与听感优先；原创身份；双人对话分段并绑定音色；不持续说教。",
    )

    val default: CategoryDirection = dir("日常陪伴", "随和轻松", 1.0f, "自然", "口语语气词", STORY)

    fun of(categoryId: String): CategoryDirection = byCategory[categoryId] ?: default
}

/**
 * F-12 结构化原创：构造提示词 → 调模型 → 逐条校验（长度/禁题/精确与近似去重）→ 产出素材草稿（UNREVIEWED）与声音剧本。
 * parse() 是纯函数，单测覆盖；不整批吞错误，被拒条目带原因返回。
 */
class ContentGenerator(
    private val client: LlmClient,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Result(val items: List<Material>, val rejected: List<Pair<String, String>>, val usage: AiCallLog? = null)

    // encodeDefaults = true：请求 JSON 显式带上 count / interpret / duoHost 等默认值字段，弱模型不依赖 system 提示词里的条数数字也不会把默认 count=3 漏掉（默认省略导致 mock/弱模型按 1 条产出）
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    suspend fun generate(
        req: GenerationRequest,
        config: LlmConfig,
        existing: List<Material>,
        recentTitles: List<String> = emptyList(),
        onCall: (AiCallLog) -> Unit = {},
    ): Result {
        val (system, user) = buildPrompt(req, recentTitles)
        // 讲解类一条 700–1200 字，segments/soundScript 还会把正文再带一遍：每条按 3600 token 预算（上限 16000）；flash 写长稿常超 60 s，超时下限 240 s
        // 用户 12-20：生成预算放宽松、留足余量。流式读取后总时长不再卡死（只有 90 s 不来数据才算卡住），timeout 只是兜底；token 上限按每条 4200 给到 32000
        val genCfg = config.copy(timeoutSec = maxOf(config.timeoutSec, 480))
        val root = client.chatJson(genCfg, system, user, "generate:" + req.categoryId, config.model, maxOutputTokens = maxOf(config.maxOutputTokens, 1000 + 4200 * req.count).coerceAtMost(32_000), onCall = onCall)
        val short = ArrayList<GeneratedItem>()
        val first = parse(req, root.toString(), existing) { short += it }
        if (short.isEmpty()) return first
        // 过短不直接丢：给模型一次扩写机会（保持标题与立意，补背景、细节、例子，不重复已写内容）
        val spec = ContentSpec.of(req.categoryId)
        val accepted = ArrayList(first.items)
        val rejected = ArrayList(first.rejected)
        for (item in short) {
            val name = item.title.ifBlank { item.speechText.take(16) }
            val (sys, usr) = expandPrompt(req, json.encodeToString(GeneratedItem.serializer(), item), spec)
            // runCatching 会吞掉 CancellationException：作业被取消时必须原样抛出
            // 扩写要把整条 JSON（正文 + segments + 声音剧本，正文会再带一遍）重写一遍，4000 token 真机实测被截断成无效 JSON，给 12000
            val out = try { kotlin.Result.success(client.chatJson(genCfg, sys, usr, "expand:" + req.categoryId, config.model, maxOutputTokens = 12_000, onCall = onCall)) }
                catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (t: Throwable) { kotlin.Result.failure(t) }
                .getOrElse { e -> AiLog.log("expand:" + req.categoryId + " 扩写失败，保留原稿：" + LlmClient.redact(e.message?.take(120) ?: e.javaClass.simpleName)); null }
            // 扩写不是目的，稿子能播才是：扩写没拿到结果就用原稿（parse 已保证不低于可播下限）。真机 2026-12-20：改写 0 条拒绝 2 条全是 574–699 字差几十字不到 700
            if (out == null) { accepted += toMaterial(item, req, CategoryDirections.of(req.categoryId)); continue }
            // 第二次 parse 同样接住「仍偏短」的条目：否则既不进 items 也不进 rejected，日志原因就是空的（真机 12-20 14:06）
            val stillShort = ArrayList<GeneratedItem>()
            val again = parse(req.copy(count = 1), out.toString(), existing + accepted) { stillShort += it }
            if (again.items.isNotEmpty()) { accepted += again.items; rejected.removeAll { it.first == name } }
            else {
                accepted += toMaterial(item, req, CategoryDirections.of(req.categoryId))
                val why = if (stillShort.isNotEmpty()) "扩写后仍只有 " + stillShort.first().speechText.length + " 字（栏目下限 " + spec.minChars + "）" else again.rejected.joinToString("；") { it.second }.ifBlank { "模型没返回可用条目" }
                AiLog.log("expand:" + req.categoryId + " 扩写稿未通过校验，保留原稿：" + why)
            }
        }
        return Result(accepted, rejected)
    }

    /** 扩写提示：只在条目低于篇幅下限时使用；要求沿用原立意与风格把稿子写满，而不是另起一篇。 */
    internal fun expandPrompt(req: GenerationRequest, itemJson: String, spec: ContentSpec.Spec): Pair<String, String> {
        val system = "你是家庭直播间的「AI 主播」编剧。下面这条口播稿写得太短（不足 " + spec.minChars + " 字），请把它扩写成 " + spec.range + " 字的完整节目稿。\n" +
            "要求：\n" +
            "1. 沿用原标题、立意与语气，不另起一篇；已写的句子可以保留，但要补足背景、来龙去脉、细节、画面、例子或与当下生活的联系，把每个点讲透，不要用空话凑字。\n" +
            "2. 只输出一个 JSON 对象，字段与输入相同：title, displayText, speechText, tags[], emotion, estimatedSeconds, segments[], factClaims[], soundScript{}；segments 按语义一句一段并给 pauseAfterMs，soundScript 给每句 emotion/emphasis。\n" +
            "3. speechText 是朗读原文，不要 Markdown 或舞台提示。"
        return system to ("{\"item\":" + itemJson + "}")
    }

    fun buildPrompt(req: GenerationRequest, recentTitles: List<String> = emptyList()): Pair<String, String> {
        val d = CategoryDirections.of(req.categoryId)
        val constraint = CategoryDirections.constraints[d.constraintGroup] ?: ""
        // 篇幅按栏目内容规格（ContentSpec）：诗词/典故 700–1200 字，感悟/手艺 500–900 字，笑话/谜语短
        val range = req.lengthRange.ifBlank { ContentSpec.rangeOf(req.categoryId) }
        val system = """你是家庭直播间的「AI 主播」编剧兼语音导演，为栏目「${d.label}」创作可直接朗读的中文口播内容，并同时给出声音剧本（SoundScript）。
硬性要求：
1. 只输出一个 JSON 对象：{"schemaVersion":1,"items":[...]}，items 必须恰好 ${req.count} 条、每条 speechText ${range} 字，不要因为篇幅只写一条或把几首诗合成一条。每条 item 字段：title, displayText, speechText, tags[], emotion, estimatedSeconds, segments[], factClaims[], soundScript{}。
2. speechText 是朗读原文：口语化、有温度、不输出冗长 AI 腔；不要 Markdown、括号说明或舞台提示写进正文，情绪、重读、停顿只放在 segments 与 soundScript 里。
3. 区分三类内容：可信事实（factClaims 只写确有其事的内容，来源不足就不写）、参考风格（referenceExamples 只借鉴语气与节奏，禁止复制或近似改写）、待生成内容。
4. 禁止：冒名引文、虚假商品承诺、低俗/歧视、内容重复、假装读取观众评论。
5. 本栏目表演策略：情绪「${d.delivery.emotion}」，节奏${d.delivery.style}，技巧：${d.technique}。
6. 本栏目生成约束：$constraint
7. 长度 ${range}（按 speechText 中文正文计，不含 segments 与 soundScript）；宁少讲一个点也要讲透，但不要两三句就收尾；语言 ${req.language}。
8. 不要把内容切得过碎，保持情绪连贯与音色一致；停顿用 segments[].pauseAfterMs（毫秒）表示，由音频引擎精确插入。
9. knowledgeFacts 是主播亲自确认过的事实（手艺经历、工艺、商品参数与价格、观众常问），可以放心引用；不在其中的商品参数、价格、经历一律不得编造。
${if (req.persona.isNotBlank()) "10. persona 是主播自己写的人设与语言风格，所有内容都用这个口吻与称呼，不得与之矛盾。" else ""}
${if (req.theme.isNotBlank()) "本次指定主题方向：「${req.theme}」。所有条目都要围绕这个主题从不同角度展开，不要写成与主题无关的泛泛内容。" else ""}
${if (req.interpret) interpretBlock(req) else ""}
soundScript 结构：{"categoryId":"${req.categoryId}","voiceProfileId":"","delivery":{"emotion":"","intensity":0.6,"style":"","pace":1.0},"segments":[{"type":"speech","text":"","emotion":null,"emphasis":[],"paralinguistic":null},{"type":"pause","durationMs":800},{"type":"expression","expression":"","intensity":0.6}]}；paralinguistic 只能取 laughter / sigh / breath。
${if (req.duoHost) "本档节目是双主持（主播 = 主音色，搭档 = 第二音色）：segments 每段必须给 speaker（只能是「主播」或「搭档」），写成两人自然交替的对话式播讲：主播主讲，搭档接话、反问、感叹、补充；讲解类栏目主播为主、搭档只接话 3–6 次；不要写成一个人的独白，也不要出现第三个人。" else "doubleSpeaker 栏目（双人对话）必须在 segments 里给 speaker（如「主播」「搭档」）。"}"""
        val user = buildJsonObject {
            put("request", json.encodeToJsonElement(GenerationRequest.serializer(), req))
            put("近期已播、请勿重复的标题", JsonArray(recentTitles.take(30).map { JsonPrimitive(it) }))
        }.toString()
        return system to user
    }

    /** 解读时「往直播主题靠」的那一条：主题来自主播档案；没有主题就不提 */
    private fun GenerationRequest.topicsLine(): String {
        val t = topics.filter { it.isNotBlank() }
        if (t.isEmpty()) return "- 与手上的活、慢生活有自然关联时，用比喻或类比轻轻带过去，不牵强；没有关联就不要硬靠。"
        return "- 与「" + t.joinToString("、") + "」有自然关联时，用比喻或类比轻轻带过去，不牵强；没有关联就不要硬靠。"
    }

    /** 素材来源（锚点）按栏目类型区分：非诗词栏目的感悟/故事以生活事件为锚，诗词只能点缀（2026-12-19 模拟器实测 flash 在「生活感悟」也整条围绕一首诗写） */
    private fun anchorLine(req: GenerationRequest): String = when (CategoryDirections.of(req.categoryId).constraintGroup) {
        CategoryDirections.POETRY -> "- 素材来源：以一首诗或一句名句为锚，围绕它展开。"
        CategoryDirections.JOKE -> "- 素材来源：生活里的小尴尬、工作趣事、观众可能问的问题；不要围绕诗词写。"
        CategoryDirections.FACT -> "- 素材来源：主播确认过的事实与经历；没有事实支撑就写经历型感悟，不围绕诗词写。"
        else -> "- 素材来源：以生活事件、工作处境、家庭、直播间里的人、主播自己的经历为锚；诗词名句最多点缀一句，不要整条围绕一首诗或一位古人展开。"
    }

    /** 解读式播讲规则（用户 2026-12-19 方向调整）：不朗读，像专业解读主播一样带着自己的理解讲给成年观众。 */
    fun interpretBlock(req: GenerationRequest): String {
        val sb = StringBuilder(
            "11. 本条是「解读式播讲」，不是朗读：像一个有自己理解的专业解读主播在跟成年观众聊天。\n" +
            "- 开场 1–2 句先把人拉进来：一个画面、一个反差或一个问题；严禁「先读全文、再逐句解释」的模板，也不要报幕式地说「今天给大家讲…」。\n" +
            "- 篇幅要撑得起一段节目：围绕作品讲出层次——作者与处境、写作缘起或典故（有据可考才讲，拿不准就不编）、关键句逐联品读、意象与美、再落到今天的我们（工作、家庭、中年心境）；每个点讲透再往下走，不要两三句就收尾。\n" +
            "- 用自己的理解把作品和现实生活连起来：工作、家庭、中年心境、手上的活、直播间里的人；接地气、有画面、让人感同身受；可以浅白也可以深一点，但不说教、不故作高深、不堆术语。\n" +
            (req.topicsLine()) + "\n" +
            anchorLine(req) + "\n" +
            "- 诗词类：原作只挑最打动人的关键句嵌入讲解，不全文背诵；面向成年人，重意境、感悟与美；不要挑妇孺皆知的篇目来凑数。\n" +
            "- 全程有情绪起伏与语气：segments 按语义切句（一句一段）；soundScript.segments 给每句 emotion（中性/高兴/悲伤/愤怒/恐惧/厌恶/惊讶）、emphasis（要重读的词）、paralinguistic（sigh / breath / laughter，少用）、pause；语气词（啊、呢、吧、你猜、说真的）自然出现，不刻意。\n" +
            "- 开头、中段、结尾各放一句「拉住观众」的话：提问、共情或邀请留言（如「你有没有过这种时候」），不假装看到评论。\n" +
            "- 宁少讲一个点也要讲透，禁止空话套话与 AI 腔；字数不够就用更细的品读和更真的例子去填，不要用感叹和重复凑字。"
        )
        if (req.styles.isNotEmpty()) sb.append("\n- 解读风格从以下几种里选一种最适合本条素材与时段的，整条保持一致，并把风格名写进 soundScript.delivery.style：\n").append(req.styles.joinToString("\n") { "  · " + it })
        if (req.timeOfDay.isNotBlank()) sb.append("\n- 当前时段：").append(req.timeOfDay).append("。深夜更轻更慢，早上更明快。")
        sb.append("\n- 稿子会被缓存、在任何时段反复播出：不要写具体钟点、日期和相对时间（「下午三点多」「昨晚」「刚才」「现在是晚上八点」都不要），时间感只用上面的时段词体现，或者干脆不提。")
        if (req.sourceText.isNotBlank()) sb.append("\n- sourceTitle / sourceText 是要解读的原作：忠实原作与作者，不杜撰生平轶事；只产出 1 条基于它的解读式播讲稿，displayText 放原作与出处，factClaims 写明依据；标题自然一点（可用「原作名·聊聊」之类），不要「赏析」二字。")
        return sb.toString()
    }

    /** 逐条校验并转成素材草稿；哈希与指纹按 MaterialRepository.save 同一口径先算好，便于批内去重。 */
    fun parse(req: GenerationRequest, raw: String, existing: List<Material>, onShort: ((GeneratedItem) -> Unit)? = null): Result {
        val raw = normalize(raw)
        val resp = try { json.decodeFromString(GenerationResponse.serializer(), raw) } catch (e: Exception) {
            // 严格反序列化失败（常见：模型把 factClaims/tags 的字符串写成对象、数字写成字符串）→ 逐条宽松解析，不让一条坏字段拖垮整批
            val items = try { json.parseToJsonElement(raw).jsonObject["items"]?.jsonArray } catch (e2: Exception) { null }
                ?: return Result(emptyList(), listOf("" to "JSON 解析失败：" + LlmClient.redact(e.message)))
            val lenient = items.mapNotNull { el -> (el as? JsonObject)?.let { lenientItem(it) } }
            if (lenient.isEmpty()) return Result(emptyList(), listOf("" to "JSON 解析失败：" + LlmClient.redact(e.message)))
            AiLog.log("generate:" + req.categoryId + " 严格解析失败已逐条宽松恢复 items=" + lenient.size + "/" + items.size + " 原因=" + LlmClient.redact(e.message?.take(120)))
            GenerationResponse(schemaVersion = 1, items = lenient)
        }
        val d = CategoryDirections.of(req.categoryId)
        // 没给长度时按栏目篇幅规格校验（与提示词同一口径），过短的交给扩写而不是直接丢
        val range = Regex("(\\d+)\\s*[-–~]\\s*(\\d+)").find(req.lengthRange.ifBlank { ContentSpec.rangeOf(req.categoryId) })?.let { m -> m.groupValues[1].toInt() to m.groupValues[2].toInt() }
        val exclude = req.excludeFingerprints.toHashSet()
        val accepted = ArrayList<Material>()
        val rejected = ArrayList<Pair<String, String>>()
        val seenHashes = HashSet<String>(exclude)
        val seenSigs = ArrayList<Long>()
        for (m in existing) { m.normalizedHash.let { seenHashes += it }; m.similaritySignature?.toLongOrNull()?.let { seenSigs += it } }
        for (item0 in resp.items) {
            // 入库前抹掉句首的具体钟点（模型偶尔不听话），稿子其余部分不动
            var item = item0
            val (soft, strikes) = TimeMention.soften(item.speechText)
            if (strikes > 0) {
                AiLog.log("generate:" + req.categoryId + " 去掉具体钟点 " + strikes + " 处：" + item.speechText.take(24))
                // 声音剧本才是真正送 TTS 的文本（SoundScriptRenderer.partsOf 优先读它），钟点要一起抹；否则校验只对着 speechText 生效
                item = item.copy(
                    speechText = soft,
                    segments = item.segments.map { it.copy(text = TimeMention.soften(it.text).first) },
                    soundScript = item.soundScript?.let { ss -> ss.copy(segments = ss.segments.map { s -> if (s is SoundScriptSegment.Speech) s.copy(text = TimeMention.soften(s.text).first) else s }) },
                )
            }
            val reason = validate(item, req, range, seenHashes, seenSigs)
            if (reason != null) {
                val name = item.title.ifBlank { item.speechText.take(16) }
                // 只是篇幅不足、其余校验都过的条目交给 generate() 扩写一次，不在这里直接丢（扩写失败 generate() 会保留原稿）
                if (onShort != null && range != null && reason.startsWith("长度") && TextNormalizer.normalize(item.speechText).length < range.first && validate(item, req, null, seenHashes, seenSigs) == null) { onShort(item); continue }
                rejected += name to reason; continue
            }
            val mat = toMaterial(item, req, d)
            seenHashes += mat.normalizedHash
            mat.similaritySignature?.toLongOrNull()?.let { seenSigs += it }
            accepted += mat
        }
        return Result(accepted, rejected)
    }

    /** 宽松取字段：字符串数组里的对象取 claim/text/content/fact/value 之一；标量一律转字符串；不合规的字段跳过而不是报错。 */
    /**
     * 严格解析前就地修正模型偶发的结构偏差（真机 glm-5.3-flash 复现）：segments 漏写 text 却给了 content/speech；
     * factClaims/tags/sourceRefs 的元素写成对象。修不了的原样保留，交给后面的宽松路径。
     */
    fun normalize(raw: String): String {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return raw
        val items = root["items"] as? JsonArray ?: return raw
        fun textOf(el: JsonElement): String? = when (el) {
            is JsonPrimitive -> el.contentOrNull
            is JsonObject -> listOf("text", "content", "claim", "fact", "value", "name").firstNotNullOfOrNull { k -> (el[k] as? JsonPrimitive)?.contentOrNull }
            else -> null
        }
        val fixed = JsonArray(items.map { el ->
            val o = el as? JsonObject ?: return@map el
            val b = o.toMutableMap()
            (o["segments"] as? JsonArray)?.let { segs ->
                b["segments"] = JsonArray(segs.map { s ->
                    val so = s as? JsonObject ?: return@map s
                    if (!(so["text"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) return@map so
                    val alt = listOf("content", "speech", "line", "say").firstNotNullOfOrNull { k -> (so[k] as? JsonPrimitive)?.contentOrNull }
                    if (alt.isNullOrBlank()) so else JsonObject(so + ("text" to JsonPrimitive(alt)))
                })
            }
            for (k in listOf("factClaims", "tags", "sourceRefs")) {
                val arr = o[k] as? JsonArray ?: continue
                if (arr.any { it is JsonObject }) b[k] = JsonArray(arr.mapNotNull { textOf(it)?.let(::JsonPrimitive) })
            }
            JsonObject(b)
        })
        return JsonObject(root + ("items" to fixed)).toString()
    }

    private fun lenientItem(o: JsonObject): GeneratedItem {
        fun str(k: String): String = o[k]?.let { c -> (c as? JsonPrimitive)?.contentOrNull ?: c.toString() } ?: ""
        fun strs(k: String): List<String> = (o[k] as? JsonArray)?.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNull
                is JsonObject -> listOf("claim", "text", "content", "fact", "value", "name").firstNotNullOfOrNull { key -> (el[key] as? JsonPrimitive)?.contentOrNull }
                else -> null
            } }?.filter { it.isNotBlank() } ?: emptyList()
        val segments = (o["segments"] as? JsonArray)?.mapNotNull { el -> (el as? JsonObject)?.let { GeneratedSegment(it["speaker"]?.let { c -> (c as? JsonPrimitive)?.contentOrNull } ?: "主播", (it["text"] as? JsonPrimitive)?.contentOrNull ?: return@let null, (it["pauseAfterMs"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0) } } ?: emptyList()
        val script = (o["soundScript"] as? JsonObject)?.let { ss -> runCatching { json.decodeFromJsonElement(SoundScript.serializer(), ss) }.getOrNull() }
        return GeneratedItem(
            title = str("title"), displayText = str("displayText"), speechText = str("speechText"),
            tags = strs("tags"), origin = str("origin").ifBlank { "ai" }, emotion = str("emotion"),
            estimatedSeconds = str("estimatedSeconds").toDoubleOrNull()?.toInt() ?: 0,
            sourceRefs = strs("sourceRefs"), segments = segments, factClaims = strs("factClaims"), soundScript = script,
        )
    }

    /** 剧本里的台词（播放时优先用它），校验禁题/重复时一并算进去 */
    private fun scriptText(item: GeneratedItem): String =
        item.soundScript?.segments.orEmpty().filterIsInstance<SoundScriptSegment.Speech>().joinToString("") { it.text }

    private fun validate(item: GeneratedItem, req: GenerationRequest, range: Pair<Int, Int>?, hashes: Set<String>, sigs: List<Long>): String? {
        val speech = item.speechText.trim()
        if (speech.isEmpty()) return "speechText 为空"
        val len = TextNormalizer.normalize(speech).length
        if (range != null && (len < range.first || len > range.second)) return "长度 $len 字超出 ${range.first}–${range.second}"
        val hay = item.title + speech + scriptText(item)
        req.forbiddenTopics.firstOrNull { it.isNotBlank() && hay.contains(it) }?.let { return "涉及禁题「$it」" }
        val hash = TextNormalizer.sha256(TextNormalizer.normalize(item.title + speech))
        if (hash in hashes) return "与已有内容精确重复"
        val sig = TextNormalizer.simhash(TextNormalizer.normalize(speech))
        if (sigs.any { TextNormalizer.hamming(it, sig) <= 3 }) return "与已有内容近似"
        return null
    }

    private fun toMaterial(item: GeneratedItem, req: GenerationRequest, d: CategoryDirection): Material {
        val speech = item.speechText.trim()
        val title = item.title.trim().ifBlank { speech.take(14) }
        val segments = item.segments.filter { it.text.isNotBlank() }
        val segmentsJson = if (segments.isEmpty()) null else PlanCodec.encodeMaterialSegments(segments.map { MaterialSegment(it.speaker, it.text.trim(), it.pauseAfterMs.toLong()) })
        val script = item.soundScript ?: deriveScript(req.categoryId, d, segments, speech)
        // 时长按实际会朗读的文本估：有剧本用剧本台词，其次分段，最后整段（播放服务合成时的优先级相同；此前只按整段估，复审 L9）
        val spokenEstimateText = script.segments.filterIsInstance<SoundScriptSegment.Speech>().takeIf { it.isNotEmpty() }?.joinToString("") { it.text }
            ?: segments.takeIf { it.isNotEmpty() }?.joinToString("") { it.text } ?: speech
        val norm = TextNormalizer.normalize(title + speech)
        return Material(
            id = "ai-" + UUID.randomUUID().toString(),
            title = title,
            displayText = item.displayText.ifBlank { speech },
            speechText = speech,
            categoryId = req.categoryId,
            tags = (item.tags + "ai").distinct().joinToString(","),
            origin = MaterialOrigin.AI,
            author = "AI",
            factRefs = (item.sourceRefs + item.factClaims).filter { it.isNotBlank() }.joinToString("；").ifBlank { null },
            emotion = item.emotion.ifBlank { d.delivery.emotion },
            tone = d.delivery.style,
            durationMs = TextNormalizer.estimateSpeechMs(spokenEstimateText),
            voiceHint = req.voiceHints.firstOrNull(),
            themeIds = req.theme,
            normalizedHash = TextNormalizer.sha256(norm),
            similaritySignature = TextNormalizer.simhash(TextNormalizer.normalize(speech)).toString(),
            createdAt = clock(),
            reviewStatus = ReviewStatus.UNREVIEWED,
            segmentsJson = segmentsJson,
            soundScriptJson = json.encodeToString(SoundScript.serializer(), script),
        )
    }

    /** 模型没给剧本时按栏目策略推导：每段 speech + 段后停顿；模型不支持的标签由 TTS Adapter 降级。 */
    private fun deriveScript(categoryId: String, d: CategoryDirection, segments: List<com.yousheng.live.core.model.GeneratedSegment>, speech: String): SoundScript {
        val parts = ArrayList<SoundScriptSegment>()
        if (segments.isEmpty()) parts += SoundScriptSegment.Speech(speech)
        else for (s in segments) {
            // 保留 speaker：双人对话栏目的角色要靠它用第二音色（2026-12-20 修复：原先丢掉了 speaker，播出来全是主音色）
            parts += SoundScriptSegment.Speech(s.text.trim(), speaker = s.speaker)
            if (s.pauseAfterMs > 0) parts += SoundScriptSegment.Pause(s.pauseAfterMs)
        }
        return SoundScript(categoryId, "", d.delivery, parts)
    }
}