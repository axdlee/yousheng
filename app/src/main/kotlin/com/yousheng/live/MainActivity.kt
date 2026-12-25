package com.yousheng.live

import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import com.yousheng.live.feature.playback.PlaybackLink
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.yousheng.live.core.data.AppGraph
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import com.yousheng.live.feature.home.HomeScreen
import com.yousheng.live.feature.knowledge.KnowledgeScreen
import com.yousheng.live.feature.material.MaterialEditorScreen
import com.yousheng.live.feature.material.MaterialScreen
import com.yousheng.live.feature.more.MoreScreen
import com.yousheng.live.feature.plan.CategoryEditScreen
import com.yousheng.live.feature.plan.CategoryListScreen
import com.yousheng.live.feature.plan.PlanEditorScreen
import com.yousheng.live.feature.plan.PlanScreen
import com.yousheng.live.feature.settings.AiSettingsScreen
import com.yousheng.live.feature.settings.VoiceSettingsScreen
import com.yousheng.live.feature.studio.StudioScreen
import com.yousheng.live.core.debug.YsDebug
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
@Serializable data object CategoryListRoute : NavKey
@Serializable data class CategoryEditRoute(val categoryId: String?) : NavKey
@Serializable data object MaterialListRoute : NavKey
    @Serializable data class MaterialCategoryRoute(val categoryId: String) : NavKey
@Serializable data class MaterialEditorRoute(val materialId: String?, val defaultCategoryId: String? = null) : NavKey
@Serializable data object StudioRoute : NavKey
@Serializable data object AiSettingsRoute : NavKey
@Serializable data object VoiceSettingsRoute : NavKey
/** debug 源集注册的开发工具页（名字见 YsDebug）；release 里没有注册项，路由不可达。 */
@Serializable data class DebugRoute(val name: String) : NavKey
/** 从「更多 · 使用引导」重看首次引导（带返回）。 */
@Serializable data class OnboardingRoute(val start: String? = null) : NavKey
@Serializable data object KnowledgeRoute : NavKey
@Serializable data object ProfileRoute : NavKey
@Serializable data object RemoteRoute : NavKey
@Serializable data object HistoryRoute : NavKey
@Serializable data object PreferenceRoute : NavKey
@Serializable data object DiagnosticsRoute : NavKey
@Serializable data object DataRoute : NavKey
@Serializable data object MusicRoute : NavKey
@Serializable data object VoiceProfilesRoute : NavKey

/** 正式首页为阶段 01 陪伴页；阶段 00 探针的页面本体在 app/src/debug 源集，经 YsDebug 注入（release 为 null，入口也只在 debug 显示）。 */
class MainActivity : ComponentActivity() {

    /** 脚本导入：am start --es autoImport imports/xxx.json（相对 getExternalFilesDir），进入素材页后自动导入一次 */
    private var pendingImport by mutableStateOf<String?>(null)
    /** 浮窗「需要麦克风权限」等入口用 am start --es openRoute voice-settings 直达某页；用完即清，旋转不重放 */
    private var pendingRoute by mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 脚本导入是调试入口：正式包不接受外部 intent 指定导入文件（审计 P1）
        if (BuildConfig.DEBUG) pendingImport = intent.getStringExtra("autoImport")
        pendingRoute = intent.getStringExtra("openRoute").also { intent.removeExtra("openRoute") }
        applyDebugKeyIntent(intent)
    }

    /**
     * Debug 包专属：用 adb 配 Key，避免真机输入法（Wetype 中文模式）吃字母。
     * am start -n com.yousheng.live.debug/com.yousheng.live.MainActivity
     *   --es cloudApiKey <硅基流动 Key> [--es cloudModel FunAudioLLM/CosyVoice2-0.5B]
     *   --es llmApiKey <Key> [--es llmBaseUrl …] [--es llmPath …] [--es llmModel …] [--es llmLightModel …]
     * Key 只进 Keystore 加密的 DataStore；Release 包直接忽略。
     */
    private fun applyDebugKeyIntent(intent: Intent) {
        if (!BuildConfig.DEBUG) return
        // 模拟器没法用 adb 输中文（输入法无广播接收器）：用 intent 走首页同一条「文字指令」解析与分发链路，便于自动化走查
        intent.getStringExtra("debugCommand")?.let { text ->
            intent.removeExtra("debugCommand")
            lifecycleScope.launch {
                com.yousheng.live.engine.command.LocalCommandParser.loadLexicon(AppGraph.db)
                val o = com.yousheng.live.engine.command.LocalCommandParser().parse(text, com.yousheng.live.core.model.CommandSource.UI)
                android.util.Log.i("YS/DEBUG", "文字指令「" + text + "」→ " + o.message + " / " + o.commands.size + " 条")
                if (!o.needsConfirm && o.commands.isNotEmpty()) com.yousheng.live.core.data.AppGraph.settings.rememberCommand(text) // 与首页指令栏一样进「最近」胶囊
                o.commands.forEach { c -> val r = com.yousheng.live.feature.playback.PlaybackLink.send(applicationContext, c); android.util.Log.i("YS/DEBUG", "结果 " + r.status + " " + r.message) }
            }
        }
        // 脚本试听：am start … --es debugPreview <voiceId>|<文本>，走与多音字卡「试听」同一条 previewVoice 链路（模拟器被别的脚本占着时免点 UI）
        intent.getStringExtra("debugPreview")?.let { spec ->
            intent.removeExtra("debugPreview")
            val voiceId = spec.substringBefore('|', "").trim()
            val text = spec.substringAfter('|', "").trim()
            lifecycleScope.launch {
                val c = com.yousheng.live.engine.command.Command(
                    com.yousheng.live.core.model.CommandAction.PREVIEW, com.yousheng.live.core.model.CommandSource.UI,
                    args = mapOf("voiceId" to voiceId, "text" to text))
                val r = com.yousheng.live.feature.playback.PlaybackLink.send(applicationContext, c)
                android.util.Log.i("YS/DEBUG", "脚本试听 " + voiceId + " → " + r.status + " " + r.message)
            }
        }
        // 脚本导入参考音频：am start … --es debugImportVoice <设备上的绝对路径>|<参考文本>|<名字>，走与音色页「选音频导入」同一条链路
        // （解码 → 体检 → 条件降噪 → 落盘），结果看 YS/DEBUG「脚本导入参考」
        intent.getStringExtra("debugImportVoice")?.let { spec ->
            intent.removeExtra("debugImportVoice")
            val parts = spec.split('|')
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val r = runCatching {
                    val f = java.io.File(parts[0].trim())
                    require(f.isFile) { "文件不存在：" + parts[0] }
                    val notes = ArrayList<String>()
                    val v = com.yousheng.live.engine.tts.ZipVoiceTtsEngine.importVoice(
                        applicationContext, android.net.Uri.fromFile(f), parts.getOrNull(2)?.trim() ?: "", parts.getOrNull(1)?.trim() ?: "") { notes += it }
                    "OK " + v.id + "「" + v.displayName + "」" + (if (notes.isEmpty()) "" else "（" + notes.joinToString("；") + "）")
                }
                android.util.Log.i("YS/DEBUG", "脚本导入参考 " + parts[0].trim().substringAfterLast('/') + " → " + r.fold({ it }, { "FAIL " + (it.message ?: it.toString()) }))
            }
        }
        val cloudKey = intent.getStringExtra("cloudApiKey")?.trim()
        val llmKey = intent.getStringExtra("llmApiKey")?.trim()
        if (cloudKey == null && llmKey == null) return
        val cloudModel = intent.getStringExtra("cloudModel")?.trim()
        val llmBaseUrl = intent.getStringExtra("llmBaseUrl")?.trim()
        val llmPath = intent.getStringExtra("llmPath")?.trim()
        val llmModel = intent.getStringExtra("llmModel")?.trim()
        val llmLight = intent.getStringExtra("llmLightModel")?.trim()
        listOf("cloudApiKey", "llmApiKey").forEach { intent.removeExtra(it) }
        lifecycleScope.launch {
            val s = AppGraph.settings
            if (cloudKey != null) {
                val cur = s.cloudTts.first()
                s.saveCloudTts(cur.copy(apiKey = cloudKey, model = cloudModel ?: cur.model, voice = if (cloudModel != null && cloudModel != cur.model) "" else cur.voice))
            }
            if (llmKey != null) {
                val cur = s.llm.first()
                s.saveLlm(cur.copy(apiKey = llmKey, baseUrl = llmBaseUrl ?: cur.baseUrl, path = llmPath ?: cur.path, model = llmModel ?: cur.model, lightModel = llmLight ?: cur.lightModel))
            }
            android.util.Log.i("YS/DEBUG", "adb 配 Key 已保存 cloud=" + (cloudKey != null) + " llm=" + (llmKey != null))
        }
    }

    override fun onResume() {
        super.onResume()
        // 栏目/方案名可能刚被改过：刷新本地指令引擎的词表，语音/文字指令才能命中新名字
        com.yousheng.live.engine.command.LocalCommandParser.refreshLexicon(AppGraph.db, lifecycleScope)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // 全局深色，系统栏图标始终用浅色
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        // 只在首次创建时读：旋转重建会再走一次 onCreate 且 intent 没变，否则每次旋转都往返回栈顶再压一层素材页，盖住正在编辑的页面（第六轮审计）
        if (BuildConfig.DEBUG && savedInstanceState == null) pendingImport = intent.getStringExtra("autoImport")
        if (savedInstanceState == null) pendingRoute = intent.getStringExtra("openRoute").also { intent.removeExtra("openRoute") }
        applyDebugKeyIntent(intent)
        setContent {
            YouShengTheme {
                val backStack = rememberNavBackStack(HomeRoute)
                // 返回只弹到首页为止：2026-12-19 模拟器曾出现「NavDisplay backstack cannot be empty」崩溃（重复弹栈）
                val popBack: () -> Unit = { if (backStack.size > 1) backStack.removeLastOrNull() }
                val importPath = pendingImport
                LaunchedEffect(importPath) { if (importPath != null && backStack.lastOrNull() !is MaterialListRoute) backStack.add(MaterialListRoute) }
                val openRoute = pendingRoute
                var micFocusOnce by remember { mutableStateOf(false) }
                LaunchedEffect(openRoute) {
                    if (openRoute == "voice-settings" && backStack.lastOrNull() !is VoiceSettingsRoute) backStack.add(VoiceSettingsRoute)
                    if (openRoute == "voice-settings") micFocusOnce = true
                    if (openRoute != null) pendingRoute = null
                }
                // 全应用唯一回执出口：PlaybackLink.results → PlaybackLink.snackbar（每个页面的 YsScaffold 底部画同一个 SnackbarHostState，
                // 本处负责消费并展示，页面自己的本地提示与它纵向排在 YsSnackbarStack 里，不再出现两个重叠的提示条）
                LaunchedEffect(Unit) {
                    PlaybackLink.results.collect { r ->
                        if (r.message.isBlank()) return@collect   // 试听接单等空文案只走状态，不弹空白 snackbar
                        val res = PlaybackLink.snackbar.showSnackbar(
                            message = r.message,
                            actionLabel = if (r.undoToken != null) "撤销" else null,
                            duration = androidx.compose.material3.SnackbarDuration.Short,
                        )
                        if (res == androidx.compose.material3.SnackbarResult.ActionPerformed && r.undoToken != null) PlaybackLink.undo(r.undoToken)
                    }
                }
                // 首次引导未完成（含「先逛逛」前退出）时显示引导页代替主导航
                val onboarded by remember { AppGraph.settings.settings.map { it.onboarded } }.collectAsState(initial = null)
                // 「重置全部数据」后：返回栈退回首页、引导页换一个全新的 ViewModel（否则会复用上一次引导的「已完成」进度）
                val resetEpoch by AppGraph.resetEpoch.collectAsState()
                LaunchedEffect(resetEpoch) { if (resetEpoch > 0) while (backStack.size > 1) backStack.removeLastOrNull() }
                var seededStack by androidx.compose.runtime.saveable.rememberSaveable(resetEpoch) { mutableStateOf(false) }
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val closeApp: () -> Unit = { if (backStack.size > 1) popBack() else (ctx as? android.app.Activity)?.finish() }
                if (onboarded == null) {
                    // DataStore 首值到达前先画背景：避免全新安装闪一帧首页并触发首页副作用（权限弹窗/浮窗恢复）
                    com.yousheng.live.ui.components.YsBackground { }
                } else {
                    // 首次引导也作为 NavDisplay 栈顶的一页（OnboardingRoute）：点「克隆自己的声音」进音色管理再返回，
                    // 回到引导选声音页且向导进度/已选音色不丢（此前直接 setOnboarded(true) 把用户甩到首页）。
                    if (!seededStack) {
                        if (backStack.size == 1 && backStack.firstOrNull() is HomeRoute && onboarded == false) {
                            backStack.removeAt(0)
                            backStack.add(0, OnboardingRoute())
                        }
                        seededStack = true
                    }
                    LaunchedEffect(onboarded) {
                        if (onboarded == true && backStack.firstOrNull() is OnboardingRoute) {
                            backStack.removeAll { it is OnboardingRoute }
                            if (backStack.isEmpty()) backStack.add(HomeRoute)
                        }
                    }
                    Box(Modifier.fillMaxSize().imePadding()) {
                // 软键盘弹出时整窗让位（enableEdgeToEdge 下 adjustResize 不会自动缩窗口，这里统一补 IME inset，输入框不被键盘盖住）
                // 恢复备份 / 重置数据换了库：整棵导航重建（页面的 ViewModel 按导航条目隔离并在弹出时清理，见下方 entryDecorators；
                // 2026-12-22 走查 134：此前没挂 ViewModelStore 装饰器，viewModel() 全部落到 Activity 作用域，一个页面类全 App 只有一个 VM、
                // 弹出也不清，恢复备份后素材页一直停在旧库的数据）
                key(resetEpoch) {
                NavDisplay(
                    backStack = backStack,
                    onBack = closeApp,
                    entryDecorators = listOf(
                        androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator(),
                        androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator(),
                    ),
                    // 原生 App 的页面切换：新页从右侧滑入、旧页向左让位；返回/预测性返回反向，不再是网页式的交叉淡入
                    transitionSpec = {
                        ContentTransform(
                            fadeIn(tween(200)) + slideInHorizontally(tween(280, easing = FastOutSlowInEasing)) { it / 4 },
                            fadeOut(tween(140)) + slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 6 },
                        )
                    },
                    popTransitionSpec = {
                        ContentTransform(
                            fadeIn(tween(200)) + slideInHorizontally(tween(280, easing = FastOutSlowInEasing)) { -it / 6 },
                            fadeOut(tween(140)) + slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { it / 4 },
                        )
                    },
                    predictivePopTransitionSpec = {
                        ContentTransform(
                            fadeIn(tween(200)) + slideInHorizontally(tween(280, easing = FastOutSlowInEasing)) { -it / 6 },
                            fadeOut(tween(140)) + slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { it / 4 },
                        )
                    },
                    entryProvider = entryProvider {
                        entry<HomeRoute> {
                            HomeScreen(
                                onOpenMore = { backStack.add(MoreRoute) },
                                onPlans = { backStack.add(PlanListRoute) },
                                onMaterials = { backStack.add(MaterialListRoute) },
                                onOpenAiSettings = { backStack.add(AiSettingsRoute) },
                                onOpenProfile = { backStack.add(ProfileRoute) },
                                onOpenVoiceSettings = { backStack.add(VoiceSettingsRoute) },
                                onOpenDiagnostics = { backStack.add(DiagnosticsRoute) },
                                onOpenVoices = { backStack.add(VoiceProfilesRoute) },
                                onOpenOnboarding = { start -> backStack.add(OnboardingRoute(start)) },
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
                                onOpenDebug = { name -> backStack.add(DebugRoute(name)) },
                                onOpenOnboarding = { backStack.add(OnboardingRoute()) },
                                onOpenCategories = { backStack.add(CategoryListRoute) },
                                onTab = { tab -> switchRootTab(backStack, tab) },
                            )
                        }
                        entry<OnboardingRoute> { key ->
                            com.yousheng.live.feature.onboarding.OnboardingScreen(
                                onBack = { closeApp() },
                                onFinish = {
                                    backStack.removeAll { it is OnboardingRoute }
                                    if (backStack.isEmpty()) backStack.add(HomeRoute)
                                },
                                onOpenVoices = { if (backStack.lastOrNull() !is VoiceProfilesRoute) backStack.add(VoiceProfilesRoute) },
                                vm = androidx.lifecycle.viewmodel.compose.viewModel(factory = com.yousheng.live.feature.onboarding.OnboardingViewModel.factory(key.start)),
                            )
                        }
                        entry<DebugRoute> { key ->
                            // 页面壳（标题 + 返回）也只为已注册的 debug 页存在；release 里 YsDebug 没有注册项，这里不会进入
                            val label = YsDebug.label(key.name) ?: return@entry
                            Scaffold(
                                topBar = {
                                    TopAppBar(
                                        title = { Text(label) },
                                        navigationIcon = { IconButton(onClick = popBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回") } },
                                    )
                                },
                            ) { padding -> Box(Modifier.fillMaxSize().padding(padding)) { YsDebug.screen(key.name)?.invoke() } }
                        }
                        entry<PlanListRoute> {
                            PlanScreen(
                                onEdit = { id -> backStack.add(PlanEditorRoute(id)) },
                                onOpenMaterials = { id -> if (id == null) backStack.add(MaterialListRoute) else backStack.add(MaterialCategoryRoute(id)) },
                                onOpenCategories = { backStack.add(CategoryListRoute) },
                                onOpenStudio = { backStack.add(StudioRoute) },
                                bottomBar = { com.yousheng.live.ui.components.YsNavigationBar(com.yousheng.live.ui.components.RootTab.Plans) { tab -> switchRootTab(backStack, tab) } },
                            )
                        }
                        entry<PlanEditorRoute> { key -> PlanEditorScreen(planId = key.planId, onBack = popBack) }
                        entry<CategoryListRoute> {
                            CategoryListScreen(onBack = popBack, onEdit = { id -> backStack.add(CategoryEditRoute(id)) }, onOpenMaterials = { id -> backStack.add(MaterialCategoryRoute(id)) })
                        }
                        entry<CategoryEditRoute> { key -> CategoryEditScreen(categoryId = key.categoryId, onBack = popBack) }
                        entry<MaterialListRoute> {
                            MaterialScreen(
                                onEdit = { id, cat -> backStack.add(MaterialEditorRoute(id, cat)) }, autoImportPath = importPath,
                                onOpenStudio = { backStack.add(StudioRoute) },
                                onOpenCategories = { backStack.add(CategoryListRoute) },
                                bottomBar = { com.yousheng.live.ui.components.YsNavigationBar(com.yousheng.live.ui.components.RootTab.Materials) { tab -> switchRootTab(backStack, tab) } },
                            )
                        }
                        entry<MaterialCategoryRoute> { key ->
                            MaterialScreen(
                                onEdit = { id, cat -> backStack.add(MaterialEditorRoute(id, cat)) }, initialCategory = key.categoryId,
                                onOpenStudio = { backStack.add(StudioRoute) }, onOpenCategories = { backStack.add(CategoryListRoute) },
                            )
                        }
                        entry<MaterialEditorRoute> { key -> MaterialEditorScreen(materialId = key.materialId, onBack = popBack, defaultCategoryId = key.defaultCategoryId) }
                        entry<StudioRoute> { StudioScreen(onBack = popBack, onOpenSettings = { backStack.add(AiSettingsRoute) }, onOpenPlans = { backStack.add(PlanListRoute) }, onOpenMaterials = { backStack.add(MaterialListRoute) }, onOpenCategories = { backStack.add(CategoryListRoute) }) }
                        entry<AiSettingsRoute> { AiSettingsScreen(onBack = popBack) }
                        entry<VoiceSettingsRoute> { VoiceSettingsScreen(onBack = popBack, onOpenVoices = { backStack.add(VoiceProfilesRoute) }, focusMic = micFocusOnce) }
                        entry<KnowledgeRoute> { KnowledgeScreen(onBack = popBack) }
                        entry<ProfileRoute> { com.yousheng.live.feature.profile.ProfileScreen(onBack = popBack, onOpenKnowledge = { backStack.add(KnowledgeRoute) }, onOpenAiSettings = { backStack.add(AiSettingsRoute) }) }
            entry<RemoteRoute> { com.yousheng.live.feature.settings.RemoteSettingsScreen(onBack = popBack) }
            entry<HistoryRoute> { com.yousheng.live.feature.history.HistoryScreen(onBack = popBack, onOpenHome = { switchRootTab(backStack, com.yousheng.live.ui.components.RootTab.Home) }, onEditMaterial = { id -> backStack.add(MaterialEditorRoute(id)) }) }
            entry<PreferenceRoute> { com.yousheng.live.feature.settings.PreferenceScreen(onBack = popBack) }
            entry<DiagnosticsRoute> { com.yousheng.live.feature.settings.DiagnosticsScreen(onBack = popBack) }
            entry<DataRoute> { com.yousheng.live.feature.settings.DataScreen(onBack = popBack) }
            entry<MusicRoute> { com.yousheng.live.feature.music.MusicScreen(onBack = popBack) }
        entry<VoiceProfilesRoute> { com.yousheng.live.feature.voice.VoiceProfileScreen(onBack = popBack) }
                    },
                )
                }
                // 统一等待态：各页面画在自己的骨架里（YsScaffold 顶栏下、首页在大卡里），这里不再悬浮盖住 FAB / 顶栏按钮（第二十一轮）
                // AI 未配置统一提示（闭环审计 A1）：任何 AI 入口发现没配 AI 都调用 AiMissingPrompt.show()，在这里弹「去 AI 设置」一步直达
                val aiMissing by com.yousheng.live.engine.ai.AiMissingPrompt.visible.collectAsState()
                if (aiMissing) com.yousheng.live.ui.components.YsAiMissingDialog(
                    onDismiss = { com.yousheng.live.engine.ai.AiMissingPrompt.dismiss() },
                    onOpenAiSettings = {
                        com.yousheng.live.engine.ai.AiMissingPrompt.dismiss()
                        if (backStack.lastOrNull() !is AiSettingsRoute) backStack.add(AiSettingsRoute)
                    },
                )
                }
            }
        }
    }
}
}
