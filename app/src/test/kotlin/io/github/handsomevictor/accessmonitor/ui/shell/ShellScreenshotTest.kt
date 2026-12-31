package io.github.handsomevictor.accessmonitor.ui.shell

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureActions
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureSamples
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureScreen
import io.github.handsomevictor.accessmonitor.ui.nav.Navigator
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewActions
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewSamples
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewScreen
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 外壳的截图: 底部导航、顶栏，里面是总览和还没做的抓包这两个标签页。
 * 总览自己各种状态的截图在 OverviewScreenshotTest，动态页的在 FeedScreenshotTest。
 *
 * 拍法和基准图的位置见 [captureScreen]。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ShellScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val zone = TimeZone.getDefault()

    // 总览上的时间按时区显示: 固定成 UTC，换一台电脑截出来的图才一样。
    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    /** @param capturing 正在抓包: 抓包页是正在抓的样子，底部的抓包标签上有小点。 */
    private fun capture(name: String, dark: Boolean, vararg stack: Route, capturing: Boolean = false) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                AppShell(
                    capturing = capturing,
                    capture = { CaptureScreen(state = if (capturing) CaptureSamples.running() else CaptureSamples.ready(), actions = CaptureActions()) },
                    navigator = Navigator(stack.toList()),
                    runSelfCheck = { error("截图里不进诊断页") },
                    overview = { OverviewScreen(state = OverviewSamples.state(), actions = OverviewActions()) },
                    apps = { error("应用页的截图在 AppsScreenshotTest") },
                    feed = { error("动态页的截图在 FeedScreenshotTest") },
                    detail = { _, _ -> error("详情页的截图在 AppDetailScreenshotTest") },
                    onboarding = { _, _ -> error("引导页的截图在 OnboardingScreenshotTest") },
                    settings = { error("设置页的截图在 SettingsScreenshotTest") },
                    trustList = { error("已信任的提示的截图在 SettingsScreenshotTest") },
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
    @Config(qualifiers = "+zh-rCN")
    fun capture_dark_zh() = capture("shell_capture_dark_zh", dark = true, Route.Overview, Route.Capture)

    // 下面四张把两个页面各自凑齐: 浅色、深色，中文和英文各有 100% 和 200% 字体。

    @Test
    @Config(fontScale = 2.0f)
    fun overview_light_en_font200() = capture("shell_overview_light_en_font200", dark = false, Route.Overview)

    @Test
    fun capture_light_en() = capture("shell_capture_light_en", dark = false, Route.Overview, Route.Capture)

    @Test
    @Config(fontScale = 2.0f)
    fun capture_dark_en_font200() = capture("shell_capture_dark_en_font200", dark = true, Route.Overview, Route.Capture)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun capture_light_zh_font200() = capture("shell_capture_light_zh_font200", dark = false, Route.Overview, Route.Capture)

    /** 正在抓包时: 抓包页是正在抓的样子，底部的抓包标签上有小点。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun capture_running_light_zh() = capture("shell_capture_running_light_zh", dark = false, Route.Overview, Route.Capture, capturing = true)

    /** 正在抓包时在别的页面上: 只有底部的小点说明抓包还开着。 */
    @Test
    fun capture_running_elsewhere_dark_en() = capture("shell_capture_running_elsewhere_dark_en", dark = true, Route.Overview, capturing = true)
}
