package io.github.handsomevictor.accessmonitor.ui.feed

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureDialog
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.feed.FeedKind
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 动态页的截图。图标是占位块（截图里不加载真的图标）。例子里的名字、版本和签名都是编的。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class FeedScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val zone = TimeZone.getDefault()

    // 时间按时区显示: 固定成 UTC，换一台电脑截出来的图才一样。
    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(dark: Boolean, state: FeedUiState, picker: Boolean = false) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { FeedScreen(state = state, actions = FeedActions(), initialPicker = picker) }
        }
    }

    private fun capture(name: String, dark: Boolean, state: FeedUiState) {
        show(dark, state)
        composeRule.captureScreen(name)
    }

    /** 更早的两天: 卸载、已卸载应用更早的记录、没有名称的应用、一行里说几件事。 */
    private val history = FeedSamples.state(days = listOf(FeedSamples.yesterday, FeedSamples.earlier), truncated = true)

    /** 选择要看的应用，再加一类: 筛选标签那一排多一个"清除筛选"。 */
    private val filtered = FeedSamples.state(
        days = FeedSamples.days.map { day -> day.copy(rows = day.rows.filter { it.packageName == "com.example.chat" && it.change.kind != FeedKind.INFO }) },
        kinds = setOf(FeedKind.PERMISSION, FeedKind.SIGNATURE),
        app = FeedSamples.apps[1],
    )

    private val noMatch = FeedSamples.state(days = emptyList(), hasRecords = true, kinds = setOf(FeedKind.BACKGROUND_ACCESS))

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun list_light_zh() = capture("feed_list_light_zh", dark = false, FeedSamples.state())

    @Test
    @Config(fontScale = 2.0f)
    fun list_dark_en_font200() = capture("feed_list_dark_en_font200", dark = true, FeedSamples.state())

    @Test
    fun list_light_en() = capture("feed_list_light_en", dark = false, FeedSamples.state())

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun list_dark_zh_font200() = capture("feed_list_dark_zh_font200", dark = true, FeedSamples.state())

    @Test
    fun history_dark_en() = capture("feed_history_dark_en", dark = true, history)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun history_light_zh() = capture("feed_history_light_zh", dark = false, history)

    @Test
    fun filtered_light_en() = capture("feed_filtered_light_en", dark = false, filtered)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun filtered_dark_zh() = capture("feed_filtered_dark_zh", dark = true, filtered)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun empty_light_zh() = capture("feed_empty_light_zh", dark = false, FeedSamples.state(days = emptyList()))

    @Test
    fun empty_dark_en() = capture("feed_empty_dark_en", dark = true, FeedSamples.state(days = emptyList()))

    @Test
    @Config(fontScale = 2.0f)
    fun empty_light_en_font200() = capture("feed_empty_light_en_font200", dark = false, FeedSamples.state(days = emptyList()))

    @Test
    fun unchecked_light_en() = capture("feed_unchecked_light_en", dark = false, FeedSamples.state(days = emptyList(), everRefreshed = false))

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun unchecked_dark_zh_font200() =
        capture("feed_unchecked_dark_zh_font200", dark = true, FeedSamples.state(days = emptyList(), everRefreshed = false))

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun nomatch_light_zh() = capture("feed_nomatch_light_zh", dark = false, noMatch)

    @Test
    @Config(fontScale = 2.0f)
    fun nomatch_dark_en_font200() = capture("feed_nomatch_dark_en_font200", dark = true, noMatch)

    @Test
    fun unreadable_light_en() = capture(
        "feed_unreadable_light_en",
        dark = false,
        FeedSamples.state(
            days = listOf(FeedSamples.today),
            unreadable = Reading.Reason.FAILED,
            appsLastOk = FeedSamples.NOW - 6 * 3_600_000L,
            refreshFailed = true,
        ),
    )

    @Test
    fun picker_light_en() {
        show(dark = false, FeedSamples.state(), picker = true)
        composeRule.captureDialog("feed_picker_light_en")
    }

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun picker_dark_zh_font200() {
        show(dark = true, FeedSamples.state(app = FeedSamples.apps[3]), picker = true)
        composeRule.captureDialog("feed_picker_dark_zh_font200")
    }
}
