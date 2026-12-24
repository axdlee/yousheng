
package com.yousheng.live.ui.components
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import com.yousheng.live.R
import com.yousheng.live.feature.playback.PlaybackLink
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yousheng.live.engine.ai.AiActivity
import androidx.compose.ui.unit.sp
import com.yousheng.live.ui.theme.GoldInk
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.ui.theme.GoldPrimary
import com.yousheng.live.ui.theme.Danger
import androidx.compose.foundation.layout.requiredSize


/**
 * 深夜书斋设计系统（design/tokens.css + app.css）的 Compose 版本：
 * 近黑底 + 乌木表面 + 香槟金只给关键操作；宋体标题；圆角 10/14/20/28；触控 ≥44dp。
 * 页面骨架、卡片、芯片、按钮、列表行、开关、滑杆、输入框、空态都从这里取，页面不要自己拼样式。
 */

/** 全局圆角：卡片 14、胶囊、首页大卡 28、小图标底 12 */
object YsShape {
    val Card = RoundedCornerShape(14.dp)
    val Pill = RoundedCornerShape(50)
    val Hero = RoundedCornerShape(28.dp)
    val Media = RoundedCornerShape(20.dp)
    val Tile = RoundedCornerShape(12.dp)
}

/** 发丝线：白 7%，对应 --color-line-subtle；卡片描边与分隔线都用它 */
val LineSubtle = Color(0x12FFFFFF)

/** 首页大卡：右上灯焰晕开的暖金 → 夜色（对应 design/home.html .hero 径向渐变） */
val HeroBrush = Brush.linearGradient(colorStops = arrayOf(0f to Color(0xFF2A2519), 0.45f to Color(0xFF1A191D), 1f to Color(0xFF151517)))

/** 夜色底 + 顶部一抹烛光，代替纯黑背景 */
@Composable
fun YsBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val bg = MaterialTheme.colorScheme.background
    val top = MaterialTheme.colorScheme.secondary.copy(alpha = 0.06f)
    Box(
        modifier.fillMaxSize().background(Brush.verticalGradient(colorStops = arrayOf(0f to top, 0.3f to bg))),
        content = content,
    )
}

/** 顶栏标题：宋体 24sp Medium、字距 1sp（.topbar h1） */
@Composable
fun YsTopbarTitleStyle(): TextStyle = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 31.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.sp)

/** 卡片标题：宋体 20sp Medium、字距 1.2sp（.card h2） */
@Composable
fun YsCardTitleStyle(): TextStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp)

/**
 * 统一消息条宿主：页面本地 snackbar 与全局 PlaybackLink.snackbar 在同一个 Column 里上下排列，
 * 不再像 MainActivity 以前那样悬浮叠在页面底部，造成两条提示重叠（2026-12-23 试听双消息修复）。
 */
@Composable
fun YsSnackbarStack(local: (@Composable () -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (local != null) local()
        SnackbarHost(hostState = PlaybackLink.snackbar)
    }
}

/**
 * 二级页面统一骨架：透明顶栏（返回 40dp 圆钮 + 居中宋体标题 + 右侧动作）+ 夜色背景；[bottomBar] 可放根页底部导航。
 * 内容区拿到的 padding 已含顶栏高度与系统栏，LazyColumn / YsScrollColumn 直接用即可。
 */
@Composable
fun YsScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    showTopBar: Boolean = true,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = bottomBar,
        snackbarHost = { YsSnackbarStack(snackbarHost) },
        floatingActionButton = floatingActionButton,
        // 云端等待态画在页面骨架里（顶栏下、内容上，内容整体下移），不再悬浮盖住 FAB / 顶栏按钮（第二十一轮；首页在大卡里自己画）
        topBar = {
            val bg = MaterialTheme.colorScheme.background
            val statusBars = WindowInsets.statusBars
            Box(
                // 顶栏透明：列表滚到状态栏 / 标题底下时要有夜色遮罩，否则卡片图标与「5G」、信号叠在一起（v0.4.4 素材库走查）。
                // 只画不加高：实色盖住 状态栏 + 顶栏，再接一段渐变，顶栏槽位高度与 v0.4.3 完全一致（内容位置不变）
                Modifier.drawBehind {
                    val sb = statusBars.getTop(this).toFloat()
                    val bar = if (showTopBar) 56.dp.toPx() else 0f
                    val grad = (if (showTopBar) 6.dp else 12.dp).toPx()
                    drawRect(bg, topLeft = Offset(0f, 0f), size = Size(size.width, sb + bar))
                    drawRect(
                        Brush.verticalGradient(0f to bg, 1f to Color.Transparent, startY = sb + bar, endY = sb + bar + grad),
                        topLeft = Offset(0f, sb + bar), size = Size(size.width, grad),
                    )
                },
            ) {
                Column {
                    if (showTopBar) YsTopBar(title, onBack, actions)
                    // 没有顶栏的根页自己躲开状态栏（有顶栏时顶栏已经吃掉了状态栏 inset）
                    YsAiWorking(
                        Modifier.padding(start = 20.dp, end = 20.dp)
                            .then(if (showTopBar) Modifier else Modifier.statusBarsPadding())
                            .padding(top = if (showTopBar) 0.dp else 6.dp, bottom = 6.dp),
                    )
                }
            }
        },
    ) { padding ->
        YsBackground { content(padding) }
    }
}

@Composable
private fun YsTopBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit) {
    // 顶栏自己吃掉状态栏/挖孔的内边距：Scaffold 只给内容区补 inset，顶栏不给（真机挖孔屏会把返回钮与标题压掉一半）
    Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).height(56.dp).padding(horizontal = 8.dp)) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp).align(Alignment.CenterStart)) {   // 触控目标 48dp
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
            }
        }
        Text(
            title, style = YsTopbarTitleStyle(), color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 56.dp),
        )
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** 品牌页头（根页用）：宋体金字名 + 问候 + 右侧印章形灯图标；小窗 / 分屏（< 320dp）时名字与动作一行、问候语另起一行（第二十一轮） */
@Composable
fun YsBrandHeader(name: String, greeting: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = maxWidth < 320.dp
        val nameStyle = MaterialTheme.typography.titleLarge.copy(
            fontSize = if (narrow) 18.sp else 20.sp, letterSpacing = if (narrow) 2.sp else 6.sp, fontWeight = FontWeight.Medium,
        )
        if (narrow) {
            // 名字先拿满一行的本征宽度（Row 先量非 weight 子项，动作按钮放同一行会把标题挤成零宽），动作与问候语放第二行
            Column(Modifier.padding(top = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = nameStyle, color = GoldPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    LampSeal()
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    actions()
                    Spacer(Modifier.width(8.dp))
                    Text(greeting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(name, style = nameStyle, color = GoldPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    Text(greeting, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                actions()
                Spacer(Modifier.width(12.dp))
                LampSeal()
            }
        }
    }
}

/** 品牌印章：34dp 暗色圆角块 + 纸灯插画 */
@Composable
private fun LampSeal() {
    Box(
        modifier = Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF242428)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.hero_lantern),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopEnd,
        )
    }
}

/** 根页「新建」悬浮按钮：常规尺寸是带文字的胶囊；小窗 / 分屏（高 < 560dp 或宽 < 320dp）改 56dp 圆钮只放图标，不挡列表（第二十一轮） */
@Composable
fun YsFab(text: String, icon: ImageVector, onClick: () -> Unit) {
    val cfg = LocalConfiguration.current
    if (cfg.screenHeightDp < 560 || cfg.screenWidthDp < 320) {
        FloatingActionButton(
            onClick = onClick, modifier = Modifier.size(56.dp), shape = CircleShape, containerColor = GoldPrimary, contentColor = GoldInk,
            elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp, pressedElevation = 6.dp),
        ) { Icon(icon, contentDescription = text, modifier = Modifier.size(24.dp)) }
    } else YsPrimaryButton(text, onClick = onClick, icon = icon, fill = false)
}

/** 灯：底部导航「陪伴」与品牌印章用的线稿图标（SVG 路径来自 design/app.css tabbar） */
/** 可滚动的内容列：20dp 左右边距、14dp 行距，配合 YsScaffold 使用 */
@Composable
fun YsScrollColumn(padding: PaddingValues, bottomSpace: Dp = 72.dp, scrollState: ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(scrollState)
            .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = bottomSpace),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

/** 内容卡片：乌木表面、14dp 圆角、发丝线描边、18dp 内边距；深色下不用投影 */
@Composable
fun YsCard(modifier: Modifier = Modifier, contentPadding: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = YsShape.Card,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, LineSubtle),
    ) {
        Column(Modifier.padding(contentPadding), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

/** 小节标签：3×12dp 金竖条 + 12sp 字距 1.7sp 的灰字；[more] 可带右侧金色动作 */
@Composable
fun YsSectionLabel(text: String, modifier: Modifier = Modifier, more: String? = null, onMore: (() -> Unit)? = null, help: String? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).height(12.dp).clip(RoundedCornerShape(2.dp)).background(GoldPrimary))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.7.sp, fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (help != null) YsHelpTip(help)
        if (more != null && onMore != null) {
            Spacer(Modifier.weight(1f))
            Text(more, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp, fontSize = 12.sp), color = GoldPrimary,
                modifier = Modifier.clip(YsShape.Pill).clickableNoRipple(onMore).padding(horizontal = 10.dp, vertical = 8.dp))
        }
    }
}

/**
 * 说明按需展开：18dp 矢量问号视觉紧贴文字，44×44dp 触控区用 requiredSize 居中扩出来，
 * 不再靠 padding(13.dp) 撑出四周透明空隙（否则「?」会和标题错开半行）。
 */
@Composable
fun YsHelpTip(text: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier = modifier.size(width = 24.dp, height = 44.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .requiredSize(44.dp)
                .clip(CircleShape)
                .clickableNoRipple { open = true }
                .semantics { role = Role.Button; contentDescription = "说明：" + text.take(20) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Rounded.HelpOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
        YsHelpMenu(open = open, text = text, onDismiss = { open = false })
    }
}

@Composable
private fun YsHelpMenu(open: Boolean, text: String, onDismiss: () -> Unit) {
    if (open) {
        DropdownMenu(expanded = true, onDismissRequest = onDismiss, shape = YsShape.Tile) {
            Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).widthIn(max = 280.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/**
 * 标题 + 紧跟末字的「?」：用 InlineTextContent 把图标嵌在标题文本末尾，
 * 换行时跟在最后一行最后一个字后面，不会悬空在标题块右侧；触控区 44×44dp 居中扩出。
 */
@Composable
fun YsHelpTitle(title: String, help: String?, style: TextStyle, color: Color, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    if (help.isNullOrBlank()) {
        Text(title, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Clip, modifier = modifier)
        return
    }
    val slotW = with(LocalDensity.current) { 26.dp.toSp() }
    val text = buildAnnotatedString {
        append(title)
        appendInlineContent("yshelp", "?")
    }
    Text(
        text = text,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Clip,
        modifier = modifier,
        inlineContent = mapOf(
            "yshelp" to InlineTextContent(Placeholder(width = slotW, height = 22.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter)) {
                InlineHelpBubble(help)
            },
        ),
    )
}

@Composable
private fun InlineHelpBubble(text: String) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .requiredSize(44.dp)
                .clip(CircleShape)
                .clickableNoRipple { open = true }
                .semantics { role = Role.Button; contentDescription = "说明：" + text.take(20) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Rounded.HelpOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
        YsHelpMenu(open = open, text = text, onDismiss = { open = false })
    }
}

/** 有界水波纹的点击（胶囊/按钮的按压反馈；之前关掉 ripple 是「网页感」的来源之一） */
@Composable
fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return this.clickable(interactionSource = source, indication = ripple(), onClick = onClick)
}

/** 胶囊芯片：高 44dp；未选中 = 表面色 + 发丝线，选中 = 金色实心，soft = 金色 14% 底金字 */
/** 胶囊文字放不下时怎么办：省略（默认）/ 折成多行（长标签）/ 保持完整宽度（短标签，让 FlowRow 把它挪到下一行而不是压扁） */
enum class YsPillFit { Ellipsis, Wrap, Keep }

@Composable
fun YsPill(text: String, selected: Boolean, onClick: () -> Unit, icon: ImageVector? = null, enabled: Boolean = true, modifier: Modifier = Modifier, soft: Boolean = false, fit: YsPillFit = YsPillFit.Ellipsis) {
    // Keep：先量完整宽度再决定放不放得下（FlowRow 默认把放不下的那枚压在行尾省略）
    val keepModifier = if (fit == YsPillFit.Keep) Modifier.width(IntrinsicSize.Max) else Modifier
    val cs = MaterialTheme.colorScheme
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        // Wrap 允许文字换到 2–3 行，高度必须跟着长（固定 44dp 时第二行会压到下一枚胶囊上）
        modifier = modifier.then(keepModifier).let { if (fit == YsPillFit.Wrap) it.heightIn(min = 44.dp) else it.height(44.dp) },
        shape = YsShape.Pill,
        leadingIcon = icon?.let { { Icon(it, contentDescription = null, modifier = Modifier.size(16.dp)) } },
        label = { Text(text, style = MaterialTheme.typography.bodyMedium.let { if (selected) it.copy(fontWeight = FontWeight.SemiBold) else it }, maxLines = if (fit == YsPillFit.Wrap) 3 else 1, overflow = if (fit == YsPillFit.Wrap) TextOverflow.Clip else TextOverflow.Ellipsis) },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = if (soft) GoldPrimary.copy(alpha = 0.14f) else cs.surface,
            labelColor = if (soft) GoldPrimary else cs.onSurface,
            selectedContainerColor = cs.primary,
            selectedLabelColor = cs.onPrimary,
            selectedLeadingIconColor = cs.onPrimary,
            iconColor = if (soft) GoldPrimary else cs.onSurface,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled, selected = selected,
            borderColor = if (soft) Color.Transparent else LineSubtle,
            selectedBorderColor = Color.Transparent,
        ),
    )
}

/** 状态胶囊：26dp 高 12sp 粗体；live = 金色 14% 底 + 烛光点，idle = surface-2 底灰字 */
@Composable
fun YsStatusPill(text: String, live: Boolean, modifier: Modifier = Modifier) {
    val dot = Color(0xFFE8B86B)
    Row(
        modifier.clip(YsShape.Pill).background(if (live) GoldPrimary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (live) Box(Modifier.size(6.dp).shadow(8.dp, CircleShape, ambientColor = dot, spotColor = dot).background(dot, CircleShape))
        if (live) Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.7.sp, fontSize = 12.sp),
            color = if (live) GoldPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 入口格子：两列网格里的横向格子（36dp 金色 14% 圆角底图标 + 名称），用于「更多」根页 */
@Composable
fun YsEntryTile(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 76.dp),
        shape = YsShape.Card,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, LineSubtle),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(YsShape.Tile).background(GoldPrimary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(8.dp))
            // 大字号 1.3× 时「AI 创作室」「主播知识库」会被截成「AI 创…」：允许两行（第六轮大字号走查）
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 列表容器：卡片外观 + 18dp 左右 / 4dp 上下内边距，行与行之间发丝分隔线 */
@Composable
fun YsRows(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = YsShape.Card, color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, LineSubtle)) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp), content = content)
    }
}

/**
 * 列表行：≥64dp；左侧 40dp 圆角图标底（surface-2）+ 金色图标，中间标题/说明，右侧值 / 箭头 / 自定义尾部。
 * [onClick] 为空时不可点，也不画箭头。
 */
@Composable
fun YsRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    showChevron: Boolean = onClick != null,
    trailing: (@Composable () -> Unit)? = null,
    help: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    // 窄屏 / 大字号（1.3× 360dp）下标题列只剩 130dp，「本地 MOSS-TTS-Nano」会在 Na|no 处断词：
    // 右侧状态字改到副标题下面单独一行，把宽度让给标题（第十四轮）
    val narrow = (LocalConfiguration.current.screenWidthDp - 170) / LocalDensity.current.fontScale < 160
    // 小窗 / 分屏（≈220dp）下卡片内只有 144dp：标题旁的「?」与尾部箭头会把「AI 写成节目稿」挤成竖排，
    // 这时「?」挪到标题下面、箭头不画（第二十一轮）
    val tight = (LocalConfiguration.current.screenWidthDp - 170) / LocalDensity.current.fontScale < 100
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp)
            .then(if (onClick != null) Modifier.clickableNoRipple(enabled, onClick) else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            YsHelpTitle(title, if (tight) null else help, MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, lineHeight = 22.sp), cs.onSurface.copy(alpha = if (enabled) 1f else 0.5f))
            if (help != null && tight) YsHelpTip(help)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp), color = cs.onSurfaceVariant)
            if (value != null && narrow) Text(value, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
        if (value != null && !narrow) { Spacer(Modifier.width(8.dp)); Text(value, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant) }
        if (trailing != null) { Spacer(Modifier.width(8.dp)); trailing() }
        if (showChevron && !tight) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp)) }
    }
}

@Composable
/** 点按用系统水波纹（原生 App 的触感反馈；之前无涟漪是「网页感」的来源之一） */
private fun Modifier.clickableNoRipple(enabled: Boolean, onClick: () -> Unit): Modifier = this.clickable(enabled = enabled, onClick = onClick)

/** 主按钮：48dp 金色胶囊、墨字 */
@Composable
fun YsPrimaryButton(text: String, onClick: () -> Unit, enabled: Boolean = true, icon: ImageVector? = null, modifier: Modifier = Modifier, fill: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(48.dp).then(if (fill) Modifier.fillMaxWidth() else Modifier),
        shape = YsShape.Pill,
        contentPadding = PaddingValues(horizontal = 18.dp),
        colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = GoldInk),
    ) {
        if (icon != null) { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 幽灵按钮：48dp 透明底 + 白 18% 描边、墨白字；danger = 红描边红字（重置全部数据这类不可逆操作，设计稿 data.html 的红描边） */
@Composable
fun YsSecondaryButton(text: String, onClick: () -> Unit, enabled: Boolean = true, icon: ImageVector? = null, modifier: Modifier = Modifier, fill: Boolean = false, danger: Boolean = false) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(48.dp).then(if (fill) Modifier.fillMaxWidth() else Modifier),
        shape = YsShape.Pill,
        contentPadding = PaddingValues(horizontal = 18.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) Danger else MaterialTheme.colorScheme.onSurface),
        border = BorderStroke(1.dp, if (danger) Danger.copy(alpha = 0.75f) else Color(0x2EFFFFFF)),
    ) {
        if (icon != null) { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 两个并排按钮（方案卡 / 备份卡 / 遥控地址卡）：卡片里放不下两个就上下叠成整行，不让文字省略成「使用并…」 */
@Composable
fun YsButtonRow(left: @Composable (Modifier) -> Unit, right: @Composable (Modifier) -> Unit, spacing: Dp = 10.dp, minEach: Dp = 150.dp) {
    // 卡片左右各 20dp 页边距 + 18dp 内边距；窄屏（360dp）或大字号时两个按钮各分不到 minEach 就叠放
    val widthDp = LocalConfiguration.current.screenWidthDp
    val fontScale = LocalDensity.current.fontScale
    val available = (widthDp - 76) / fontScale
    if (available >= (minEach * 2 + spacing).value) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) { left(Modifier.weight(1f)); right(Modifier.weight(1f)) }
    else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) { left(Modifier.fillMaxWidth()); right(Modifier.fillMaxWidth()) }
}

/** 小图标按钮：48dp 触控区、20dp 图标（卡片右上角的复制/删除等） */
@Composable
fun YsIconButton(icon: ImageVector, contentDescription: String?, onClick: () -> Unit, tint: Color = MaterialTheme.colorScheme.onSurface, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(20.dp))
    }
}

/** 金色开关（.switch 48×28：开 = 金 30% 轨道 + 金滑块；关 = surface-2 轨道 + 灰滑块） */
@Composable
fun YsSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, enabled: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    Switch(
        checked = checked, onCheckedChange = onCheckedChange, enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = GoldPrimary, checkedTrackColor = GoldPrimary.copy(alpha = 0.3f).compositeOverSurface(cs.surface),
            uncheckedThumbColor = cs.onSurfaceVariant, uncheckedTrackColor = cs.surfaceVariant, uncheckedBorderColor = LineSubtle,
        ),
    )
}

/** 开关行：左标题 + 说明，右开关（开 = 金色） */
@Composable
fun YsSwitchRow(title: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier, help: String? = null) {
    val cs = MaterialTheme.colorScheme
    // 整行可点（原生开关行习惯），语义挂在行上；开关本体只负责画，免得读屏读出两个可点目标
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            YsHelpTitle(title, help, MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), cs.onSurface.copy(alpha = if (enabled) 1f else 0.5f))
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        YsSwitch(checked, null, enabled)
    }
}

private fun Color.compositeOverSurface(surface: Color): Color =
    Color(
        red = red * alpha + surface.red * (1 - alpha), green = green * alpha + surface.green * (1 - alpha),
        blue = blue * alpha + surface.blue * (1 - alpha), alpha = 1f,
    )

/** 滑杆行：44dp 宽标签 + 3dp 轨道（金色进度、墨白 18dp 滑块）+ 44dp 右对齐百分比 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun YsSliderRow(icon: ImageVector?, label: String, value: Float, onChange: (Float) -> Unit, onChangeFinished: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.widthIn(min = 44.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(12.dp))
        androidx.compose.material3.Slider(
            value = value, onValueChange = onChange, onValueChangeFinished = onChangeFinished, modifier = Modifier.weight(1f).height(44.dp).semantics { contentDescription = label },
            thumb = { Box(Modifier.size(18.dp).shadow(3.dp, CircleShape).background(cs.onSurface, CircleShape)) },
            track = { state ->
                val fraction = if (state.valueRange.endInclusive > state.valueRange.start) ((state.value - state.valueRange.start) / (state.valueRange.endInclusive - state.valueRange.start)) else 0f
                Box(
                    Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(cs.surfaceVariant)
                        .drawBehind { drawRect(GoldPrimary, size = size.copy(width = size.width * fraction)) },
                )
            },
        )
        Spacer(Modifier.width(12.dp))
        Text((value * 100).toInt().toString() + "%", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.widthIn(min = 44.dp), textAlign = TextAlign.End)
    }
}

/** InField 的可见标签同时作为框内 YsField 的读屏名称（框本身没有 label / placeholder 时用） */
val LocalYsFieldDesc = androidx.compose.runtime.compositionLocalOf<String?> { null }

/** 胶囊输入框：48dp、夜色底、发丝线，聚焦时金色描边；单行框键盘右下角默认「下一项」，最后一项收键盘 */
@Composable
fun YsField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, enabled: Boolean = true, singleLine: Boolean = true, maxLines: Int = 1, trailing: (@Composable () -> Unit)? = null, label: String? = null, password: Boolean = false, keyboardType: KeyboardType = KeyboardType.Text, onSubmit: (() -> Unit)? = null) {
    // 聚焦时描边转金：只有光标不够，深色底上用户看不出在填哪一格
    var focused by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val shape = if (singleLine) YsShape.Pill else YsShape.Card
    val fieldName = label ?: LocalYsFieldDesc.current ?: placeholder.takeIf { it.isNotBlank() }
    Column(modifier.fillMaxWidth()) {
    if (label != null) {
        Text(label, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp), color = cs.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
    }
    BasicTextField(
        value = value, onValueChange = onValueChange, enabled = enabled, singleLine = singleLine, maxLines = maxLines,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
        cursorBrush = SolidColor(GoldPrimary),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        // 单行框默认「下一项」：表单里不用手点下一个框；给了 onSubmit 的（指令栏 / 密码）才是「完成」；多行保留换行
        keyboardOptions = KeyboardOptions(
            keyboardType = if (password) KeyboardType.Password else keyboardType,
            imeAction = if (!singleLine) ImeAction.Default else if (onSubmit != null) ImeAction.Done else ImeAction.Next,
        ),
        // 单行框给了 onSubmit（如首页指令栏）：键盘右下角的键就是「发送」，不必再去点按钮
        keyboardActions = KeyboardActions(
            onNext = { if (!focus.moveFocus(FocusDirection.Down)) focus.clearFocus() },
            onDone = { if (onSubmit != null && value.isNotBlank()) onSubmit(); focus.clearFocus() },
        ),
        // modifier 已交给外层 Column（调用方的 weight 生效在这里）；输入框自己只填满，否则 weight 在 Column 里第二次生效把输入框压成 0 高
        // 读屏：标签 > InField 的标签 > 占位文字作为名称，密码框标成密码（uiautomator 也据此打码）
        modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { fieldName?.let { contentDescription = it }; if (password) password() },
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).clip(shape).background(cs.background).border(1.dp, if (focused) GoldPrimary else LineSubtle, shape)
                    .padding(horizontal = 18.dp, vertical = if (singleLine) 0.dp else 14.dp),
                contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                        inner()
                    }
                    if (trailing != null) { Spacer(Modifier.width(10.dp)); trailing() }
                }
            }
        },
    )
    }
}

/**
 * 表单对话框统一传 `properties = YsDialogProps` + `modifier = Modifier.imePadding()`：默认 Dialog 窗口不为软键盘让位，
 * 键盘弹出时「取消 / 保存」会被盖住（2026-12-24 模拟器实测，知识库「AI 快速添加」首当其冲），这样整张对话框抬到键盘上方、内容自己滚。
 */
val YsDialogProps = DialogProperties(decorFitsSystemWindows = false)

/** 危险操作确认框（删除 / 清空 / 彻底删）：标题 + 说明 + 红色确认键；各页面的破坏性操作统一走它，不再裸删 */
@Composable
fun YsConfirmDialog(title: String, text: String, confirmLabel: String = "删除", danger: Boolean = true, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextAction(confirmLabel, onClick = onConfirm, danger = danger) },
        dismissButton = { TextAction("取消", onClick = onDismiss, color = MaterialTheme.colorScheme.onSurfaceVariant) },
    )
}

/** 空态：宋体标题 + 说明，居中，上下 36dp */
@Composable
fun YsEmpty(text: String, modifier: Modifier = Modifier, title: String? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (title != null) Text(title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.8.sp), color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
        if (title != null) Spacer(Modifier.height(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/** 引导空态：卡片 + 宋体标题 + 一句说明 + 最多两个动作。列表为空时不止给一句话，要把「下一步」直接放在手里
 *  （约定 13：有 AI 一键入口的地方，空态里就要给那个按钮） */
@Composable
fun YsEmptyGuide(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Pair<String, () -> Unit>? = null,
    secondary: Pair<String, () -> Unit>? = null,
) {
    YsCard(modifier) {
        if (icon != null) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(GoldPrimary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.height(12.dp))
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (primary != null || secondary != null) {
            Spacer(Modifier.height(14.dp))
            YsButtonRow(
                left = { m -> secondary?.let { (l, c) -> YsSecondaryButton(l, c, modifier = m, fill = true) } },
                right = { m -> primary?.let { (l, c) -> YsPrimaryButton(l, c, modifier = m) } },
            )
        }
    }
}

/** 根页底部导航的四个标签 */
enum class RootTab(val label: String) {
    Home("陪伴"), Plans("方案"), Materials("素材"), More("更多")
}

/** 底部标签栏：乌木表面 96%、顶部发丝线、无指示胶囊；选中金色 */
@Composable
fun YsNavigationBar(selected: RootTab, onSelect: (RootTab) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val pick: (RootTab) -> Unit = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelect(it) }
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = GoldPrimary,
        selectedTextColor = GoldPrimary,
        unselectedIconColor = cs.onSurfaceVariant,
        unselectedTextColor = cs.onSurfaceVariant,
        indicatorColor = GoldPrimary.copy(alpha = 0.14f),
    )
    NavigationBar(
        containerColor = cs.surface, tonalElevation = 0.dp,
        modifier = Modifier.drawBehind { drawLine(LineSubtle, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) },
    ) {
        NavigationBarItem(selected == RootTab.Home, { pick(RootTab.Home) }, icon = { Icon(Icons.Rounded.PlayCircle, null, modifier = Modifier.size(24.dp)) }, label = { Text(RootTab.Home.label, style = MaterialTheme.typography.labelSmall) }, colors = itemColors)
        NavigationBarItem(selected == RootTab.Plans, { pick(RootTab.Plans) }, icon = { Icon(Icons.Rounded.Layers, null, modifier = Modifier.size(24.dp)) }, label = { Text(RootTab.Plans.label, style = MaterialTheme.typography.labelSmall) }, colors = itemColors)
        NavigationBarItem(selected == RootTab.Materials, { pick(RootTab.Materials) }, icon = { Icon(Icons.AutoMirrored.Rounded.MenuBook, null, modifier = Modifier.size(24.dp)) }, label = { Text(RootTab.Materials.label, style = MaterialTheme.typography.labelSmall) }, colors = itemColors)
        NavigationBarItem(selected == RootTab.More, { pick(RootTab.More) }, icon = { Icon(Icons.Rounded.Apps, null, modifier = Modifier.size(24.dp)) }, label = { Text(RootTab.More.label, style = MaterialTheme.typography.labelSmall) }, colors = itemColors)
    }
}

/** 云端模型统一等待态：只要有调用在进行就显示「AI 正在…」，让用户知道 App 没有卡死；点一下展开说明 */
@Composable
fun YsAiWorking(modifier: Modifier = Modifier, horizontalPadding: Dp = 28.dp) {
    val ops by AiActivity.ops.collectAsState()
    if (ops.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(350); tick++ } }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ops.size) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    var expanded by remember { mutableStateOf(false) }
    val sec = ((now - ops.minOf { it.startedAt }) / 1000).coerceAtLeast(0)
    val text = if (ops.size == 1) "AI 正在" + AiActivity.label(ops.first().purpose) + " · " + sec + " 秒" else "AI 正在处理 " + ops.size + " 项任务 · " + sec + " 秒"
    Surface(
        modifier.fillMaxWidth().padding(horizontal = horizontalPadding).clickableNoRipple { expanded = !expanded },
        shape = YsShape.Pill, color = cs.surface, border = BorderStroke(1.dp, GoldPrimary.copy(alpha = 0.5f)), shadowElevation = 10.dp,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (i in 0 until 3) {
                    Box(Modifier.size(5.dp).background(GoldPrimary.copy(alpha = if ((tick + i) % 3 == 0) 1f else 0.3f), CircleShape))
                    if (i < 2) Spacer(Modifier.width(4.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(text, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 1)
            }
            if (expanded) Text("云端模型通常需要 20–90 秒，可以先去做别的；完成或失败都会提示。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}

/**
 * AI 未配置的统一提示（2026-12-21 闭环审计 A1）：
 * 任何 AI 入口（方案一句话/重排、栏目补全/AI 写稿、素材写成节目稿、知识库起草）在未配置 AI 时都弹它，
 * 由 MainActivity 根部根据 [com.yousheng.live.engine.ai.AiMissingPrompt] 显示，一步直达「AI 设置」。
 */
@Composable
fun YsAiMissingDialog(onDismiss: () -> Unit, onOpenAiSettings: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("还没配置 AI 服务", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface) },
        text = { Text("AI 生成需要先在「AI 设置」里选服务商、填 API Key 并测试连接。配好后再回来试。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        confirmButton = { TextAction("去 AI 设置", onClick = onOpenAiSettings) },
        dismissButton = { TextAction("取消", onClick = onDismiss, color = MaterialTheme.colorScheme.onSurfaceVariant) },
    )
}


/** 内联状态横幅的语气：错误红卡、成功金绿卡、进行中（带小转圈）、普通说明 */
enum class YsBannerTone { Error, Success, Progress, Info }

/**
 * 页面/弹层内的结果与错误反馈卡（对齐 CloneSheet 红卡：有色描边浅底 + 正文，可选右侧动作或「收起」）。
 * 失败原因直接写在触发按钮旁边的卡片里，不再藏进用户看不到的角落，也不弹两次全局 snackbar。
 */
@Composable
fun YsInlineBanner(
    text: String,
    tone: YsBannerTone,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val accent = when (tone) {
        YsBannerTone.Error -> Danger
        YsBannerTone.Success -> cs.primary
        YsBannerTone.Progress -> cs.primary
        YsBannerTone.Info -> cs.onSurfaceVariant
    }
    Row(
        modifier = modifier.fillMaxWidth()
            .clip(YsShape.Card)
            .background(accent.copy(alpha = if (tone == YsBannerTone.Info) 0.06f else 0.09f))
            .border(1.dp, accent.copy(alpha = 0.36f), YsShape.Card)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (tone == YsBannerTone.Progress) {
            androidx.compose.material3.CircularProgressIndicator(color = accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        } else if (tone == YsBannerTone.Success) {
            androidx.compose.material3.Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (tone == YsBannerTone.Info) cs.onSurface else accent,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) TextAction(actionLabel, onClick = onAction)
        if (onDismiss != null) {
            androidx.compose.material3.IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "收起提示", tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
            }
        }
    }
}
