package com.yousheng.live.feature.plan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.Category
import com.yousheng.live.engine.ai.CreativeAssistant
import com.yousheng.live.engine.ai.LlmClient
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 栏目管理（PRD「用户可自定义栏目」+「每个分类可定义…」）：列表 / 编辑 / AI 补全规则。 */
class CategoryViewModel : ViewModel() {
    private val dao = AppGraph.db.categoryDao()
    val categories: StateFlow<List<Category>> = dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val aiConfigured = MutableStateFlow(false)
    val busy = MutableStateFlow(false)
    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val message: SharedFlow<String> = _message

    data class Form(
        val id: String?, val name: String, val description: String, val cooldownDays: String,
        val purpose: String, val defaultLength: String, val tone: String, val pace: String, val voiceHint: String,
        val musicHint: String, val originalRatio: String, val factRule: String, val forbidden: String, val example: String,
        val builtin: Boolean,
    )

    init {
        viewModelScope.launch { aiConfigured.value = AppGraph.settings.llmConfig().isConfigured }
    }

    suspend fun load(id: String?): Form {
        val c = id?.let { dao.byId(it) } ?: return Form(id, "", "", "7", "", "", "", "", "", "", "", "", "", "", false)
        return Form(c.id, c.name, c.description, c.cooldownDays.toString(), c.purpose, c.defaultLength, c.tone, c.pace, c.voiceHint, c.musicHint, c.originalRatio, c.factRule, c.forbidden, c.example, c.builtin)
    }

    /** 返回 true 表示哪些字段已有值（编辑页用「AI 补全规则」时只填空着的） */
    fun save(form: Form, onDone: () -> Unit) = viewModelScope.launch {
        val name = form.name.trim()
        if (name.isEmpty()) { _message.emit("栏目名不能为空"); return@launch }
        val cooldown = form.cooldownDays.trim().toIntOrNull()?.coerceIn(1, 365) ?: 7
        val id = form.id ?: "cat-" + java.util.UUID.randomUUID().toString().take(8)
        val order = if (form.id == null) ((dao.all().maxOfOrNull { it.sortOrder } ?: 0) + 10) else (dao.byId(id)?.sortOrder ?: 90)
        dao.upsert(
            Category(
                id = id, name = name, description = form.description.trim(), sortOrder = order, builtin = form.builtin, cooldownDays = cooldown,
                purpose = form.purpose.trim(), defaultLength = form.defaultLength.trim(), tone = form.tone.trim(), pace = form.pace.trim(),
                voiceHint = form.voiceHint.trim(), musicHint = form.musicHint.trim(), originalRatio = form.originalRatio.trim(),
                factRule = form.factRule.trim(), forbidden = form.forbidden.trim(), example = form.example.trim(),
            )
        )
        _message.emit("已保存栏目「" + name + "」")
        onDone()
    }

    fun delete(id: String, onDone: () -> Unit) = viewModelScope.launch {
        val n = AppGraph.db.materialDao().countByCategory(id)
        if (n > 0) { _message.emit("这个栏目下还有 " + n + " 条素材，先把它们移到别的栏目再删"); return@launch }
        dao.deleteCustom(id)
        _message.emit("已删除栏目")
        onDone()
    }

    /** AI 补全：只覆盖当前为空的规则字段，用户确认后仍需点保存 */
    fun aiFill(form: Form, onFilled: (Form) -> Unit) = viewModelScope.launch {
        val cfg = AppGraph.settings.llmConfig()
        android.util.Log.i("YS/AI", "category_rule start name=" + form.name + " configured=" + cfg.isConfigured)
        if (!cfg.isConfigured) { _message.emit("还没配置 AI：更多 → AI 设置"); return@launch }
        busy.value = true
        val calls = AppGraph.db.aiCallLogDao()
        val logs = mutableListOf<com.yousheng.live.core.model.AiCallLog>()
        CreativeAssistant(AppGraph.llmClient).categoryRule(cfg, form.name.ifBlank { "新栏目" }, form.description) { logs += it }
            .onSuccess { r ->
                onFilled(
                    form.copy(
                        purpose = r.purpose.ifBlank { form.purpose }, defaultLength = r.defaultLength.ifBlank { form.defaultLength }, tone = r.tone.ifBlank { form.tone },
                        pace = r.pace.ifBlank { form.pace }, voiceHint = r.voiceHint.ifBlank { form.voiceHint }, musicHint = r.musicHint.ifBlank { form.musicHint },
                        originalRatio = r.originalRatio.ifBlank { form.originalRatio }, factRule = r.factRule.ifBlank { form.factRule }, forbidden = r.forbidden.ifBlank { form.forbidden }, example = r.example.ifBlank { form.example },
                    )
                )
                _message.emit("已补全规则草案，确认后再保存")
            }
            .onFailure { _message.emit("补全失败：" + LlmClient.redact(it.message ?: "")) }
        logs.forEach { calls.insert(it) }
        busy.value = false
    }

    companion object {
        fun factory() = viewModelFactory { initializer { CategoryViewModel() } }
    }
}
