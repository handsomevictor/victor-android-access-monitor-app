package io.github.handsomevictor.accessmonitor.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * App 的主题。所有页面都包在它里面。
 *
 * @param dynamicColor 用系统动态取色（Material You，跟着壁纸变）。关掉就用内置的蓝灰配色。
 *   截图测试里一律关掉，结果才稳定。
 */
@Composable
fun AccessMonitorTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val scheme = when {
        // minSdk 是 34，动态取色一定可用。
        dynamicColor && darkTheme -> dynamicDarkColorScheme(LocalContext.current)
        dynamicColor -> dynamicLightColorScheme(LocalContext.current)
        darkTheme -> DarkScheme
        else -> LightScheme
    }
    CompositionLocalProvider(
        LocalSeverityColors provides if (darkTheme) DarkSeverity else LightSeverity,
        LocalChartColors provides if (darkTheme) DarkChart else LightChart,
    ) {
        // 字体: 系统默认字体和 Material 3 自带的字号层级，不自定义零散字号。
        MaterialTheme(colorScheme = scheme, shapes = AppShapes, content = content)
    }
}

/** 圆角: 小标签 8dp，列表项分组 16dp，卡片 20dp。 */
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** 间距。基于 4dp 网格，页面里只用这几个值。 */
object Spacing {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp

    /** 页面左右边距。 */
    val page = 16.dp

    /** 可点击区域的最小边长。 */
    val touch = 48.dp
}

/** 主题里 Material 3 没有的那部分: 严重程度的颜色、图表的颜色、数字和等宽文字的样式。 */
object AppTheme {
    val severity: SeverityColors
        @Composable @ReadOnlyComposable
        get() = LocalSeverityColors.current

    val chart: ChartColors
        @Composable @ReadOnlyComposable
        get() = LocalChartColors.current
}

/** 数字（流量、时间、次数）: 每个数字一样宽，列表里右对齐时上下能对齐。 */
fun TextStyle.tabularNumbers(): TextStyle = copy(fontFeatureSettings = "tnum")

/** 包名、UID、签名: 等宽字体。 */
fun TextStyle.monospace(): TextStyle = copy(fontFamily = FontFamily.Monospace)
