package com.yousheng.live.engine.ai

import com.yousheng.live.core.model.AiCallLog
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** 阶段 05 轻量创作辅助：AI 建议新栏目（风格扩展）与作品故事 / 取名。只做结构化 JSON，不含任何播放逻辑。 */
class CreativeAssistant(private val client: LlmClient) {

    /** AI 建议的栏目：名称 / 说明 / 风格 + 规则草案（PRD：AI 提议分类时生成名称、标签、生成规则、示例及推荐搭配）。 */
    data class CategoryDraft(val name: String, val description: String, val style: String, val purpose: String = "", val tone: String = "", val example: String = "", val music: String = "")
    /** 栏目规则草案（PRD「每个分类可定义」）：字段与 Category 实体同名，空串 = 不改。 */
    data class CategoryRule(
        val purpose: String, val defaultLength: String, val tone: String, val pace: String, val voiceHint: String,
        val musicHint: String, val originalRatio: String, val factRule: String, val forbidden: String, val example: String,
    )
    data class NameIdea(val name: String, val meaning: String)
    data class WorkStory(val names: List<NameIdea>, val story: String)
    /** 今日主题（PRD 特色功能）：按日期、主播档案与最近讲过的内容定一个今天的选题。 */
    data class TodayTheme(val theme: String, val reason: String, val goal: String)

    /** 参考 existing（已有栏目名，避免重复）与 theme，给 3 个新栏目建议。 */
    suspend fun suggestCategories(config: LlmConfig, existing: List<String>, theme: String, onCall: (AiCallLog) -> Unit = {}): Result<List<CategoryDraft>> {
        val profile = com.yousheng.live.core.model.BroadcasterProfileRuntime.current
        val system = "你是一档陪伴类直播节目的内容策划，栏目要贴合主播的主题与观众。只输出 JSON，不要解释。"
        val user = "主播档案：\n" + profile.personaBlock() + "\n\n已有栏目：" + existing.joinToString("、") + "。\n" +
            (if (theme.isNotBlank()) "本次主题或方向：" + theme + "。\n" else "") +
            "请建议 3 个不与已有栏目重复的新栏目，适合直播口播。输出格式：\"categories\":[{\"name\":\"栏目名（2-6 字）\",\"description\":\"一句话说明\",\"style\":\"语言风格\",\"purpose\":\"内容目的\",\"tone\":\"语气\",\"example\":\"一句示例开头\",\"music\":\"推荐搭配的音乐（如 古风 / 轻音乐）\"}]"
        return runCatching {
            val root = client.chatJson(config, system, user, purpose = "suggest_categories", onCall = onCall).jsonObject
            root["categories"]?.jsonArray.orEmpty().mapNotNull { e ->
                val o = e.jsonObject
                val name = o.str("name").trim()
                if (name.isEmpty()) null else CategoryDraft(name, o.str("description"), o.str("style"), o.str("purpose"), o.str("tone"), o.str("example"), o.str("music"))
            }.distinctBy { it.name }.filter { it.name !in existing }.take(3)
        }
    }

    /** 今日主题：结合日期（星期 / 季节）、主播档案与最近已讲的标题，给一个不重复、具体的今日选题。 */
    suspend fun todayTheme(config: LlmConfig, dateLine: String, recentTitles: List<String>, onCall: (AiCallLog) -> Unit = {}): Result<TodayTheme> {
        val profile = com.yousheng.live.core.model.BroadcasterProfileRuntime.current
        val system = "你是一档每天更新的陪伴类直播节目的选题策划。选题要具体、贴主播、让成年观众有共鸣，不故作高深。只输出 JSON，不要解释。"
        val user = "主播档案：\n" + profile.personaBlock() + "\n\n今天：" + dateLine + "。\n" +
            (if (recentTitles.isNotEmpty()) "最近已讲过的标题（不要重复）：" + recentTitles.take(30).joinToString("、") + "。\n" else "") +
            "请给出今天的主题。输出格式：{\"theme\":\"今日主题（一句话，具体到可讲的内容）\",\"reason\":\"为什么今天适合讲这个（一句话）\",\"goal\":\"今天想让观众得到什么（一句话）\"}"
        return runCatching {
            val root = client.chatJson(config, system, user, purpose = "today_theme", onCall = onCall).jsonObject
            val theme = root.str("theme").trim()
            if (theme.isEmpty()) throw IllegalStateException("模型没有给出今日主题")
            TodayTheme(theme, root.str("reason"), root.str("goal"))
        }
    }

    /** 栏目规则：按栏目名 / 说明与主播档案补全 10 项规则，用户在编辑页确认后才保存。 */
    suspend fun categoryRule(config: LlmConfig, name: String, description: String, onCall: (AiCallLog) -> Unit = {}): Result<CategoryRule> {
        val profile = com.yousheng.live.core.model.BroadcasterProfileRuntime.current
        val system = "你是一档陪伴类直播节目的内容策划，为栏目写可执行的生成规则：具体、不空泛，长度给区间，事实规则保守。只输出 JSON，不要解释。"
        val user = "主播档案：\n" + profile.personaBlock() + "\n\n栏目名：" + name + "\n栏目说明：" + description + "\n" +
            "请给出这个栏目的规则。输出格式：{\"purpose\":\"内容目的一句话\",\"defaultLength\":\"500-900\",\"tone\":\"语气\",\"pace\":\"慢/中慢/中速/稍快\",\"voiceHint\":\"音色提示\",\"musicHint\":\"音乐提示\",\"originalRatio\":\"原创比例一句话\",\"factRule\":\"事实规则一句话\",\"forbidden\":\"禁止内容，顿号分隔\",\"example\":\"一句示例\"}"
        return runCatching {
            val root = client.chatJson(config, system, user, purpose = "category_rule", onCall = onCall).jsonObject
            CategoryRule(root.str("purpose"), root.str("defaultLength"), root.str("tone"), root.str("pace"), root.str("voiceHint"), root.str("musicHint"), root.str("originalRatio"), root.str("factRule"), root.str("forbidden"), root.str("example"))
        }
    }

    /** 作品故事：根据主播描述的作品特点，给 3 个名字与一段 150 字内的故事。 */


    suspend fun workStory(config: LlmConfig, features: String, craft: String = "", onCall: (AiCallLog) -> Unit = {}): Result<WorkStory> {
        val profile = com.yousheng.live.core.model.BroadcasterProfileRuntime.current
        val system = "你是一位主播的文案助手，语气温暖、具体、不夸张。只输出 JSON，不要解释。"
        val user = "主播档案：\n" + profile.personaBlock() + "\n\n" + (if (craft.isBlank()) "" else "作品类型：" + craft + "。\n") + "作品特点：" + features + "\n" +
            "请给作品起 3 个候选名（每个附一句寓意），并写一段 150 字以内的作品故事。输出格式：\"names\":[{\"name\":\"名\",\"meaning\":\"寓意\"}],\"story\":\"故事\""
        return runCatching {
            val root = client.chatJson(config, system, user, purpose = "work_story", onCall = onCall).jsonObject
            val names = root["names"]?.jsonArray.orEmpty().mapNotNull { e -> e.jsonObject.str("name").takeIf { it.isNotBlank() }?.let { NameIdea(it, e.jsonObject.str("meaning")) } }.take(3)
            WorkStory(names, root.str("story"))
        }
    }
}