package com.yousheng.live.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.LimitPager
import com.yousheng.live.core.data.SettingsRepository
import com.yousheng.live.core.data.db.AiCallLogDao
import com.yousheng.live.engine.ai.LlmClient
import com.yousheng.live.engine.ai.LlmConfig
import com.yousheng.live.engine.ai.LlmException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** F-12 自定义 Provider：OpenAI 兼容接口配置、连接测试、调用记录与 token 用量。 */
class AiSettingsViewModel(private val settings: SettingsRepository, private val client: LlmClient, private val calls: AiCallLogDao) : ViewModel() {

    val config = settings.llm.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LlmConfig())
    val autoReview = settings.aiSettings.map { it.autoReview }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    /** 调用记录分页（每页 30 条）：点「加载更多」把 LIMIT 调大一页重新查 */
    private val callPager = LimitPager(30)
    val callLog = callPager.flow { calls.recent(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val callTotal = calls.observeCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    fun loadMoreCalls() = callPager.more()
    /** 今日已用 token：按 ai_call_log 全天精确求和（原先只统计最近 30 条调用记录，调用多了会少算）。 */
    val todayTokens = callLog.map {
        val day = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        calls.tokensSince(day)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val message = _message
    val testResult = MutableStateFlow<String?>(null)
    val testing = MutableStateFlow(false)

    /** 最近拉取到的模型列表（持久化缓存，换服务商后重新拉取覆盖） */
    val models = settings.llmModelCache.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val fetching = MutableStateFlow(false)
    val fetchMsg = MutableStateFlow<String?>(null)

    /** 表单里 Key 留空 = 沿用已保存的 Key */
    private suspend fun withSavedKey(c: LlmConfig): LlmConfig = if (c.apiKey.isNotBlank()) c else c.copy(apiKey = settings.llmConfig().apiKey)

    /** 用户 2026-12-20：服务商支持拉模型列表的就不让用户手写模型名 */
    fun fetchModels(c: LlmConfig) = viewModelScope.launch {
        fetching.value = true
        fetchMsg.value = "拉取中…"
        try {
            val list = client.listModels(withSavedKey(c).copy(timeoutSec = 20))
            settings.saveLlmModelCache(list)
            fetchMsg.value = "已拉取 " + list.size + " 个模型，点模型框右侧「选」"
        } catch (e: LlmException) {
            fetchMsg.value = e.message ?: "拉取失败"
        } catch (e: Exception) {
            // 非 LlmException（如 SSL/未知主机被包成其他异常）也要落地，否则 fetching 卡死、按钮永久禁用
            fetchMsg.value = "拉取失败：" + (e.message ?: e.javaClass.simpleName)
        } finally { fetching.value = false }
    }

    /** 读一次真实持久化配置（stateIn 的初始值是默认值，不能拿来填表单）。 */
    suspend fun current(): LlmConfig = settings.llmConfig()
    fun save(c: LlmConfig) = viewModelScope.launch { settings.saveLlm(c); _message.emit("已保存") }
    fun clearKey() = viewModelScope.launch { settings.clearLlmKey(); _message.emit("已清除 API Key") }
    fun setAutoReview(on: Boolean) = viewModelScope.launch { settings.setAutoReview(on) }

    /** 连接测试：发一条最小对话，报告延迟、模型名与脱敏后的错误。 */
    fun testConnection(c: LlmConfig) = viewModelScope.launch {
        testing.value = true
        testResult.value = "测试中…"
        val t0 = System.currentTimeMillis()
        try {
            val r = client.chat(withSavedKey(c).copy(timeoutSec = 20, dailyTokenLimit = Long.MAX_VALUE), listOf("user" to "只回复两个字：收到"), purpose = "connection_test")
            testResult.value = "成功：" + r.content.trim().take(40) + "（" + (System.currentTimeMillis() - t0) + " ms，模型 " + r.model + "）"
        } catch (e: LlmException) {
            testResult.value = "失败：" + e.message
        } finally { testing.value = false }
    }

    companion object {
        fun factory(): ViewModelProvider.Factory = viewModelFactory {
            initializer { AiSettingsViewModel(AppGraph.settings, AppGraph.llmClient, AppGraph.db.aiCallLogDao()) }
        }
    }
}
