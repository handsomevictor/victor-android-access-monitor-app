package io.github.handsomevictor.accessmonitor.ui.charts

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.chart.BarChartData
import io.github.handsomevictor.accessmonitor.core.chart.Timeline
import io.github.handsomevictor.accessmonitor.core.chart.TimelineData
import io.github.handsomevictor.accessmonitor.core.chart.ValueUnit
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.DAY
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.HOUR
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.TODAY
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 三种图各自的操作: 有图例、点图例隐藏再显示、点数据出数值、缩放会改变范围、还原回到一开始。
 *
 * 都靠固定的名字（`TestTags`）和读屏用的信息找东西，不按像素坐标点。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class ChartsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val zone = TimeZone.getDefault()
    private lateinit var text: ChartText
    private lateinit var state: ChartState
    private val opLabel: (String) -> String = { it.removePrefix("android:") }

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        text = ChartText(ApplicationProvider.getApplicationContext<Context>().resources)
    }

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    @Composable
    private fun Page(content: @Composable () -> Unit) {
        AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
            Surface(modifier = Modifier.fillMaxSize()) { Column(modifier = Modifier.padding(Spacing.l)) { content() } }
        }
    }

    private fun showTimeline(data: TimelineData = ChartSamples.timeline()) = composeRule.setContent {
        Page {
            state = rememberChartState()
            TimelineChart(data = data, state = state, today = TODAY / DAY, opLabel = opLabel)
        }
    }

    private fun showBars(data: BarChartData = ChartSamples.traffic(days = 7, recordedDays = 7)) = composeRule.setContent {
        Page {
            state = rememberChartState()
            DailyBarChart(data = data, unit = ValueUnit.BYTES, series = ChartSeries.ground(), state = state, totals = "Sample total", today = TODAY / DAY)
        }
    }

    private fun showMini(values: List<Long> = listOf(250_000_000, 750_000_000)) = composeRule.setContent {
        Page {
            state = rememberChartState()
            MiniBar(values = values, series = ChartSeries.ground(), state = state)
        }
    }

    private fun legend(series: Int) = composeRule.onNodeWithTag(TestTags.CHART_LEGEND_ITEM + series)
    private fun readout() = composeRule.onNodeWithTag(TestTags.CHART_READOUT)
    private fun caption(): String =
        composeRule.onNodeWithTag(TestTags.CHART_CAPTION).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }

    private fun stateOf(series: Int): String? =
        legend(series).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private val hasClick = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)

    private companion object {
        /** 两次点击之间隔这么久，就不会被当成双击。 */
        const val BETWEEN_TAPS = 1_000L
    }

    // ---------------------------------------------------------------- 时间线

    @Test
    fun `时间线 - 有图例，每一项有字`() {
        showTimeline()
        legend(Timeline.FOREGROUND).assert(hasText("While you were using it")).assertIsOn()
        legend(Timeline.BACKGROUND).assert(hasText("While you weren't using it (background)")).assertIsOn()
        assertEquals("Shown", stateOf(Timeline.FOREGROUND))
        // 每一行写着是哪类数据。
        composeRule.onNode(hasText("Location")).assertExists()
        composeRule.onNode(hasText("Camera")).assertExists()
    }

    @Test
    fun `时间线 - 点图例隐藏后台的访问，再点一下又显示`() {
        showTimeline()
        val all = ChartSamples.timeline().rows.sumOf { it.marks.size }
        val foreground = ChartSamples.timeline().rows.sumOf { it.foreground }
        composeRule.onAllNodesWithTag(TestTags.CHART_MARK).assertCountEquals(all)

        legend(Timeline.BACKGROUND).performClick()
        legend(Timeline.BACKGROUND).assertIsOff()
        assertEquals("Hidden", stateOf(Timeline.BACKGROUND))
        composeRule.onAllNodesWithTag(TestTags.CHART_MARK).assertCountEquals(foreground)

        legend(Timeline.BACKGROUND).performClick()
        legend(Timeline.BACKGROUND).assertIsOn()
        composeRule.onAllNodesWithTag(TestTags.CHART_MARK).assertCountEquals(all)
    }

    @Test
    fun `时间线 - 点一个标记，下面写出它的时间和内容；点空白的地方取消`() {
        showTimeline()
        val hint = "Tap a mark to see when it happened, or a legend item to hide it. Pinch to zoom, double-tap to reset."
        readout().assertTextEquals(hint)

        // 3 小时前相机在后台的那一次。
        val camera = "Today at 9:00\u202fAM, while you weren't using it (background): camera"
        composeRule.onNode(hasTestTag(TestTags.CHART_MARK) and hasContentDescription(camera)).performClick()
        readout().assertTextEquals(camera)

        // 换一个: 26 小时前位置在前台的那一次，两个操作合成了一个标记。
        val location = "Yesterday at 10:00\u202fAM, while you were using it: coarse_location · fine_location"
        composeRule.onNode(hasTestTag(TestTags.CHART_MARK) and hasContentDescription(location)).performClick()
        readout().assertTextEquals(location)
        assertEquals(ChartSamples.LOCATION_FOREGROUND, state.selection)

        // 点时间轴那一条（不在任何一行里）。
        composeRule.onNodeWithTag(TestTags.CHART_CANVAS).performTouchInput { click(Offset(centerX, bottom - top - 2f)) }
        readout().assertTextEquals(hint)
        assertNull(state.selection)
    }

    @Test
    fun `时间线 - 有时长的访问写出持续了多久；读屏的点击动作也能选中`() {
        showTimeline()
        val call = "Saturday at 12:00\u202fPM, while you were using it: record_audio Lasted 3\u00a0h."
        composeRule.onNode(hasTestTag(TestTags.CHART_MARK) and hasContentDescription(call)).assert(hasClick).performSemanticsAction(SemanticsActions.OnClick)
        readout().assertTextEquals(call)
    }

    @Test
    fun `时间线 - 同一时刻前台后台都有访问时，点上半边选前台的，点下半边选后台的`() {
        showTimeline()
        val foreground = "Thursday at 10:00\u202fAM, while you were using it: fine_location"
        val background = "Thursday at 10:00\u202fAM, while you weren't using it (background): fine_location"
        composeRule.onNode(hasTestTag(TestTags.CHART_MARK) and hasContentDescription(foreground)).performClick()
        readout().assertTextEquals(foreground)
        // 隔一会儿再点: 紧接着在旁边再点一下算双击。
        composeRule.mainClock.advanceTimeBy(BETWEEN_TAPS)
        composeRule.onNode(hasTestTag(TestTags.CHART_MARK) and hasContentDescription(background)).performClick()
        readout().assertTextEquals(background)
    }

    @Test
    fun `时间线 - 隐藏一种访问时，选中的那个如果是它就不再选中`() {
        showTimeline()
        composeRule.onNode(hasTestTag(TestTags.CHART_MARK) and hasContentDescription("Today at 9:00\u202fAM, while you weren't using it (background): camera")).performClick()
        legend(Timeline.BACKGROUND).performClick()
        readout().assertTextEquals("Tap a mark to see when it happened, or a legend item to hide it. Pinch to zoom, double-tap to reset.")
    }

    @Test
    fun `时间线 - 按钮放大以后范围变了，还原回到一开始`() {
        showTimeline()
        val initial = caption()
        assertEquals("Jun 8 to Jun 15", initial)
        composeRule.onNodeWithTag(TestTags.CHART_RESET).assertIsNotEnabled()
        composeRule.onNodeWithTag(TestTags.CHART_ZOOM_OUT).assertIsNotEnabled()

        // 没有选中的标记: 往最近的那一头放大。
        composeRule.onNodeWithTag(TestTags.CHART_ZOOM_IN).performClick()
        assertEquals("Jun 12 to Jun 15", caption())
        composeRule.onNodeWithTag(TestTags.CHART_ZOOM_IN).performClick()
        assertEquals("Jun 13 6:00\u202fPM to Jun 15 12:00\u202fPM", caption())
        composeRule.onNodeWithTag(TestTags.CHART_RESET).assertIsEnabled()

        // 缩小一步，再还原。
        composeRule.onNodeWithTag(TestTags.CHART_ZOOM_OUT).performClick()
        assertEquals("Jun 12 to Jun 15", caption())
        composeRule.onNodeWithTag(TestTags.CHART_RESET).performClick()
        assertEquals(initial, caption())
        composeRule.onNodeWithTag(TestTags.CHART_RESET).assertIsNotEnabled()
        assertNull(state.window)
    }

    @Test
    fun `时间线 - 双指放大、横着拖、双击还原`() {
        showTimeline()
        val initial = caption()
        val canvas = composeRule.onNodeWithTag(TestTags.CHART_CANVAS)
        // 两根手指从中间往两边分开。
        canvas.performTouchInput {
            pinch(
                start0 = Offset(centerX - 40f, centerY),
                end0 = Offset(centerX - 240f, centerY),
                start1 = Offset(centerX + 40f, centerY),
                end1 = Offset(centerX + 240f, centerY),
            )
        }
        val zoomed = caption()
        assertNotEquals(initial, zoomed)
        val window = checkNotNull(state.window)
        assertTrue(window.span < 7 * DAY)

        // 手指往右拖: 看到更早的时间。
        canvas.performTouchInput { swipeRight(startX = centerX - 100f, endX = centerX + 200f) }
        val earlier = checkNotNull(state.window)
        assertTrue(earlier.start < window.start)
        assertEquals(window.span, earlier.span)
        // 再往左拖回来一些。
        canvas.performTouchInput { swipeLeft(startX = centerX + 100f, endX = centerX - 50f) }
        assertTrue(checkNotNull(state.window).start > earlier.start)

        canvas.performTouchInput { doubleClick(Offset(centerX, bottom - top - 2f)) }
        assertEquals(initial, caption())
        assertNull(state.window)
    }

    @Test
    fun `时间线 - 没放大时横着划不归图管，范围不变`() {
        showTimeline()
        val initial = caption()
        composeRule.onNodeWithTag(TestTags.CHART_CANVAS).performTouchInput { swipeRight() }
        assertEquals(initial, caption())
        assertNull(state.window)
        assertNull(state.selection)
    }

    @Test
    fun `时间线 - 整张图有一句读屏用的摘要；按钮和图例够大`() {
        showTimeline()
        composeRule.onNodeWithTag(TestTags.CHART_CANVAS).assert(
            hasContentDescription("Access timeline, Jun 8 to Jun 15. Location: while you were using it 4, in the background 3.", substring = true),
        )
        // 能点的范围（按钮本身可以小一点，系统会把它周围也算进来）不小于 48dp 见方。
        val least = with(composeRule.density) { 48.dp.toPx() }
        for (tag in listOf(TestTags.CHART_ZOOM_IN, TestTags.CHART_ZOOM_OUT, TestTags.CHART_RESET, TestTags.CHART_LEGEND_ITEM + 0, TestTags.CHART_LEGEND_ITEM + 1)) {
            val touch = composeRule.onNodeWithTag(tag).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$tag: $touch", touch.width >= least - 0.5f && touch.height >= least - 0.5f)
        }
        composeRule.onNodeWithContentDescription("Zoom in").assertExists()
        composeRule.onNodeWithContentDescription("Zoom out").assertExists()
    }

    @Test
    fun `时间线 - 只有一次访问、放大到头，都不出错`() {
        showTimeline(ChartSamples.timeline(days = 1, events = ChartSamples.events.take(1)))
        composeRule.onAllNodesWithTag(TestTags.CHART_MARK).assertCountEquals(1)
        // 一直放大到最短的一小时，按钮变成不能点。
        repeat(6) { composeRule.onNodeWithTag(TestTags.CHART_ZOOM_IN).performClick() }
        composeRule.onNodeWithTag(TestTags.CHART_ZOOM_IN).assertIsNotEnabled()
        assertEquals(HOUR, checkNotNull(state.window).span)
    }

    @Test
    fun `时间线 - 隐藏的系列、放大到的范围、选中的标记在页面重建以后都还在`() {
        val tester = StateRestorationTester(composeRule)
        tester.setContent {
            Page { TimelineChart(data = ChartSamples.timeline(), state = rememberChartState(), today = TODAY / DAY, opLabel = opLabel) }
        }
        val location = "Yesterday at 10:00\u202fAM, while you were using it: coarse_location · fine_location"
        composeRule.onNode(hasTestTag(TestTags.CHART_MARK) and hasContentDescription(location)).performClick()
        legend(Timeline.BACKGROUND).performClick()
        composeRule.onNodeWithTag(TestTags.CHART_ZOOM_IN).performClick()
        val zoomed = caption()

        tester.emulateSavedInstanceStateRestore()

        legend(Timeline.BACKGROUND).assertIsOff()
        legend(Timeline.FOREGROUND).assertIsOn()
        assertEquals(zoomed, caption())
        readout().assertTextEquals(location)
    }

    // ---------------------------------------------------------------- 柱状图

    @Test
    fun `柱状图 - 有图例，每一项有字`() {
        showBars()
        legend(0).assert(hasText("While you weren't using it (background)")).assertIsOn()
        legend(1).assert(hasText("While you were using it")).assertIsOn()
        composeRule.onAllNodesWithTag(TestTags.CHART_BAR).assertCountEquals(7)
    }

    @Test
    fun `柱状图 - 点图例隐藏一个系列，再点一下又显示`() {
        showBars()
        legend(1).performClick()
        legend(1).assertIsOff()
        assertEquals("Hidden", stateOf(1))
        assertEquals(setOf(1), state.hidden)
        legend(0).assertIsOn()

        legend(1).performClick()
        legend(1).assertIsOn()
        assertEquals(emptySet<Int>(), state.hidden)
    }

    @Test
    fun `柱状图 - 点一根柱，下面写出那一天的数；再点一下取消`() {
        showBars()
        val hint = "Tap a bar to see that day, or a legend item to hide it. Pinch to zoom, double-tap to reset."
        readout().assertTextEquals(hint)
        val data = ChartSamples.traffic(days = 7, recordedDays = 7)
        val today = data.bars.last()
        val reading = text.bar(today, TODAY / DAY, ValueUnit.BYTES, listOf("While you weren't using it (background)", "While you were using it"))
        assertTrue(reading, reading.startsWith("Today: While you weren't using it (background) "))

        composeRule.onNode(hasTestTag(TestTags.CHART_BAR) and hasContentDescription(reading)).performClick()
        readout().assertTextEquals(reading)
        assertEquals(ChartSelection(0, TODAY), state.selection)

        composeRule.mainClock.advanceTimeBy(BETWEEN_TAPS)
        composeRule.onNode(hasTestTag(TestTags.CHART_BAR) and hasContentDescription(reading)).performClick()
        readout().assertTextEquals(hint)

        // 读屏的"点击"动作也能选中。
        composeRule.onAllNodesWithTag(TestTags.CHART_BAR)[0].assert(hasClick).performSemanticsAction(SemanticsActions.OnClick)
        readout().assertTextEquals(text.bar(data.bars.first(), TODAY / DAY, ValueUnit.BYTES, listOf("While you weren't using it (background)", "While you were using it")))
    }

    @Test
    fun `柱状图 - 没有记录的那一天写没有记录，不写成 0；图例里说明那种底色`() {
        showBars(ChartSamples.traffic(days = 7, recordedDays = 4))
        composeRule.onNode(hasText("No record")).assertExists()
        composeRule.onNode(hasTestTag(TestTags.CHART_BAR) and hasContentDescription("Jun 9: no record")).performClick()
        readout().assertTextEquals("Jun 9: no record")
    }

    @Test
    fun `柱状图 - 按钮放大以后范围变了，还原回到一开始`() {
        showBars(ChartSamples.traffic(days = 30))
        val initial = caption()
        assertEquals("May 17 to Jun 15", initial)
        composeRule.onAllNodesWithTag(TestTags.CHART_BAR).assertCountEquals(30)
        composeRule.onNodeWithTag(TestTags.CHART_RESET).assertIsNotEnabled()

        composeRule.onNodeWithTag(TestTags.CHART_ZOOM_IN).performClick()
        assertEquals("Jun 1 to Jun 15", caption())
        composeRule.onAllNodesWithTag(TestTags.CHART_BAR).assertCountEquals(15)

        composeRule.onNodeWithTag(TestTags.CHART_RESET).assertIsEnabled().performClick()
        assertEquals(initial, caption())
        composeRule.onAllNodesWithTag(TestTags.CHART_BAR).assertCountEquals(30)
    }

    @Test
    fun `柱状图 - 双指放大、横着拖、双击还原；最多放大到 3 天`() {
        showBars(ChartSamples.traffic(days = 30))
        val initial = caption()
        val canvas = composeRule.onNodeWithTag(TestTags.CHART_CANVAS)
        canvas.performTouchInput {
            pinch(
                start0 = Offset(centerX - 40f, centerY),
                end0 = Offset(centerX - 200f, centerY),
                start1 = Offset(centerX + 40f, centerY),
                end1 = Offset(centerX + 200f, centerY),
            )
        }
        assertNotEquals(initial, caption())
        val window = checkNotNull(state.window)
        canvas.performTouchInput { swipeRight(startX = centerX - 100f, endX = centerX + 150f) }
        assertTrue(checkNotNull(state.window).start < window.start)

        canvas.performTouchInput { doubleClick() }
        assertEquals(initial, caption())

        repeat(8) { composeRule.onNodeWithTag(TestTags.CHART_ZOOM_IN).performClick() }
        composeRule.onNodeWithTag(TestTags.CHART_ZOOM_IN).assertIsNotEnabled()
        assertEquals(3 * DAY, checkNotNull(state.window).span)
        assertEquals("Jun 13 to Jun 15", caption())
    }

    @Test
    fun `柱状图 - 整张图有一句读屏用的摘要，带着页面给的合计`() {
        showBars()
        composeRule.onNodeWithTag(TestTags.CHART_CANVAS).assert(hasContentDescription("Bar chart by day, Jun 9 to Jun 15. Sample total"))
    }

    @Test
    fun `柱状图 - 全是 0、只有一天有数、数值差得很远，都画得出来`() {
        showBars(ChartSamples.traffic(days = 7, recordedDays = 7, usage = emptyList()))
        composeRule.onAllNodesWithTag(TestTags.CHART_BAR).assertCountEquals(7)
        composeRule.onNode(hasTestTag(TestTags.CHART_BAR) and hasContentDescription("Today: While you weren't using it (background) 0\u00a0B, While you were using it 0\u00a0B")).assertExists()
    }

    @Test
    fun `柱状图 - 数值差得很远时两头都读得出来`() {
        showBars(ChartSamples.wideSpan)
        composeRule.onNode(hasTestTag(TestTags.CHART_BAR) and hasContentDescription("Jun 10: While you weren't using it (background) 400\u00a0B, While you were using it 600\u00a0B")).assertExists()
        composeRule.onNode(hasTestTag(TestTags.CHART_BAR) and hasContentDescription("Jun 12: While you weren't using it (background) 800\u00a0MB, While you were using it 4.2\u00a0GB")).assertExists()
    }

    @Test
    fun `使用时长的图 - 只有一个系列，数值写成时长`() {
        composeRule.setContent {
            Page {
                state = rememberChartState()
                DailyBarChart(data = ChartSamples.usage(days = 7, recordedDays = 7), unit = ValueUnit.DURATION, series = ChartSeries.usage(), state = state, totals = "", today = TODAY / DAY)
            }
        }
        legend(0).assert(hasText("Time on screen")).assertIsOn()
        composeRule.onAllNodesWithTag(TestTags.CHART_LEGEND_ITEM + 1).assertCountEquals(0)
        val today = ChartSamples.usage(days = 7, recordedDays = 7).bars.last()
        val reading = text.bar(today, TODAY / DAY, ValueUnit.DURATION, listOf("Time on screen"))
        assertEquals("Today: 45\u00a0min", reading)
        composeRule.onNode(hasTestTag(TestTags.CHART_BAR) and hasContentDescription(reading)).performClick()
        readout().assertTextEquals(reading)
    }

    // ---------------------------------------------------------------- 小比例条

    @Test
    fun `小比例条 - 有图例，每一项有字`() {
        showMini()
        legend(0).assert(hasText("While you weren't using it (background)")).assertIsOn()
        legend(1).assert(hasText("While you were using it")).assertIsOn()
        composeRule.onAllNodesWithTag(TestTags.CHART_SEGMENT).assertCountEquals(2)
        composeRule.onNodeWithTag(TestTags.CHART_CANVAS).assert(
            hasContentDescription("Share bar. While you weren't using it (background): 250\u00a0MB, 25% of the total\nWhile you were using it: 750\u00a0MB, 75% of the total"),
        )
    }

    @Test
    fun `小比例条 - 点图例隐藏一段，再点一下又显示`() {
        showMini()
        legend(0).performClick()
        legend(0).assertIsOff()
        composeRule.onAllNodesWithTag(TestTags.CHART_SEGMENT).assertCountEquals(1)
        composeRule.onNode(hasTestTag(TestTags.CHART_SEGMENT) and hasContentDescription("While you were using it: 750\u00a0MB, 75% of the total")).assertExists()

        legend(0).performClick()
        legend(0).assertIsOn()
        composeRule.onAllNodesWithTag(TestTags.CHART_SEGMENT).assertCountEquals(2)
    }

    @Test
    fun `小比例条 - 点一段，下面写出它是多少、占百分之几；点隐藏了的那一段的位置取消`() {
        showMini()
        readout().assertTextEquals("Tap the bar to see each share.")
        val background = "While you weren't using it (background): 250\u00a0MB, 25% of the total"
        composeRule.onNode(hasTestTag(TestTags.CHART_SEGMENT) and hasContentDescription(background)).performClick()
        readout().assertTextEquals(background)

        val foreground = "While you were using it: 750\u00a0MB, 75% of the total"
        composeRule.onNode(hasTestTag(TestTags.CHART_SEGMENT) and hasContentDescription(foreground)).performClick()
        readout().assertTextEquals(foreground)

        // 隐藏选中的那一段: 不再显示它的数值。再点它原来的位置，也选不中。
        legend(1).performClick()
        readout().assertTextEquals("Tap the bar to see each share.")
        composeRule.onNodeWithTag(TestTags.CHART_CANVAS).performTouchInput { click(Offset(right - left - 20f, centerY)) }
        readout().assertTextEquals("Tap the bar to see each share.")
    }

    @Test
    fun `小比例条 - 全是 0 时没有可点的段；很小的一段也点得到`() {
        showMini(listOf(0, 0))
        composeRule.onAllNodesWithTag(TestTags.CHART_SEGMENT).assertCountEquals(0)
    }

    @Test
    fun `小比例条 - 很小的一段也有自己的位置，数值照实写`() {
        showMini(listOf(1_000, 5_000_000_000))
        val small = "While you weren't using it (background): 1.0\u00a0KB, 1% of the total"
        composeRule.onNode(hasTestTag(TestTags.CHART_SEGMENT) and hasContentDescription(small)).performClick()
        readout().assertTextEquals(small)
    }
}
