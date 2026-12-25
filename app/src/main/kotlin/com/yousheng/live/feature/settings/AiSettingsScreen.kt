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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.activity.compose.BackHandler
import com.yousheng.live.ui.components.YsConfirmDialog
import com.yousheng.live.ui.components.YsInlineBanner
import com.yousheng.live.ui.components.YsBannerTone
import com.yousheng.live.ui.components.YsButtonRow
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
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
import com.yousheng.live.engine.ai.LlmPreset
import com.yousheng.live.engine.ai.LlmProtocol
import com.yousheng.live.engine.ai.LlmProviders
import com.yousheng.live.ui.components.YsShape
import com.yousheng.live.ui.components.YsSwitchRow
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.DAILY_TOKEN_LIMIT_DEFAULT
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.VoiceCatalog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq

/** F-12 自定义 Provider 设置：Base URL / 路径 / 请求头 / 模型 / Key（Keystore 加密）/ 温度 / 最大输出 / 超时 / 并发 / 每日 token 限制 / 连接测试 / 调用记录。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSettingsScreen(onBack: () -> Unit, vm: AiSettingsViewModel = viewModel(factory = AiSettingsViewModel.factory())) {
    val autoReview by vm.autoReview.collectAsStateWithLifecycle()
    val callLog by vm.callLog.collectAsStateWithLifecycle()
    val callTotal by vm.callTotal.collectAsStateWithLifecycle()
    val todayTokens by vm.todayTokens.collectAsStateWithLifecycle()
    val testResult by vm.testResult.collectAsState()
    val testOk by vm.testOk.collectAsState()
    val testing by vm.testing.collectAsState()
    val feedback by vm.feedback.collectAsState()
    var confirmClearKey by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    // 表单草稿 rememberSaveable：旋转或进程被回收重建也不丢未保存输入（Skill 铁律：不清用户输入）
    var baseUrl by rememberSaveable { mutableStateOf("") }
    var protocolName by rememberSaveable { mutableStateOf(LlmProtocol.OPENAI.name) }
    val protocol: LlmProtocol = runCatching { LlmProtocol.valueOf(protocolName) }.getOrDefault(LlmProtocol.OPENAI)
    fun setProtocol(p: LlmProtocol) { protocolName = p.name }
    var pickTarget by rememberSaveable { mutableStateOf<Int?>(null) }
    val models by vm.models.collectAsState()
    val fetching by vm.fetching.collectAsState()
    val fetchMsg by vm.fetchMsg.collectAsState()
    val fetchOk by vm.fetchOk.collectAsState()
    var path by rememberSaveable { mutableStateOf("") }
    var headers by rememberSaveable { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf("") }
    var lightModel by rememberSaveable { mutableStateOf("") }
    var fallbackModel by rememberSaveable { mutableStateOf("") }
    var apiKey by rememberSaveable { mutableStateOf("") }
    var temperature by rememberSaveable { mutableStateOf("") }
    var maxTokens by rememberSaveable { mutableStateOf("") }
    var timeout by rememberSaveable { mutableStateOf("") }
    var concurrency by rememberSaveable { mutableStateOf("") }
    var dailyLimit by rememberSaveable { mutableStateOf("") }
    var initialized by rememberSaveable { mutableStateOf(false) }
    var savedForm by remember { mutableStateOf<AiFormValues?>(null) }

    fun formValues() = AiFormValues(
        baseUrl = baseUrl, protocol = protocol, path = path, headers = headers,
        model = model, lightModel = lightModel, fallbackModel = fallbackModel, apiKey = apiKey,
        temperature = temperature, maxTokens = maxTokens, timeout = timeout, concurrency = concurrency, dailyLimit = dailyLimit,
    )
    fun fillFrom(c: LlmConfig) {
        val f = AiFormValues.from(c)
        baseUrl = f.baseUrl; protocolName = f.protocol.name; path = f.path; headers = f.headers
        model = f.model; lightModel = f.lightModel; fallbackModel = f.fallbackModel; apiKey = f.apiKey
        temperature = f.temperature; maxTokens = f.maxTokens; timeout = f.timeout; concurrency = f.concurrency; dailyLimit = f.dailyLimit
    }

    LaunchedEffect(Unit) {
        val loaded = vm.current()
        if (!initialized) { fillFrom(loaded); initialized = true }
        if (savedForm == null) savedForm = AiFormValues.from(loaded)
    }

    val changed = if (initialized) formValues().changedLabels(savedForm) else emptyList()
    val dirty = changed.isNotEmpty()
    fun safeBack() { if (dirty) confirmDiscard = true else onBack() }
    BackHandler(enabled = dirty) { confirmDiscard = true }

    if (confirmDiscard) {
        YsConfirmDialog(
            title = "放弃未保存的修改？",
            text = "有 " + changed.size + " 项改动还没点「保存」：" + changed.take(6).joinToString("、") + (if (changed.size > 6) " 等" else "") + "。\n直接离开会丢掉这些输入；也可以先点「连接测试」确认能通再保存。",
            confirmLabel = "放弃修改",
            onConfirm = { confirmDiscard = false; onBack() },
            onDismiss = { confirmDiscard = false },
        )
    }
    if (confirmClearKey) {
        YsConfirmDialog(
            title = "清除云端 AI 的 API Key？",
            text = "清掉后云端 AI 生成、知识库 / 风格 AI 起草都不可用，进行中的生成任务会失败；本地播讲和「云端好声音」的 Key 都不受影响。要换 Key 直接在输入框粘贴新的再保存即可，不必先清。",
            confirmLabel = "清除 Key",
            onConfirm = { confirmClearKey = false; apiKey = ""; vm.clearKey(); savedForm = savedForm?.copy(apiKey = ""); localError = null },
            onDismiss = { confirmClearKey = false },
        )
    }

    fun buildValidated(): LlmConfig {
        val f = formValues()
        val providerId = LlmProviders.match(f.protocol, f.baseUrl, f.path)?.id ?: LlmProviders.CUSTOM
        return f.toConfig(providerId)
    }
    val cs = MaterialTheme.colorScheme
    val cloud by AppGraph.settings.cloudTts.collectAsState(initial = CloudTtsConfig("", ""))
    val cloudReady = cloud.isConfigured
    var showCloud by remember { mutableStateOf(false) }
    val context = LocalContext.current

    // 服务商预设只是帮用户填好地址与默认模型（用户 2026-12-20：OpenAI / Anthropic 格式的任何服务商都要能用，不绑死智谱）
    val presets = LlmProviders.all
    val activePreset = LlmProviders.match(protocol, baseUrl, path)
    fun applyPreset(p: LlmPreset) { setProtocol(p.protocol); baseUrl = p.baseUrl; path = p.path; model = p.model; lightModel = p.lightModel }

    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    fun hideIme() { keyboard?.hide(); focusManager.clearFocus() }

    YsScaffold(title = "AI 设置", onBack = { safeBack() }) { padding ->
        YsScrollColumn(padding) {
            YsSectionLabel("云端 AI 接口", help = "OpenAI 或 Anthropic 格式的任何服务商都行：选预设只帮你填地址和默认模型，模型名可以改、也可以拉取列表后选；Key 经 Keystore 加密，只存在这台手机上")
            YsCard {
                Lab("服务商预设")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { p ->
                        YsPill(text = p.label, selected = p.id == activePreset?.id, onClick = { hideIme(); applyPreset(p) })
                    }
                }
                activePreset?.let { TextAction("没有 Key？去注册 " + it.label.substringBefore(" · "), { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it.signupUrl))) }) }
                Lab("接口格式")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LlmProtocol.entries.forEach { pr ->
                        YsPill(text = pr.label, selected = protocol == pr, onClick = {
                            hideIme(); setProtocol(pr)
                            if (path.isBlank() || LlmProtocol.entries.any { it.defaultPath == path.trim() }) path = pr.defaultPath
                        })
                    }
                }
                if (activePreset == null) Text("自定义服务商 · " + protocol.label + "（地址不在预设里也能用）", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                Lab("Base URL（如 https://api.example.com）")
                YsField(value = baseUrl, onValueChange = { baseUrl = it }, placeholder = "")
                Lab("路径（" + protocol.defaultPath + "）")
                YsField(value = path, onValueChange = { path = it }, placeholder = "")
                Lab("额外请求头（每行 Key: Value）")
                TextArea(value = headers, onValueChange = { headers = it }, placeholder = "X-Title: YouSheng")
                Lab("主模型（原创生成）")
                YsField(value = model, onValueChange = { model = it }, placeholder = "", trailing = if (models.isEmpty()) null else ({ TextAction("选", { pickTarget = 0 }) }))
                Lab("轻量模型（选题、栏目规则、档案整理等短任务，可空=用主模型）")
                YsField(value = lightModel, onValueChange = { lightModel = it }, placeholder = "", trailing = if (models.isEmpty()) null else ({ TextAction("选", { pickTarget = 1 }) }))
                Lab("备用模型（429/5xx 后切换，可空）")
                YsField(value = fallbackModel, onValueChange = { fallbackModel = it }, placeholder = "", trailing = if (models.isEmpty()) null else ({ TextAction("选", { pickTarget = 2 }) }))
                // 用户 2026-12-20：服务商支持拉模型列表的就不让用户手写模型名；结果缓存，下次进来直接选
                YsSecondaryButton(if (fetching) "拉取中…" else "拉取模型列表", onClick = {
                    hideIme(); localError = null
                    val err = formValues().validate(forTest = true, hasSavedKey = savedForm?.apiKey?.isNotBlank() == true, requireModel = false)
                    if (err != null) localError = err else vm.fetchModels(buildValidated())
                }, enabled = !fetching && initialized)
                if (fetching) {
                    Spacer(Modifier.height(8.dp))
                    YsInlineBanner(text = fetchMsg ?: "正在拉取模型列表…", tone = YsBannerTone.Progress)
                } else if (fetchMsg != null) {
                    Spacer(Modifier.height(8.dp))
                    YsInlineBanner(
                        text = fetchMsg ?: "", tone = if (fetchOk == true) YsBannerTone.Success else YsBannerTone.Error,
                        actionLabel = if (fetchOk == false) "重试" else null,
                        onAction = if (fetchOk == false) ({
                            val err = formValues().validate(forTest = true, hasSavedKey = savedForm?.apiKey?.isNotBlank() == true, requireModel = false)
                            if (err != null) localError = err else vm.fetchModels(buildValidated())
                        }) else null,
                        onDismiss = { vm.fetchMsg.value = null },
                    )
                }
                pickTarget?.let { t ->
                    ModelPickerSheet(
                        models = models,
                        title = when (t) { 0 -> "选主模型"; 1 -> "选轻量模型"; else -> "选备用模型" },
                        current = when (t) { 0 -> model; 1 -> lightModel; else -> fallbackModel },
                        onPick = { m -> when (t) { 0 -> model = m; 1 -> lightModel = m; else -> fallbackModel = m }; pickTarget = null },
                        onDismiss = { pickTarget = null },
                    )
                }
                Lab("API Key（Keystore 加密保存；留空保持不变）")
                // Key 用 OutlinedTextField 的 PasswordVisualTransformation 掩码（语义树只露圆点，uiautomator 读不到明文）
                val focusManager = LocalFocusManager.current
                OutlinedTextField(
                    value = apiKey, onValueChange = { apiKey = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("••••••••••••••••") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }), shape = YsShape.Pill, colors = fieldColors(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) { Lab("温度"); YsField(value = temperature, onValueChange = { temperature = it }, placeholder = "", keyboardType = KeyboardType.Decimal) }
                    Column(Modifier.weight(1f)) { Lab("最大输出"); YsField(value = maxTokens, onValueChange = { maxTokens = it.filter(Char::isDigit) }, placeholder = "", keyboardType = KeyboardType.Number) }
                    Column(Modifier.weight(1f)) { Lab("超时 s"); YsField(value = timeout, onValueChange = { timeout = it.filter(Char::isDigit) }, placeholder = "", keyboardType = KeyboardType.Number) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) { Lab("并发（1–8）"); YsField(value = concurrency, onValueChange = { concurrency = it.filter(Char::isDigit) }, placeholder = "", keyboardType = KeyboardType.Number) }
                    Column(Modifier.weight(1f)) {
                        Lab("每日 token 上限")
                        YsField(value = dailyLimit, onValueChange = { dailyLimit = it.filter(Char::isDigit) }, placeholder = "", keyboardType = KeyboardType.Number)
                        Spacer(Modifier.height(6.dp))
                        Text("今日已用 " + com.yousheng.live.core.data.TextNormalizer.tokens(todayTokens) + " · 达到上限后不再发起新的生成 · 默认 " + (DAILY_TOKEN_LIMIT_DEFAULT / 10_000) + " 万，填 0 不限", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(14.dp))
                localError?.let { err ->
                    YsInlineBanner(text = err, tone = YsBannerTone.Error, onDismiss = { localError = null })
                    Spacer(Modifier.height(10.dp))
                }
                feedback?.let { fb ->
                    YsInlineBanner(text = fb.text, tone = if (fb.ok) YsBannerTone.Success else YsBannerTone.Error, onDismiss = { vm.dismissFeedback() })
                    Spacer(Modifier.height(10.dp))
                }
                if (dirty) {
                    Text("有 " + changed.size + " 项未保存的修改：" + changed.joinToString("、") + "（点「保存」才会用于生成）", style = MaterialTheme.typography.bodySmall, color = cs.primary)
                    Spacer(Modifier.height(8.dp))
                }
                YsPrimaryButton("保存", onClick = {
                    hideIme(); localError = null
                    val err = formValues().validate(forTest = false)
                    if (err != null) localError = err else {
                        val c = buildValidated()
                        vm.save(c)
                        savedForm = AiFormValues.from(c)
                    }
                }, enabled = initialized, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    YsSecondaryButton(if (testing) "测试中…" else "连接测试", onClick = {
                        hideIme(); localError = null
                        val err = formValues().validate(forTest = true, hasSavedKey = savedForm?.apiKey?.isNotBlank() == true)
                        if (err != null) localError = err else vm.testConnection(buildValidated())
                    }, enabled = !testing && initialized, modifier = Modifier.weight(1f), fill = true)
                    TextAction("清除 Key", { confirmClearKey = true }, danger = true)
                }
                testResult?.let {
                    Spacer(Modifier.height(10.dp))
                    YsInlineBanner(
                        text = it,
                        tone = when { testing -> YsBannerTone.Progress; testOk == true -> YsBannerTone.Success; else -> YsBannerTone.Error },
                        actionLabel = if (!testing && testOk == false) "重试" else null,
                        onAction = if (!testing && testOk == false) ({
                            hideIme(); localError = null
                            val err = formValues().validate(forTest = true, hasSavedKey = savedForm?.apiKey?.isNotBlank() == true)
                            if (err != null) localError = err else vm.testConnection(buildValidated())
                        }) else null,
                        onDismiss = if (!testing) ({ vm.testResult.value = null; vm.testOk.value = null }) else null,
                    )
                }
            }
            YsCard { YsSwitchRow("AI 生成后自动入库", help = "默认开：生成好的内容直接入库可播；关闭则进「AI 创作室」待审列表，确认后才播", checked = autoReview, onChange = { vm.setAutoReview(it) }) }
            YsSectionLabel("播讲声音", help = "云端 TTS 音质好、延迟低；没填 Key 时可改用本地离线声音（本地 ZipVoice 模型可在「语音控制」页下载，装好后自动生效）。Key 只存在这台手机上")
        YsCard {
            YsRow(
                title = if (cloudReady) "云端好声音 · 已配置" else "云端好声音 · 还没填 Key",
                icon = Icons.Rounded.GraphicEq,
                subtitle = if (cloudReady) "模型 " + cloud.model.substringAfterLast('/') + " · 音色 " + (VoiceCatalog.cloudPresetName(cloud.voice.substringAfterLast(':')) ?: cloud.voice.ifBlank { "服务默认" }) else "填硅基流动 API Key 后才会用云端；点这里填写",
                onClick = { showCloud = true },
            )
        }
        if (showCloud) CloudTtsSheet(onDismiss = { showCloud = false })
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
                if (callLog.isNotEmpty() && callLog.size < callTotal) {
                    Hairline()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        TextAction("加载更多（还有 " + (callTotal - callLog.size) + " 条）", { vm.loadMoreCalls() })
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
