package io.github.handsomevictor.accessmonitor.ui.charts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.chart.TimeWindow
import io.github.handsomevictor.accessmonitor.core.chart.Timeline
import io.github.handsomevictor.accessmonitor.core.chart.TrafficSplit
import io.github.handsomevictor.accessmonitor.core.chart.ValueUnit
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.DAY
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.HOUR
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.NOW
import io.github.handsomevictor.accessmonitor.ui.charts.ChartSamples.TODAY
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.detail.DetailText
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 三种图表单独摆出来的截图: 浅色深色、中英文、200% 字体，选中了一个、隐藏了一个系列、放大了、数值差得很远。
 * 每张图放在和详情页一样的卡片里。例子里的时间和数字都是编的。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ChartsScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val zone = TimeZone.getDefault()

    // 时间按时区显示: 固定成 UTC，换一台电脑截出来的图才一样。
    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    /** 选中、隐藏、放大都不靠点击来拍: 直接告诉图一开始是什么样（[initial]）。 */
    private fun capture(name: String, dark: Boolean, initial: ChartInitial = ChartInitial.Default, chart: @Composable (ChartState) -> Unit) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                    // 200% 字体时一张图比屏幕高: 能滚，拍到的是最上面的一屏。
                    Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = Spacing.l)) {
                        GroupBox(position = GroupPosition.ONLY) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
                                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                            ) {
                                chart(rememberChartState(initial))
                            }
                        }
                    }
                }
            }
        }
        composeRule.captureScreen(name)
    }

    @Composable
    private fun TimelineSample(state: ChartState, days: Int = 7) {
        val resources = LocalResources.current
        val text = remember(resources) { DetailText(resources) }
        TimelineChart(data = remember(days) { ChartSamples.timeline(days) }, state = state, today = ChartSamples.NOW / ChartSamples.DAY, opLabel = remember(text) { text::op })
    }

    @Composable
    private fun TrafficSample(state: ChartState, split: TrafficSplit = TrafficSplit.GROUND, days: Int = 30) {
        DailyBarChart(
            data = remember(split, days) { ChartSamples.traffic(days, split) },
            unit = ValueUnit.BYTES,
            series = if (split == TrafficSplit.GROUND) ChartSeries.ground() else ChartSeries.network(),
            state = state,
            totals = "",
            today = ChartSamples.NOW / ChartSamples.DAY,
        )
    }

    // ---------------------------------------------------------------- 时间线

    @Test
    fun timeline_light_en() = capture("charts_timeline_light_en", dark = false) { TimelineSample(it) }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun timeline_dark_zh() = capture("charts_timeline_dark_zh", dark = true) { TimelineSample(it) }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun timeline_selected_light_zh() =
        capture("charts_timeline_selected_light_zh", dark = false, initial = ChartInitial(selection = ChartSamples.LOCATION_FOREGROUND)) { TimelineSample(it) }

    @Test
    fun timeline_selected_dark_en() = capture(
        "charts_timeline_selected_dark_en",
        dark = true,
        // 麦克风那一行里带时长的一次。
        initial = ChartInitial(selection = ChartSelection(row = 2, time = NOW - 2 * DAY, series = Timeline.FOREGROUND)),
    ) { TimelineSample(it) }

    @Test
    fun timeline_hidden_light_en() = capture("charts_timeline_hidden_light_en", dark = false, initial = ChartInitial(hidden = setOf(Timeline.FOREGROUND))) { TimelineSample(it) }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun timeline_zoomed_dark_zh() = capture(
        "charts_timeline_zoomed_dark_zh",
        dark = true,
        initial = ChartInitial(window = TimeWindow(NOW - 30 * HOUR, NOW + 1)),
    ) { TimelineSample(it) }

    @Test
    fun timeline_month_light_en() = capture("charts_timeline_month_light_en", dark = false) { TimelineSample(it, days = 30) }

    @Test
    @Config(fontScale = 2.0f)
    fun timeline_light_en_font200() = capture("charts_timeline_light_en_font200", dark = false) { TimelineSample(it) }

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun timeline_dark_zh_font200() =
        capture("charts_timeline_dark_zh_font200", dark = true, initial = ChartInitial(selection = ChartSamples.LOCATION_FOREGROUND)) { TimelineSample(it) }

    // ---------------------------------------------------------------- 按天的柱状图

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun bars_light_zh() = capture("charts_bars_light_zh", dark = false) { TrafficSample(it) }

    @Test
    fun bars_dark_en() = capture("charts_bars_dark_en", dark = true) { TrafficSample(it) }

    @Test
    fun bars_selected_light_en() =
        capture("charts_bars_selected_light_en", dark = false, initial = ChartInitial(selection = ChartSelection(row = 0, time = TODAY - 3 * DAY))) { TrafficSample(it) }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun bars_hidden_dark_zh() = capture("charts_bars_hidden_dark_zh", dark = true, initial = ChartInitial(hidden = setOf(1))) { TrafficSample(it) }

    @Test
    fun bars_network_week_light_en() = capture("charts_bars_network_week_light_en", dark = false) { TrafficSample(it, TrafficSplit.NETWORK, days = 7) }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun bars_zoomed_light_zh() = capture(
        "charts_bars_zoomed_light_zh",
        dark = false,
        initial = ChartInitial(window = TimeWindow(TODAY - 9 * DAY, TODAY - 2 * DAY), selection = ChartSelection(row = 0, time = TODAY - 5 * DAY)),
    ) { TrafficSample(it) }

    @Test
    fun bars_wide_span_dark_en() = capture("charts_bars_wide_span_dark_en", dark = true, initial = ChartInitial(selection = ChartSelection(row = 0, time = TODAY - 5 * DAY))) {
        DailyBarChart(data = ChartSamples.wideSpan, unit = ValueUnit.BYTES, series = ChartSeries.ground(), state = it, totals = "", today = ChartSamples.NOW / ChartSamples.DAY)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun bars_single_day_light_zh() = capture("charts_bars_single_day_light_zh", dark = false) {
        DailyBarChart(data = ChartSamples.singleDay, unit = ValueUnit.BYTES, series = ChartSeries.ground(), state = it, totals = "", today = ChartSamples.NOW / ChartSamples.DAY)
    }

    @Test
    fun bars_usage_light_en() = capture("charts_bars_usage_light_en", dark = false) {
        DailyBarChart(data = remember { ChartSamples.usage() }, unit = ValueUnit.DURATION, series = ChartSeries.usage(), state = it, totals = "", today = ChartSamples.NOW / ChartSamples.DAY)
    }

    @Test
    @Config(fontScale = 2.0f)
    fun bars_dark_en_font200() = capture("charts_bars_dark_en_font200", dark = true) { TrafficSample(it) }

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun bars_light_zh_font200() =
        capture("charts_bars_light_zh_font200", dark = false, initial = ChartInitial(selection = ChartSelection(row = 0, time = TODAY - 3 * DAY))) { TrafficSample(it) }

    // ---------------------------------------------------------------- 小比例条

    @Composable
    private fun ShareSample(state: ChartState, values: List<Long> = listOf(409_000_000L, 1_990_000_000L)) {
        MiniBar(values = values, series = ChartSeries.ground(), state = state)
    }

    @Test
    fun mini_light_en() = capture("charts_mini_light_en", dark = false) { ShareSample(it) }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun mini_selected_dark_zh() = capture("charts_mini_selected_dark_zh", dark = true, initial = ChartInitial(selection = ChartSelection(row = 0, time = 0, series = 0))) { ShareSample(it) }

    @Test
    fun mini_hidden_dark_en() = capture("charts_mini_hidden_dark_en", dark = true, initial = ChartInitial(hidden = setOf(1))) { ShareSample(it) }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun mini_tiny_share_light_zh() = capture("charts_mini_tiny_share_light_zh", dark = false, initial = ChartInitial(selection = ChartSelection(row = 0, time = 0, series = 0))) {
        ShareSample(it, values = listOf(1_000L, 5_000_000_000L))
    }

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun mini_light_zh_font200() = capture("charts_mini_light_zh_font200", dark = false) { ShareSample(it) }
}
