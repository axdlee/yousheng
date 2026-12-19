package com.yousheng.live

import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.yousheng.live.feature.home.HomeScreen
import com.yousheng.live.feature.knowledge.KnowledgeScreen
import com.yousheng.live.feature.material.MaterialEditorScreen
import com.yousheng.live.feature.material.MaterialScreen
import com.yousheng.live.feature.more.MoreScreen
import com.yousheng.live.feature.plan.PlanEditorScreen
import com.yousheng.live.feature.plan.PlanScreen
import com.yousheng.live.feature.settings.AiSettingsScreen
import com.yousheng.live.feature.settings.VoiceSettingsScreen
import com.yousheng.live.feature.studio.StudioScreen
import com.yousheng.live.probe.ui.ProbeScreen
import com.yousheng.live.probe.ui.ProbeViewModel
import com.yousheng.live.ui.theme.YouShengTheme
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute : NavKey
@Serializable data object MoreRoute : NavKey
/** 根页（陪伴/方案/素材/更多）之间切换：首页始终留在栈底，目标根页压在首页上；回首页则清掉上面的页面 */
private fun switchRootTab(backStack: MutableList<NavKey>, tab: com.yousheng.live.ui.components.RootTab) {
    backStack.removeAll { it !is HomeRoute }
    if (backStack.lastOrNull() !is HomeRoute) backStack.add(HomeRoute)
    when (tab) {
        com.yousheng.live.ui.components.RootTab.Plans -> backStack.add(PlanListRoute)
        com.yousheng.live.ui.components.RootTab.Materials -> backStack.add(MaterialListRoute)
        com.yousheng.live.ui.components.RootTab.More -> backStack.add(MoreRoute)
        com.yousheng.live.ui.components.RootTab.Home -> Unit
    }
}

@Serializable data object PlanListRoute : NavKey
@Serializable data class PlanEditorRoute(val planId: String?) : NavKey
@Serializable data object MaterialListRoute : NavKey
@Serializable data class MaterialEditorRoute(val materialId: String?) : NavKey
@Serializable data object StudioRoute : NavKey
@Serializable data object AiSettingsRoute : NavKey
@Serializable data object VoiceSettingsRoute : NavKey
@Serializable data object ProbeRoute : NavKey
@Serializable data object KnowledgeRoute : NavKey
@Serializable data object ProfileRoute : NavKey
@Serializable data object RemoteRoute : NavKey
@Serializable data object HistoryRoute : NavKey
@Serializable data object PreferenceRoute : NavKey
@Serializable data object DiagnosticsRoute : NavKey
@Serializable data object DataRoute : NavKey
@Serializable data object MusicRoute : NavKey
@Serializable data object VoiceProfilesRoute : NavKey

/** 正式首页为阶段 01 陪伴页；阶段 00 探针仍可从右上角进入，待 POC 全部完成后再移除。 */
class MainActivity : ComponentActivity() {
    private val viewModel: ProbeViewModel by viewModels()

    /** 脚本导入：am start --es autoImport imports/xxx.json（相对 getExternalFilesDir），进入素材页后自动导入一次 */
    private var pendingImport by mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingImport = intent.getStringExtra("autoImport")
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // 全局深色，系统栏图标始终用浅色
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        pendingImport = intent.getStringExtra("autoImport")
        setContent {
            YouShengTheme {
                val backStack = rememberNavBackStack(HomeRoute)
                // 返回只弹到首页为止：2026-12-19 模拟器曾出现「NavDisplay backstack cannot be empty」崩溃（重复弹栈）
                val popBack: () -> Unit = { if (backStack.size > 1) backStack.removeLastOrNull() }
                val importPath = pendingImport
                LaunchedEffect(importPath) { if (importPath != null && backStack.lastOrNull() !is MaterialListRoute) backStack.add(MaterialListRoute) }
                NavDisplay(
                    backStack = backStack,
                    onBack = popBack,
                    entryProvider = entryProvider {
                        entry<HomeRoute> {
                            HomeScreen(
                                onOpenMore = { backStack.add(MoreRoute) },
                                onPlans = { backStack.add(PlanListRoute) },
                                onMaterials = { backStack.add(MaterialListRoute) },
                            )
                        }
                        entry<MoreRoute> {
                            MoreScreen(
                                onBack = popBack,
                                onOpenStudio = { backStack.add(StudioRoute) },
                                onOpenKnowledge = { backStack.add(KnowledgeRoute) },
                                onOpenHistory = { backStack.add(HistoryRoute) },
                                onOpenMusic = { backStack.add(MusicRoute) },
                                onOpenVoices = { backStack.add(VoiceProfilesRoute) },
                                onOpenVoiceSettings = { backStack.add(VoiceSettingsRoute) },
                                onOpenRemote = { backStack.add(RemoteRoute) },
                                onOpenSettings = { backStack.add(AiSettingsRoute) },
                                onOpenPreference = { backStack.add(PreferenceRoute) },
                                onOpenProfile = { backStack.add(ProfileRoute) },
                                onOpenDiagnostics = { backStack.add(DiagnosticsRoute) },
                                onOpenData = { backStack.add(DataRoute) },
                                onOpenProbe = { backStack.add(ProbeRoute) },
                                onTab = { tab -> switchRootTab(backStack, tab) },
                            )
                        }
                        entry<ProbeRoute> {
                            Scaffold(
                                topBar = {
                                    TopAppBar(
                                        title = { Text("阶段 00 探针") },
                                        navigationIcon = { IconButton(onClick = popBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                                    )
                                },
                            ) { padding -> Box(Modifier.fillMaxSize().padding(padding)) { ProbeScreen(viewModel) } }
                        }
                        entry<PlanListRoute> {
                            PlanScreen(
                                onEdit = { id -> backStack.add(PlanEditorRoute(id)) },
                                onOpenMaterials = { backStack.add(MaterialListRoute) },
                                bottomBar = { com.yousheng.live.ui.components.YsNavigationBar(com.yousheng.live.ui.components.RootTab.Plans) { tab -> switchRootTab(backStack, tab) } },
                            )
                        }
                        entry<PlanEditorRoute> { key -> PlanEditorScreen(planId = key.planId, onBack = popBack) }
                        entry<MaterialListRoute> {
                            MaterialScreen(
                                onEdit = { id -> backStack.add(MaterialEditorRoute(id)) }, autoImportPath = importPath,
                                bottomBar = { com.yousheng.live.ui.components.YsNavigationBar(com.yousheng.live.ui.components.RootTab.Materials) { tab -> switchRootTab(backStack, tab) } },
                            )
                        }
                        entry<MaterialEditorRoute> { key -> MaterialEditorScreen(materialId = key.materialId, onBack = popBack) }
                        entry<StudioRoute> { StudioScreen(onBack = popBack, onOpenSettings = { backStack.add(AiSettingsRoute) }) }
                        entry<AiSettingsRoute> { AiSettingsScreen(onBack = popBack) }
                        entry<VoiceSettingsRoute> { VoiceSettingsScreen(onBack = popBack) }
                        entry<KnowledgeRoute> { KnowledgeScreen(onBack = popBack) }
                        entry<ProfileRoute> { com.yousheng.live.feature.profile.ProfileScreen(onBack = popBack, onOpenKnowledge = { backStack.add(KnowledgeRoute) }, onOpenAiSettings = { backStack.add(AiSettingsRoute) }) }
            entry<RemoteRoute> { com.yousheng.live.feature.settings.RemoteSettingsScreen(onBack = popBack) }
            entry<HistoryRoute> { com.yousheng.live.feature.history.HistoryScreen(onBack = popBack) }
            entry<PreferenceRoute> { com.yousheng.live.feature.settings.PreferenceScreen(onBack = popBack) }
            entry<DiagnosticsRoute> { com.yousheng.live.feature.settings.DiagnosticsScreen(onBack = popBack) }
            entry<DataRoute> { com.yousheng.live.feature.settings.DataScreen(onBack = popBack) }
            entry<MusicRoute> { com.yousheng.live.feature.music.MusicScreen(onBack = popBack) }
        entry<VoiceProfilesRoute> { com.yousheng.live.feature.voice.VoiceProfileScreen(onBack = popBack) }
                    },
                )
            }
        }
    }
}