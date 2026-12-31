package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.chart.ChartRange
import io.github.handsomevictor.accessmonitor.core.chart.TrafficSplit
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.DAY
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.NOW
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 详情页的访问时间线、流量、使用时长、连接记录四个分区: 每种情况显示什么，点了以后通知谁。
 * 状态是直接给的，不经过数据库。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class AppDetailChartSectionsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = DetailActions(
        onSetUpAccess = { events += "access" },
        onSetUpUsage = { events += "usage" },
        onTimelineRange = { events += "timeline:$it" },
        onTrafficRange = { events += "traffic:$it" },
        onTrafficSplit = { events += "split:$it" },
        onUsageRange = { events += "usage:$it" },
        onOpenCapture = { events += "capture" },
    )
    private val zone = TimeZone.getDefault()

    private companion object {
        /** 顶栏下面一点的位置（像素）。 */
        const val CLEAR_OF_TOP_BAR = 400f
    }

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(state: AppDetailUiState) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { AppDetailScreen(state = state, actions = actions) }
        }
    }

    private val list get() = composeRule.onNodeWithTag(TestTags.DETAIL_LIST)

    /**
     * 把列表滚到符合 [matcher] 的那一项，再返回它。
     *
     * 列表是铺到顶栏下面的，"滚到看得见"只管它在不在列表的范围里，可能正好被顶栏盖住。
     * 所以滚到以后，太靠上的再往下挪一点，点的时候才点得到它。
     */
    private fun scrollTo(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        list.performScrollToNode(matcher)
        val top = composeRule.onNode(matcher).fetchSemanticsNode().boundsInRoot.top
        if (top < CLEAR_OF_TOP_BAR) list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> val _ = scroll(0f, top - CLEAR_OF_TOP_BAR) }
        composeRule.waitForIdle()
        return composeRule.onNode(matcher)
    }

    private fun scrollTo(text: String, substring: Boolean = false) = scrollTo(hasText(text, substring = substring))
    private fun within(tag: String, matcher: SemanticsMatcher): SemanticsMatcher = matcher and hasAnyAncestor(hasTestTag(tag))

    /** 整个列表里哪儿都没有: 把列表从头滚到尾去找。 */
    private fun nowhere(matcher: SemanticsMatcher) {
        val found = try {
            list.performScrollToNode(matcher)
            true
        } catch (_: AssertionError) {
            false
        }
        assertFalse("不应该有: ${matcher.description}", found)
    }

    private fun nowhere(text: String, substring: Boolean = false) = nowhere(hasText(text, substring = substring))

    /** 列表里某一项排第几。 */
    private fun indexOf(key: String): Int = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key)

    // ---------------------------------------------------------------- 顺序

    @Test
    fun `分区的顺序 - 权限、访问时间线、流量、使用时长、连接记录、应用信息`() {
        show(DetailSamples.state())
        val order = listOf("h-permissions", "h-timeline", "h-traffic", "h-usage", "h-connections", "h-info").map(::indexOf)
        assertTrue("都找得到: $order", order.all { it >= 0 })
        assertEquals(order.sorted(), order)
        scrollTo("Access timeline").assertIsDisplayed()
        scrollTo("Data usage").assertIsDisplayed()
        scrollTo("Time in use").assertIsDisplayed()
        scrollTo("Connections").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 访问时间线

    @Test
    fun `访问时间线 - 默认 7 天，有图、有一句说明记录怎么来的`() {
        show(DetailSamples.state())
        scrollTo(hasTestTag(TestTags.rangeChip(TestTags.DETAIL_TIMELINE, "WEEK"))).assertIsSelected()
        composeRule.onNodeWithTag(TestTags.rangeChip(TestTags.DETAIL_TIMELINE, "DAY")).assertIsNotSelected()
        scrollTo(hasTestTag(TestTags.DETAIL_TIMELINE)).assertIsDisplayed()
        composeRule.onNode(within(TestTags.DETAIL_TIMELINE, hasTestTag(TestTags.CHART_TIMELINE))).assertExists()
        scrollTo("This is not a complete log. Watchful looks about every 6 hours", substring = true).assertIsDisplayed()
        nowhere("Anything earlier may be incomplete", substring = true)
    }

    @Test
    fun `访问时间线 - 换范围通知出去`() {
        show(DetailSamples.state())
        scrollTo(hasTestTag(TestTags.rangeChip(TestTags.DETAIL_TIMELINE, "DAY"))).performClick()
        composeRule.onNodeWithTag(TestTags.rangeChip(TestTags.DETAIL_TIMELINE, "MONTH")).performClick()
        assertEquals(listOf("timeline:DAY", "timeline:MONTH"), events)
    }

    @Test
    fun `访问时间线 - 图在列表里也点得动 - 点标记出数值，点图例隐藏`() {
        show(DetailSamples.state())
        scrollTo(hasTestTag(TestTags.DETAIL_TIMELINE))
        val camera = "Today at 9:00\u202fAM, while you weren't using it (background): Camera"
        composeRule.onNode(hasTestTag(TestTags.CHART_MARK) and hasContentDescription(camera)).performClick()
        composeRule.onNode(within(TestTags.DETAIL_TIMELINE, hasTestTag(TestTags.CHART_READOUT))).assertTextEquals(camera)
    }

    @Test
    fun `访问时间线 - 记录开始得比范围晚时，说明更早的可能不全`() {
        show(DetailSamples.state(timeline = SectionUi.Ready(DetailSamples.timelineUi(recordedSince = NOW - 2 * DAY))))
        scrollTo("Watchful has recorded access without a gap since Saturday at 12:00\u202fPM. Anything earlier may be incomplete.").assertIsDisplayed()
    }

    @Test
    fun `访问时间线 - 这段时间没有访问 - 写明没有，不画空的图；范围还能换`() {
        show(DetailSamples.state(timeline = SectionUi.Ready(TimelineUi(ChartSamples.timeline(events = emptyList()), null))))
        scrollTo("No access to sensitive data was recorded in this period.").assertIsDisplayed()
        // 没有图就不说"每个标记"，说检查是怎么做的。
        scrollTo("Watchful checks about every 6 hours and whenever you open it. Each check shows only the most recent access to each kind of data.").assertIsDisplayed()
        nowhere("Each mark is", substring = true)
        nowhere(hasTestTag(TestTags.CHART_TIMELINE))
        scrollTo(hasTestTag(TestTags.rangeChip(TestTags.DETAIL_TIMELINE, "MONTH"))).performClick()
        assertEquals(listOf("timeline:MONTH"), events)
    }

    @Test
    fun `访问时间线 - 没授权 - 说明授权以后能看到什么，给一个去设置的入口，不画图`() {
        show(DetailSamples.state(timeline = SectionUi.Unreadable(Reading.Reason.NOT_GRANTED)))
        scrollTo("To see when this app used your location, camera or microphone, Watchful needs the access-records permission.").assertIsDisplayed()
        composeRule.onNodeWithText("Set up").performClick()
        assertEquals(listOf("access"), events)
        nowhere(hasTestTag(TestTags.CHART_TIMELINE))
        nowhere(hasTestTag(TestTags.rangeChip(TestTags.DETAIL_TIMELINE, "WEEK")))
    }

    @Test
    fun `访问时间线 - 别的原因读不到 - 写明原因，没有去设置的入口`() {
        show(DetailSamples.state(timeline = SectionUi.Unreadable(Reading.Reason.UNSUPPORTED)))
        scrollTo("Can't read recent access: not supported on this system", substring = true).assertIsDisplayed()
        nowhere("Set up")
        nowhere(hasTestTag(TestTags.CHART_TIMELINE))
    }

    @Test
    fun `还在加载 - 三个分区各画一块占位，不写加载中，不画图`() {
        show(DetailSamples.state(timeline = SectionUi.Loading, traffic = SectionUi.Loading, usage = SectionUi.Loading))
        scrollTo("Access timeline")
        for (key in listOf("timeline-loading", "traffic-loading", "usage-loading")) assertTrue(key, indexOf(key) >= 0)
        for (key in listOf("timeline", "traffic", "usage")) assertEquals(key, -1, indexOf(key))
        // 一句静止的"加载中"看不出是在等还是卡住了，用占位块；读屏照样听得到在加载。
        nowhere("Loading")
        list.performScrollToNode(hasContentDescription("Loading"))
        assertTrue(composeRule.onAllNodes(hasContentDescription("Loading")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `读不到时 - 直接写原因，不显示占位块`() {
        show(
            DetailSamples.state(
                timeline = SectionUi.Unreadable(Reading.Reason.FAILED),
                traffic = SectionUi.Unreadable(Reading.Reason.FAILED),
                usage = SectionUi.Unreadable(Reading.Reason.FAILED),
            ),
        )
        scrollTo("Can't read usage: reading failed", substring = true).assertIsDisplayed()
        for (key in listOf("timeline-loading", "traffic-loading", "usage-loading")) assertEquals(key, -1, indexOf(key))
        nowhere(hasContentDescription("Loading"))
    }

    // ---------------------------------------------------------------- 流量

    @Test
    fun `流量 - 默认 7 天、按前台后台分；合计的写法和总览页一样`() {
        val state = DetailSamples.state()
        val traffic = (state.traffic as SectionUi.Ready).content
        show(state)
        scrollTo(hasTestTag(TestTags.rangeChip(TestTags.DETAIL_TRAFFIC, "WEEK"))).assertIsSelected()
        scrollTo(hasTestTag(TestTags.DETAIL_TRAFFIC_SUMMARY))
        composeRule.onNode(hasText("712\u00a0MB used in this period")).assertIsDisplayed()
        composeRule.onNode(hasText("117\u00a0MB in the background · 16% of all its data")).assertIsDisplayed()
        assertEquals(traffic.total, traffic.background + traffic.foreground)
        // 小比例条在合计下面，带图例。
        composeRule.onNode(within(TestTags.DETAIL_TRAFFIC_SUMMARY, hasTestTag(TestTags.CHART_MINI))).assertExists()
        scrollTo(hasTestTag(TestTags.DETAIL_TRAFFIC))
        composeRule.onNode(within(TestTags.DETAIL_TRAFFIC, hasTestTag(TestTags.CHART_BARS))).assertExists()
        composeRule.onNodeWithTag(TestTags.SPLIT_CHIP + "GROUND").assertIsSelected()
        // 存档盖得住这 7 天: 不用说明。
        nowhere("only go back to")
    }

    @Test
    fun `流量 - 看 30 天而存档比 30 天短时，说明记录从什么时候才开始`() {
        show(DetailSamples.state(trafficRange = ChartRange.MONTH, traffic = SectionUi.Ready(DetailSamples.trafficUi(days = 30))))
        scrollTo(hasTestTag(TestTags.rangeChip(TestTags.DETAIL_TRAFFIC, "MONTH"))).assertIsSelected()
        scrollTo("The data-usage records only go back to May 23 at 12:00\u202fAM. This is the total since then.").assertIsDisplayed()
    }

    @Test
    fun `流量 - 换范围、换分法通知出去；按网络分时图例是移动网络和 Wi-Fi`() {
        show(DetailSamples.state())
        scrollTo(hasTestTag(TestTags.rangeChip(TestTags.DETAIL_TRAFFIC, "WEEK"))).performClick()
        scrollTo(hasTestTag(TestTags.DETAIL_TRAFFIC))
        composeRule.onNodeWithTag(TestTags.SPLIT_CHIP + "NETWORK").performClick()
        assertEquals(listOf("traffic:WEEK", "split:NETWORK"), events)
    }

    @Test
    fun `流量 - 按网络分时，图例是移动网络和 Wi-Fi，合计还是前台后台`() {
        show(DetailSamples.state(trafficSplit = TrafficSplit.NETWORK, traffic = SectionUi.Ready(DetailSamples.trafficUi(split = TrafficSplit.NETWORK))))
        scrollTo(hasTestTag(TestTags.DETAIL_TRAFFIC))
        composeRule.onNodeWithTag(TestTags.SPLIT_CHIP + "NETWORK").assertIsSelected()
        composeRule.onNode(within(TestTags.DETAIL_TRAFFIC, hasTestTag(TestTags.CHART_LEGEND_ITEM + 0))).assert(hasText("Mobile data"))
        composeRule.onNode(within(TestTags.DETAIL_TRAFFIC, hasTestTag(TestTags.CHART_LEGEND_ITEM + 1))).assert(hasText("Wi-Fi"))
        scrollTo(hasTestTag(TestTags.DETAIL_TRAFFIC_SUMMARY))
        composeRule.onNode(within(TestTags.DETAIL_TRAFFIC_SUMMARY, hasTestTag(TestTags.CHART_LEGEND_ITEM + 0))).assert(hasText("While you weren't using it (background)"))
    }

    @Test
    fun `流量 - 和别的应用记在一起时明说`() {
        show(DetailSamples.state(traffic = SectionUi.Ready(DetailSamples.trafficUi(others = 2))))
        scrollTo("The phone records this app's data usage together with 2 other apps, and they can't be told apart. These numbers are for all of them.").assertIsDisplayed()
    }

    @Test
    fun `流量 - 只和另一个应用记在一起时用单数`() {
        show(DetailSamples.state(traffic = SectionUi.Ready(DetailSamples.trafficUi(others = 1))))
        scrollTo("together with 1 other app, and the two can't be told apart", substring = true).assertIsDisplayed()
    }

    @Test
    fun `流量 - 没和别的应用记在一起、手机在 UTC 时区时，没有那两句说明`() {
        show(DetailSamples.state(traffic = SectionUi.Ready(DetailSamples.trafficUi(recordedDays = 30))))
        nowhere("can't be told apart", substring = true)
        nowhere("A day here runs from", substring = true)
        assertEquals(-1, indexOf("traffic-note"))
    }

    @Test
    fun `流量 - 手机不在 UTC 时区时，说明这里的一天从几点到几点`() {
        val traffic = DetailSamples.trafficUi(recordedDays = 30).copy(dayBoundary = ChartSamples.TODAY - 6 * DAY + 8 * 3_600_000L)
        show(DetailSamples.state(traffic = SectionUi.Ready(traffic)))
        scrollTo(
            "Data usage is counted per day, not per hour. The phone splits days by international standard time, " +
                "so a day here runs from 8:00\u202fAM to 8:00\u202fAM the next day.",
        ).assertIsDisplayed()
    }

    @Test
    fun `流量 - 这段时间没用流量 - 写明没有，不画空的图`() {
        show(DetailSamples.state(traffic = SectionUi.Ready(DetailSamples.trafficUi(usage = emptyList()))))
        scrollTo("This app used no data in this period.").assertIsDisplayed()
        nowhere(hasTestTag(TestTags.DETAIL_TRAFFIC))
        nowhere(hasTestTag(TestTags.DETAIL_TRAFFIC_SUMMARY))
    }

    @Test
    fun `流量 - 没授权 - 给一个去打开使用情况访问的入口，不画图`() {
        show(DetailSamples.state(traffic = SectionUi.Unreadable(Reading.Reason.NOT_GRANTED)))
        scrollTo("To see how much data this app used, turn on usage access for Watchful.").assertIsDisplayed()
        composeRule.onNodeWithText("Set up").performClick()
        assertEquals(listOf("usage"), events)
        nowhere(hasTestTag(TestTags.DETAIL_TRAFFIC))
    }

    @Test
    fun `流量 - 别的原因读不到 - 写明原因`() {
        show(DetailSamples.state(traffic = SectionUi.Unreadable(Reading.Reason.FAILED)))
        scrollTo("Can't read data usage: reading failed", substring = true).assertIsDisplayed()
        nowhere(hasTestTag(TestTags.DETAIL_TRAFFIC))
    }

    // ---------------------------------------------------------------- 使用时长

    @Test
    fun `使用时长 - 默认 7 天；合计用大白话；有前台服务时另写一句`() {
        show(DetailSamples.state())
        scrollTo(hasTestTag(TestTags.rangeChip(TestTags.DETAIL_USAGE, "WEEK"))).assertIsSelected()
        scrollTo(hasTestTag(TestTags.DETAIL_USAGE))
        composeRule.onNode(hasText("Opened on 6 days, 6\u00a0h 51\u00a0min on screen in total")).assertIsDisplayed()
        composeRule.onNode(hasText("Last opened: today at 11:30\u202fAM")).assertIsDisplayed()
        composeRule.onNode(hasText("It also kept running with an ongoing notification for 20\u00a0min.")).assertIsDisplayed()
        composeRule.onNode(within(TestTags.DETAIL_USAGE, hasTestTag(TestTags.CHART_BARS))).assertExists()
        nowhere("Usage records only go back to")
    }

    @Test
    fun `使用时长 - 看 30 天而存档比 30 天短时，说明记录从什么时候才开始`() {
        show(DetailSamples.state(usageRange = ChartRange.MONTH, usage = SectionUi.Ready(DetailSamples.usageUi(days = 30))))
        scrollTo("Usage records only go back to May 26 at 12:00\u202fAM. The phone itself keeps only about a week, so there is nothing earlier.").assertIsDisplayed()
    }

    @Test
    fun `使用时长 - 换范围通知出去`() {
        show(DetailSamples.state())
        scrollTo(hasTestTag(TestTags.rangeChip(TestTags.DETAIL_USAGE, "WEEK"))).performClick()
        assertEquals(listOf("usage:WEEK"), events)
    }

    @Test
    fun `使用时长 - 这段时间没打开过 - 写明没有，不画空的图`() {
        show(DetailSamples.state(usage = SectionUi.Ready(DetailSamples.usageUi(list = emptyList()))))
        scrollTo("This app was not opened in this period.").assertIsDisplayed()
        nowhere(hasTestTag(TestTags.DETAIL_USAGE))
    }

    @Test
    fun `使用时长 - 没授权和别的原因读不到`() {
        show(DetailSamples.state(usage = SectionUi.Unreadable(Reading.Reason.NOT_GRANTED), traffic = SectionUi.Unreadable(Reading.Reason.UNSUPPORTED)))
        scrollTo("To see how long this app was in use, turn on usage access for Watchful.").assertIsDisplayed()
        composeRule.onNodeWithText("Set up").performClick()
        assertEquals(listOf("usage"), events)
        nowhere(hasTestTag(TestTags.DETAIL_USAGE))
    }

    @Test
    fun `流量和使用时长缺的是同一项授权 - 去设置只在流量那里放一个，使用时长写同上`() {
        show(DetailSamples.state(traffic = SectionUi.Unreadable(Reading.Reason.NOT_GRANTED), usage = SectionUi.Unreadable(Reading.Reason.NOT_GRANTED)))
        scrollTo("Same as above: this needs usage access.").assertIsDisplayed()
        nowhere("To see how long this app was in use, turn on usage access for Watchful.")
        // 现在画出来的"去设置"都在"使用时长"这个标题的上面: 使用时长自己没有按钮。
        list.performScrollToNode(hasText("Same as above: this needs usage access."))
        val heading = composeRule.onNodeWithText("Time in use").fetchSemanticsNode().boundsInRoot.top
        val buttons = composeRule.onAllNodes(hasText("Set up")).fetchSemanticsNodes()
        assertTrue("流量那里的按钮还在", buttons.isNotEmpty())
        assertTrue(buttons.all { it.boundsInRoot.top < heading })
        // 列表是铺到顶栏下面的: 往下挪一点，最靠近"使用时长"的那个按钮才不会被顶栏盖住。
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> val _ = scroll(0f, -CLEAR_OF_TOP_BAR) }
        composeRule.waitForIdle()
        val shown = composeRule.onAllNodes(hasText("Set up"))
        shown[shown.fetchSemanticsNodes().size - 1].performClick()
        assertEquals(listOf("usage"), events)
    }

    @Test
    fun `卸载了的应用没有流量这一块 - 使用时长自己带着去设置`() {
        show(
            DetailSamples.state(
                removedAt = NOW - DAY,
                traffic = SectionUi.Unreadable(Reading.Reason.NOT_GRANTED),
                usage = SectionUi.Unreadable(Reading.Reason.NOT_GRANTED),
            ),
        )
        scrollTo("To see how long this app was in use, turn on usage access for Watchful.").assertIsDisplayed()
        nowhere("Same as above", substring = true)
    }

    @Test
    fun `使用时长 - 别的原因读不到 - 写明原因`() {
        show(DetailSamples.state(usage = SectionUi.Unreadable(Reading.Reason.FAILED)))
        scrollTo("Can't read usage: reading failed", substring = true).assertIsDisplayed()
        nowhere("Set up")
    }

    // ---------------------------------------------------------------- 连接记录、卸载了的应用

    @Test
    fun `连接记录还是空的 - 一句说明写明要去抓一次，下面一个去抓包页的按钮`() {
        show(DetailSamples.state())
        scrollTo(hasTestTag(TestTags.DETAIL_CONNECTIONS))
        composeRule.onNodeWithText(
            "No connections have been recorded for this app yet. Connection records come from a capture that you start yourself: " +
                "start one on the Capture tab and use this app while it runs.",
        ).assertIsDisplayed()
        scrollTo(hasTestTag(TestTags.DETAIL_CONNECTIONS_GO))
        composeRule.onNodeWithText("Go to Capture").assertIsDisplayed().performClick()
        assertEquals(listOf("capture"), events)
    }

    @Test
    fun `卸载了的应用 - 以前的访问和使用时长还看得到；流量和连接记录不显示`() {
        show(DetailSamples.state(removedAt = NOW - DAY))
        assertTrue(indexOf("h-timeline") >= 0)
        assertTrue(indexOf("h-usage") >= 0)
        assertEquals(-1, indexOf("h-traffic"))
        assertEquals(-1, indexOf("h-connections"))
    }

    // ---------------------------------------------------------------- 滚动

    @Test
    fun `手指落在图上往上划 - 页面照样滚动，图不拦着`() {
        show(DetailSamples.state())
        scrollTo(hasTestTag(TestTags.DETAIL_TIMELINE))
        val before = composeRule.onNodeWithTag(TestTags.DETAIL_TIMELINE).fetchSemanticsNode().boundsInRoot.top
        composeRule.onNode(within(TestTags.DETAIL_TIMELINE, hasTestTag(TestTags.CHART_CANVAS))).performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f) }
        composeRule.waitForIdle()
        val after = composeRule.onNodeWithTag(TestTags.DETAIL_TIMELINE).fetchSemanticsNode().boundsInRoot.top
        assertTrue("图应该跟着页面往上走了: $before → $after", after < before - 100f)
    }
}
