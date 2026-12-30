package io.github.handsomevictor.accessmonitor

import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.data.diag.CheckItem
import io.github.handsomevictor.accessmonitor.data.diag.JobStatus
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheckReport
import io.github.handsomevictor.accessmonitor.data.diag.StoreStatus
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import io.github.handsomevictor.accessmonitor.diagnostics.DiagnosticsScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 诊断页的截图测试和文字检查。数据是编的。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class DiagnosticsScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val report = SelfCheckReport(
        time = 0,
        sdk = 37,
        grants = Grants(appOpsStats = false, usageAccess = true, notifications = false),
        items = listOf(
            CheckItem(Sources.PACKAGES, null, 180, mapOf("apps" to 312L, "system" to 240L)),
            CheckItem(Sources.special(SpecialAccessType.ACCESSIBILITY), null, 40, mapOf("holders" to 2L)),
            CheckItem(Sources.special(SpecialAccessType.DEFAULT_DIALER), Reading.Unavailable(Reading.Reason.UNSUPPORTED), 0, emptyMap()),
            CheckItem(Sources.APP_OPS, Reading.Unavailable(Reading.Reason.NOT_GRANTED), 1, emptyMap()),
            CheckItem(Sources.NET, Reading.Unavailable(Reading.Reason.FAILED, "IllegalStateException"), 3, emptyMap()),
            CheckItem(Sources.USAGE, null, 25, mapOf("rows" to 0L)),
            CheckItem("something-new", null, 1, mapOf("rows" to 1L)),
        ),
        job = JobStatus(periodMs = 6 * 3_600_000L, requiresIdle = true, requiresBatteryNotLow = true, requiresCharging = false, persisted = true),
        store = StoreStatus(apps = 312, snapshots = 4, lastSnapshotTime = 0, lastSnapshotTrigger = "scheduled", findings = 3),
    )

    private fun capture(name: String, dark: Boolean, shown: SelfCheckReport? = report) {
        composeRule.setContent { AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { DiagnosticsScreen(shown) } }
        composeRule.captureScreen(name)
    }

    @Test
    fun light_en() = capture("diagnostics_light_en", dark = false)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun dark_zh() = capture("diagnostics_dark_zh", dark = true)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun light_zh_font200() = capture("diagnostics_light_zh_font200", dark = false)

    @Test
    fun running_light_en() = capture("diagnostics_running_light_en", dark = false, shown = null)

    @Test
    @Config(fontScale = 2.0f)
    fun dark_en_font200() = capture("diagnostics_dark_en_font200", dark = true)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `最近一次刷新用了多久 - 有这个数才写这一行`() {
        val timed = report.copy(store = report.store.copy(lastRefreshMs = 640))
        val shown = mutableStateOf(timed)
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { DiagnosticsScreen(shown.value) } }
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("最近一次刷新用时"))
        composeRule.onNodeWithText("640 毫秒").assertIsDisplayed()

        shown.value = report
        composeRule.onAllNodesWithText("最近一次刷新用时").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `读不到的项和读到的项一样列出来，并写明原因`() {
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { DiagnosticsScreen(report) } }
        composeRule.onNodeWithText("读得到 · 312 项 · 180 毫秒").assertIsDisplayed()
        composeRule.onNodeWithText("最近对敏感数据的访问").assertIsDisplayed()
        composeRule.onNodeWithText("读不到：没有授权").assertIsDisplayed()
        composeRule.onNodeWithText("读不到：这个系统不支持").assertIsDisplayed()
        composeRule.onNodeWithText("读不到：读取时出错 (IllegalStateException)").assertIsDisplayed()
        composeRule.onNodeWithText("读得到 · 0 项 · 25 毫秒").assertIsDisplayed()
    }

    @Test
    fun `左上角有返回箭头，点一下返回一次`() {
        var backs = 0
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { DiagnosticsScreen(report, onBack = { backs++ }) }
        }
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backs)
    }
}
