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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AiFeedback(val text: String, val ok: Boolean)

/** F-12 自定义 Provider：OpenAI 兼容接口配置、连接测试、调用记录与 token 用量。 */
class AiSettingsViewModel(private val settings: SettingsRepository, private val client: LlmClient, private val calls: AiCallLogDao) : ViewModel() {

    val config = settings.llm.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LlmConfig())
    val autoReview = settings.aiSettings.map { it.autoReview }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    private val callPager = LimitPager(30)
    val callLog = callPager.flow { calls.recent(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val callTotal = calls.observeCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    fun loadMoreCalls() = callPager.more()
    val todayTokens = kotlinx.coroutines.flow.combine(callLog, com.yousheng.live.core.data.dayStartFlow()) { _, day -> day }.map { calls.tokensSince(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    /** 保存/清除 Key 的就地反馈（内联横幅展示，不走 snackbar，避免与全局提示叠两层） */
    val feedback = MutableStateFlow<AiFeedback?>(null)
    fun dismissFeedback() { feedback.value = null }

    val testResult = MutableStateFlow<String?>(null)
    val testOk = MutableStateFlow<Boolean?>(null)
    val testing = MutableStateFlow(false)

    val models = settings.llmModelCache.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val fetching = MutableStateFlow(false)
    val fetchMsg = MutableStateFlow<String?>(null)
    val fetchOk = MutableStateFlow<Boolean?>(null)

    private fun errText(e: Throwable, fallback: String): String {
        if (LlmClient.isCleartextBlocked(e)) return LlmClient.CLEARTEXT_HINT
        val f = runCatching { LlmClient.friendly(e) }.getOrNull()?.takeIf { it.isNotBlank() }
        return f ?: (e.message?.takeIf { it.isNotBlank() } ?: fallback)
    }

    /** 表单里 Key 留空 = 沿用已保存的 Key */
    private suspend fun withSavedKey(c: LlmConfig): LlmConfig = if (c.apiKey.isNotBlank()) c else c.copy(apiKey = settings.llmConfig().apiKey)

    fun fetchModels(c: LlmConfig) = viewModelScope.launch {
        if (fetching.value) return@launch
        fetching.value = true
        fetchMsg.value = "正在拉取模型列表…"
        fetchOk.value = null
        try {
            val effective = withSavedKey(c).copy(timeoutSec = 20, dailyTokenLimit = Long.MAX_VALUE)
            if (effective.apiKey.isBlank()) {
                fetchOk.value = false
                fetchMsg.value = "还没填 API Key：先填 Key 再拉取模型列表（大多数服务商不登录不给列表）。"
                return@launch
            }
            val list = client.listModels(effective)
            settings.saveLlmModelCache(list)
            fetchOk.value = true
            fetchMsg.value = "已拉取 " + list.size + " 个模型：点上方模型输入框右侧的「选」直接挑（下次进来不用重拉）"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fetchOk.value = false
            fetchMsg.value = errText(e, "拉取模型列表失败，请检查 Base URL 与 Key")
        } finally { fetching.value = false }
    }

    suspend fun current(): LlmConfig = settings.llmConfig()

    fun save(c: LlmConfig) = viewModelScope.launch {
        settings.saveLlm(c)
        feedback.value = AiFeedback("已保存并立即生效。未粘贴新 Key 时会保留已保存的 Key。", ok = true)
    }

    fun clearKey() = viewModelScope.launch {
        settings.clearLlmKey()
        testResult.value = null
        testOk.value = null
        feedback.value = AiFeedback("已清除云端 AI 的 API Key（云端好声音的 Key 不受影响）。本地离线播讲照常可用。", ok = true)
    }

    fun setAutoReview(on: Boolean) = viewModelScope.launch { settings.setAutoReview(on) }

    /** 连接测试：发一条最小对话，报告延迟、模型名与脱敏后的错误（含普通网络/SSL 异常，绝不让协程崩溃）。 */
    fun testConnection(c: LlmConfig) = viewModelScope.launch {
        if (testing.value) return@launch
        testing.value = true
        testResult.value = "正在用当前填写的地址、模型和 Key 发一条测试消息…"
        testOk.value = null
        val t0 = System.currentTimeMillis()
        try {
            val effective = withSavedKey(c).copy(timeoutSec = 20, dailyTokenLimit = Long.MAX_VALUE)
            if (effective.apiKey.isBlank()) {
                testOk.value = false
                testResult.value = "还没填 API Key。粘贴 Key 后再点「连接测试」。"
                return@launch
            }
            val r = client.chat(effective, listOf("user" to "只回复两个字：收到"), purpose = "connection_test")
            testOk.value = true
            val preview = r.content.trim().replace(Regex("\\s+"), " ").take(20)
            testResult.value = "连接成功：模型「" + r.model + "」耗时 " + (System.currentTimeMillis() - t0) + " ms\n回复预览：" + preview + "\n记得点「保存」让配置生效到播讲。"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            testOk.value = false
            testResult.value = errText(e, "连接失败")
        } finally { testing.value = false }
    }

    companion object {
        fun factory(): ViewModelProvider.Factory = viewModelFactory {
            initializer { AiSettingsViewModel(AppGraph.settings, AppGraph.llmClient, AppGraph.db.aiCallLogDao()) }
        }
    }
}
