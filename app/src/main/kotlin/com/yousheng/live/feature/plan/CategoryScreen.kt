package com.yousheng.live.feature.plan

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.core.model.Category
import com.yousheng.live.engine.ai.AiMissingPrompt
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.ui.components.YsBannerTone
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsConfirmDialog
import com.yousheng.live.ui.components.YsEmptyGuide
import com.yousheng.live.ui.components.YsInlineBanner
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldPrimary

private fun Category.hasRules(): Boolean = listOf(purpose, defaultLength, tone, pace, voiceHint, musicHint, originalRatio, factRule, forbidden, example).any { it.isNotBlank() }

/** 栏目管理列表：每个栏目一行，点进去编辑规则；右上角新建。 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun CategoryListScreen(
    onBack: () -> Unit,
    onEdit: (String?) -> Unit,
    onOpenMaterials: (String) -> Unit = {},
    vm: CategoryViewModel = viewModel(factory = CategoryViewModel.factory()),
) {
    val categories by vm.categories.collectAsState()
    val counts by vm.counts.collectAsState()
    val styles by vm.styles.collectAsState()
    val aiOk by vm.aiConfigured.collectAsState()
    val autoReview by vm.autoReview.collectAsState()
    val suggestions by vm.suggestions.collectAsState()
    val suggesting by vm.suggesting.collectAsState()
    // 「合成语音」先弹对话框：只补缺的 / 全部重新合成（与素材页批量合成同一口径）
    val idsByCat by vm.playableIdsByCategory.collectAsState()
    val audioIds by vm.audioIds.collectAsState()
    var synthTarget by remember { mutableStateOf<Category?>(null) }
    var writeTarget by remember { mutableStateOf<Category?>(null) }
    var query by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Category?>(null) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }
    // 预合成「完成」回执走 MainActivity 根级 snackbar，页面不再重复提示
    // 页面说明改为标题旁「?」（与全 App 口径一致，v0.4.4）：此前首屏先占一整段说明，列表被压到下半屏
    YsScaffold(title = "栏目管理", onBack = onBack, snackbarHost = { SnackbarHost(snackbar) }, actions = {
        YsHelpTip("每个栏目可以定内容目的、长度、语气、语速、音色、音乐、原创比例、重复冷却、事实规则、禁止内容和示例；AI 写稿与选底乐会按这些来。留空的项沿用引擎按栏目类型的默认值。任何栏目都能删：它下面的素材进回收站，节目方案里引用它的段一并去掉。")
        TextAction("AI 建议", onClick = { vm.suggest() })
        TextAction("新建", onClick = { onEdit(null) })
    }) { padding ->
        YsScrollColumn(padding) {
            // AI 建议的等待提示与结果卡放在列表之前（v0.4.4）：此前挂在页面最底部，列表一长用户以为「AI 建议」没反应
            if (suggesting) Text("AI 正在按主播档案与现有栏目想新点子…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (suggestions.isNotEmpty()) {
                YsCard {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("AI 建议的新栏目", style = com.yousheng.live.ui.components.YsCardTitleStyle(), modifier = Modifier.weight(1f))
                        TextAction("收起", onClick = { vm.dismissSuggestions() })
                    }
                    suggestions.forEach { d ->
                        androidx.compose.material3.HorizontalDivider(color = com.yousheng.live.ui.components.LineSubtle)
                        Text(d.name + (if (d.style.isNotBlank()) "  ·  " + d.style else ""), style = MaterialTheme.typography.titleSmall, color = GoldPrimary, modifier = Modifier.padding(top = 10.dp))
                        Text(d.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                        Row { TextAction("加入栏目", onClick = { vm.addSuggestion(d) }) }
                    }
                }
            }
            YsCard {
                YsField(value = query, onValueChange = { query = it }, placeholder = "搜索栏目")
                val shown = categories.filter { query.isBlank() || it.name.contains(query, true) }
                // 搜索无结果要说清楚，不能只剩一个空卡（v0.4.4）
                if (shown.isEmpty() && categories.isNotEmpty()) Text("没有名字含「" + query + "」的栏目。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
                shown.forEachIndexed { i, c ->
                    if (i > 0) androidx.compose.material3.HorizontalDivider(color = com.yousheng.live.ui.components.LineSubtle)
                    YsRow(
                        title = c.name,
                        subtitle = c.description.ifBlank { "（没有说明）" },
                        value = (counts[c.id] ?: 0).toString() + " 条 · " + (if (c.hasRules()) "已定规则" else "默认规则"),
                        onClick = { onEdit(c.id) },
                    )
                    // 每个栏目就地三件事：让 AI 写几条、看这个栏目的素材、删除（内置的只能改不能删）
                    // 四个动作用 FlowRow 自动换行，屏幕窄时「删除」不会被挤出右边缘
                    androidx.compose.foundation.layout.FlowRow(Modifier.padding(start = 14.dp, end = 16.dp, bottom = if (i == categories.lastIndex) 0.dp else 12.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        // 四个动作一行放得下（纯文字而非 TextButton，免得最小触控尺寸把「删除」挤到下一行）；没配 AI 时「AI 写稿」仍可点，点了提示去哪配
                        RowAction("AI 写稿", onClick = { if (aiOk) writeTarget = c else AiMissingPrompt.show() })
                        RowAction("播放", onClick = { vm.play(c) })
                        RowAction("合成语音", onClick = { synthTarget = c })
                        RowAction("看素材", onClick = { onOpenMaterials(c.id) })
                        RowAction("删除", { deleteTarget = c }, danger = true)
                    }
                }
            }
            if (categories.isEmpty()) YsEmptyGuide(
                "还没有栏目", "栏目 = 一类内容的规则（讲什么、多长、什么语气）。新建一个，或让 AI 在首次引导里按你的档案建议几个。",
                icon = Icons.Rounded.Add,
                primary = "新建栏目" to { onEdit(null) },
                secondary = "放入示例栏目" to { vm.importSample() },
            )
            YsPrimaryButton("新建栏目", { onEdit(null) }, icon = Icons.Rounded.Add)
            deleteTarget?.let { c ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { deleteTarget = null },
                    title = { Text("删除栏目「" + c.name + "」？") },
                    text = { Text("这个栏目下的 " + (counts[c.id] ?: 0) + " 条素材会进回收站，节目方案里引用它的段会一并去掉（段删光的方案跟着删）。内置栏目删了也能用「放入示例栏目」找回。") },
                    confirmButton = { TextAction("删除", onClick = { deleteTarget = null; vm.delete(c.id) {} }, danger = true) },
                    dismissButton = { TextAction("取消", onClick = { deleteTarget = null }) },
                )
            }
            writeTarget?.let { c ->
                com.yousheng.live.feature.material.AiTalkSheet(
                    title = "给「" + c.name + "」写节目稿", scope = (counts[c.id] ?: 0).toString() + " 条已有 · 按栏目规则与主播档案写新内容", countLabel = "写几条",
                    styles = styles, autoReview = autoReview, busy = false,
                    onDismiss = { writeTarget = null }, onStart = { n, st -> writeTarget = null; vm.aiWrite(c, n, st) },
                )
            }
            synthTarget?.let { c ->
                val ids = idsByCat[c.id].orEmpty()
                SynthDialog(
                    count = ids.size, cached = ids.count { it in audioIds }, scope = "「" + c.name + "」可播",
                    onDismiss = { synthTarget = null }, onSynth = { force -> synthTarget = null; vm.preSynth(c, force) },
                )
            }
        }
    }
}

/** 行内小动作：纯文字 + 点击，触控高度 ≥44dp（不用 TextButton，免得最小触控尺寸把第四个动作挤到下一行）。 */
@Composable
private fun RowAction(text: String, onClick: () -> Unit, danger: Boolean = false) {
    Text(
        text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1,
        color = if (danger) Danger else GoldPrimary,
        modifier = Modifier.clickable(onClick = onClick, role = Role.Button).padding(horizontal = 8.dp, vertical = 12.dp),
    )
}

/** 栏目编辑：基础信息 + 生成规则；「AI 补全规则」只填空着的字段，保存前都是草稿。 */
@Composable
fun CategoryEditScreen(
    categoryId: String?,
    onBack: () -> Unit,
    vm: CategoryViewModel = viewModel(factory = CategoryViewModel.factory()),
) {
    // 表单缓存在 VM：旋转后用缓存当初值，未保存的修改不丢（第六轮审计）
    var form by remember { mutableStateOf(vm.cachedForm(categoryId) ?: CategoryViewModel.Form(categoryId, "", "", "7", "", "", "", "", "", "", "", "", "", "", false)) }
    var loaded by remember { mutableStateOf(false) }
    var initial by remember { mutableStateOf(vm.initialForm(categoryId)) }
    var confirmBack by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    // 只有加载完以后才把修改写回缓存：首次进入时空白初值若先写进缓存，load() 会直接命中缓存、永远读不到库里的栏目
    LaunchedEffect(form, loaded) { if (loaded) vm.rememberForm(categoryId, form) }
    // 13 个字段的表单：改过没保存就返回（顶栏箭头、系统返回键、返回手势）都要确认（第六轮审计）
    val dirty = loaded && initial != null && form != initial
    // 本地校验（v0.4.4）：栏目名 1 个字 / 默认长度不是「下限-上限」就在字段旁说清楚并禁用保存，不再靠用户猜
    val rules = CategoryFormRules.validate(form.name, form.defaultLength)
    val nameError = rules.nameError
    val nameHint = rules.nameHint
    val lengthError = rules.lengthError
    val canSave = form.name.isNotBlank() && rules.canSave
    BackHandler(enabled = dirty) { confirmBack = true }
    val busy by vm.busy.collectAsState()
    val aiOk by vm.aiConfigured.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(categoryId) { form = vm.load(categoryId); initial = vm.initialForm(categoryId); loaded = true }
    if (confirmBack) {
        AlertDialog(
            onDismissRequest = { confirmBack = false },
            title = { Text("放弃未保存的修改？") },
            confirmButton = { TextAction("放弃", { confirmBack = false; onBack() }, danger = true) },
            dismissButton = { TextAction("继续编辑", { confirmBack = false }) },
        )
    }
    // 删除是级联的（素材进回收站、方案去段），此前点「删除」直接执行；现在先确认，文案与列表页一致（v0.4.4）
    if (confirmDelete && categoryId != null) {
        YsConfirmDialog(
            title = "删除栏目「" + form.name + "」？",
            text = "这个栏目下的素材会进回收站，节目方案里引用它的段会一并去掉（段删光的方案跟着删）。内置栏目删了也能用「放入示例栏目」找回。",
            onConfirm = { confirmDelete = false; vm.delete(categoryId, onBack) }, onDismiss = { confirmDelete = false },
        )
    }
    // 顶栏加「保存」（与素材 / 方案编辑器一致）：13 个字段的表单此前只能滚到最底才能保存（v0.4.4）
    YsScaffold(
        title = if (categoryId == null) "新建栏目" else "编辑栏目",
        onBack = { if (dirty) confirmBack = true else onBack() },
        snackbarHost = { SnackbarHost(snackbar) },
        actions = { TextAction("保存", { vm.save(form, onBack) }, enabled = !busy && canSave && dirty) },
    ) { padding ->
        YsScrollColumn(padding) {
            if (!loaded) return@YsScrollColumn
            YsCard {
                Text("基础", style = com.yousheng.live.ui.components.YsCardTitleStyle())
                InField("栏目名（2–6 字）") {
                    YsField(form.name, { form = form.copy(name = it) }, "如 手作常识")
                    if (nameError != null) YsInlineBanner(nameError, YsBannerTone.Error)
                    else if (nameHint != null) YsInlineBanner(nameHint, YsBannerTone.Info)
                }
                InField("一句话说明") { YsField(form.description, { form = form.copy(description = it) }, "这个栏目讲什么、给谁听", maxLines = 2) }
                InField("重复冷却（天）") {
                    YsField(form.cooldownDays, { form = form.copy(cooldownDays = it.filter { c -> c.isDigit() }) }, "7", keyboardType = KeyboardType.Number)
                    Text("同一条素材多少天内不重复播；库存不足时会放宽而不是生成伪内容。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            YsCard {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("生成规则", style = com.yousheng.live.ui.components.YsCardTitleStyle(), modifier = Modifier.weight(1f))
                    YsHelpTip("这些规则会进 AI 写稿的提示词；音乐提示还会用来选底乐。不确定的留空即可。")
                }
                if (aiOk) {
                    YsSecondaryButton(if (busy) "AI 补全中…" else "AI 补全规则", enabled = !busy && form.name.isNotBlank(), icon = Icons.Rounded.AutoAwesome, onClick = { vm.aiFill(form) { form = it } })
                }
                InField("内容目的") { YsField(form.purpose, { form = form.copy(purpose = it) }, "如 让观众学会一个打磨小常识", maxLines = 2) }
                InField("默认长度（字，区间）") {
                    YsField(form.defaultLength, { form = form.copy(defaultLength = it) }, "如 500-900")
                    lengthError?.let { YsInlineBanner(it, YsBannerTone.Error) }
                }
                InField("语气") { YsField(form.tone, { form = form.copy(tone = it) }, "如 温和、像老朋友聊天", maxLines = 2) }
                InField("语速") { YsField(form.pace, { form = form.copy(pace = it) }, "如 慢 / 中速 / 稍快") }
                InField("音色") { YsField(form.voiceHint, { form = form.copy(voiceHint = it) }, "如 女声、偏暖", maxLines = 2) }
                InField("音乐") { YsField(form.musicHint, { form = form.copy(musicHint = it) }, "如 古风 / 轻音乐；底乐会按这个挑") }
                InField("原创比例") { YsField(form.originalRatio, { form = form.copy(originalRatio = it) }, "如 七成自己写、三成引用", maxLines = 2) }
                InField("事实规则") { YsField(form.factRule, { form = form.copy(factRule = it) }, "如 不编价格和承诺，讲不清就说要查", maxLines = 2) }
                InField("禁止内容（顿号分隔）") { YsField(form.forbidden, { form = form.copy(forbidden = it) }, "如 医疗建议、竞品贬低", maxLines = 2) }
                InField("示例") { YsField(form.example, { form = form.copy(example = it) }, "一句示例开头，给 AI 对味用", maxLines = 2) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                if (categoryId != null && !form.builtin) {
                    YsSecondaryButton("删除", enabled = !busy, onClick = { confirmDelete = true }, modifier = Modifier.weight(1f), fill = true)
                }
                YsPrimaryButton("保存", enabled = !busy && canSave, onClick = { vm.save(form, onBack) }, modifier = Modifier.weight(2f))
            }
        }
    }
}
