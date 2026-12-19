package com.yousheng.live.feature.home

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.alpha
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
import com.yousheng.live.core.model.CraftStage
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.LocalCommandParser
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.feature.playback.PlaybackSnapshot
import com.yousheng.live.ui.components.HeroBrush
import com.yousheng.live.ui.components.YsBrandHeader
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsStatusPill
import com.yousheng.live.ui.components.YsSwitch
import com.yousheng.live.ui.components.RootTab
import com.yousheng.live.ui.components.YsBackground
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsNavigationBar
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.components.YsShape
import com.yousheng.live.ui.components.YsSliderRow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * 陪伴页（F-18 子集）：深绿大卡显示当前播讲与主控按钮，下方依次是快捷操作、文字指令、音量、内容、方案、手作阶段、救场、音色。
 * 其余入口收到「更多」根页，首页不再堆按钮。
 */
@Composable
fun HomeScreen(
    onOpenMore: () -> Unit,
    onOpenPlans: () -> Unit = {},
    onOpenMaterials: () -> Unit = {},
    onPlans: () -> Unit = {},
    onMaterials: () -> Unit = {},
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
    val voices by remember { AppGraph.db.voiceProfileDao().observeAll() }.collectAsState(initial = emptyList())
    val duo by remember { AppGraph.settings.settings }.collectAsState(initial = com.yousheng.live.core.data.Settings())

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) { if (android.os.Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    LaunchedEffect(Unit) { PlaybackLink.results.collect { r -> snackbar.showSnackbar(r.message) } }

    fun send(action: CommandAction, vararg args: Pair<String, String>, apply: com.yousheng.live.core.model.ApplyMode = ApplyMode.NOW) {
        scope.launch { PlaybackLink.dispatch(Command(action, CommandSource.UI, apply, args.toMap())) }
    }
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
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { YsNavigationBar(RootTab.Home, ::go) },
    ) { padding ->
        YsBackground {
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                YsBrandHeader("有声小筑", greeting() + "，今天想怎么播")
                HeroCard(
                    snap = snap,
                    restoreHint = restoreHint,
                    onPlay = {
                        // 圆钮兼播放/暂停：待命/停止 → 开始（有未结束会话则恢复）；播讲/只听音乐/留白中 → 暂停；其余 → 继续
                        when (snap.phase) {
                            SessionState.IDLE, SessionState.STOPPED -> PlaybackLink.start(context)
                            SessionState.PLAYING, SessionState.MUSIC_ONLY, SessionState.SILENCE -> send(CommandAction.PAUSE)
                            else -> send(CommandAction.RESUME)
                        }
                    },
                    onSkip = { send(CommandAction.SKIP_ITEM) },
                    onStop = { send(CommandAction.STOP) },
                )
                QuickChips(snap, onMusic = { send(CommandAction.MUSIC_ONLY, "minutes" to "5") }, onSilence = { send(CommandAction.SILENCE, "minutes" to "5") }, onSkip = { send(CommandAction.SKIP_ITEM) })
                CommandCard(onDispatch = { c -> scope.launch { PlaybackLink.dispatch(c) } }, onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg, duration = SnackbarDuration.Long) } })
                VolumeCard(snap)
                ContentCard(snap) { send(CommandAction.SET_AUTOGEN, "value" to it.toString()) }
                YsSectionLabel("方案 · 当前内容播完后切换")
                PillRow(plans.map { it.id to it.name }, snap.planId) { id -> send(CommandAction.SET_PRESET, "id" to id, apply = ApplyMode.AFTER_ITEM) }
                YsSectionLabel("直播阶段")
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.yousheng.live.core.model.StageRules.of(duo.profile).forEach { st -> YsPill(st.label, snap.stage == st.key, { send(CommandAction.SET_STAGE, "stage" to st.key) }) }
                }
                RescueCard(
                    onRescue = { cat -> scope.launch {
                        val m = AppGraph.materials.allLive().filter { it.categoryId == cat && !it.title.isNullOrBlank() }.randomOrNull()
                        if (m == null) snackbar.showSnackbar("「" + cat + "」栏目暂无可用素材") else {
                            snackbar.showSnackbar("插播：" + m.title, duration = SnackbarDuration.Long)
                            PlaybackLink.dispatch(Command(CommandAction.INSERT_SEGMENT, CommandSource.UI, ApplyMode.NOW, mapOf("materialIds" to m.id, "when" to "now")))
                        }
                    } },
                    onTopic = { cat -> scope.launch {
                        val t = AppGraph.materials.allLive().filter { it.categoryId == cat && !it.title.isNullOrBlank() }.map { it.title }.randomOrNull()
                        snackbar.showSnackbar(t?.let { "话题卡：" + it } ?: "「" + cat + "」栏目暂无话题", duration = SnackbarDuration.Long)
                    } },
                )
                YsSectionLabel("主音色 · 下一条生效")
                PillRow(voices.map { it.id to it.displayName }, snap.voiceId) { id -> send(CommandAction.SET_VOICE, "id" to id, apply = ApplyMode.AFTER_ITEM) }
                YsSectionLabel("对话第二音色 · 「无」= 全部用主音色")
                PillRow(listOf("" to "无") + voices.map { it.id to it.displayName }, duo.duoVoiceId) { id -> scope.launch { AppGraph.settings.setDuoVoiceId(id) } }
            }
        }
    }
}

private fun greeting(): String {
    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when (h) { in 5..10 -> "早上好"; in 11..13 -> "中午好"; in 14..17 -> "下午好"; in 18..22 -> "晚上好"; else -> "夜深了" }
}

/** 夜色大卡：状态胶囊 + 方案名、宋体标题、分段、进度、「灯」形主控按钮与两个幽灵钮 */
@Composable
private fun HeroCard(snap: PlaybackSnapshot, restoreHint: Boolean, onPlay: () -> Unit, onSkip: () -> Unit, onStop: () -> Unit) {
    val playing = snap.phase == SessionState.PLAYING || snap.phase == SessionState.MUSIC_ONLY || snap.phase == SessionState.SILENCE
    Box(
        Modifier.fillMaxWidth().clip(YsShape.Hero).background(HeroBrush),
    ) {
        // 右上角水墨葫芦插画：左缘渐隐，避免压住标题
        Image(
            painter = painterResource(com.yousheng.live.R.drawable.hero_lantern), contentDescription = null,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 0.dp).width(200.dp).aspectRatio(720f / 773f).alpha(0.92f)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(brush = Brush.horizontalGradient(0f to Color.Transparent, 1f to Color.Black, startX = 0f, endX = size.width * 0.4f), blendMode = BlendMode.DstIn)
                },
        )
    Column(
        Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 20.dp, bottom = 22.dp),
    ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                YsStatusPill(phaseLabel(snap), live = playing)
                Spacer(Modifier.weight(1f))
                Text(snap.planName.ifEmpty { "未选方案" }, style = MaterialTheme.typography.labelLarge, color = HeroMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
            Spacer(Modifier.height(16.dp))
            Text(
                if (snap.phase == SessionState.IDLE || snap.phase == SessionState.STOPPED) "点灯，开始播讲" else snap.title.ifEmpty { "—" },
                style = MaterialTheme.typography.headlineMedium, color = Color(0xFFF2EFE9), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 72.dp),
            )
            if (snap.subtitle.isNotEmpty()) Text(snap.subtitle, style = MaterialTheme.typography.bodyMedium, color = HeroMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (snap.segmentName.isNotEmpty()) {
                Text("第 " + (snap.segmentIndex + 1) + "/" + snap.segmentCount + " 段 · " + snap.segmentName, style = MaterialTheme.typography.labelLarge, color = HeroMuted)
            }
            if (snap.status.isNotEmpty()) Text(snap.status, style = MaterialTheme.typography.bodySmall, color = Color(0xFFE8D9B8), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (snap.durationMs > 0) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { (snap.positionMs.toFloat() / snap.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(YsShape.Pill),
                    color = Color(0xFFC9A86A),
                    trackColor = Color.White.copy(alpha = 0.12f),
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(fmt(snap.positionMs), style = MaterialTheme.typography.labelMedium, color = HeroMuted)
                    Spacer(Modifier.weight(1f))
                    Text(fmt(snap.durationMs), style = MaterialTheme.typography.labelMedium, color = HeroMuted)
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(26.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                GhostIcon(Icons.Filled.SkipNext, "下一条", onSkip, enabled = snap.phase != SessionState.IDLE)
                // 「灯」：暖金径向渐变 + 金色光晕，是整个首页的标志性画面
                Box(contentAlignment = Alignment.Center, modifier = Modifier.shadow(28.dp, CircleShape, clip = false, ambientColor = Color(0x66C9A86A), spotColor = Color(0x99E8B86B))) {
                    Surface(
                        onClick = onPlay,
                        shape = CircleShape,
                        color = Color.Transparent,
                        modifier = Modifier.size(84.dp).clip(CircleShape).background(
                            Brush.radialGradient(colorStops = arrayOf(0f to Color(0xFFF3DDAE), 0.55f to Color(0xFFD4B06F), 1f to Color(0xFF8F6F30))),
                        ),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (playing) "暂停" else if (snap.phase == SessionState.IDLE || snap.phase == SessionState.STOPPED) "开始" else "继续",
                                tint = Color(0xFF17140E),
                                modifier = Modifier.size(42.dp),
                            )
                        }
                    }
                }
                GhostIcon(Icons.Filled.Stop, "停止", onStop, enabled = snap.phase != SessionState.IDLE && snap.phase != SessionState.STOPPED)
            }
            if (restoreHint) {
                Spacer(Modifier.height(10.dp))
                Text("上次播讲未正常结束，点「开始」从上次位置继续", style = MaterialTheme.typography.bodySmall, color = Color(0xFFE8D9B8), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
    }
    }
}

/** 大卡内的次要文字色 */
private val HeroMuted = Color(0xFFB9B2A6)

@Composable
private fun GhostIcon(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean) {
    androidx.compose.material3.Surface(
        onClick = onClick, enabled = enabled, shape = CircleShape, color = Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = if (enabled) 0.28f else 0.12f)),
        modifier = Modifier.size(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = label, tint = Color.White.copy(alpha = if (enabled) 0.88f else 0.35f), modifier = Modifier.size(22.dp)) }
    }
}

/** 快捷操作胶囊行 */
@Composable
private fun QuickChips(snap: PlaybackSnapshot, onMusic: () -> Unit, onSilence: () -> Unit, onSkip: () -> Unit) {
    val hasItem = snap.materialId != null
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { YsPill("只听音乐 5 分钟", false, onMusic, Icons.Filled.MusicNote, enabled = snap.phase != SessionState.IDLE) }
        item { YsPill("留白 5 分钟", false, onSilence, Icons.Filled.Bedtime, enabled = snap.phase != SessionState.IDLE) }
        item { YsPill("下一条", false, onSkip, Icons.Filled.SkipNext, enabled = snap.phase != SessionState.IDLE) }
        item { YsPill(if (snap.favorite) "取消收藏" else "收藏", snap.favorite, { dispatchNow(CommandAction.FAVORITE_CURRENT, "value" to (!snap.favorite).toString()) }, if (snap.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, enabled = hasItem) }
        item { YsPill("不再播放", false, { dispatchNow(CommandAction.BLOCK_CURRENT) }, Icons.Filled.Block, enabled = hasItem) }
    }
}

/** F-20 文字指令入口（语音走同一解析器）：解析后逐条分发；需确认或没听懂只提示不执行。 */
@Composable
private fun CommandCard(onDispatch: (Command) -> Unit, onMessage: (String) -> Unit) {
    val parser = remember { LocalCommandParser() }
    var text by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            YsField(text, { text = it }, "对我说：暂停 / 下一条 / 音乐小一点", modifier = Modifier.weight(1f))
            YsPrimaryButton("执行", onClick = {
                val o = parser.parse(text, CommandSource.UI)
                text = ""
                if (o.needsConfirm || o.commands.isEmpty()) onMessage(o.message)
                else { onMessage(o.message); o.commands.forEach(onDispatch) }
            }, enabled = text.isNotBlank(), fill = false)
    }
}

@Composable
private fun VolumeCard(snap: PlaybackSnapshot) {
    var voice by remember(snap.voiceVolume) { mutableFloatStateOf(snap.voiceVolume) }
    var music by remember(snap.musicVolume) { mutableFloatStateOf(snap.musicVolume) }
    YsCard {
        Text("音量", style = YsCardTitleStyle())
        YsSliderRow(null, "人声", voice, { voice = it }, { dispatchNow(CommandAction.SET_VOLUME, "channel" to "voice", "value" to (voice * 100).toInt().toString()) })
        YsSliderRow(null, "底乐", music, { music = it }, { dispatchNow(CommandAction.SET_VOLUME, "channel" to "music", "value" to (music * 100).toInt().toString()) })
        Text("音乐音量是播讲时的底乐电平；停顿与只听音乐时回升 12 dB", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ContentCard(snap: PlaybackSnapshot, onChange: (Boolean) -> Unit) {
    YsCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("自动补货", style = MaterialTheme.typography.titleSmall)
                Text("后台按库存目标预合成，机身较热时暂停", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            YsSwitch(checked = snap.autogen, onCheckedChange = onChange)
        }
        Text(
            "库存目标 " + snap.stockTargetMin + " 分钟 · TTS " + (if (snap.engineReady) "已就绪" else "未配置") + " · 音色 " + snap.voiceName.ifEmpty { "—" },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (snap.status.contains("准备") || snap.status.contains("补充")) {
            YsSecondaryButton("取消准备新内容", { dispatchNow(CommandAction.CANCEL_REFRESH) })
        }
    }
}

/** 救场助手（PRD「互动话题卡 / 救场助手」）：救场一句插播；话题卡只给主播看，不播放 */
@Composable
private fun RescueCard(onRescue: (String) -> Unit, onTopic: (String) -> Unit) {
    YsCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            YsSecondaryButton("救场一句", { onRescue("jokes") }, icon = Icons.Filled.GraphicEq, modifier = Modifier.weight(1f))
            YsSecondaryButton("话题卡", { onTopic("thoughts") }, modifier = Modifier.weight(1f))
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
    SessionState.PLAYING -> if (s.status.startsWith("合成")) "合成中" else "播讲中"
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