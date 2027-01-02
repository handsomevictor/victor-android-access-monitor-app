package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.chart.TrafficSplit
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureSamples
import io.github.handsomevictor.accessmonitor.ui.charts.ChartInitial
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSelection
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 详情页的截图。图标是占位块（截图里不加载真的图标）。例子里的名字、时间和数字都是编的。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class AppDetailScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val zone = TimeZone.getDefault()

    // 时间按时区显示: 固定成 UTC，换一台电脑截出来的图才一样。
    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    /**
     * 展开的样子不靠点击来拍: 点过的那一行会带着按压的底色，而且全部测试一起跑和单独跑时拍出来不一样
     * （等 2 秒、清掉焦点都没用，原因没有查清）。所以直接告诉页面一开始展开哪些。
     *
     * @param initial 一开始展开哪些。
     * @param scrollTo 拍之前滚到写着这些字的那一项。
     * @param top 滚到那一项以后，把写着这些字的那一行挪到顶栏的下沿。展开的提示比一屏还长时，用它拍上半截。
     */
    private fun capture(
        name: String,
        dark: Boolean,
        state: AppDetailUiState = DetailSamples.state(),
        initial: DetailExpansion = DetailExpansion(),
        scrollTo: String? = null,
        top: String? = null,
    ) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                AppDetailScreen(state = state, actions = DetailActions(), initial = initial)
            }
        }
        val list = composeRule.onNode(hasScrollToNodeAction())
        if (scrollTo != null) list.performScrollToNode(hasText(scrollTo, substring = true))
        if (top != null) {
            val bar = composeRule.onNodeWithTag(TestTags.TOP_BAR).fetchSemanticsNode().boundsInRoot.bottom
            val line = composeRule.onNode(hasText(top)).fetchSemanticsNode().positionInRoot.y
            list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> val _ = scroll(0f, line - bar - GAP_BELOW_BAR) }
        }
        composeRule.captureScreen(name)
    }

    /**
     * 拍一个分区: 把它的标题滚到顶栏的下沿。
     *
     * 列表是铺到顶栏下面的，"滚到看得见"只管标题在不在列表的范围里，可能正好被顶栏盖住，所以滚到以后再挪一下。
     *
     * @param heading 分区的标题。
     */
    private fun section(
        name: String,
        dark: Boolean,
        heading: String,
        state: AppDetailUiState = DetailSamples.state(),
        initial: DetailExpansion = DetailExpansion(),
    ) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                AppDetailScreen(state = state, actions = DetailActions(), initial = initial)
            }
        }
        val list = composeRule.onNode(hasScrollToNodeAction())
        // 先用手指划一下: 大标题是跟着手指的滑动收起来的，直接跳到某一项它不会收。
        list.performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.3f) }
        composeRule.waitForIdle()
        list.performScrollToNode(hasText(heading))
        val bar = composeRule.onNodeWithTag(TestTags.TOP_BAR).fetchSemanticsNode().boundsInRoot.bottom
        val top = composeRule.onNode(hasText(heading)).fetchSemanticsNode().boundsInRoot.top
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> val _ = scroll(0f, top - bar - GAP_BELOW_BAR) }
        composeRule.captureScreen(name)
    }

    private companion object {
        /** 标题和顶栏之间留的空（像素）。 */
        const val GAP_BELOW_BAR = 40f
    }

    @Test
    fun top_light_en() = capture("detail_top_light_en", dark = false)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun top_dark_zh() = capture("detail_top_dark_zh", dark = true)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun top_light_zh_font200() = capture("detail_top_light_zh_font200", dark = false)

    @Test
    fun finding_open_dark_en() = capture(
        "detail_finding_open_dark_en",
        dark = true,
        initial = DetailExpansion(findings = setOf(RuleId.R19)),
        scrollTo = "I trust this",
    )

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun finding_open_light_zh_font200() = capture(
        "detail_finding_open_light_zh_font200",
        dark = false,
        initial = DetailExpansion(findings = setOf(RuleId.R19)),
        scrollTo = "我信任",
    )

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun finding_open_light_zh() = capture(
        "detail_finding_open_light_zh",
        dark = false,
        initial = DetailExpansion(findings = setOf(RuleId.R19)),
        scrollTo = "我信任",
    )

    // 字体放大以后展开的提示比一屏长，分两张拍。上半截: 级别的解释、这是什么意思、你可以怎么做。
    @Test
    @Config(fontScale = 2.0f)
    fun finding_open_light_en_font200() = capture(
        "detail_finding_open_light_en_font200",
        dark = false,
        initial = DetailExpansion(findings = setOf(RuleId.R19)),
        scrollTo = "I trust this",
        top = "Permission is off, yet access was recorded",
    )

    // 下半截: 依据、去系统设置的按钮、"我信任"的开关。
    @Test
    @Config(fontScale = 2.0f)
    fun finding_open_lower_light_en_font200() = capture(
        "detail_finding_open_lower_light_en_font200",
        dark = false,
        initial = DetailExpansion(findings = setOf(RuleId.R19)),
        scrollTo = "I trust this",
    )

    @Test
    fun permissions_light_en() = capture("detail_permissions_light_en", dark = false, scrollTo = "Read contacts")

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun permissions_dark_zh() = capture("detail_permissions_dark_zh", dark = true, scrollTo = "读取通讯录")

    @Test
    @Config(fontScale = 2.0f)
    fun permissions_dark_en_font200() = capture("detail_permissions_dark_en_font200", dark = true, scrollTo = "Not granted (seen off since")

    /** "这些状态是什么意思"点开以后: 四句在权限标题的下面。 */
    @Test
    fun statuses_open_light_en() = capture(
        "detail_statuses_open_light_en",
        dark = false,
        initial = DetailExpansion(statuses = true),
        scrollTo = "Only while in use: Android lets",
    )

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun statuses_open_dark_zh_font200() = capture(
        "detail_statuses_open_dark_zh_font200",
        dark = true,
        initial = DetailExpansion(statuses = true),
        scrollTo = "仅使用期间：",
    )

    /** 权限关着却有访问时间、又没有对应的提示，访问在看到它关着之前: 相机那一行说可能是权限还开着时用的。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun denied_access_light_zh() = capture(
        "detail_denied_access_light_zh",
        dark = false,
        state = DetailSamples.state(findings = emptyList(), deniedSince = DetailSamples.deniedSinceRecently),
        scrollTo = "关着却有访问时间",
    )

    @Test
    @Config(fontScale = 2.0f)
    fun denied_access_dark_en_font200() = capture(
        "detail_denied_access_dark_en_font200",
        dark = true,
        state = DetailSamples.state(findings = emptyList(), deniedSince = DetailSamples.deniedSinceRecently),
        scrollTo = "Off, yet a use is on record",
    )

    /** 同样没有对应的提示，但访问在看到它关着之后: 不说"关掉之前用的"，说没有把握、所以没列进提示。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun denied_access_later_dark_zh() = capture(
        "detail_denied_access_later_dark_zh",
        dark = true,
        state = DetailSamples.state(findings = emptyList()),
        scrollTo = "有访问晚于看到它关着的时间",
    )

    @Test
    @Config(fontScale = 2.0f)
    fun denied_access_later_light_en_font200() = capture(
        "detail_denied_access_later_light_en_font200",
        dark = false,
        state = DetailSamples.state(findings = emptyList()),
        scrollTo = "A use here is later than",
    )

    /** 读不到流量或使用时长: 摘要里多一句。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun usage_unreadable_dark_zh() = capture(
        "detail_usage_unreadable_dark_zh",
        dark = true,
        state = DetailSamples.state(findings = emptyList(), usageUnreadable = true),
    )

    @Test
    fun technical_light_en() = capture(
        "detail_technical_light_en",
        dark = false,
        initial = DetailExpansion(rest = true, technical = true),
        scrollTo = "Open in system settings",
    )

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun technical_dark_zh() = capture(
        "detail_technical_dark_zh",
        dark = true,
        initial = DetailExpansion(technical = true),
        scrollTo = "在系统设置中打开",
    )

    @Test
    fun unreadable_light_en() = capture(
        "detail_unreadable_light_en",
        dark = false,
        state = DetailSamples.state(
            findings = emptyList(),
            ops = null,
            accessUnreadable = Reading.Reason.NOT_GRANTED,
            special = listOf(SpecialAccessType.OVERLAY),
            specialUnreadable = listOf(SpecialUnreadableUi(SpecialAccessType.ACCESSIBILITY, Reading.Reason.UNSUPPORTED)),
            components = ComponentsUi.Unreadable(Reading.Reason.FAILED),
        ),
        scrollTo = "Can't read recent access",
    )

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun unreadable_dark_zh() = capture(
        "detail_unreadable_dark_zh",
        dark = true,
        state = DetailSamples.state(
            findings = emptyList(),
            ops = null,
            accessUnreadable = Reading.Reason.NOT_GRANTED,
            special = emptyList(),
            specialUnreadable = listOf(SpecialUnreadableUi(SpecialAccessType.ACCESSIBILITY, Reading.Reason.UNSUPPORTED)),
            components = ComponentsUi.Unreadable(Reading.Reason.FAILED),
        ),
        initial = DetailExpansion(technical = true),
        scrollTo = "在系统设置中打开",
    )

    @Test
    fun removed_light_en() = capture(
        "detail_removed_light_en",
        dark = false,
        state = DetailSamples.state(removedAt = DetailSamples.NOW - DetailSamples.DAY, findings = DetailSamples.findings.take(1)),
    )

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun missing_dark_zh() = capture0("detail_missing_dark_zh", dark = true, AppDetailUiState(packageName = "com.example.unknown", loading = false))

    // ---------------------------------------------------------------- 访问时间线、流量、使用时长

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun timeline_light_zh() = section("detail_timeline_light_zh", dark = false, heading = "访问时间线")

    @Test
    fun timeline_selected_dark_en() = section(
        "detail_timeline_selected_dark_en",
        dark = true,
        heading = "Access timeline",
        state = DetailSamples.state(timeline = SectionUi.Ready(DetailSamples.timelineUi(recordedSince = DetailSamples.NOW - 5 * DetailSamples.DAY))),
        initial = DetailExpansion(timeline = ChartInitial(selection = ChartSamples.LOCATION_FOREGROUND)),
    )

    @Test
    @Config(fontScale = 2.0f)
    fun timeline_light_en_font200() = section("detail_timeline_light_en_font200", dark = false, heading = "Access timeline")

    @Test
    fun traffic_dark_en() = section("detail_traffic_dark_en", dark = true, heading = "Data usage")

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun traffic_selected_light_zh() = section(
        "detail_traffic_selected_light_zh",
        dark = false,
        heading = "流量",
        state = DetailSamples.state(
            trafficSplit = TrafficSplit.NETWORK,
            traffic = SectionUi.Ready(DetailSamples.trafficUi(split = TrafficSplit.NETWORK, others = 2).copy(dayBoundary = ChartSamples.TODAY + 8 * ChartSamples.HOUR)),
        ),
        initial = DetailExpansion(traffic = ChartInitial(selection = ChartSelection(row = 0, time = ChartSamples.TODAY - 3 * ChartSamples.DAY))),
    )

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun traffic_dark_zh_font200() = section("detail_traffic_dark_zh_font200", dark = true, heading = "流量")

    @Test
    fun usage_light_en() = section("detail_usage_light_en", dark = false, heading = "Time in use")

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun usage_dark_zh() = section(
        "detail_usage_dark_zh",
        dark = true,
        heading = "使用时长",
        initial = DetailExpansion(usage = ChartInitial(selection = ChartSelection(row = 0, time = ChartSamples.TODAY - 2 * ChartSamples.DAY))),
    )

    /** 三样都没授权。 */
    private val notGranted = DetailSamples.state(
        ops = null,
        accessUnreadable = Reading.Reason.NOT_GRANTED,
        traffic = SectionUi.Unreadable(Reading.Reason.NOT_GRANTED),
        usage = SectionUi.Unreadable(Reading.Reason.NOT_GRANTED),
    )

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun charts_needs_grant_light_zh() = section("detail_charts_needs_grant_light_zh", dark = false, heading = "访问时间线", state = notGranted)

    @Test
    fun charts_needs_grant_dark_en() = section("detail_charts_needs_grant_dark_en", dark = true, heading = "Access timeline", state = notGranted)

    /** 都读得到，但是这段时间什么都没有。 */
    private val nothing = DetailSamples.state(
        timeline = SectionUi.Ready(TimelineUi(ChartSamples.timeline(events = emptyList()), null)),
        traffic = SectionUi.Ready(DetailSamples.trafficUi(usage = emptyList())),
        usage = SectionUi.Ready(DetailSamples.usageUi(list = emptyList())),
    )

    @Test
    fun charts_none_light_en() = section("detail_charts_none_light_en", dark = false, heading = "Access timeline", state = nothing)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun charts_none_dark_zh() = section("detail_charts_none_dark_zh", dark = true, heading = "访问时间线", state = nothing)

    @Test
    fun charts_unreadable_light_en() = section(
        "detail_charts_unreadable_light_en",
        dark = false,
        heading = "Access timeline",
        state = DetailSamples.state(
            timeline = SectionUi.Unreadable(Reading.Reason.UNSUPPORTED),
            traffic = SectionUi.Unreadable(Reading.Reason.FAILED),
            usage = SectionUi.Loading,
        ),
    )

    // ---------------------------------------------------------------- 连接记录（有抓包记录时）

    private val connected = DetailSamples.state().copy(connections = CaptureSamples.connections())

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun connections_light_zh() = section("detail_connections_light_zh", dark = false, heading = "连接记录", state = connected)

    @Test
    @Config(fontScale = 2.0f)
    fun connections_light_en_font200() = section("detail_connections_light_en_font200", dark = false, heading = "Connections", state = connected)

    /** 点了"查看全部"以后。 */
    @Test
    fun connections_all_dark_en() =
        section("detail_connections_all_dark_en", dark = true, heading = "Connections", state = connected, initial = DetailExpansion(connections = true))

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun connections_light_zh_font200() = section("detail_connections_light_zh_font200", dark = false, heading = "连接记录", state = connected)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun connections_dark_zh() = section("detail_connections_dark_zh", dark = true, heading = "连接记录", state = connected)

    /** 很长的域名和写全的 IPv6 地址: 看它们放不下一行时在哪里断开。 */
    @Test
    @Config(fontScale = 2.0f)
    fun connections_long_dark_en_font200() = section(
        "detail_connections_long_dark_en_font200",
        dark = true,
        heading = "Connections",
        state = DetailSamples.state().copy(connections = CaptureSamples.longConnections()),
    )

    /** 没有列表的状态（没有记录）: 直接拍。 */
    private fun capture0(name: String, dark: Boolean, state: AppDetailUiState) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { AppDetailScreen(state = state, actions = DetailActions()) }
        }
        composeRule.captureScreen(name)
    }
}
