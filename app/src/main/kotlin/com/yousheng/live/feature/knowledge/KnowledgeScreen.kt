package com.yousheng.live.feature.knowledge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.model.KnowledgeItem
import com.yousheng.live.feature.plan.InField
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsDialogProps
import com.yousheng.live.ui.components.YsConfirmDialog
import com.yousheng.live.ui.components.YsEmpty
import com.yousheng.live.ui.components.YsEmptyGuide
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsStatusPill
import com.yousheng.live.ui.theme.GoldPrimary

/**
 * 主播知识库（F-14）：说明 + 选中操作条 + 分类筛选 + 知识卡（复选 / 标题·分类 / 确认状态 / 内容 / 编辑）+ 新增·编辑对话框。
 * v0.4.5：回执走页面 snackbar（对话框内提示只留在对话框里）、空态引导、分类筛选胶囊、多选栏可换行、「AI 快速添加」直接聚焦口述框。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KnowledgeScreen(onBack: () -> Unit, vm: KnowledgeViewModel = viewModel(factory = KnowledgeViewModel.factory())) {
    val items by vm.items.collectAsStateWithLifecycle()
    val editing by vm.editing.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf(setOf<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    // 分类筛选：只列库里出现过的分类；只有一个分类时不显示筛选（没有可筛的）
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val presentCategories = remember(items) { KnowledgeViewModel.CATEGORIES.filter { c -> items.any { it.category == c.first } } }
    val shown = remember(items, filter) { if (filter == null) items else items.filter { it.category == filter } }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.toast.collect { snackbar.showSnackbar(it) } }
    YsScaffold(
        title = "主播知识库",
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar) },
        actions = { TextAction("新增", { vm.new() }) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                // 设计稿标题内的「已确认 N / M」放在 24sp 顶栏会被截断，改为页首状态胶囊
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    YsStatusPill("已确认 " + items.count { it.confirmed } + " / " + items.size, live = true)
                    YsHelpTip("录入手艺经历、制作方法、工艺、商品参数与价格。只有「已确认」的条目会作为事实提供给 AI 原创；未确认的不会进入提示词。")
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    TextAction("AI 快速添加", { vm.new(focusAi = true) })
                }
            }
            if (presentCategories.size >= 2) {
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        YsPill("全部", filter == null, { filter = null })
                        presentCategories.forEach { (k, label) -> YsPill(label, filter == k, { filter = if (filter == k) null else k }) }
                    }
                }
            }
            if (selected.isNotEmpty()) {
                item {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("已选 " + selected.size, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextAction("取消选择", { selected = emptySet() })
                        TextAction("确认选中", { vm.setConfirmed(selected.toList(), true); selected = emptySet() })
                        TextAction("取消确认", { vm.setConfirmed(selected.toList(), false); selected = emptySet() })
                        TextAction("删除", { confirmDelete = true }, danger = true)
                    }
                }
                if (confirmDelete) item { YsConfirmDialog(
                    title = "删除所选 " + selected.size + " 条知识？",
                    text = "删掉后不再进入生成提示词，无法恢复。",
                    onConfirm = { confirmDelete = false; vm.delete(selected.toList()); selected = emptySet() }, onDismiss = { confirmDelete = false },
                ) }
            }
            if (items.isEmpty()) {
                item {
                    YsEmptyGuide(
                        title = "还没有知识",
                        text = "手写一条经历或做法，或点「AI 快速添加」口述一句让它帮你整理；确认后 AI 原创会把这些当成事实。",
                        modifier = Modifier.padding(top = 24.dp),
                        icon = Icons.Rounded.MenuBook,
                        primary = "新增" to { vm.new() },
                        secondary = "AI 快速添加" to { vm.new(focusAi = true) },
                    )
                }
            } else if (shown.isEmpty()) {
                item { YsEmpty(text = "换个分类看看，或点「新增」加一条", title = "这个分类下还没有知识", modifier = Modifier.padding(top = 24.dp)) }
            }
            items(shown, key = { it.id }) { item ->
                KnowledgeCard(item, checked = item.id in selected, onToggle = { on -> selected = if (on) selected + item.id else selected - item.id }, onEdit = { vm.edit(item) })
            }
        }
    }
    editing?.let { item -> EditDialog(item, vm) }
}

private fun categoryLabel(key: String) = KnowledgeViewModel.CATEGORIES.firstOrNull { it.first == key }?.second ?: key

/** 设计稿 .card.kn：复选 + 标题/分类 + 状态 pill，内容最多 3 行，右下「编辑」。 */
@Composable
private fun KnowledgeCard(item: KnowledgeItem, checked: Boolean, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    YsCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // 复选框是批量选择（确认 / 取消确认 / 删除），不是确认开关本身；确认状态由右侧胶囊文字读出
            Checkbox(checked = checked, onCheckedChange = onToggle, modifier = Modifier.semantics { contentDescription = "选择：" + item.title })
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.onSurface)
                Text(categoryLabel(item.category), style = MaterialTheme.typography.labelSmall, color = GoldPrimary, modifier = Modifier.padding(top = 3.dp))
            }
            YsStatusPill(if (item.confirmed) "已确认" else "待确认", live = item.confirmed)
        }
        Text(item.content, style = MaterialTheme.typography.bodySmall.copy(lineHeight = 22.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { TextAction("编辑", onEdit) }
    }
}

/** 新增 / 编辑对话框：AI 口述行、标题、内容、分类 pill、已确认勾选；解读风格类多一句描述与 AI 生成。 */
@Composable
private fun EditDialog(item: KnowledgeItem, vm: KnowledgeViewModel) {
    var title by rememberSaveable { mutableStateOf(item.title) }
    var content by rememberSaveable { mutableStateOf(item.content) }
    var category by rememberSaveable { mutableStateOf(item.category) }
    var confirmed by rememberSaveable { mutableStateOf(item.confirmed) }
    // 已经敲了字再按返回 / 点「取消」：先问一句，避免长文本草稿被误触丢掉（第二十轮）
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val dirty = title != item.title || content != item.content || category != item.category
    val requestClose = { if (dirty && (title.isNotBlank() || content.isNotBlank())) confirmDiscard = true else vm.cancel() }
    val isNew = item.title.isBlank()
    val focusAi by vm.focusAi.collectAsStateWithLifecycle()
    val aiFocus = remember { FocusRequester() }
    // 「AI 快速添加」进来的：对话框画好就把光标放进「口述」框并弹键盘，直接说
    LaunchedEffect(focusAi) { if (focusAi) { runCatching { aiFocus.requestFocus() }; vm.focusAi.value = false } }
    AlertDialog(
        onDismissRequest = requestClose,
        // 默认 Dialog 窗口不为软键盘让位：键盘弹出时「取消 / 保存」被盖住（2026-12-24 模拟器实测），整张对话框抬到键盘上方，内容列自己滚
        modifier = Modifier.imePadding(),
        properties = YsDialogProps,
        title = { Text(if (isNew) "新增知识" else "编辑知识") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (category != "style") {
                    val line by vm.draftLine.collectAsStateWithLifecycle()
                    val drafting by vm.draftingKnowledge.collectAsStateWithLifecycle()
                    // 提示显示在对话框内：页面级的 snackbar 会被对话框遮住，用户看不见
                    val note by vm.message.collectAsStateWithLifecycle()
                    InField(if (isNew) "一句话口述你的经历、做法或常被问的问题，AI 帮你写成一条知识" else "补充或纠正一句，AI 融进这条（不会覆盖原有内容）") {
                        YsField(value = line, onValueChange = { vm.draftLine.value = it }, placeholder = "", singleLine = false, maxLines = 4, modifier = Modifier.focusRequester(aiFocus))
                    }
                    YsSecondaryButton(
                        if (drafting) "AI 正在整理…" else if (isNew) "AI 写成知识并加入" else "AI 融进这条",
                        {
                            // 新增：AI 回填后直接入库（待确认），少一步「保存」，回执走页面 snackbar；编辑：只回填，让主播看一眼再保存
                            if (isNew) vm.draftKnowledge(line) { tt, cc, cat -> vm.save(tt, cc, cat, false) }
                            else vm.draftKnowledge(line, item) { tt, cc, cat -> title = tt; content = cc; category = cat; vm.message.value = "已把补充融进这条，确认后点保存" }
                        },
                        enabled = line.isNotBlank() && !drafting,
                        icon = Icons.Rounded.AutoAwesome,
                        modifier = Modifier.fillMaxWidth(),
                        fill = true,
                    )
                    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                }
                InField("标题") { YsField(value = title, onValueChange = { title = it }, placeholder = "") }
                InField(if (category == "style") "风格提示词（写给模型看：口吻、节奏、情绪、适合的时段与素材）" else "内容（事实描述，可含参数与价格）") {
                    YsField(value = content, onValueChange = { content = it }, placeholder = "", singleLine = false, maxLines = 10)
                }
                InField("分类") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        KnowledgeViewModel.CATEGORIES.take(3).forEach { (k, label) -> YsPill(label, category == k, { category = k }) }
                        KnowledgeViewModel.CATEGORIES.drop(3).forEach { (k, label) -> YsPill(label, category == k, { category = k }) }
                    }
                }
                if (category == "style") {
                    val desc by vm.styleDesc.collectAsStateWithLifecycle()
                    val generating by vm.generatingStyle.collectAsStateWithLifecycle()
                    InField("一句话描述你想要的风格（如：像深夜电台，慢一点，带点沧桑）") {
                        YsField(value = desc, onValueChange = { vm.styleDesc.value = it }, placeholder = "", singleLine = false, maxLines = 6)
                    }
                    YsPrimaryButton(if (generating) "生成中…" else "用 AI 生成风格名与提示词", { vm.suggestStyle(desc) { n, p -> title = n; content = p } }, enabled = desc.isNotBlank() && !generating)
                }
                // 整行可切换（读屏读到「已确认是事实」而不是一颗无名复选框）
                Row(Modifier.heightIn(min = 44.dp).toggleable(value = confirmed, role = Role.Checkbox, onValueChange = { confirmed = it }), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Checkbox(checked = confirmed, onCheckedChange = null)
                    Text("已确认是事实", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    YsHelpTip("已确认的条目才会作为事实提供给 AI 原创生成参考；未确认的不会进入提示词")
                }
                if (confirmed && vm.isTemplateDraft(content)) Text(
                    "这条还是 AI 的模板初稿（含「待补充」/「示例：」），把你的真实情况填进去再勾确认", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                )
            }
        },
        confirmButton = { TextAction("保存", { vm.save(title, content, category, confirmed) }, enabled = title.isNotBlank() && content.isNotBlank() && !(confirmed && vm.isTemplateDraft(content))) },
        dismissButton = { TextAction("取消", requestClose, color = MaterialTheme.colorScheme.onSurface) },
    )
    if (confirmDiscard) YsConfirmDialog(
        title = "放弃未保存的修改？", text = "刚写的标题和内容不会保存。", confirmLabel = "放弃",
        onConfirm = { vm.cancel() }, onDismiss = { confirmDiscard = false },
    )
}
