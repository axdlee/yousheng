package com.yousheng.live.feature.knowledge

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.engine.ai.AiMissingPrompt
import com.yousheng.live.core.model.KnowledgeItem
import kotlinx.coroutines.flow.MutableSharedFlow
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

    /**
     * 一句话口述（经历 / 做法 / 经验 / 常被问的问题）→ AI 整理成一条知识库条目，回填对话框由主播确认后保存。
     * existing 非空 = 编辑已有条目时的「补充一句」：AI 把新信息融进原条目，而不是覆盖。
     */
    fun draftKnowledge(sentence: String, existing: KnowledgeItem? = null, onDone: (title: String, content: String, category: String) -> Unit) = viewModelScope.launch {
        val d = sentence.trim()
        if (d.isEmpty()) { message.value = if (existing == null) "先写一句话：你的经历、做法、经验或常被问的问题" else "先补充一句要融进去的内容"; return@launch }
        if (draftingKnowledge.value) return@launch   // 连点保护（第十六轮）
        val cfg = settings.llmConfig()
        if (!cfg.isConfigured) { AiMissingPrompt.show(); return@launch }
        draftingKnowledge.value = true
        val logs = mutableListOf<com.yousheng.live.core.model.AiCallLog>()
        try {
            val schema = "{\"title\":\"标题（6-18 字）\",\"content\":\"内容（40-200 字，第一人称，保留用户给的事实；用户没说的细节不要编，可以用「待补充」标出）\",\"category\":\"story|method|craft|product|faq|persona|forbidden|other 之一\"}。只输出 JSON。"
            val system = if (existing == null) {
                "你是直播主播的知识库助理。用户口述一句自己的经历、做法、经验或常被问到的问题，你把它整理成一条知识库条目，输出一个 JSON 对象：" + schema
            } else {
                "你是直播主播的知识库助理。知识库里已有一条条目，用户补充或纠正了一句话。你把补充的信息融进这条条目：保留原有事实，补上新信息，纠正矛盾处，去掉重复，不要编造。输出融合后的完整条目 JSON 对象：" + schema
            }
            val user = if (existing == null) d else "已有条目：\n标题：" + existing.title + "\n内容：" + existing.content + "\n\n用户补充：" + d
            val o = com.yousheng.live.engine.ai.LlmClient().chatJson(cfg, system, user, "knowledge_draft", cfg.model, onCall = { logs += it }) as? kotlinx.serialization.json.JsonObject ?: throw IllegalStateException("不是 JSON 对象")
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
    /** 对话框内的提示（AI 融进 / 生成失败）：对话框开着时页面级 snackbar 会被遮住，只能显示在对话框里；对话框关闭即清 */
    val message = MutableStateFlow<String?>(null)
    /** 页面级一次性回执（已保存 / 已确认 / 已删除），页面用 snackbar 收（v0.4.5） */
    val toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** 「AI 快速添加」：对话框打开后把焦点放到口述框 */
    val focusAi = MutableStateFlow(false)
    /** 口述框 / 风格描述框的草稿放在 VM 里：对话框开着跳去「AI 设置」再返回，页面重建也不丢输入 */
    val draftLine = MutableStateFlow("")
    val styleDesc = MutableStateFlow("")

    fun new(focusAi: Boolean = false) { message.value = null; this.focusAi.value = focusAi; editing.value = KnowledgeItem(UUID.randomUUID().toString(), "", "", "craft", false, System.currentTimeMillis(), System.currentTimeMillis()) }
    fun edit(item: KnowledgeItem) { message.value = null; focusAi.value = false; editing.value = item }
    fun cancel() { editing.value = null; draftLine.value = ""; styleDesc.value = ""; message.value = null; focusAi.value = false }

    /** 保存；并进了已有的同标题条目时 appended=true 表示新内容追加在原文后、需重新确认。回执走 toast（对话框已关） */
    fun save(title: String, content: String, category: String, confirmed: Boolean) = viewModelScope.launch {
        val cur = editing.value ?: return@launch
        val t = title.trim(); val c = content.trim()
        if (t.isEmpty() || c.isEmpty()) { message.value = "标题和内容都不能为空"; return@launch }
        // 同标题去重：并进已有条目而不是再建一条（AI 快速添加最容易撞名）；已确认的旧条目保留原文，新内容追加在后并要求重新确认
        // 只在新建时去重；编辑已有条目改了名字也不往别的条目上写
        val dup = dao.byTitle(t)?.takeIf { it.id != cur.id && cur.title.isBlank() }
        val appended = dup != null && dup.content.trim() != c
        val mergedContent = if (appended) dup!!.content.trim() + "\n" + c else c
        dao.upsert((dup ?: cur).copy(
            title = t, content = mergedContent,
            category = if (dup != null && dup.category.isNotBlank()) dup.category else category,
            confirmed = !appended && ((dup?.confirmed ?: false) || confirmed),
            updatedAt = System.currentTimeMillis(),
        ))
        editing.value = null
        draftLine.value = ""
        message.value = null
        toast.emit(when {
            appended -> "已有同名条目，新内容已追加到「" + t + "」原文后，请重新确认"
            dup != null -> "知识库里已有「" + t + "」，没有重复添加"
            else -> "已保存知识「" + t + "」"
        })
    }

    /** AI 起草的模板初稿特征：含「待补充」或以「示例：」开头，必须由主播填成真实内容后才能确认 */
    fun isTemplateDraft(content: String): Boolean = content.contains("待补充") || content.trimStart().startsWith("示例：")

    fun setConfirmed(ids: List<String>, confirmed: Boolean) = viewModelScope.launch {
        if (confirmed) {
            val drafts = ids.filter { id -> dao.byId(id)?.content?.let { isTemplateDraft(it) } == true }
            if (drafts.isNotEmpty()) {
                val real = ids - drafts.toSet()
                if (real.isNotEmpty()) dao.setConfirmed(real, true, System.currentTimeMillis())
                toast.emit((if (real.isNotEmpty()) "已确认 " + real.size + " 条；" else "") + "有 " + drafts.size + " 条还是 AI 的模板初稿（含「待补充」），先点「编辑」填成你的真实情况再确认")
                return@launch
            }
        }
        if (ids.isEmpty()) return@launch
        dao.setConfirmed(ids, confirmed, System.currentTimeMillis())
        toast.emit(if (confirmed) "已确认 " + ids.size + " 条，AI 原创会参考这些事实" else "已取消确认 " + ids.size + " 条")
    }

    fun delete(ids: List<String>) = viewModelScope.launch { if (ids.isNotEmpty()) { dao.delete(ids); toast.emit("已删除 " + ids.size + " 条知识") } }

    companion object {
        // 分类标签不绑定具体行业：经历/背景、方法/过程、专业知识、产品/参数，手作与任何主题都适用
        val CATEGORIES = listOf("style" to "解读风格", "story" to "经历 / 背景", "method" to "方法 / 过程", "craft" to "专业知识", "product" to "产品 / 参数 / 价格", "faq" to "观众常问", "persona" to "人设 / 语言风格", "forbidden" to "不提的话题", "other" to "其他")
        fun factory() = viewModelFactory { initializer { KnowledgeViewModel(AppGraph.db.knowledgeDao(), AppGraph.settings) } }
    }
}