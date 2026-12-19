package com.yousheng.live.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.engine.ai.LlmConfig
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.components.YsShape
import com.yousheng.live.ui.components.YsSwitchRow

private data class LlmPreset(val label: String, val baseUrl: String, val path: String, val model: String, val lightModel: String, val signupUrl: String)

/** F-12 自定义 Provider 设置：Base URL / 路径 / 请求头 / 模型 / Key（Keystore 加密）/ 温度 / 最大输出 / 超时 / 并发 / 每日 token 限制 / 连接测试 / 调用记录。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSettingsScreen(onBack: () -> Unit, vm: AiSettingsViewModel = viewModel(factory = AiSettingsViewModel.factory())) {
    val autoReview by vm.autoReview.collectAsStateWithLifecycle()
    val callLog by vm.callLog.collectAsStateWithLifecycle()
    val todayTokens by vm.todayTokens.collectAsStateWithLifecycle()
    val testResult by vm.testResult.collectAsState()
    val testing by vm.testing.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }

    var baseUrl by remember { mutableStateOf("") }
    var path by remember { mutableStateOf("") }
    var headers by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var lightModel by remember { mutableStateOf("") }
    var fallbackModel by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var temperature by remember { mutableStateOf("") }
    var maxTokens by remember { mutableStateOf("") }
    var timeout by remember { mutableStateOf("") }
    var concurrency by remember { mutableStateOf("") }
    var dailyLimit by remember { mutableStateOf("") }
    var initialized by remember { mutableStateOf(false) }
    // 等真实配置读到后再填表单，避免把默认值写回去
    LaunchedEffect(Unit) {
        val loaded = vm.current()
        if (!initialized) {
            baseUrl = loaded.baseUrl; path = loaded.path; headers = loaded.headers.entries.joinToString("\n") { it.key + ": " + it.value }
            model = loaded.model; lightModel = loaded.lightModel; fallbackModel = loaded.fallbackModel; apiKey = loaded.apiKey
            temperature = loaded.temperature.toString(); maxTokens = loaded.maxOutputTokens.toString(); timeout = loaded.timeoutSec.toString()
            concurrency = loaded.concurrency.toString(); dailyLimit = loaded.dailyTokenLimit.toString()
            initialized = true
        }
    }

    fun build() = LlmConfig(
        baseUrl = baseUrl.trim(), path = path.trim().ifBlank { "/v1/chat/completions" },
        headers = headers.lines().mapNotNull { l -> l.split(":", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap(),
        model = model.trim(), lightModel = lightModel.trim(), fallbackModel = fallbackModel.trim(),
        apiKey = apiKey, // 空串 = 保持原 Key（saveLlm 的约定）
        temperature = temperature.toFloatOrNull() ?: 0.7f, maxOutputTokens = maxTokens.toIntOrNull() ?: 2048,
        timeoutSec = timeout.toIntOrNull() ?: 60, concurrency = concurrency.toIntOrNull() ?: 1, dailyTokenLimit = dailyLimit.toLongOrNull() ?: 200_000,
    )
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current

    // 服务商预设：技术小白只填 Key；端点与模型名已用真实 Key 验证（GLM）或为服务商公开文档值（DeepSeek）
    val presets = listOf(
        // 用户 2026-12-19 定口径：主力用 glm-5.3-flash（glm-5.4 思考慢，长生成 60 s+ 且易把 max_tokens 用光）
        LlmPreset("智谱 GLM（推荐）", "https://open.bigmodel.cn/api/paas/v4", "/chat/completions", "glm-5.3-flash", "glm-5.3-flash", "https://open.bigmodel.cn"),
        LlmPreset("智谱 GLM 编码套餐", "https://open.bigmodel.cn/api/coding/paas/v4", "/chat/completions", "glm-5.3-flash", "glm-5.3-flash", "https://open.bigmodel.cn"),
        LlmPreset("DeepSeek", "https://api.deepseek.com/v1", "/chat/completions", "deepseek-chat", "deepseek-chat", "https://platform.deepseek.com"),
    )
    val activePreset = presets.firstOrNull { it.baseUrl == baseUrl.trim().trimEnd('/') }

    YsScaffold(title = "AI 设置", onBack = onBack, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        YsScrollColumn(padding) {
            YsSectionLabel("OpenAI 兼容接口（自定义 Provider）")
            YsCard {
                Lab("服务商预设（点一下自动填好地址和模型，只需再粘贴 Key）")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { p ->
                        YsPill(text = p.label, selected = p == activePreset, onClick = {
                            baseUrl = p.baseUrl; path = p.path; model = p.model; lightModel = p.lightModel
                        })
                    }
                }
                activePreset?.let { TextAction("没有 Key？去注册 " + it.label.substringBefore("（") , { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it.signupUrl))) }) }
                Lab("Base URL（如 https://api.example.com）")
                YsField(value = baseUrl, onValueChange = { baseUrl = it }, placeholder = "")
                Lab("路径（默认 /v1/chat/completions）")
                YsField(value = path, onValueChange = { path = it }, placeholder = "")
                Lab("额外请求头（每行 Key: Value）")
                TextArea(value = headers, onValueChange = { headers = it }, placeholder = "X-Title: YouSheng")
                Lab("主模型（原创生成）")
                YsField(value = model, onValueChange = { model = it }, placeholder = "")
                Lab("轻量模型（标签/纠音/复杂指令，可空=用主模型）")
                YsField(value = lightModel, onValueChange = { lightModel = it }, placeholder = "")
                Lab("备用模型（429/5xx 后切换，可空）")
                YsField(value = fallbackModel, onValueChange = { fallbackModel = it }, placeholder = "")
                Lab("API Key（Keystore 加密保存；留空保持不变）")
                // YsField 不支持掩码输入，Key 保留 OutlinedTextField 并对齐胶囊字段样式
                OutlinedTextField(
                    value = apiKey, onValueChange = { apiKey = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("••••••••••••••••") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), shape = YsShape.Pill, colors = fieldColors(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) { Lab("温度"); YsField(value = temperature, onValueChange = { temperature = it }, placeholder = "") }
                    Column(Modifier.weight(1f)) { Lab("最大输出"); YsField(value = maxTokens, onValueChange = { maxTokens = it.filter(Char::isDigit) }, placeholder = "") }
                    Column(Modifier.weight(1f)) { Lab("超时 s"); YsField(value = timeout, onValueChange = { timeout = it.filter(Char::isDigit) }, placeholder = "") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) { Lab("并发"); YsField(value = concurrency, onValueChange = { concurrency = it.filter(Char::isDigit) }, placeholder = "") }
                    Column(Modifier.weight(1f)) {
                        Lab("每日 token 上限")
                        YsField(value = dailyLimit, onValueChange = { dailyLimit = it.filter(Char::isDigit) }, placeholder = "")
                        Spacer(Modifier.height(6.dp))
                        Text("今日已用 " + todayTokens, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    YsPrimaryButton("保存", onClick = { vm.save(build()) }, enabled = initialized, modifier = Modifier.weight(1f))
                    YsSecondaryButton("连接测试", onClick = { vm.testConnection(build()) }, enabled = !testing && baseUrl.isNotBlank() && model.isNotBlank())
                    TextAction("清除 Key", { apiKey = ""; vm.clearKey() }, danger = true)
                }
                testResult?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = when { it.startsWith("成功") -> cs.primary; it.startsWith("测试中") -> cs.onSurfaceVariant; else -> cs.error })
                }
            }
            YsCard { YsSwitchRow("AI 生成后自动审核入库", "关闭则进「AI 创作室」待审列表", checked = autoReview, onChange = { vm.setAutoReview(it) }) }
            YsSectionLabel("最近调用")
            YsCard {
                if (callLog.isEmpty()) Text("还没有调用记录", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                callLog.forEachIndexed { i, c ->
                    if (i > 0) Hairline()
                    Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(c.purpose + " · " + c.model, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(12.dp))
                            Text((if (c.ok) "✓ " else "✗ ") + (c.promptTokens + c.completionTokens) + " tok · " + c.latencyMs + " ms", style = MaterialTheme.typography.bodyMedium, color = if (c.ok) cs.primary else cs.error)
                        }
                        c.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
    }
}

/** 字段标签（设计稿 .lab：小号灰字，下距 6dp） */
@Composable
private fun Lab(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
}

/** 多行输入：夜色底 + 发丝线、聚焦金色描边（设计稿 .in textarea） */
@Composable
private fun TextArea(value: String, onValueChange: (String) -> Unit, placeholder: String) {
    OutlinedTextField(value = value, onValueChange = onValueChange, modifier = Modifier.fillMaxWidth(), placeholder = { Text(placeholder) }, minLines = 3, shape = YsShape.Card, colors = fieldColors())
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    unfocusedContainerColor = MaterialTheme.colorScheme.background, focusedContainerColor = MaterialTheme.colorScheme.background,
    unfocusedBorderColor = LineSubtle, focusedBorderColor = MaterialTheme.colorScheme.primary,
)

/** 行间发丝线（设计稿 .call 的 border-bottom） */
@Composable
private fun Hairline() = HorizontalDivider(color = LineSubtle, thickness = 1.dp)
