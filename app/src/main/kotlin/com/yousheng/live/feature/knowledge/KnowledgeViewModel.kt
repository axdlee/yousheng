package com.yousheng.live.feature.knowledge

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.engine.ai.AiMissingPrompt
import com.yousheng.live.core.model.KnowledgeItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

/** 主播知识库：录入 → 人工确认 → 进入 AI 生成参考（未确认的绝不给模型）。 */
class KnowledgeViewModel(private val dao: com.yousheng.live.core.data.db.KnowledgeDao, private val settings: com.yousheng.live.core.data.SettingsRepository = AppGraph.settings) : ViewModel() {
    val generatingStyle = MutableStateFlow(false)

    /** 解读风格「一句话描述」→ 风格名 + 可直接用的风格提示词（经云端 LLM；未配置时提示） */
    fun suggestStyle(description: String, onDone: (name: String, prompt: String) -> Unit) = viewModelScope.launch {
        val d = description.trim()
        if (d.isEmpty()) { message.value = "先写一句你想要的风格"; return@launch }
        if (!settings.llmConfig().isConfigured) { AiMissingPrompt.show(); return@launch }
        generatingStyle.value = true
        try {
            val system = "你是直播口播的语音导演。用户给一句风格描述，你输出一个 JSON 对象：{\"name\":\"风格名（2-6 字）\",\"prompt\":\"风格提示词（80-160 字，写给另一个模型看：口吻、节奏、情绪、适合的时段与素材、要避免什么）\"}。只输出 JSON。"
            val cfg = settings.llmConfig()
            val o = com.yousheng.live.engine.ai.LlmClient().chatJson(cfg, system, d, "style", cfg.model) as? kotlinx.serialization.json.JsonObject ?: throw IllegalStateException("不是 JSON 对象")
            val name = (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
            val prompt = (o["prompt"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
            if (name.isBlank() || prompt.isBlank()) { message.value = "模型没有返回风格，换句话再试"; return@launch }
            onDone(name, prompt)
        } catch (e: Exception) {
            message.value = "生成风格失败：" + com.yousheng.live.engine.ai.LlmClient.redact(e.message)
        } finally { generatingStyle.value = false }
    }
    val draftingKnowledge = MutableStateFlow(false)

    /** 一句话口述（经历 / 做法 / 经验 / 常被问的问题）→ AI 整理成一条知识库条目，回填对话框由主播确认后保存 */
    fun draftKnowledge(sentence: String, onDone: (title: String, content: String, category: String) -> Unit) = viewModelScope.launch {
        val d = sentence.trim()
        if (d.isEmpty()) { message.value = "先写一句话：你的经历、做法、经验或常被问的问题"; return@launch }
        val cfg = settings.llmConfig()
        if (!cfg.isConfigured) { AiMissingPrompt.show(); return@launch }
        draftingKnowledge.value = true
        val logs = mutableListOf<com.yousheng.live.core.model.AiCallLog>()
        try {
            val system = "你是直播主播的知识库助理。用户口述一句自己的经历、做法、经验或常被问到的问题，你把它整理成一条知识库条目，输出一个 JSON 对象：{\"title\":\"标题（6-18 字）\",\"content\":\"内容（40-160 字，第一人称，保留用户给的事实；用户没说的细节不要编，可以用「待补充」标出）\",\"category\":\"story|method|craft|product|faq|persona|forbidden|other 之一\"}。只输出 JSON。"
            val o = com.yousheng.live.engine.ai.LlmClient().chatJson(cfg, system, d, "knowledge_draft", cfg.model, onCall = { logs += it }) as? kotlinx.serialization.json.JsonObject ?: throw IllegalStateException("不是 JSON 对象")
            val title = (o["title"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
            val content = (o["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
            val rawCat = (o["category"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
            val cat = rawCat.takeIf { k -> CATEGORIES.any { it.first == k } } ?: "craft"
            if (title.isBlank() || content.isBlank()) { message.value = "模型没有返回可用的条目，换句话再试"; return@launch }
            onDone(title, content, cat)
        } catch (e: Exception) {
            message.value = "生成知识失败：" + com.yousheng.live.engine.ai.LlmClient.redact(e.message)
        } finally {
            draftingKnowledge.value = false
            // 与其它 AI 入口一致：记入「最近调用」与今日 token 用量
            logs.forEach { AppGraph.db.aiCallLogDao().insert(it) }
        }
    }
    val items = dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val editing = MutableStateFlow<KnowledgeItem?>(null)
    val message = MutableStateFlow<String?>(null)

    fun new() { editing.value = KnowledgeItem(UUID.randomUUID().toString(), "", "", "craft", false, System.currentTimeMillis(), System.currentTimeMillis()) }
    fun edit(item: KnowledgeItem) { editing.value = item }
    fun cancel() { editing.value = null }

    fun save(title: String, content: String, category: String, confirmed: Boolean, onDone: () -> Unit) = viewModelScope.launch {
        val cur = editing.value ?: return@launch
        val t = title.trim(); val c = content.trim()
        if (t.isEmpty() || c.isEmpty()) { message.value = "标题和内容都不能为空"; return@launch }
        dao.upsert(cur.copy(title = t, content = c, category = category, confirmed = confirmed, updatedAt = System.currentTimeMillis()))
        editing.value = null
        onDone()
    }

    /** AI 起草的模板初稿特征：含「待补充」或以「示例：」开头，必须由主播填成真实内容后才能确认 */
    fun isTemplateDraft(content: String): Boolean = content.contains("待补充") || content.trimStart().startsWith("示例：")

    fun setConfirmed(ids: List<String>, confirmed: Boolean) = viewModelScope.launch {
        if (confirmed) {
            val drafts = ids.filter { id -> dao.byId(id)?.content?.let { isTemplateDraft(it) } == true }
            if (drafts.isNotEmpty()) {
                val real = ids - drafts.toSet()
                if (real.isNotEmpty()) dao.setConfirmed(real, true, System.currentTimeMillis())
                message.value = (if (real.isNotEmpty()) "已确认 " + real.size + " 条；" else "") + "有 " + drafts.size + " 条还是 AI 的模板初稿（含「待补充」），先点「编辑」填成你的真实情况再确认"
                return@launch
            }
        }
        if (ids.isEmpty()) return@launch
        dao.setConfirmed(ids, confirmed, System.currentTimeMillis())
        message.value = if (confirmed) "已确认 " + ids.size + " 条，AI 原创会参考这些事实" else "已取消确认 " + ids.size + " 条"
    }

    fun delete(ids: List<String>) = viewModelScope.launch { if (ids.isNotEmpty()) dao.delete(ids) }

    companion object {
        // 分类标签不绑定具体行业：经历/背景、方法/过程、专业知识、产品/参数，手作与任何主题都适用
        val CATEGORIES = listOf("style" to "解读风格", "story" to "经历 / 背景", "method" to "方法 / 过程", "craft" to "专业知识", "product" to "产品 / 参数 / 价格", "faq" to "观众常问", "persona" to "人设 / 语言风格", "forbidden" to "不提的话题", "other" to "其他")
        fun factory() = viewModelFactory { initializer { KnowledgeViewModel(AppGraph.db.knowledgeDao(), AppGraph.settings) } }
    }
}