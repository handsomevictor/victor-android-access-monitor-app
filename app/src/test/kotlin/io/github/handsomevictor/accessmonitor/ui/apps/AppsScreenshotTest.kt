package io.github.handsomevictor.accessmonitor.ui.apps

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.list.AppFilter
import io.github.handsomevictor.accessmonitor.core.list.AppKind
import io.github.handsomevictor.accessmonitor.core.list.AppSort
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 应用页的截图。图标是占位块（截图里不加载真的图标）。例子里的名字和数字都是编的。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class AppsScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val zone = TimeZone.getDefault()

    // 日期按时区显示: 固定成 UTC，换一台电脑截出来的图才一样。
    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun capture(name: String, dark: Boolean, state: AppsUiState, query: String = "") {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { AppsScreen(state = state, query = query, actions = AppsActions()) }
        }
        composeRule.captureScreen(name)
    }

    private val unreadable = listOf(
        UnreadableUi(UnreadableKind.ACCESS, Reading.Reason.NOT_GRANTED),
        UnreadableUi(UnreadableKind.TRAFFIC, Reading.Reason.NOT_GRANTED),
    )

    @Test
    fun list_light_en() = capture("apps_list_light_en", dark = false, AppsSamples.state())

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun list_dark_zh() = capture("apps_list_dark_zh", dark = true, AppsSamples.state())

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun list_light_zh_font200() = capture("apps_list_light_zh_font200", dark = false, AppsSamples.state())

    @Test
    fun filtered_dark_en() = capture(
        "apps_filtered_dark_en",
        dark = true,
        AppsSamples.state(
            rows = AppsSamples.rows.take(2),
            total = 412,
            filter = AppFilter(query = "example", kinds = setOf(AppKind.USER), granted = setOf(DataCategory.CAMERA)),
            sort = AppSort.LAST_ACCESS,
        ),
        query = "example",
    )

    @Test
    @Config(fontScale = 2.0f)
    fun filtered_light_en_font200() = capture(
        "apps_filtered_light_en_font200",
        dark = false,
        AppsSamples.state(rows = AppsSamples.rows.take(2), total = 412, filter = AppFilter(withFindings = true), sort = AppSort.INSTALLED),
    )

    @Test
    fun unreadable_light_en() = capture(
        "apps_unreadable_light_en",
        dark = false,
        AppsSamples.state(rows = AppsSamples.rows.map { it.copy(backgroundBytes = null, latestAccess = null) }, unreadable = unreadable, refreshFailed = true),
    )

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun unreadable_dark_zh() = capture(
        "apps_unreadable_dark_zh",
        dark = true,
        AppsSamples.state(rows = AppsSamples.rows.map { it.copy(backgroundBytes = null, latestAccess = null) }, unreadable = unreadable),
    )

    @Test
    fun nomatch_light_en() = capture(
        "apps_nomatch_light_en",
        dark = false,
        AppsSamples.state(rows = emptyList(), total = 412, filter = AppFilter(query = "zzz", noLauncher = true)),
        query = "zzz",
    )

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun empty_dark_zh() = capture("apps_empty_dark_zh", dark = true, AppsSamples.state(rows = emptyList()))

    @Test
    fun banner_light_en() = capture(
        "apps_banner_light_en",
        dark = false,
        AppsSamples.state(missingGrants = MissingGrants(usageAccess = true, accessRecords = true)),
    )

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun banner_dark_zh_font200() = capture(
        "apps_banner_dark_zh_font200",
        dark = true,
        AppsSamples.state(missingGrants = MissingGrants(usageAccess = false, accessRecords = true)),
    )
}
