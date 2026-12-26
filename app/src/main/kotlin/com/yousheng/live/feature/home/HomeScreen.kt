package com.yousheng.live.feature.home

import com.yousheng.live.feature.settings.LocalTtsSetupCard
import androidx.compose.runtime.produceState
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.SettingsVoice
import androidx.compose.ui.semantics.Role
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.feature.overlay.FloatingWindow
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntOffset
import com.yousheng.live.ui.theme.GoldPrimary
import com.yousheng.live.ui.theme.CandleAccent
import androidx.compose.ui.unit.sp
import com.yousheng.live.ui.components.LineSubtle
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import com.yousheng.live.feature.voice.rememberVoiceEntries
import androidx.compose.ui.draw.clip
import androidx.compose.material3.HorizontalDivider
import com.yousheng.live.ui.components.YsAiWorking
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsRows
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.core.model.QueueItem
import com.yousheng.live.core.model.QueueItemStatus
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.core.model.AudioState
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.LocalCommandParser
import com.yousheng.live.ui.components.YsEmptyGuide
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.feature.playback.PlaybackSnapshot
import com.yousheng.live.ui.components.YsBrandHeader
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsStatusPill
import com.yousheng.live.ui.components.YsSwitch
import com.yousheng.live.ui.components.RootTab
import com.yousheng.live.ui.components.YsBackground
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.clickableNoRipple
import com.yousheng.live.ui.components.YsNavigationBar
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsShape
import com.yousheng.live.ui.components.YsSliderRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

private enum class VoicePick { MAIN, DUO }

/**
 * 陪伴页（F-18 子集）：深绿大卡显示当前播讲与主控按钮，下方依次是快捷操作、文字指令、音量、内容、方案、手作阶段、救场、音色。
 * 其余入口收到「更多」根页，首页不再堆按钮。
 */
@Composable
fun HomeScreen(
    onOpenMore: () -> Unit,
    onOpenPlans: () -> Unit = {},
    onOpenMaterials: () -> Unit = {},
    onOpenAiSettings: () -> Unit = {},
    onOpenProfile: () -> Unit = {},
    onOpenVoiceSettings: () -> Unit = {},
    onOpenVoices: () -> Unit = {},
    onOpenOnboarding: (String?) -> Unit = {},
    onPlans: () -> Unit = {},
    onMaterials: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snap by PlaybackLink.state.collectAsState()
    // 服务未运行时也提示「上次播讲未正常结束」：崩溃恢复在服务 onCreate 里做，但用户得先点开始
    var restoreHint by remember { mutableStateOf(false) }
    LaunchedEffect(snap.phase) {
        restoreHint = snap.phase == SessionState.IDLE && withContext(kotlinx.coroutines.Dispatchers.IO) {
            AppGraph.db.sessionDao().latest()?.let { it.state != SessionState.STOPPED && it.endedAt == null } == true
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val plans by remember { AppGraph.db.planDao().observeAll() }.collectAsState(initial = emptyList())
    val voices by remember { AppGraph.db.voiceProfileDao().observeActive() }.collectAsState(initial = emptyList())
    val duo by remember { AppGraph.settings.settings }.collectAsState(initial = com.yousheng.live.core.data.Settings())
    // 开播前准备：没配云端 AI、档案还是空、或播讲声音两种引擎都没就绪时在首页提示（引导页里跳过的在这里补）
    val llmCfg by remember { AppGraph.settings.llm }.collectAsState(initial = com.yousheng.live.engine.ai.LlmConfig())
    val profile = duo.profile
    val profileUnset = profile.name.isBlank() || profile.topics.isEmpty()
    // 播讲声音是否可用：按 ttsEngine 设置看云端 TTS 或本地模型包（与 PlaybackService 的 engineReady 同口径）
    val cloudTtsCfg by remember { AppGraph.settings.cloudTts }.collectAsState(initial = com.yousheng.live.engine.tts.CloudTtsConfig())
    val dlActive by com.yousheng.live.engine.model.ModelDownloadManager.active.collectAsState()
    val bundleProgress by com.yousheng.live.engine.model.BundledModels.progress.collectAsState()
    val dlFinished by com.yousheng.live.engine.model.ModelDownloadManager.finished.collectAsState()
    // 初始 null 表示未查完（不闪「未配置」卡）；下载任务终态（dlFinished，逐条目 READY 早于文件落位不能用）或内置释放结束自动重查，下好模型首页引导立即收起
    val ttsFlags by produceState(initialValue = null as List<Boolean>?, dlFinished, bundleProgress.running) {
        value = withContext(Dispatchers.IO) {
            listOf(
                runCatching { com.yousheng.live.engine.tts.ZipVoiceTtsEngine.isModelReady(context) }.getOrDefault(false),
                runCatching { com.yousheng.live.engine.tts.SuxinLightTtsEngine.isModelReady(context) }.getOrDefault(false),
                runCatching { com.yousheng.live.engine.tts.MatchaTtsEngine.isModelReady(context) }.getOrDefault(false),
                runCatching { com.yousheng.live.engine.tts.moss.MossTtsEngine.isModelReady(context) }.getOrDefault(false),
            )
        }
    }
    val localTtsReady = ttsFlags?.get(0) == true
    val suxinTtsReady = ttsFlags?.get(1) == true
    val matchaTtsReady = ttsFlags?.get(2) == true
    val mossTtsReady = ttsFlags?.get(3) == true
    val ttsReady = when (duo.ttsEngine) { "cloud" -> cloudTtsCfg.isConfigured; "zipvoice" -> localTtsReady; "suxin-light" -> suxinTtsReady; com.yousheng.live.engine.tts.MatchaTtsEngine.ID -> matchaTtsReady; com.yousheng.live.engine.tts.moss.MossTtsEngine.ID -> mossTtsReady; else -> cloudTtsCfg.isConfigured || localTtsReady || suxinTtsReady || matchaTtsReady || mossTtsReady }
    val ttsLabel = when { cloudTtsCfg.isConfigured && localTtsReady -> "云端 CosyVoice2 + 本地 ZipVoice"; cloudTtsCfg.isConfigured && suxinTtsReady -> "云端 CosyVoice2 + 本地 Suxin-Light"; cloudTtsCfg.isConfigured -> "云端 CosyVoice2"; localTtsReady -> "本地 ZipVoice"; suxinTtsReady -> "本地 Suxin-Light"; matchaTtsReady -> "本地 Matcha-Baker"; else -> "" }
    val needsSetup = !llmCfg.isConfigured || profileUnset || !ttsReady
    // 接下来（PRD 首页「队列」）：直接读服务发布的真实待播插播 + 调度预告（snap.upcoming），不读混有当前播放/僵尸行的 queue_items PENDING 集合
    // 库里没有可播内容（素材空 / 没有方案）：给「AI 一键建节目」与「放入示例内容」两条路（引导完成后不再自动放示例包）
    val liveMaterialCount by remember { AppGraph.materials.observeLiveCount() }.collectAsState(initial = -1)
    val libraryEmpty = liveMaterialCount == 0 || plans.isEmpty()

    // 通知权限延后到用户第一次开始播讲时请求，首次打开首页不打断探索；拒绝时说清丢了什么，系统「不再询问」时由 rememberPermissionRequest 引去设置（第十九轮）
    val askNotification = com.yousheng.live.ui.components.rememberPermissionRequest(Manifest.permission.POST_NOTIFICATIONS, "通知") { granted, systemFixed ->
        // 系统已固定拒绝时 rememberPermissionRequest 会弹「去设置」说明，这里只接还能再弹的那次拒绝
        if (!granted && !systemFixed) scope.launch { snackbar.showSnackbar("通知权限没开：媒体卡片不受影响，但 AI 生成进度和「全部取消」的通知会看不到", duration = SnackbarDuration.Long) }
    }
    fun requestNotificationIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            askNotification()
        }
    }
    // 首页快捷键：浮窗显示/隐藏（未授权时直接跳系统授权页，回来即显示）
    // 后台与浮窗就绪度：通知权限 + 悬浮窗权限 + 电池优化白名单（准备卡「后台与浮窗」行）
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    val bgReady = remember(overlayOk) {
        val notif = android.os.Build.VERSION.SDK_INT < 33 || androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        notif && overlayOk && (pm?.isIgnoringBatteryOptimizations(context.packageName) == true)
    }
    val overlayShown by FloatingWindow.shown.collectAsState()
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { overlayOk = Settings.canDrawOverlays(context); onPauseOrDispose {} }
    // 进程被杀重建时浮窗会跟着消失：开着「按住说话」且正在播讲（含暂停 / 接管）就自动恢复浮窗，不用再手动点（第十轮审计）
    val pttPrefs by AppGraph.settings.pttSettings.collectAsState(initial = null)
    LaunchedEffect(overlayOk, pttPrefs?.enabled, snap.phase) {
        if (overlayOk && pttPrefs?.enabled == true && snap.phase != com.yousheng.live.core.model.SessionState.IDLE && snap.phase != com.yousheng.live.core.model.SessionState.STOPPED && !FloatingWindow.shown.value) FloatingWindow.show(context)
    }
    val overlayLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        overlayOk = Settings.canDrawOverlays(context)
        if (overlayOk && !FloatingWindow.shown.value) FloatingWindow.show(context)
    }

    fun send(action: CommandAction, vararg args: Pair<String, String>, apply: com.yousheng.live.core.model.ApplyMode = ApplyMode.NOW) {
        scope.launch { PlaybackLink.send(context, Command(action, CommandSource.UI, apply, args.toMap())) }
    }
    var pickingVoice by remember { mutableStateOf<VoicePick?>(null) }
    var showEngine by remember { mutableStateOf(false) }
    val voiceEntries = rememberVoiceEntries(voices, duo.ttsEngine)
    pickingVoice?.let { pick ->
        com.yousheng.live.feature.voice.VoicePickerSheet(
            title = if (pick == VoicePick.MAIN) "主音色" else "对话第二音色",
            entries = voiceEntries,
            selectedId = if (pick == VoicePick.MAIN) snap.voiceId.ifBlank { duo.voiceId } else duo.duoVoiceId,
            allowNone = pick == VoicePick.DUO,
            onPick = { id -> if (pick == VoicePick.MAIN) send(CommandAction.SET_VOICE, "id" to id) else send(CommandAction.SET_VOICE, "id" to id, "role" to "duo"); pickingVoice = null },
            onManage = { pickingVoice = null; onOpenVoices() },
            onDismiss = { pickingVoice = null },
        )
    }
    if (showEngine) androidx.compose.material3.AlertDialog(
        onDismissRequest = { showEngine = false },
        title = { Text("播讲引擎") },
        text = {
            Column {
                listOf("auto" to "自动（云端优先）", "zipvoice" to "只用本地 ZipVoice", "suxin-light" to "只用本地 Suxin-Light", com.yousheng.live.engine.tts.MatchaTtsEngine.ID to "只用本地 Matcha-Baker", com.yousheng.live.engine.tts.moss.MossTtsEngine.ID to "只用本地 MOSS-TTS-Nano", "cloud" to "只用云端").forEach { (k, label) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { scope.launch { AppGraph.settings.setTtsEngine(k) }; showEngine = false }, verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(selected = duo.ttsEngine == k, onClick = null, modifier = Modifier.size(44.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextAction("取消", onClick = { showEngine = false }) },
    )
    fun go(tab: RootTab) {
        when (tab) {
            RootTab.Home -> {}
            RootTab.Plans -> onPlans()
            RootTab.Materials -> onMaterials()
            RootTab.More -> onOpenMore()
        }
    }

    androidx.compose.material3.Scaffold(
        containerColor = Color.Transparent,
        // 必须走 YsSnackbarStack：它同时画本页 snackbar 与全局 PlaybackLink.snackbar；裸 SnackbarHost(snackbar) 会把 PlaybackLink.send 的回执全部吞掉
        snackbarHost = { com.yousheng.live.ui.components.YsSnackbarStack { SnackbarHost(snackbar) } },
        bottomBar = { YsNavigationBar(RootTab.Home, ::go) },
    ) { padding ->
        YsBackground {
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 问候语按小时刷新：首页常驻直播整晚，不能停在组合时算的那一句（第十一轮）
                var hourNow by remember { mutableStateOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }
                LaunchedEffect(Unit) { while (true) { hourNow = Calendar.getInstance().get(Calendar.HOUR_OF_DAY); kotlinx.coroutines.delay(60_000) } }
                YsBrandHeader("有声小筑", greeting(hourNow) + "，今天想怎么播", actions = {
                    HeaderAction(Icons.Rounded.PictureInPictureAlt, if (overlayShown) "隐藏浮窗" else "显示浮窗", active = overlayShown) {
                        if (overlayOk) FloatingWindow.toggle(context)
                        else overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
                    }
                })
                // 播放服务在后台发现的、需要用户处理的问题（如主音色参考文本坏了被清空）：粘住直到用户看到
                PlaybackLink.notice.collectAsState().value?.let { NoticeCard(it, onDismiss = { PlaybackLink.clearNotice() }) }
                PlaybackLink.info.collectAsState().value?.let { NoticeCard(it, onDismiss = { PlaybackLink.clearInfo() }, danger = false) }
                // 首屏第一眼永远是「点灯」大卡：准备卡、库空引导都放在它后面，不再把播放键挤到两屏外
                val live = snap.phase != SessionState.IDLE && snap.phase != SessionState.STOPPED
                val curPlanName = plans.firstOrNull { it.id == duo.lastPlanId }?.name.orEmpty()
                val homeSnap = if (snap.planId.isBlank() && duo.lastPlanId.isNotBlank()) snap.copy(planId = duo.lastPlanId, planName = curPlanName) else if (snap.planName.isBlank() && curPlanName.isNotBlank()) snap.copy(planName = curPlanName) else snap
                HeroCard(
                    snap = homeSnap,
                    restoreHint = restoreHint,
                    onPlay = {
                        // 圆钮兼播放/暂停：待命/停止 → 开始（有未结束会话则恢复）；播讲/只听音乐/留白中 → 暂停；其余 → 继续
                        when (snap.phase) {
                            SessionState.IDLE, SessionState.STOPPED -> { requestNotificationIfNeeded(); PlaybackLink.start(context, duo.lastPlanId.ifBlank { null }) }
                            SessionState.PLAYING, SessionState.MUSIC_ONLY, SessionState.SILENCE -> send(CommandAction.PAUSE)
                            else -> send(CommandAction.RESUME)
                        }
                    },
                    onSkip = { send(CommandAction.SKIP_ITEM) },
                    onStop = { send(CommandAction.STOP) },
                    onFixTts = onOpenVoiceSettings,
                )
                if (libraryEmpty) YsEmptyGuide(
                    "库里还没有可播的内容",
                    "可以让 AI 按你的介绍建栏目和第一批内容；也可以先放一套示例内容听听看，随时能删。",
                    icon = Icons.Rounded.AutoAwesome,
                    primary = "AI 一键建节目" to { if (llmCfg.isConfigured) onOpenOnboarding("INIT") else onOpenAiSettings() },
                    secondary = "放入示例内容" to {
                        scope.launch {
                            val n = withContext(Dispatchers.IO) { com.yousheng.live.core.data.SeedData.importInto(AppGraph.db).also { LocalCommandParser.loadLexicon(AppGraph.db) } }
                            if (duo.lastPlanId.isBlank()) {
                                val ps = withContext(Dispatchers.IO) { AppGraph.db.planDao().all() }
                                val pick = ps.firstOrNull { it.id == "plan-calm" } ?: ps.firstOrNull()
                                if (pick != null) AppGraph.settings.setPlan(pick.id)
                            }
                            snackbar.showSnackbar("已放入示例内容：" + n + " 条素材与示例方案，随时可删")
                        }
                    },
                )
                // 开播前准备：待命展开、开播后默认收成一行，不再把首屏挤满
                if (ttsFlags != null && !ttsReady) LocalTtsSetupCard(onOpenVoiceSettings = onOpenVoiceSettings, modifier = Modifier.padding(bottom = 12.dp))
                if (needsSetup) SetupCard(llmCfg.isConfigured, profile, ttsReady, ttsLabel, bgOk = bgReady, initiallyExpanded = !live, onAi = onOpenAiSettings, onProfile = onOpenProfile, onVoice = onOpenVoiceSettings, onBg = onOpenDiagnostics, onGuide = { onOpenOnboarding(null) })
                // 只有状态大卡读进度（positionMs 每 1 s 变一次）；其余卡片拿去掉进度的快照，内容不变就跳过重组
                val still = homeSnap.copy(positionMs = 0)
                QuickChips(still, onMusic = { send(CommandAction.MUSIC_ONLY, "minutes" to "5") }, onSilence = { send(CommandAction.SILENCE, "minutes" to "5") })
                CommandCard(onDispatch = { cmds -> scope.launch { for (c in cmds) PlaybackLink.send(context, c) } }, onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg, duration = SnackbarDuration.Long) } }, onAskOpenPlans = { msg -> scope.launch { val r = snackbar.showSnackbar(msg, actionLabel = "打开方案列表", duration = SnackbarDuration.Long); if (r == SnackbarResult.ActionPerformed) onPlans() } })
                VolumeCard(still)
                ContentCard(still, ttsReady = ttsReady, voiceName = voiceEntries.firstOrNull { it.profile.id == snap.voiceId.ifBlank { duo.voiceId } }?.meta?.name ?: "", onFixTts = onOpenVoiceSettings) { send(CommandAction.SET_AUTOGEN, "value" to it.toString()) }
                QueueCard(
            homeSnap.upcoming,
            onPlay = { u -> u.materialId?.let { dispatchNow(CommandAction.PLAY_MATERIALS, "ids" to it) } },
            onRemove = { u -> u.queueItemId?.let { id -> dispatchNow(CommandAction.REMOVE_QUEUE, "itemId" to id) } },
        )
                YsSectionLabel("方案", help = "选好以后，当前这条播完就切到新方案")
                PillRow(plans.map { it.id to it.name }, homeSnap.planId) { id ->
                    if (id != homeSnap.planId) {
                        // 一次动作只给一条真实回执：排队等当前条播完时给「立即切换」动作（quiet 抑制重复全局条）；未开播立即生效的走全局回执，点已选方案不重复切
                        scope.launch {
                            val name = plans.firstOrNull { it.id == id }?.name ?: ""
                            val res = PlaybackLink.send(context, Command(CommandAction.SET_PRESET, CommandSource.UI, ApplyMode.AFTER_ITEM, mapOf("id" to id)), quiet = true)
                            if (res.status == com.yousheng.live.core.model.CommandStatus.QUEUED) {
                                val r = snackbar.showSnackbar("当前这条播完后切到「" + name + "」", actionLabel = "立即切换", duration = SnackbarDuration.Short)
                                if (r == SnackbarResult.ActionPerformed) PlaybackLink.send(context, Command(CommandAction.SET_PRESET, CommandSource.UI, ApplyMode.NOW, mapOf("id" to id)))
                            } else {
                                PlaybackLink.emitResult(res)
                            }
                        }
                    }
                }
val stages = com.yousheng.live.core.model.StageRules.of(duo.profile)
if (stages.isNotEmpty()) {
    YsSectionLabel("直播阶段")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        stages.forEach { st -> YsPill(st.label, snap.stage == st.key, { send(CommandAction.SET_STAGE, "stage" to st.key) }) }
    }
}
                RescueCard(
                    onRescue = { _ ->
                        scope.launch {
                            val picked = pickHomeRescueMaterial()
                            if (picked == null) snackbar.showSnackbar("还没有能用来救场的已审核稿件：先去素材库生成或导入一些内容", duration = SnackbarDuration.Long)
                            else PlaybackLink.send(context, Command(CommandAction.PLAY_MATERIALS, CommandSource.UI, ApplyMode.NOW, mapOf("ids" to picked.id)))
                        }
                    },
                    onTopic = { _ ->
                        scope.launch {
                            val topic = pickHomeTopicMaterial()
                            if (topic == null) snackbar.showSnackbar("还没有可用的话题素材：先去素材库生成或导入一些内容", duration = SnackbarDuration.Long)
                            else {
                                val clean = topic.speechText.trim().replace('\n', ' ')
                                val fullText = if (clean.startsWith(topic.title.trim())) clean else topic.title + "。" + clean
                                PlaybackLink.info("话题卡：" + fullText.take(120) + (if (fullText.length > 120) "…" else ""))
                            }
                        }
                    },
                )
                // 声音：引擎 + 主音色 + 对话音色，选择走底部抽屉（只列当前设置下能用的音色，不能用的写明原因）
                YsSectionLabel("声音")
                YsRows {
                    val entries = voiceEntries
                    // 服务未运行时快照里没有音色 id，回落到设置里持久化的 voiceId（默认音色由 AppGraph.ensureDefaultVoice 写入）
                    val main = entries.firstOrNull { it.profile.id == snap.voiceId.ifBlank { duo.voiceId } }
                    val mainReason = main?.reason
                    YsRow(
                        title = "主音色", icon = Icons.Rounded.RecordVoiceOver,
                        subtitle = mainReason ?: main?.meta?.note,
                        value = main?.meta?.name ?: "未选",
                        onClick = { pickingVoice = VoicePick.MAIN },
                        help = "下一条开始用它",
                    )
                    HorizontalDivider(color = com.yousheng.live.ui.components.LineSubtle)
                    val duoV = entries.firstOrNull { it.profile.id == duo.duoVoiceId }
                    YsRow(
                        title = "对话第二音色", icon = Icons.Rounded.GraphicEq,
                        subtitle = duoV?.reason ?: duoV?.meta?.note,
                        value = if (duo.duoVoiceId.isBlank()) "无" else duoV?.meta?.name ?: "未选",
                        onClick = { pickingVoice = VoicePick.DUO },
                        help = "双人对话栏目里的第二个人；选「无」就全部用主音色",
                    )
                    HorizontalDivider(color = com.yousheng.live.ui.components.LineSubtle)
                    YsRow(
                        title = "播讲引擎", icon = Icons.Rounded.Science,
                        value = when (duo.ttsEngine) { "zipvoice" -> "本地 ZipVoice"; "suxin-light" -> "本地 Suxin-Light"; com.yousheng.live.engine.tts.MatchaTtsEngine.ID -> "本地 Matcha-Baker"; com.yousheng.live.engine.tts.moss.MossTtsEngine.ID -> "本地 MOSS"; "cloud" -> "云端"; else -> "自动" },
                        onClick = { showEngine = true },
                        help = when (duo.ttsEngine) { "zipvoice" -> "只用本地：离线、零流量，Ace 3 上合成本身就比实时慢"; "cloud" -> "只用云端：音质好、不发热，需要网络和 Key"; com.yousheng.live.engine.tts.MatchaTtsEngine.ID -> "只用本地固定女声：离线、零流量，合成快、不做克隆"; com.yousheng.live.engine.tts.moss.MossTtsEngine.ID -> "只用本地 MOSS-TTS-Nano：18 个内置音色，离线、零流量，不做克隆"; else -> "自动：云端优先，没配 Key 或云端失败时本地兜底" },
                    )
                }
            }
        }
    }
}

private fun greeting(h: Int): String {
    return when (h) { in 5..10 -> "早上好"; in 11..13 -> "中午好"; in 14..17 -> "下午好"; in 18..22 -> "晚上好"; else -> "夜深了" }
}

/** 「小品」卡：按系统媒体卡片的骨架——左侧方形封面（纸灯），右侧状态/宋体标题/信息，进度细线 + 一行控件。
 *  去掉了大面积径向光与出血插画：那是「网页 banner」感的来源（design/home.html .hero，2026-12-19 二稿） */
/** 需要用户处理的提示卡：红字 + 「知道了」，不自动消失 */
@Composable
private fun NoticeCard(text: String, onDismiss: () -> Unit, danger: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    val tint = if (danger) cs.error else GoldPrimary
    Column(
        Modifier.fillMaxWidth().clip(YsShape.Card).background(cs.surface)
            .border(1.dp, tint.copy(alpha = 0.6f), YsShape.Card).padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = tint)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            YsSecondaryButton("知道了", onDismiss)
        }
    }
}

/** 「开播前准备」卡：每项一行，缺的带跳转；整卡只在有缺项时出现。 */
@Composable
private fun SetupCard(aiOk: Boolean, profile: BroadcasterProfile, ttsOk: Boolean, ttsLabel: String, bgOk: Boolean, onAi: () -> Unit, onProfile: () -> Unit, onVoice: () -> Unit, onBg: () -> Unit, onGuide: () -> Unit, initiallyExpanded: Boolean = true) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    YsCard {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickableNoRipple { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
            Text("开播前准备", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
            Text(if (expanded) "收起" else "展开补齐", style = MaterialTheme.typography.labelMedium, color = GoldPrimary)
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(20.dp))
        }
        if (expanded) {
        Text(
            "缺哪项点哪项。不填也能先放入示例内容，但 AI 写稿、按你的主题编排用不上，没有播讲声音时只会放底乐。",
            fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SetupRow(aiOk, "云端 AI", if (aiOk) "已配置" else "填接口地址和 Key", onAi)
        val profileUnset = profile.name.isBlank() || profile.topics.isEmpty()
        SetupRow(!profileUnset, "主播档案", if (profileUnset) "一句话介绍自己" else profile.name + " · " + profile.topicLine(), onProfile)
        SetupRow(ttsOk, "播讲声音", if (ttsOk) ttsLabel else "选本地声音或填云端声音 Key", onVoice)
        // 直播时 App 要在后台活着、浮窗能按住说话：通知 / 悬浮窗 / 电池优化三项缺一不可（PRD F-18 开播前准备）
        SetupRow(bgOk, "后台与浮窗", if (bgOk) "通知 / 悬浮窗 / 电池优化已就绪" else "去运行诊断逐项授权，直播时后台不被冻结", onBg)
        Spacer(Modifier.height(6.dp))
        // 只是重看流程，不会重跑初始化（重跑要在引导第 4 步里确认）
        YsSecondaryButton("重看使用引导", onClick = onGuide, icon = Icons.Rounded.AutoAwesome)
        }
    }
}

@Composable
private fun SetupRow(ok: Boolean, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickableNoRipple(onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (ok) GoldPrimary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = 12.sp, lineHeight = 17.sp, color = if (ok) MaterialTheme.colorScheme.onSurfaceVariant else CandleAccent)
        }
        // 待办行整行可点，右侧只放箭头表示可进入；窄屏下副标题会顶到箭头，隔开一点
        if (!ok) { Spacer(Modifier.width(10.dp)); Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(18.dp)) }
    }
}

@Composable
private fun HeroCard(snap: PlaybackSnapshot, restoreHint: Boolean, onPlay: () -> Unit, onSkip: () -> Unit, onStop: () -> Unit, onFixTts: (() -> Unit)? = null) {
    val playing = snap.phase == SessionState.PLAYING || snap.phase == SessionState.MUSIC_ONLY || snap.phase == SessionState.SILENCE
    val idle = snap.phase == SessionState.IDLE || snap.phase == SessionState.STOPPED
    val haptic = LocalHapticFeedback.current
    // 状态行与标题/副标题/恢复提示同句时不重复画（之前「上次播讲已恢复」三行同义）
    val titleText = if (idle) "点灯，开始播讲" else snap.title.ifEmpty { "—" }
    val dupStatus = snap.status.isEmpty() || snap.status == titleText || snap.status == snap.subtitle || (restoreHint && snap.status.startsWith("上次播讲"))
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = YsShape.Media,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, LineSubtle),
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 18.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                // 封面：纸灯插画取右上角主体，1px 金线收边
                Image(
                    painter = painterResource(com.yousheng.live.R.drawable.hero_lantern), contentDescription = null,
                    contentScale = ContentScale.Crop, alignment = Alignment.TopEnd,
                    modifier = Modifier.size(96.dp).clip(YsShape.Tile).border(1.dp, GoldPrimary.copy(alpha = 0.35f), YsShape.Tile),
                )
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        YsStatusPill(phaseLabel(snap), live = playing)
                        Text(
                            snap.planName.ifEmpty { "未选方案" }, style = MaterialTheme.typography.labelSmall, color = HeroMuted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        titleText,
                        style = MaterialTheme.typography.headlineSmall, color = Color(0xFFF2EFE9), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    val nonSpeech = snap.itemKind == com.yousheng.live.core.model.SegmentKind.MUSIC || snap.itemKind == com.yousheng.live.core.model.SegmentKind.SILENCE || snap.phase == SessionState.MUSIC_ONLY || snap.phase == SessionState.SILENCE
                    val segLabel = if (!nonSpeech && snap.segmentCount > 0) "第 " + (snap.segmentIndex + 1) + "/" + snap.segmentCount + " 段" else ""
                    val pl = phaseLabel(snap)
                    val meta = listOf(snap.subtitle, segLabel, if (nonSpeech) "" else snap.voiceName)
                        .filter { it.isNotBlank() && it != pl }
                        .distinct()
                    if (meta.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = HeroMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (!dupStatus) {
                Spacer(Modifier.height(10.dp))
                Text(snap.status, style = MaterialTheme.typography.bodySmall, color = Color(0xFFF0E4CC), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // TTS 不可用导致底乐垫场时（占位态下标题就是这段状态文本，dupStatus=true），就地给一个去配置播讲声音的入口
            if (onFixTts != null && snap.status.contains("播讲引擎暂不可用")) {
                Text(
                    "配置播讲声音", style = MaterialTheme.typography.labelLarge, color = GoldPrimary,
                    modifier = Modifier.padding(top = 4.dp).clip(YsShape.Pill).clickableNoRipple(onFixTts).padding(vertical = 8.dp),
                )
            }
            // 云端等待态放大卡里：首页不再悬浮遮挡底部的播讲按钮（第二十轮）
            YsAiWorking(Modifier.padding(top = 8.dp), horizontalPadding = 0.dp)
            if (snap.durationMs > 0) {
                Spacer(Modifier.height(16.dp))
                ProgressTrack((snap.positionMs.toFloat() / snap.durationMs).coerceIn(0f, 1f))
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(fmt(snap.positionMs), style = MaterialTheme.typography.labelSmall, color = HeroMuted)
                    Spacer(Modifier.weight(1f))
                    Text(fmt(snap.durationMs), style = MaterialTheme.typography.labelSmall, color = HeroMuted)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.CenterVertically) {
                GhostIcon(Icons.Rounded.SkipNext, "下一条", onSkip, enabled = !idle)
                // 「灯」：实心香槟金圆钮 + 顶部一道内高光，是整个首页唯一的金块
                Surface(
                    onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onPlay() },
                    shape = CircleShape,
                    color = Color.Transparent,
                    modifier = Modifier.size(68.dp).clip(CircleShape)
                        .background(Brush.radialGradient(colorStops = arrayOf(0f to Color(0xFFF1D7A2), 0.5f to Color(0xFFD2AE69), 1f to Color(0xFF9A7739))))
                        .drawWithContent {
                            drawContent()
                            // 内高光：让金钮像一枚有厚度的漆面圆片而不是平涂色块
                            drawOval(Brush.verticalGradient(listOf(Color(0x40FFFFFF), Color.Transparent)), topLeft = Offset(size.width * 0.14f, size.height * 0.06f), size = Size(size.width * 0.72f, size.height * 0.5f))
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playing) "暂停" else if (idle) "开始" else "继续",
                            tint = Color(0xFF17140E),
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
                GhostIcon(Icons.Rounded.Stop, "停止", onStop, enabled = !idle)
            }
            if (restoreHint) {
                Spacer(Modifier.height(12.dp))
                Text("上次播讲未正常结束，点「开始」从上次位置继续", style = MaterialTheme.typography.bodySmall, color = Color(0xFFE8B86B), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** 细进度线（3dp）+ 金色光点，代替系统 LinearProgressIndicator 的粗条 */
@Composable
private fun ProgressTrack(fraction: Float) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(3.dp)) {
        val thumb = 11.dp
        val travel = maxWidth - thumb
        Box(Modifier.fillMaxWidth().height(3.dp).clip(YsShape.Pill).background(Color.White.copy(alpha = 0.10f)))
        Box(
            Modifier.width(thumb).height(thumb).offset { IntOffset((travel * fraction).roundToPx(), -(thumb.toPx() - 3.dp.toPx()).toInt() / 2) }
                .background(GoldPrimary, CircleShape).align(Alignment.CenterStart),
        )
    }
}

/** 大卡内的次要文字色 */
// 大卡次要文字：在渐变最亮处（#4C7A5C）对比度 3.6、中段 5.2，原 #B9B2A6 只有 2.4/3.4（第十三轮对比度量化）
private val HeroMuted = Color(0xFFE2DBCD)

/** 头部快捷键：36dp 圆角方块，激活时金底墨图标（与右下品牌印章同宽）。 */
@Composable
private fun HeaderAction(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    // 视觉 36dp，触控区用 minimumInteractiveComponentSize 撑到 48dp（与品牌印章同宽，布局不变）
    Box(Modifier.padding(end = 10.dp).size(48.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                .background(if (active) GoldPrimary else Color(0x14C9A86A))
                .border(1.dp, GoldPrimary.copy(alpha = if (active) 0.9f else 0.35f), RoundedCornerShape(10.dp))
                .clickable(onClick = onClick, role = Role.Button),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = label, tint = if (active) Color(0xFF17140E) else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun GhostIcon(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean) {
    androidx.compose.material3.Surface(
        onClick = onClick, enabled = enabled, shape = CircleShape, color = Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = if (enabled) 0.10f else 0.06f)),
        modifier = Modifier.size(46.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = label, tint = Color.White.copy(alpha = if (enabled) 0.88f else 0.35f), modifier = Modifier.size(20.dp)) }
    }
}

/** 快捷操作胶囊行 */
@Composable
private fun QuickChips(snap: PlaybackSnapshot, onMusic: () -> Unit, onSilence: () -> Unit) {
    val hasItem = snap.materialId != null
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // PRD 首页矩阵要求「我要说话」：进入人工接管（底乐停、播讲暂停），再点一次回到播讲
        item {
            val takeover = snap.phase == SessionState.TAKEOVER
            YsPill(if (takeover) "结束接管" else "我要说话", takeover,
                { dispatchNow(if (takeover) CommandAction.RESUME else CommandAction.HUMAN_TAKEOVER) },
                Icons.Rounded.RecordVoiceOver, enabled = snap.phase != SessionState.IDLE)
        }
        item { YsPill("只听音乐 5 分钟", false, onMusic, Icons.Rounded.MusicNote, enabled = snap.phase != SessionState.IDLE) }
        item { YsPill("留白 5 分钟", false, onSilence, Icons.Rounded.Bedtime, enabled = snap.phase != SessionState.IDLE) }
        item { YsPill(if (snap.favorite) "取消收藏" else "收藏", snap.favorite, { dispatchNow(CommandAction.FAVORITE_CURRENT, "value" to (!snap.favorite).toString()) }, if (snap.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, enabled = hasItem) }
        item { YsPill("不再播放", false, { dispatchNow(CommandAction.BLOCK_CURRENT) }, Icons.Rounded.Block, enabled = hasItem) }
    }
}

/** F-20 文字指令入口（语音走同一解析器）：解析后逐条分发；需确认或没听懂只提示不执行；下面一排是最近用过的指令，点一下直接再执行。 */
@Composable
private fun CommandCard(onDispatch: (List<Command>) -> Unit, onMessage: (String) -> Unit, onAskOpenPlans: (String) -> Unit) {
    val parser = remember { LocalCommandParser() }   // 解析器带方案/栏目词表，不该每次重组都重建
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    val historyFlow = remember { AppGraph.settings.settings.map { it.cmdHistory }.distinctUntilChanged() }
    val history by historyFlow.collectAsState(initial = emptyList())
    fun execute(raw: String) {
        scope.launch {
            // 每次执行前刷新方案/栏目/音色词表：新建或改名的栏目/方案立刻能按名字点到，不会一直用进页时的旧快照
            LocalCommandParser.loadLexicon(AppGraph.db)
            val o = parser.parse(raw, CommandSource.UI)
            // 需确认 / 没听懂：保留输入让用户改一个字重发；「要打开方案列表吗」直接给跳转动作，不让用户自己找入口
            if (o.needsConfirm) {
                if (o.message.contains("方案列表")) onAskOpenPlans(o.message) else onMessage(o.message)
                return@launch
            }
            if (o.commands.isEmpty()) { onMessage(o.message); return@launch }
            text = ""
            AppGraph.settings.rememberCommand(raw)
            onDispatch(o.commands)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            YsField(text, { text = it }, "对我说：暂停 / 下一条 / 音乐小一点", modifier = Modifier.weight(1f), onSubmit = { execute(text) })
            YsPrimaryButton("执行", onClick = { execute(text) }, enabled = text.isNotBlank(), fill = false)
        }
        if (history.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(history) { h -> YsPill(h, selected = false, onClick = { execute(h) }, soft = true) }
            }
        }
    }
}

@Composable
private fun VolumeCard(snap: PlaybackSnapshot) {
    var voice by remember(snap.voiceVolume) { mutableFloatStateOf(snap.voiceVolume) }
    var music by remember(snap.musicVolume) { mutableFloatStateOf(snap.musicVolume) }
    YsCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("音量", style = YsCardTitleStyle())
            YsHelpTip("底乐是播讲时的电平；停顿和只听音乐时会自动回升")
            Spacer(Modifier.weight(1f))
        }
        YsSliderRow(null, "人声", voice, { voice = it }, { dispatchNow(CommandAction.SET_VOLUME, "channel" to "voice", "value" to (voice * 100).toInt().toString()) })
        YsSliderRow(null, "底乐", music, { music = it }, { dispatchNow(CommandAction.SET_VOLUME, "channel" to "music", "value" to (music * 100).toInt().toString()) })
    }
}

@Composable
private fun ContentCard(snap: PlaybackSnapshot, ttsReady: Boolean, voiceName: String, onFixTts: () -> Unit, onChange: (Boolean) -> Unit) {
    YsCard {
        // 整行可点（与设置页 YsSwitchRow 一致）：点标题文字也能开关，不只开关本体那 44dp
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = snap.autogen, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                com.yousheng.live.ui.components.YsHelpTitle("自动补货", "库存低于目标时后台补内容并预合成；本地合成过热时暂停，云端不受影响", MaterialTheme.typography.titleSmall, MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.width(12.dp))
            YsSwitch(checked = snap.autogen, onCheckedChange = null)
        }
        Text(
            "库存目标 " + snap.stockTargetMin + " 分钟 · 播讲引擎 " + (if (ttsReady) "已就绪" else "未配置") + " · 音色 " + snap.voiceName.ifEmpty { voiceName }.ifEmpty { "—" },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!ttsReady) {
            YsSecondaryButton("配置播讲声音", onFixTts, icon = Icons.Rounded.SettingsVoice)
        }
        // 焕新入口（PRD F-18 / F-14 三种焕新）：此前只有浮窗「焕新」和遥控网页能触发，而且只有轻焕新
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("焕新", style = MaterialTheme.typography.titleSmall)
            YsPill(text = "轻焕新", selected = false, soft = true, onClick = { dispatchNow(CommandAction.REFRESH, "mode" to "light") })
            val refreshScope = rememberCoroutineScope()
            var lastThemeId by remember { mutableStateOf<String?>(null) }
            YsPill(text = "换主题", selected = false, soft = true, onClick = {
                refreshScope.launch {
                    val cats = withContext(Dispatchers.IO) { com.yousheng.live.core.data.AppGraph.db.categoryDao().all() }
                        .filter { it.name.isNotBlank() }
                    val chosen = cats.filter { it.id != lastThemeId }.randomOrNull() ?: cats.randomOrNull()
                    if (chosen != null) {
                        lastThemeId = chosen.id
                        dispatchNow(CommandAction.REFRESH, "mode" to "theme", "categoryId" to chosen.id, "theme" to chosen.name)
                    } else {
                        dispatchNow(CommandAction.REFRESH, "mode" to "fresh")
                    }
                }
            })
            YsPill(text = "换一批", selected = false, soft = true, onClick = { dispatchNow(CommandAction.REFRESH, "mode" to "fresh") })
        }
        if (snap.refreshStatus.isNotBlank()) {
            val failed = snap.refreshStatus.contains("失败") || snap.refreshStatus.contains("未产出")
            Text(
                snap.refreshStatus,
                style = MaterialTheme.typography.bodySmall,
                color = when { failed -> MaterialTheme.colorScheme.error; snap.refreshBusy -> MaterialTheme.colorScheme.onSurfaceVariant; else -> GoldPrimary },
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
        if (snap.refreshBusy) {
            YsSecondaryButton("取消准备新内容", { dispatchNow(CommandAction.CANCEL_REFRESH) })
        }
    }
}

/** 救场助手（PRD「互动话题卡 / 救场助手」）：救场一句插播；话题卡只给主播看，不播放 */
@Composable
private fun RescueCard(onRescue: (String) -> Unit, onTopic: (String) -> Unit) {
    YsCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            YsSecondaryButton("救场一句", { onRescue("jokes") }, icon = Icons.Rounded.GraphicEq, modifier = Modifier.weight(1f))
            YsSecondaryButton("话题卡", { onTopic("thoughts") }, modifier = Modifier.weight(1f))
        }
    }
}

/** 「接下来」卡（PRD 首页「队列」）：待播插播（可移除）在前，调度预告在后（只展示真实推演，不给预告行放假移除按钮） */
@Composable
private fun QueueCard(items: List<com.yousheng.live.engine.playback.UpcomingItem>, onPlay: (com.yousheng.live.engine.playback.UpcomingItem) -> Unit, onRemove: (com.yousheng.live.engine.playback.UpcomingItem) -> Unit) {
    if (items.isEmpty()) return
    YsCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("接下来", style = YsCardTitleStyle(), modifier = Modifier.weight(1f))
            Text("即将播放 · " + items.size + " 条", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items.take(5).forEachIndexed { i, u ->
            val sub = listOfNotNull(
                u.categoryName.takeIf { it.isNotBlank() },
                if (u.kind == SegmentKind.SPEECH) (if (u.audioReady) "已就绪" else "待合成") else null,
                if (u.removable) "插播" else null,
            ).joinToString(" · ")
            val minutes = u.plannedMs?.takeIf { it > 0 }?.let { (it + 59_999) / 60_000 }
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                Text((i + 1).toString(), style = MaterialTheme.typography.labelMedium, color = GoldPrimary, modifier = Modifier.width(20.dp))
                Column(Modifier.weight(1f)) {
                    Text(u.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                if (minutes != null) Text(minutes.toString() + " 分钟", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (u.materialId != null) YsIconButton(Icons.Rounded.PlayCircle, "立即播放", { onPlay(u) }, tint = GoldPrimary)
                if (u.removable && u.queueItemId != null) YsIconButton(Icons.Rounded.Close, "从队列移除", { onRemove(u) }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PillRow(items: List<Pair<String, String>>, current: String, onSelect: (String) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(items) { (id, name) -> YsPill(name, id == current, { onSelect(id) }) }
    }
}

private fun phaseLabel(s: PlaybackSnapshot): String = when (s.phase) {
    SessionState.IDLE -> "待命"
    SessionState.PLAYING -> when {
        s.itemKind == com.yousheng.live.core.model.SegmentKind.MUSIC -> "音乐时间"
        s.itemKind == com.yousheng.live.core.model.SegmentKind.SILENCE -> "留白"
        s.status.startsWith("合成") -> "准备中"
        else -> "播讲中"
    }
    SessionState.PAUSED -> "已暂停"
    SessionState.TAKEOVER -> "人工接管中"
    SessionState.MUSIC_ONLY -> "只听音乐"
    SessionState.SILENCE -> "留白"
    SessionState.STOPPED -> "已结束"
}

private fun fmt(ms: Long): String {
    val s = ms / 1000
    return (s / 60).toString() + ":" + (s % 60).toString().padStart(2, '0')
}

private fun dispatchNow(action: CommandAction, vararg args: Pair<String, String>) {
    // 无协程上下文的按钮回调：直接投递，不等结果
    PlaybackLink.dispatchBlocking(action, args.toMap())
}


private suspend fun homePlayablePool(): Pair<Map<String, String>, List<com.yousheng.live.core.model.Material>> {
    val cats = withContext(Dispatchers.IO) { AppGraph.db.categoryDao().all().associate { it.id to it.name } }
    val blocked = withContext(Dispatchers.IO) { AppGraph.db.blockedMaterialDao().ids().toSet() }
    val all = AppGraph.materials.allLive().filter {
        it.id !in blocked && it.deletedAt == null && it.reviewStatus == com.yousheng.live.core.model.ReviewStatus.APPROVED && !com.yousheng.live.engine.ai.ContentSpec.isSketch(it)
    }
    return cats to all
}

private suspend fun pickHomeRescueMaterial(): com.yousheng.live.core.model.Material? {
    val (cats, all) = homePlayablePool()
    val rescueIds = cats.filter { (id, name) -> id in setOf("jokes", "riddles", "warm") || Regex("笑话|段子|幽默|趣闻|谜语|轻松").containsMatchIn(name) }.keys
    return all.filter { it.categoryId in rescueIds }.randomOrNull() ?: all.randomOrNull()
}

private suspend fun pickHomeTopicMaterial(): com.yousheng.live.core.model.Material? {
    val (cats, all) = homePlayablePool()
    val topicIds = cats.filter { (_, name) -> Regex("感悟|话题|故事|知识|历史|美学").containsMatchIn(name) }.keys
    return all.filter { it.categoryId in topicIds }.randomOrNull() ?: all.randomOrNull()
}
