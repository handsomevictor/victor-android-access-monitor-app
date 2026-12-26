package io.github.handsomevictor.accessmonitor.ui.shell

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.ui.nav.Navigator
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 外壳的截图: 底部导航、顶栏、还没做的那几个标签页。
 *
 * 拍法和基准图的位置见 [captureScreen]。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ShellScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun capture(name: String, dark: Boolean, vararg stack: Route) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                AppShell(
                    navigator = Navigator(stack.toList()),
                    runSelfCheck = { error("截图里不进诊断页") },
                    apps = { error("应用页的截图在 AppsScreenshotTest") },
                    detail = { _, _ -> error("详情页的截图在 AppDetailScreenshotTest") },
                    onboarding = { _, _ -> error("引导页的截图在 OnboardingScreenshotTest") },
                    settings = { error("设置页的截图在 SettingsScreenshotTest") },
                    trustList = { error("信任列表的截图在 SettingsScreenshotTest") },
                )
            }
        }
        composeRule.captureScreen(name)
    }

    @Test
    fun overview_light_en() = capture("shell_overview_light_en", dark = false, Route.Overview)

    @Test
    fun overview_dark_en() = capture("shell_overview_dark_en", dark = true, Route.Overview)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun overview_light_zh() = capture("shell_overview_light_zh", dark = false, Route.Overview)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun overview_dark_zh_font200() = capture("shell_overview_dark_zh_font200", dark = true, Route.Overview)

    @Test
    @Config(fontScale = 2.0f)
    fun feed_light_en_font200() = capture("shell_feed_light_en_font200", dark = false, Route.Overview, Route.Feed)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun capture_dark_zh() = capture("shell_capture_dark_zh", dark = true, Route.Overview, Route.Capture)

    // 下面七张把三个页面各自凑齐: 浅色、深色，中文和英文各有 100% 和 200% 字体。

    @Test
    @Config(fontScale = 2.0f)
    fun overview_light_en_font200() = capture("shell_overview_light_en_font200", dark = false, Route.Overview)

    @Test
    fun feed_dark_en() = capture("shell_feed_dark_en", dark = true, Route.Overview, Route.Feed)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun feed_light_zh() = capture("shell_feed_light_zh", dark = false, Route.Overview, Route.Feed)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun feed_dark_zh_font200() = capture("shell_feed_dark_zh_font200", dark = true, Route.Overview, Route.Feed)

    @Test
    fun capture_light_en() = capture("shell_capture_light_en", dark = false, Route.Overview, Route.Capture)

    @Test
    @Config(fontScale = 2.0f)
    fun capture_dark_en_font200() = capture("shell_capture_dark_en_font200", dark = true, Route.Overview, Route.Capture)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun capture_light_zh_font200() = capture("shell_capture_light_zh_font200", dark = false, Route.Overview, Route.Capture)
}
