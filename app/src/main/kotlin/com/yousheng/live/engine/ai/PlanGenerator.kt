package com.yousheng.live.engine.ai

import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.Category
import com.yousheng.live.core.model.OrderMode
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.SegmentUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

/**
 * F-11「AI 也可以生成方案」：按主题/目标让文本模型用现有栏目编排一张节目方案。
 * 输出只信任栏目 id、条数/分钟与间隔，其余字段（id、音色等）由本地补齐；非法段落直接丢弃，空方案视为失败。
 */
class PlanGenerator(private val client: LlmClient) {

    data class Draft(val name: String, val description: String, val segments: List<ProgramSegment>)

    fun buildPrompt(theme: String, goal: String, categories: List<Category>, exampleNames: List<String>, profile: com.yousheng.live.core.model.BroadcasterProfile = com.yousheng.live.core.model.BroadcasterProfileRuntime.current): Pair<String, String> {
        val catList = categories.joinToString("\n") { c -> "- " + c.id + "：" + c.name + (if (c.description.isNotBlank()) "（" + c.description + "）" else "") }
        val system = """
            你是一档陪伴类直播节目的编导。根据主播档案、主题和目标，用给定栏目编排一张节目方案；栏目取舍要贴合主播的主题与观众。
            只能使用给定栏目 id；3 到 8 个段；每段按条数(1-10)或分钟(1-60)计量；相邻段之间可有 0-30 秒间隔。
            节奏要有起伏：知识类与轻松类交替，开头一段要吸引人，结尾留温暖寄语。
            输出 JSON：{"name":"方案名(不超过12字)","description":"一句话说明","segments":[{"categoryId":"...","unit":"COUNT或MINUTES","value":3,"gapSeconds":5,"orderMode":"SMART"}]}
        """.trimIndent()
        val user = "主播档案：\n" + profile.personaBlock() + "\n\n主题：" + theme.ifBlank { profile.topicLine() } +
            (if (goal.isNotBlank()) "\n目标：" + goal else "") + "\n可用栏目：\n" + catList +
            (if (exampleNames.isNotEmpty()) "\n已有方案名（不要重复）：" + exampleNames.joinToString("、") else "")
        return system to user
    }

    fun parse(root: JsonObject, categories: List<Category>): Result<Draft> {
        // 模型有时写栏目名而不是 id：先按 id 精确匹配，再按栏目名（忽略大小写与空白）匹配
        val byId = categories.associateBy { it.id }
        val byName = categories.associateBy { it.name.trim().lowercase() }
        fun resolveCategory(v: String): Category? = byId[v] ?: byName[v.trim().lowercase()]
        val raw = (root["segments"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        val dropped = ArrayList<String>()
        val segments = raw.mapNotNull { s ->
            val want = s.str("categoryId").ifBlank { s.str("category").ifBlank { s.str("name") } }
            val cat = resolveCategory(want) ?: run { dropped += want; return@mapNotNull null }
            val unit = if (s.str("unit") == "MINUTES") SegmentUnit.MINUTES else SegmentUnit.COUNT
            val value = (s["value"]?.jsonPrimitive?.intOrNull ?: 3).coerceIn(1, if (unit == SegmentUnit.MINUTES) 60 else 10)
            val gap = (s["gapSeconds"]?.jsonPrimitive?.intOrNull ?: 0).coerceIn(0, 30)
            val order = OrderMode.entries.firstOrNull { it.name == s.str("orderMode") } ?: OrderMode.SMART
            ProgramSegment(id = "seg-" + UUID.randomUUID().toString().take(6), categoryId = cat.id, unit = unit, value = value, gapSeconds = gap, orderMode = order)
        }
        if (segments.isEmpty()) {
            AiLog.log("plan_generate 无有效栏目段 模型给=" + dropped.joinToString("|") + " 已知栏目=" + byId.keys.joinToString("|"))
            return Result.failure(LlmException("模型没有给出有效的栏目段（已知栏目：" + categories.joinToString("、") { it.name } + "）", retryable = false))
        }
        if (dropped.isNotEmpty()) AiLog.log("plan_generate 丢弃未知栏目段=" + dropped.joinToString("|"))
        return Result.success(Draft((root.str("name").ifBlank { "AI 方案" }).take(12), root.str("description").take(80), segments))
    }

    suspend fun generate(
        config: LlmConfig, theme: String, goal: String, categories: List<Category>,
        exampleNames: List<String> = emptyList(), onCall: (AiCallLog) -> Unit = {},
    ): Result<Draft> {
        val (system, user) = buildPrompt(theme, goal, categories, exampleNames)
        return try {
            parse(client.chatJson(config, system, user, purpose = "plan_generate", onCall = onCall).jsonObject, categories)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
