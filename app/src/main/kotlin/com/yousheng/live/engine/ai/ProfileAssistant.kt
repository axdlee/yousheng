package com.yousheng.live.engine.ai

import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.core.model.StageRule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 「AI 帮我填」：使用者是技术小白，只会用一句不规范的话描述自己的直播；这里把它整理成
 * 主播档案 + 栏目建议 + 知识库初稿 + 解读风格初稿 + 方案主题，全部可编辑、知识条目默认未确认。
 * 铁律：模型不得编造具体事实（价格、年份、地名、经历），缺的信息写成「待补充」或提问式占位。
 */
class ProfileAssistant(private val client: LlmClient) {

    data class CategoryDraft(val name: String, val description: String)
    data class KnowledgeDraft(val title: String, val content: String, val category: String)
    data class StyleDraft(val title: String, val prompt: String)

    data class Draft(
        val profile: BroadcasterProfile,
        /** 建议新增的栏目（不含已有的） */
        val categories: List<CategoryDraft>,
        /** 知识库初稿：默认未确认，使用者改完再确认 */
        val knowledge: List<KnowledgeDraft>,
        /** 解读风格初稿：默认未确认 */
        val styles: List<StyleDraft>,
        /** 「一键编排方案」时用的主题句 */
        val planTheme: String,
    )

    private val system = """
        你是一位直播账号的运营策划，服务对象是不懂技术、不擅长写作的主播。使用者会用一两句不规范、甚至不通顺的话描述自己的直播，
        你负责整理成结构化档案并补齐配套内容。要求：
        1. 严禁编造使用者没有说过的具体事实（价格、年份、地名、销量、经历、证书）。缺的信息用「待补充」或一句提问占位（如「做这行几年了？常用什么材料？」），由使用者自己填。
        2. topics 是直播主题/产品，1–4 个；每个不超过 8 个字。background 是第一人称的 60 字以内自我介绍模板，未知处留「待补充」。
           已有档案若与使用者这次说的不一致（比如换了主题或人设），以使用者这次说的为准，不要把旧档案里的主题、特长、禁忌带进新档案。
        3. categories：结合主题建议 3 个适合口播的栏目（2–6 字名 + 一句话说明），不要与已有栏目重复。
        4. knowledge：6–10 条知识库初稿，category 只能是 story（经历/背景）、method（方法/过程）、craft（工艺/专业知识）、product（产品/参数/价格）、faq（观众常问）、persona（人设/语言风格）；
           每条 content 60 字以内，是「示例 + 待补充」的模板，不能当事实用。
        5. styles：4–6 个解读风格，title 2–6 字，prompt 是给 AI 主播的 80 字以内风格指令（语气、节奏、情绪、类比方式），要贴合主题与观众，彼此差异明显。
        6. planTheme：一句 30 字以内的话，供编导据此编排节目方案。
        只输出一个 JSON 对象：{"profile":{"name":"","topics":[],"background":"","specialties":[],"tone":"","audience":"","avoid":[]},
        "categories":[{"name":"","description":""}],"knowledge":[{"title":"","content":"","category":"story"}],
        "styles":[{"title":"","prompt":""}],"planTheme":""}
    """.trimIndent()

    /** 一句话 → 完整草稿。[current] 是已有档案（已填的字段优先保留），[existingCategories] 是已有栏目名 */
    suspend fun draftFromSentence(
        config: LlmConfig, sentence: String, current: BroadcasterProfile = BroadcasterProfile.DEFAULT,
        existingCategories: List<String> = emptyList(), onCall: (AiCallLog) -> Unit = {},
    ): Result<Draft> = runCatching {
        val user = "使用者的话：" + sentence.trim() + "\n" +
            "已有档案（为空的字段请根据上面的话推断，仍推不出的留「待补充」）：" + BroadcasterProfile.encode(current) + "\n" +
            (if (existingCategories.isNotEmpty()) "已有栏目（不要重复）：" + existingCategories.joinToString("、") else "")
        parse(client.chatJson(config, system, user, purpose = "profile_draft", onCall = onCall).jsonObject, current, existingCategories)
    }

    /** 只重做解读风格（档案已定、想换一批风格时） */
    suspend fun draftStyles(config: LlmConfig, profile: BroadcasterProfile, count: Int = 5, onCall: (AiCallLog) -> Unit = {}): Result<List<StyleDraft>> = runCatching {
        val sys = "你是一位直播内容策划。根据主播档案写 " + count + " 个差异明显的解读风格（给 AI 主播的风格指令，80 字以内，含语气、节奏、情绪、类比方式）。" +
            "只输出一个 JSON 对象：{\"styles\":[{\"title\":\"2-6字\",\"prompt\":\"风格指令\"}]}"
        parseStyles(client.chatJson(config, sys, "主播档案：\n" + profile.personaBlock(), purpose = "profile_styles", onCall = onCall).jsonObject)
    }

    /** 只重做知识库初稿 */
    suspend fun draftKnowledge(config: LlmConfig, profile: BroadcasterProfile, onCall: (AiCallLog) -> Unit = {}): Result<List<KnowledgeDraft>> = runCatching {
        val sys = "你是一位直播运营策划。根据主播档案写 8 条知识库「模板条目」，每条 60 字以内，是示例 + 待补充的提问，严禁编造事实。" +
            "category 只能是 story / method / craft / product / faq / persona。只输出一个 JSON 对象：{\"knowledge\":[{\"title\":\"\",\"content\":\"\",\"category\":\"story\"}]}"
        parseKnowledge(client.chatJson(config, sys, "主播档案：\n" + profile.personaBlock(), purpose = "profile_knowledge", onCall = onCall).jsonObject)
    }

    /** 一键编排方案用的主题句（不调模型：直接从档案拼） */
    fun planThemeOf(profile: BroadcasterProfile): String =
        "围绕「" + profile.topicLine() + "」的陪伴直播" + (if (profile.audience.isNotBlank()) "，观众是" + profile.audience else "") + (if (profile.tone.isNotBlank()) "，" + profile.tone else "")

    // ------------------------------------------------------------------ 解析

    fun parse(root: JsonObject, current: BroadcasterProfile, existingCategories: List<String>): Draft {
        val p = root["profile"]?.jsonObject
        val merged = if (p == null) current else BroadcasterProfile(
            name = p.str("name").trim().take(12).ifBlank { current.name.ifBlank { "小筑" } },
            topics = p.strings("topics").map { it.trim().take(8) }.filter { it.isNotBlank() }.distinct().take(4).ifEmpty { current.topics },
            background = p.str("background").trim().take(300).ifBlank { current.background },
            // 以模型返回为准：换人设时旧档案里的特长不能混进新草稿（模型已看到旧档案，相关的它会自己保留）
            specialties = p.strings("specialties").map { it.trim() }.filter { it.isNotBlank() }.distinct().take(8).ifEmpty { current.specialties },
            tone = p.str("tone").trim().take(60).ifBlank { current.tone },
            audience = p.str("audience").trim().take(60).ifBlank { current.audience },
            avoid = p.strings("avoid").map { it.trim() }.filter { it.isNotBlank() }.distinct().take(8).ifEmpty { current.avoid },
            stages = current.stages,
        )
        val categories = root["categories"]?.jsonArray.orEmpty().mapNotNull { e ->
            val o = e.jsonObject
            val n = o.str("name").trim().take(6)
            if (n.isEmpty() || n in existingCategories) null else CategoryDraft(n, o.str("description").trim().take(60))
        }.distinctBy { it.name }.take(3)
        return Draft(merged, categories, parseKnowledge(root), parseStyles(root), root.str("planTheme").trim().take(40).ifBlank { planThemeOf(merged) })
    }

    private fun parseKnowledge(root: JsonObject): List<KnowledgeDraft> =
        root["knowledge"]?.jsonArray.orEmpty().mapNotNull { e ->
            val o = e.jsonObject
            val t = o.str("title").trim().take(30)
            val c = o.str("content").trim().take(200)
            val cat = o.str("category").trim().lowercase()
            if (t.isEmpty() || c.isEmpty()) null else KnowledgeDraft(t, c, if (cat in KNOWLEDGE_CATEGORIES) cat else "other")
        }.distinctBy { it.title }.take(10)

    private fun parseStyles(root: JsonObject): List<StyleDraft> =
        root["styles"]?.jsonArray.orEmpty().mapNotNull { e ->
            val o = e.jsonObject
            val t = o.str("title").trim().take(8)
            val p = o.str("prompt").trim().take(200)
            if (t.isEmpty() || p.isEmpty()) null else StyleDraft(t, p)
        }.distinctBy { it.title }.take(6)

    private fun JsonObject.strings(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { _ -> null } ?: runCatching { it.jsonPrimitive.content }.getOrNull() }.orEmpty()

    companion object {
        val KNOWLEDGE_CATEGORIES = setOf("story", "method", "craft", "product", "faq", "persona", "other")
    }
}
