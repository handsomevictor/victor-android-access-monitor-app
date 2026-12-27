package io.github.handsomevictor.accessmonitor.ui.overview

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.overview.TrafficRange
import io.github.handsomevictor.accessmonitor.ui.TestTags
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
 * 总览页的截图。图标是占位块（截图里不加载真的图标）。例子里的名字和数字都是编的。
 *
 * 页面比一屏长: `cards` 拍的是最上面（状态和"需要关注"），`lower` 拍的是滚到下面以后（流量和最近变化）。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class OverviewScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val zone = TimeZone.getDefault()

    // 时间按时区显示: 固定成 UTC，换一台电脑截出来的图才一样。
    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    /** @param scrollTo 拍之前先把写着这段字的那一项滚到最上面。 */
    private fun capture(name: String, dark: Boolean, state: OverviewUiState, scrollTo: String? = null) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { OverviewScreen(state = state, actions = OverviewActions()) }
        }
        if (scrollTo != null) composeRule.onNodeWithTag(TestTags.OVERVIEW_LIST).performScrollToNode(hasText(scrollTo, substring = true))
        composeRule.captureScreen(name)
    }

    /** 24 小时那一档，并且流量的记录比范围开始得晚；"需要关注"展开着。 */
    private val expanded = OverviewSamples.state(
        alerts = OverviewSamples.alerts,
        alertsExpanded = true,
        range = TrafficRange.DAY,
        trafficSince = (OverviewSamples.TODAY - 1) * 86_400_000L,
    )

    /** 访问记录因为别的原因读不到，应用列表也读不到，刷新失败。 */
    private val unreadable = OverviewSamples.state(
        alerts = emptyList(),
        alertCount = 0,
        appsUnreadable = Reading.Reason.FAILED,
        accessUnreadable = Reading.Reason.UNSUPPORTED,
        trafficUnreadable = Reading.Reason.FAILED,
        changes = emptyList(),
        refreshFailed = true,
    )

    // ---- 有数据: 最上面 ----

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun cards_light_zh() = capture("overview_cards_light_zh", dark = false, OverviewSamples.state())

    @Test
    @Config(fontScale = 2.0f)
    fun cards_dark_en_font200() = capture("overview_cards_dark_en_font200", dark = true, OverviewSamples.state())

    @Test
    fun cards_light_en() = capture("overview_cards_light_en", dark = false, OverviewSamples.state())

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun cards_dark_zh_font200() = capture("overview_cards_dark_zh_font200", dark = true, OverviewSamples.state())

    // ---- 有数据: 滚到下面 ----

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun lower_light_zh() = capture("overview_lower_light_zh", dark = false, OverviewSamples.state(), scrollTo = "后台流量前 5 名")

    @Test
    fun lower_dark_en() = capture("overview_lower_dark_en", dark = true, OverviewSamples.state(), scrollTo = "Top 5 by background data")

    @Test
    @Config(fontScale = 2.0f)
    fun lower_light_en_font200() = capture("overview_lower_light_en_font200", dark = false, OverviewSamples.state(), scrollTo = "Top 5 by background data")

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun lower_dark_zh_font200() = capture("overview_lower_dark_zh_font200", dark = true, OverviewSamples.state(), scrollTo = "后台流量前 5 名")

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun changes_light_zh() = capture("overview_changes_light_zh", dark = false, OverviewSamples.state(), scrollTo = "查看全部")

    @Test
    fun expanded_light_en() = capture("overview_expanded_light_en", dark = false, expanded, scrollTo = "Can see the list of installed apps")

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun daynote_dark_zh() = capture("overview_daynote_dark_zh", dark = true, expanded, scrollTo = "流量是按天记的")

    // ---- 缺授权 ----

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun grants_light_zh() = capture("overview_grants_light_zh", dark = false, OverviewSamples.noGrants)

    @Test
    fun grants_dark_en() = capture("overview_grants_dark_en", dark = true, OverviewSamples.noGrants)

    @Test
    @Config(fontScale = 2.0f)
    fun grants_light_en_font200() = capture("overview_grants_light_en_font200", dark = false, OverviewSamples.noGrants)

    // ---- 一切正常，没有提示 ----

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun clear_light_zh() = capture("overview_clear_light_zh", dark = false, OverviewSamples.allClear)

    @Test
    fun clear_dark_en() = capture("overview_clear_dark_en", dark = true, OverviewSamples.allClear)

    // ---- 读不到 ----

    @Test
    fun unreadable_light_en() = capture("overview_unreadable_light_en", dark = false, unreadable)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun unreadable_dark_zh() = capture("overview_unreadable_dark_zh", dark = true, unreadable)

    // ---- 还没检查过 ----

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun unchecked_light_zh() = capture("overview_unchecked_light_zh", dark = false, OverviewSamples.unchecked)

    @Test
    @Config(fontScale = 2.0f)
    fun unchecked_dark_en_font200() = capture("overview_unchecked_dark_en_font200", dark = true, OverviewSamples.unchecked)
}
