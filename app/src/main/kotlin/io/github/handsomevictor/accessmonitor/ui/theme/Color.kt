package io.github.handsomevictor.accessmonitor.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/*
 * 内置配色: 低饱和的蓝灰色。用户关掉系统动态取色时用它。
 *
 * 规则（docs/DESIGN.md）: 彩色只用于严重程度和图表；其他地方用中性色。页面里不写死色值，都从主题里拿。
 * 文字和它的底色之间的对比度至少 4.5:1，由 ThemeContrastTest 逐对检查。
 */

internal val LightScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF426278),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCFE5F5),
    onPrimaryContainer = Color(0xFF0A1E2B),
    inversePrimary = Color(0xFFAACBE4),
    secondary = Color(0xFF52616B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD6E4EF),
    onSecondaryContainer = Color(0xFF0F1D26),
    tertiary = Color(0xFF5F5B7A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE5DFFF),
    onTertiaryContainer = Color(0xFF1B1833),
    background = Color(0xFFF8F9FB),
    onBackground = Color(0xFF191C1E),
    surface = Color(0xFFF8F9FB),
    onSurface = Color(0xFF191C1E),
    surfaceVariant = Color(0xFFDDE3EA),
    onSurfaceVariant = Color(0xFF41484D),
    surfaceTint = Color(0xFF426278),
    inverseSurface = Color(0xFF2E3133),
    inverseOnSurface = Color(0xFFEFF1F3),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF71787E),
    outlineVariant = Color(0xFFC1C7CE),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF8F9FB),
    surfaceDim = Color(0xFFD8DADD),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F4F6),
    surfaceContainer = Color(0xFFECEEF1),
    surfaceContainerHigh = Color(0xFFE6E8EB),
    surfaceContainerHighest = Color(0xFFE1E3E5),
)

internal val DarkScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFAACBE4),
    onPrimary = Color(0xFF10344A),
    primaryContainer = Color(0xFF2A4A61),
    onPrimaryContainer = Color(0xFFCFE5F5),
    inversePrimary = Color(0xFF426278),
    secondary = Color(0xFFBAC8D3),
    onSecondary = Color(0xFF24323C),
    secondaryContainer = Color(0xFF3B4953),
    onSecondaryContainer = Color(0xFFD6E4EF),
    tertiary = Color(0xFFC9C3EA),
    onTertiary = Color(0xFF312D4A),
    tertiaryContainer = Color(0xFF474361),
    onTertiaryContainer = Color(0xFFE5DFFF),
    background = Color(0xFF111416),
    onBackground = Color(0xFFE1E3E5),
    surface = Color(0xFF111416),
    onSurface = Color(0xFFE1E3E5),
    surfaceVariant = Color(0xFF41484D),
    onSurfaceVariant = Color(0xFFC1C7CE),
    surfaceTint = Color(0xFFAACBE4),
    inverseSurface = Color(0xFFE1E3E5),
    inverseOnSurface = Color(0xFF2E3133),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8B9198),
    outlineVariant = Color(0xFF41484D),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF37393C),
    surfaceDim = Color(0xFF111416),
    surfaceContainerLowest = Color(0xFF0C0F10),
    surfaceContainerLow = Color(0xFF191C1E),
    surfaceContainer = Color(0xFF1D2022),
    surfaceContainerHigh = Color(0xFF272A2D),
    surfaceContainerHighest = Color(0xFF323537),
)

/** 一个严重程度用到的三种颜色。 */
@Immutable
data class SeverityTone(
    /** 图标和文字直接放在页面底色上时用。 */
    val color: Color,

    /** 小标签的底色。 */
    val container: Color,

    /** 小标签里的图标和文字。 */
    val onContainer: Color,
)

/**
 * 严重程度的语义色: 高是红，中是琥珀，低是蓝，信息是中性灰。
 *
 * 不跟着系统动态取色变: 红就是红，换了壁纸含义也不能变。
 * 界面不只靠颜色区分: 每个标记同时有图标和文字。
 */
@Immutable
data class SeverityColors(
    val high: SeverityTone,
    val medium: SeverityTone,
    val low: SeverityTone,
    val info: SeverityTone,
)

internal val LightSeverity = SeverityColors(
    high = SeverityTone(Color(0xFFB3261E), Color(0xFFF9DEDC), Color(0xFF601410)),
    medium = SeverityTone(Color(0xFF855000), Color(0xFFFFDDB3), Color(0xFF2B1700)),
    low = SeverityTone(Color(0xFF1F5FA8), Color(0xFFD5E3FF), Color(0xFF001B3D)),
    info = SeverityTone(Color(0xFF5C6166), Color(0xFFE1E3E5), Color(0xFF191C1E)),
)

internal val DarkSeverity = SeverityColors(
    high = SeverityTone(Color(0xFFF2B8B5), Color(0xFF8C1D18), Color(0xFFF9DEDC)),
    medium = SeverityTone(Color(0xFFFFB95C), Color(0xFF6A3F00), Color(0xFFFFDDB3)),
    low = SeverityTone(Color(0xFFA8C8FF), Color(0xFF1A4480), Color(0xFFD5E3FF)),
    info = SeverityTone(Color(0xFFC1C7CE), Color(0xFF3B4043), Color(0xFFE1E3E5)),
)

internal val LocalSeverityColors = staticCompositionLocalOf { LightSeverity }

/**
 * 图表里各个系列的颜色。图表只从这里取色，不在各处写色值。
 *
 * - 后台是紫，前台是青绿；移动网络是洋红，Wi-Fi 是蓝。每一对在常见的几种色觉缺陷下都分得开，
 *   深浅两套和卡片底色的对比都不低于 3:1（ThemeContrastTest 里核对）。
 * - 不跟着系统动态取色变: 同一个系列在哪张图里都是同一个颜色。
 * - 图表不只靠颜色区分: 每一对里一个画成实心，一个画成空心（见 ChartSeries）。
 */
@Immutable
data class ChartColors(
    val background: Color,
    val foreground: Color,
    val mobile: Color,
    val wifi: Color,
)

internal val LightChart = ChartColors(
    background = Color(0xFF7A4FB0),
    foreground = Color(0xFF00796B),
    mobile = Color(0xFFA8457C),
    wifi = Color(0xFF2F6DB0),
)

internal val DarkChart = ChartColors(
    background = Color(0xFFC9A9F5),
    foreground = Color(0xFF6FD3C3),
    mobile = Color(0xFFF0A6CF),
    wifi = Color(0xFF9CC4F5),
)

internal val LocalChartColors = staticCompositionLocalOf { LightChart }
