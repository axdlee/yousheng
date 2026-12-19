package com.yousheng.live.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val NightColorScheme = darkColorScheme(
    primary = GoldPrimary,
    onPrimary = GoldInk,
    primaryContainer = Color(0xFF2A241A),
    onPrimaryContainer = Color(0xFFE8D9B8),
    secondary = CandleAccent,
    onSecondary = GoldInk,
    secondaryContainer = Color(0xFF2A2217),
    onSecondaryContainer = Color(0xFFF0DDB8),
    tertiary = Color(0xFF8FB39A),
    onTertiary = Color(0xFF0E1511),
    tertiaryContainer = Color(0xFF1F2A24),
    onTertiaryContainer = Color(0xFFC8E0D0),
    background = NightBg,
    onBackground = InkText,
    surface = Surface,
    onSurface = InkText,
    surfaceVariant = Surface2,
    onSurfaceVariant = InkMuted,
    outline = Color(0xFF3A3A40),
    outlineVariant = Hairline,
    error = Danger,
    onError = Color(0xFF1A0E0C),
    errorContainer = Color(0xFF3A1F1C),
    onErrorContainer = Color(0xFFF3B7B2),
    surfaceDim = NightBg,
    surfaceBright = Color(0xFF2E2E32),
    surfaceContainerLowest = Color(0xFF0A0A0C),
    surfaceContainerLow = Color(0xFF141416),
    surfaceContainer = Surface,
    surfaceContainerHigh = Color(0xFF1F1F22),
    surfaceContainerHighest = Surface2,
    // Snackbar 等反向表面：深色设计里不要浅色块，用二级表面 + 墨白字 + 金色动作
    inverseSurface = Color(0xFF242428),
    inverseOnSurface = Color(0xFFF2EFE9),
    inversePrimary = Color(0xFFC9A86A),
)

/** 固定「深夜书斋」深色配色：不做日间切换，保证直播与夜间使用一致。 */
@Composable
fun YouShengTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NightColorScheme,
        typography = Typography,
        shapes = Shapes,
        content = content,
    )
}