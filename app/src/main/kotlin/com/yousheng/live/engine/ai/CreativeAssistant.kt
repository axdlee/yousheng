package com.yousheng.live.engine.ai

import com.yousheng.live.core.model.AiCallLog
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** 阶段 05 轻量创作辅助：AI 建议新栏目（风格扩展）与作品故事 / 取名。只做结构化 JSON，不含任何播放逻辑。 */
class CreativeAssistant(private val client: LlmClient) {

    data class CategoryDraft(val name: String, val description: String, val style: String)
    data class NameIdea(val name: String, val meaning: String)
    data class WorkStory(val names: List<NameIdea>, val story: String)

    /** 参考 existing（已有栏目名，避免重复）与 theme，给 3 个新栏目建议。 */
    suspend fun suggestCategories(config: LlmConfig, existing: List<String>, theme: String, onCall: (AiCallLog) -> Unit = {}): Result<List<CategoryDraft>> {
        val profile = com.yousheng.live.core.model.BroadcasterProfileRuntime.current
        val system = "你是一档陪伴类直播节目的内容策划，栏目要贴合主播的主题与观众。只输出 JSON，不要解释。"
        val user = "主播档案：\n" + profile.personaBlock() + "\n\n已有栏目：" + existing.joinToString("、") + "。\n" +
            (if (theme.isNotBlank()) "本次主题或方向：" + theme + "。\n" else "") +
            "请建议 3 个不与已有栏目重复的新栏目，适合直播口播。输出格式：\"categories\":[{\"name\":\"栏目名（2-6 字）\",\"description\":\"一句话说明\",\"style\":\"语言风格\"}]"
        return runCatching {
            val root = client.chatJson(config, system, user, purpose = "suggest_categories", onCall = onCall).jsonObject
            root["categories"]?.jsonArray.orEmpty().mapNotNull { e ->
                val o = e.jsonObject
                val name = o.str("name").trim()
                if (name.isEmpty()) null else CategoryDraft(name, o.str("description"), o.str("style"))
            }.distinctBy { it.name }.filter { it.name !in existing }.take(3)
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