package com.yousheng.live.feature.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SettingsVoice
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Face
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.yousheng.live.core.debug.YsDebug
import com.yousheng.live.ui.components.RootTab
import com.yousheng.live.ui.components.YsEntryTile
import com.yousheng.live.ui.components.YsNavigationBar
import com.yousheng.live.ui.components.YsBrandHeader
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSectionLabel

private data class Entry(val icon: ImageVector, val label: String, val open: () -> Unit)

/** 「更多」根页：首页收起的全部入口，按「内容 / 直播 / 设置」分组，两列格子 */
@Composable
fun MoreScreen(
    onBack: () -> Unit,
    onOpenStudio: () -> Unit,
    onOpenKnowledge: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenMusic: () -> Unit,
    onOpenVoices: () -> Unit,
    onOpenVoiceSettings: () -> Unit,
    onOpenRemote: () -> Unit,
    onOpenProfile: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenPreference: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenData: () -> Unit,
    onOpenDebug: (String) -> Unit,
    onOpenOnboarding: () -> Unit = {},
    onOpenCategories: () -> Unit = {},
    onTab: (RootTab) -> Unit = {},
) {
    YsScaffold(
        title = "更多",
        onBack = onBack,
        bottomBar = { YsNavigationBar(RootTab.More, onTab) },
        showTopBar = false,
    ) { padding ->
        YsScrollColumn(padding) {
            YsBrandHeader("更多", "全部入口都在这里，按用途分三组")
            YsSectionLabel("内容")
            TileGrid(listOf(
                Entry(Icons.Outlined.AutoAwesome, "AI 创作室", onOpenStudio),
            Entry(Icons.Outlined.Category, "栏目管理", onOpenCategories),
                Entry(Icons.Outlined.MenuBook, "主播知识库", onOpenKnowledge),
                Entry(Icons.Outlined.History, "播放历史", onOpenHistory),
                Entry(Icons.Outlined.MusicNote, "音乐中心", onOpenMusic),
            ))
            // 「声音」组并入「直播」：音色与语音控制都是直播出声的事，单独一组只剩两格（2026-12-19 瘦身）
            YsSectionLabel("直播")
            TileGrid(listOf(
                Entry(Icons.Outlined.Face, "主播设定", onOpenProfile),
                Entry(Icons.Outlined.RecordVoiceOver, "音色管理", onOpenVoices),
                Entry(Icons.Outlined.SettingsVoice, "语音控制", onOpenVoiceSettings),
                Entry(Icons.Outlined.Tune, "智能偏好", onOpenPreference),
                Entry(Icons.Outlined.SmartToy, "遥控配对", onOpenRemote),
            ))
            YsSectionLabel("设置")
            TileGrid(listOfNotNull(
                Entry(Icons.Outlined.Settings, "AI 设置", onOpenSettings),
                Entry(Icons.Outlined.ManageAccounts, "运行诊断", onOpenDiagnostics),
                Entry(Icons.Outlined.Storage, "数据管理", onOpenData),
                // 开发工具页由 debug 源集经 YsDebug 注册（阶段 00 探针）；release 里表为空，「设置」组剩 4 格（闭环审计 D1、第十轮）
                *YsDebug.entries.map { (name, label) -> Entry(Icons.Outlined.Science, label) { onOpenDebug(name) } }.toTypedArray(),
                Entry(Icons.Outlined.AutoAwesome, "使用引导", onOpenOnboarding),
            ))
        }
    }
}

/** 两列格子：每行两格等宽，奇数时最后一格独占半行 */
@Composable
private fun TileGrid(entries: List<Entry>) {
    // 窄屏或大字号（等效宽度 < 380dp）改单列：两列时每格文字只有 90dp，「主播知识库」会折成「主播知识/库」
    val cols = if (LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 380f) 1 else 2
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        entries.chunked(cols).forEach { pair ->
            Row(Modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // 落单的最后一格占满整行，比留半行空位更整齐
                pair.forEach { e -> YsEntryTile(e.icon, e.label, e.open, Modifier.weight(1f)) }
            }
        }
    }
}