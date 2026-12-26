package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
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
     */
    private fun capture(
        name: String,
        dark: Boolean,
        state: AppDetailUiState = DetailSamples.state(),
        initial: DetailExpansion = DetailExpansion(),
        scrollTo: String? = null,
    ) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                AppDetailScreen(state = state, actions = DetailActions(), initial = initial)
            }
        }
        if (scrollTo != null) composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(scrollTo, substring = true))
        composeRule.captureScreen(name)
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
    fun permissions_light_en() = capture("detail_permissions_light_en", dark = false, scrollTo = "Read contacts")

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun permissions_dark_zh() = capture("detail_permissions_dark_zh", dark = true, scrollTo = "读取通讯录")

    @Test
    @Config(fontScale = 2.0f)
    fun permissions_dark_en_font200() = capture("detail_permissions_dark_en_font200", dark = true, scrollTo = "Not granted (seen off since")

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

    /** 没有列表的状态（没有记录）: 直接拍。 */
    private fun capture0(name: String, dark: Boolean, state: AppDetailUiState) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { AppDetailScreen(state = state, actions = DetailActions()) }
        }
        composeRule.captureScreen(name)
    }
}
