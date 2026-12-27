package io.github.handsomevictor.accessmonitor.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 内置配色的对比度: 文字和它的底色之间至少 4.5:1（WCAG AA，docs/DESIGN.md 的要求）。 */
class ThemeContrastTest {

    private fun contrast(a: Color, b: Color): Double {
        val (light, dark) = listOf(a.luminance().toDouble(), b.luminance().toDouble()).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun check(name: String, foreground: Color, background: Color, least: Double = 4.5) {
        val ratio = contrast(foreground, background)
        assertTrue("$name: 对比度 ${"%.2f".format(ratio)}，应该至少 $least", ratio >= least)
    }

    @Test
    fun `对比度的算法 - 黑白是 21 比 1，同色是 1 比 1`() {
        assertEquals(21.0, contrast(Color.Black, Color.White), 0.01)
        assertEquals(1.0, contrast(Color(0xFF426278), Color(0xFF426278)), 0.0001)
    }

    private fun schemePairs(scheme: ColorScheme): List<Triple<String, Color, Color>> {
        val surfaces = listOf(
            "surface" to scheme.surface,
            "surfaceContainerLow" to scheme.surfaceContainerLow,
            "surfaceContainer" to scheme.surfaceContainer,
            "surfaceContainerHigh" to scheme.surfaceContainerHigh,
            "surfaceContainerHighest" to scheme.surfaceContainerHighest,
        )
        return listOf(
            Triple("onPrimary / primary", scheme.onPrimary, scheme.primary),
            Triple("onPrimaryContainer / primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer),
            Triple("onSecondary / secondary", scheme.onSecondary, scheme.secondary),
            Triple("onSecondaryContainer / secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer),
            Triple("onTertiary / tertiary", scheme.onTertiary, scheme.tertiary),
            Triple("onTertiaryContainer / tertiaryContainer", scheme.onTertiaryContainer, scheme.tertiaryContainer),
            Triple("onError / error", scheme.onError, scheme.error),
            Triple("onErrorContainer / errorContainer", scheme.onErrorContainer, scheme.errorContainer),
            Triple("inverseOnSurface / inverseSurface", scheme.inverseOnSurface, scheme.inverseSurface),
        ) + surfaces.flatMap { (name, surface) ->
            // 正文、次要文字、强调色文字（分区标题、按钮）、错误文字都可能直接放在这些底色上。
            listOf(
                Triple("onSurface / $name", scheme.onSurface, surface),
                Triple("onSurfaceVariant / $name", scheme.onSurfaceVariant, surface),
                Triple("primary / $name", scheme.primary, surface),
                Triple("error / $name", scheme.error, surface),
            )
        }
    }

    @Test
    fun `内置浅色配色 - 每一对文字和底色都够清楚`() = schemePairs(LightScheme).forEach { (name, fg, bg) -> check("浅色 $name", fg, bg) }

    @Test
    fun `内置深色配色 - 每一对文字和底色都够清楚`() = schemePairs(DarkScheme).forEach { (name, fg, bg) -> check("深色 $name", fg, bg) }

    private fun severityPairs(colors: SeverityColors, scheme: ColorScheme, mode: String) {
        val tones = listOf("高" to colors.high, "中" to colors.medium, "低" to colors.low, "信息" to colors.info)
        for ((name, tone) in tones) {
            check("$mode $name: 标签里的字 / 标签底色", tone.onContainer, tone.container)
            // 图标和文字也会直接放在页面底色和列表分组的底色上。
            for (surface in listOf(scheme.surface, scheme.surfaceContainerLow, scheme.surfaceContainer, scheme.surfaceContainerHigh)) {
                check("$mode $name: 颜色 / 底色", tone.color, surface)
            }
        }
    }

    @Test
    fun `严重程度的颜色 - 浅色和深色下都够清楚`() {
        severityPairs(LightSeverity, LightScheme, "浅色")
        severityPairs(DarkSeverity, DarkScheme, "深色")
    }

    @Test
    fun `严重程度的四种颜色互不相同`() {
        for (colors in listOf(LightSeverity, DarkSeverity)) {
            val all = listOf(colors.high, colors.medium, colors.low, colors.info)
            assertEquals(4, all.map { it.color }.toSet().size)
            assertEquals(4, all.map { it.container }.toSet().size)
        }
    }

    @Test
    fun `图表的颜色 - 浅色和深色下和卡片底色、页面底色都分得清`() {
        // 图上的标记和柱是图形，不是文字: 至少 3:1（WCAG 对非文字内容的要求）。
        for ((mode, colors, scheme) in listOf(Triple("浅色", LightChart, LightScheme), Triple("深色", DarkChart, DarkScheme))) {
            val series = listOf("后台" to colors.background, "前台" to colors.foreground, "移动网络" to colors.mobile, "Wi-Fi" to colors.wifi)
            for ((name, color) in series) {
                for (surface in listOf(scheme.surface, scheme.surfaceContainerLow, scheme.surfaceContainerHighest)) {
                    check("$mode $name: 颜色 / 底色", color, surface, least = 3.0)
                }
            }
        }
    }

    @Test
    fun `图表的四种颜色互不相同`() {
        for (colors in listOf(LightChart, DarkChart)) {
            assertEquals(4, setOf(colors.background, colors.foreground, colors.mobile, colors.wifi).size)
        }
    }
}
