package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.capture.StopReason
import io.github.handsomevictor.accessmonitor.core.capture.SessionSort
import io.github.handsomevictor.accessmonitor.captureDialog
import io.github.handsomevictor.accessmonitor.captureMenu
import io.github.handsomevictor.accessmonitor.captureScreen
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
 * 抓包页（开始之前、系统询问之前的说明、没能开始、正在抓、正在停止、停了以后、以前的抓包）、挑应用的页面和抓包结果页的截图。
 * 图标是占位块（截图里不加载真的图标）。例子里的应用、域名和地址都是编的。带着外壳（底部导航）的抓包页在 ShellScreenshotTest 里。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class CaptureScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val zone = TimeZone.getDefault()

    // 时间按时区显示: 固定成 UTC，换一台电脑截出来的图才一样。
    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private companion object {
        /** 拍的那一项和顶栏之间留的空（像素）。 */
        const val GAP_BELOW_BAR = 40f
    }

    /** 拍之前把列表（[listTag]）里符合 [top] 的那一项滚到顶栏的下沿。 */
    private fun scrollToTop(listTag: String, top: SemanticsMatcher) {
        val list = composeRule.onNodeWithTag(listTag)
        list.performScrollToNode(top)
        val bar = composeRule.onNodeWithTag(TestTags.TOP_BAR).fetchSemanticsNode().boundsInRoot.bottom
        val y = composeRule.onNode(top).fetchSemanticsNode().boundsInRoot.top
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> val _ = scroll(0f, y - bar - GAP_BELOW_BAR) }
    }

    /**
     * 拍抓包页。
     *
     * @param top 拍之前把符合它的那一项滚到顶栏的下沿。不给就从页面最上面拍。
     */
    private fun page(name: String, dark: Boolean, state: CaptureUiState, initial: CaptureExpansion = CaptureExpansion(), top: SemanticsMatcher? = null) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { CaptureScreen(state = state, actions = CaptureActions(), initial = initial) }
        }
        if (top != null) scrollToTop(TestTags.CAPTURE_LIST, top)
        composeRule.captureScreen(name)
    }

    /** 以前的抓包: 从它的标题拍起（上面的开始区另外拍）。 */
    private fun history(name: String, dark: Boolean) =
        page(name, dark, CaptureSamples.history(), top = isHeading() and (says("Earlier captures", exact = true) or says("以前的抓包", exact = true)))

    /** 拍挑应用的页面。 */
    private fun picker(name: String, dark: Boolean, state: PickerUiState = CaptureSamples.picker(), query: String = "", top: SemanticsMatcher? = null) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { CapturePickerScreen(state = state, query = query, actions = PickerActions()) }
        }
        if (top != null) scrollToTop(TestTags.PICKER_LIST, top)
        composeRule.captureScreen(name)
    }

    private fun tagged(tag: String) = hasTestTag(tag)

    /** 聊天这个应用展开着，它下面的 example.com 也展开着。 */
    private val expanded = SessionExpansion(
        apps = setOf(CaptureSamples.CHAT),
        lines = setOf(SessionExpansion.lineKey(CaptureSamples.CHAT, "example.com")),
    )

    /**
     * 拍抓包结果页。
     *
     * @param top 拍之前把符合它的那一项滚到顶栏的下沿。不给就从页面最上面拍。
     */
    private fun session(
        name: String,
        dark: Boolean,
        state: SessionUiState = CaptureSamples.session(),
        initial: SessionExpansion = SessionExpansion(),
        top: SemanticsMatcher? = null,
    ) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { SessionScreen(state = state, actions = SessionActions(), initial = initial) }
        }
        if (top != null) scrollToTop(TestTags.SESSION_LIST, top)
        composeRule.captureScreen(name)
    }

    private fun app(name: String) = hasTestTag(TestTags.SESSION_APP) and says(name, exact = true)

    // ---------------------------------------------------------------- 抓包页，开始之前

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun ready_light_zh() = page("capture_ready_light_zh", dark = false, state = CaptureSamples.ready())

    @Test
    fun ready_dark_en() = page("capture_ready_dark_en", dark = true, state = CaptureSamples.ready())

    @Test
    @Config(fontScale = 2.0f)
    fun ready_light_en_font200() = page("capture_ready_light_en_font200", dark = false, state = CaptureSamples.ready())

    /** 200% 字体下第一屏放不下: 从"抓多久"拍起，看选项、范围和开始按钮。 */
    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun ready_lower_dark_zh_font200() = page(
        "capture_ready_lower_dark_zh_font200",
        dark = true,
        state = CaptureSamples.ready().copy(setup = CaptureSetup(durationMinutes = 0)),
        top = isHeading() and says("抓多久", exact = true),
    )

    /** 只抓选中的应用，选了两个。 */
    @Test
    fun picked_light_en() = page("capture_picked_light_en", dark = false, state = CaptureSamples.picked(2))

    /** 只抓选中的应用，一个都没选: 页面底部的开始按钮是灰的，上面写着为什么。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun nothing_selected_dark_zh() = page("capture_nothing_selected_dark_zh", dark = true, state = CaptureSamples.picked(0))

    @Test
    @Config(fontScale = 2.0f)
    fun nothing_selected_light_en_font200() = page(
        "capture_nothing_selected_light_en_font200",
        dark = false,
        state = CaptureSamples.picked(0),
        top = isHeading() and says("Which apps", exact = true),
    )

    // ---------------------------------------------------------------- 全部应用，除了选中的

    /** 第三种范围，挑了两个不抓的: 下面写着不抓几个、是谁，和一句不抓的应用会怎样。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun except_light_zh() = page(
        "capture_except_light_zh",
        dark = false,
        state = CaptureSamples.excepting(2),
        top = isHeading() and says("抓哪些应用", exact = true),
    )

    @Test
    fun except_dark_en() = page(
        "capture_except_dark_en",
        dark = true,
        state = CaptureSamples.excepting(2),
        top = isHeading() and says("Which apps", exact = true),
    )

    @Test
    @Config(fontScale = 2.0f)
    fun except_light_en_font200() = page(
        "capture_except_light_en_font200",
        dark = false,
        state = CaptureSamples.excepting(2),
        top = tagged(TestTags.CAPTURE_SCOPE_EXCEPT),
    )

    /** 第三种范围，一个都没选: 页面底部的开始按钮是灰的，上面写着还没有选不抓的应用。 */
    @Test
    fun nothing_excluded_light_en() = page(
        "capture_nothing_excluded_light_en",
        dark = false,
        state = CaptureSamples.excepting(0),
        top = isHeading() and says("Which apps", exact = true),
    )

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun nothing_excluded_dark_zh_font200() = page(
        "capture_nothing_excluded_dark_zh_font200",
        dark = true,
        state = CaptureSamples.excepting(0),
        top = isHeading() and says("抓哪些应用", exact = true),
    )

    // ---------------------------------------------------------------- 开始以后会怎样

    private val unlimited = CaptureSamples.ready().copy(setup = CaptureSetup(durationMinutes = 0))

    /** 选了不限时: 最后一条写它不会自己停。下面是固定在页面底部的开始按钮。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun after_unlimited_light_zh() =
        page("capture_after_unlimited_light_zh", dark = false, state = unlimited, top = isHeading() and says("开始以后", exact = true))

    @Test
    fun after_unlimited_dark_en() =
        page("capture_after_unlimited_dark_en", dark = true, state = unlimited, top = isHeading() and says("After you start", exact = true))

    /** 限时的，200% 字体: 四条说明，和固定在页面底部的开始按钮。 */
    @Test
    @Config(fontScale = 2.0f)
    fun after_dark_en_font200() =
        page("capture_after_dark_en_font200", dark = true, state = CaptureSamples.ready(), top = isHeading() and says("After you start", exact = true))

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun after_light_zh_font200() =
        page("capture_after_light_zh_font200", dark = false, state = CaptureSamples.ready(), top = isHeading() and says("开始以后", exact = true))

    // ---------------------------------------------------------------- 系统询问之前的说明

    private val consent = CaptureSamples.ready().copy(phase = CapturePhase.Consent)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun consent_light_zh() = page("capture_consent_light_zh", dark = false, state = consent)

    @Test
    @Config(fontScale = 2.0f)
    fun consent_dark_en_font200() = page("capture_consent_dark_en_font200", dark = true, state = consent)

    // ---------------------------------------------------------------- 没能开始

    private fun problem(problem: StartProblem) = CaptureSamples.ready().copy(problem = problem)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun problem_vpn_light_zh() = page("capture_problem_vpn_light_zh", dark = false, state = problem(StartProblem.OTHER_VPN_ACTIVE))

    @Test
    fun problem_declined_dark_en() = page("capture_problem_declined_dark_en", dark = true, state = problem(StartProblem.CONSENT_DECLINED))

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun problem_network_light_zh_font200() =
        page("capture_problem_network_light_zh_font200", dark = false, state = problem(StartProblem.NO_NETWORK))

    /** 没有联网权限: 说明下面有一个按钮，去系统里本应用的"应用信息"页。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun problem_permission_light_zh() =
        page("capture_problem_permission_light_zh", dark = false, state = problem(StartProblem.NO_NETWORK_PERMISSION))

    /** 最长的那一句，200% 字体。 */
    @Test
    @Config(fontScale = 2.0f)
    fun problem_permission_dark_en_font200() =
        page("capture_problem_permission_dark_en_font200", dark = true, state = problem(StartProblem.NO_NETWORK_PERMISSION))

    /** 这部手机打不开系统的那个确认框。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun problem_unavailable_dark_zh() =
        page("capture_problem_unavailable_dark_zh", dark = true, state = problem(StartProblem.CONSENT_UNAVAILABLE))

    @Test
    @Config(fontScale = 2.0f)
    fun problem_unavailable_light_en_font200() =
        page("capture_problem_unavailable_light_en_font200", dark = false, state = problem(StartProblem.CONSENT_UNAVAILABLE))

    // ---------------------------------------------------------------- 通知发不出来

    @Test
    fun notify_blocked_light_en() = page(
        "capture_notify_blocked_light_en",
        dark = false,
        state = CaptureSamples.ready().copy(notification = StopNotification.BLOCKED),
        top = isHeading() and says("After you start", exact = true),
    )

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun notify_channel_dark_zh() = page(
        "capture_notify_channel_dark_zh",
        dark = true,
        state = CaptureSamples.ready().copy(notification = StopNotification.CHANNEL_OFF),
        top = isHeading() and says("开始以后", exact = true),
    )

    // ---------------------------------------------------------------- 正在抓

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun running_light_zh() = page("capture_running_light_zh", dark = false, state = CaptureSamples.running())

    @Test
    fun running_dark_en() = page("capture_running_dark_en", dark = true, state = CaptureSamples.running())

    /** 不限时，只抓选中的五个应用: 范围写出前三个的名称（其中一个已经卸载，写的是包名），后面是"还有 2 个"。 */
    @Test
    @Config(fontScale = 2.0f)
    fun running_unlimited_light_en_font200() = page(
        "capture_running_unlimited_light_en_font200",
        dark = false,
        state = CaptureSamples.running(endsAt = null, selected = CaptureSamples.FIVE_SELECTED),
    )

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun running_unlimited_dark_zh_font200() = page(
        "capture_running_unlimited_dark_zh_font200",
        dark = true,
        state = CaptureSamples.running(endsAt = null, selected = CaptureSamples.FIVE_SELECTED),
    )

    /** 同上，正常字体。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun running_selected_light_zh() = page(
        "capture_running_selected_light_zh",
        dark = false,
        state = CaptureSamples.running(selected = CaptureSamples.FIVE_SELECTED),
    )

    /** 抓的是全部应用，除了四个: 范围下面多一项，写出不抓的前三个（其中一个已经卸载，写的是包名），后面是"还有 1 个"。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun running_except_light_zh() = page(
        "capture_running_except_light_zh",
        dark = false,
        state = CaptureSamples.running(excluded = CaptureSamples.FOUR_EXCLUDED),
    )

    @Test
    @Config(fontScale = 2.0f)
    fun running_except_dark_en_font200() = page(
        "capture_running_except_dark_en_font200",
        dark = true,
        state = CaptureSamples.running(excluded = CaptureSamples.FOUR_EXCLUDED),
        top = says("When it stops", exact = true),
    )

    /** 刚开始，一条都还没记到；通知发不出来。 */
    @Test
    fun running_empty_light_en() = page(
        "capture_running_empty_light_en",
        dark = false,
        state = CaptureSamples.running(recorded = false).copy(notification = StopNotification.BLOCKED),
    )

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun stopping_light_zh() = page("capture_stopping_light_zh", dark = false, state = CaptureSamples.history().copy(phase = CapturePhase.Stopping))

    @Test
    @Config(fontScale = 2.0f)
    fun stopping_dark_en_font200() =
        page("capture_stopping_dark_en_font200", dark = true, state = CaptureSamples.history().copy(phase = CapturePhase.Stopping))

    // ---------------------------------------------------------------- 停了以后

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun ended_time_up_light_zh() = page("capture_ended_time_up_light_zh", dark = false, state = CaptureSamples.ended(StopReason.TIME_UP))

    @Test
    fun ended_revoked_dark_en() = page("capture_ended_revoked_dark_en", dark = true, state = CaptureSamples.ended(StopReason.REVOKED))

    @Test
    @Config(fontScale = 2.0f)
    fun ended_user_light_en_font200() = page("capture_ended_user_light_en_font200", dark = false, state = CaptureSamples.ended(StopReason.USER))

    /** VPN 没建起来: 没有结果可看，只有"关闭"。 */
    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun ended_failed_dark_zh_font200() =
        page("capture_ended_failed_dark_zh_font200", dark = true, state = CaptureSamples.ended(StopReason.START_FAILED, sessionId = null))

    // ---------------------------------------------------------------- 抓包要知道的几件事

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun limits_open_light_zh() = page(
        "capture_limits_open_light_zh",
        dark = false,
        state = CaptureSamples.ready(),
        initial = CaptureExpansion(limitsOpen = true),
        top = tagged(TestTags.CAPTURE_LIMITS),
    )

    @Test
    @Config(fontScale = 2.0f)
    fun limits_open_dark_en_font200() = page(
        "capture_limits_open_dark_en_font200",
        dark = true,
        state = CaptureSamples.ready(),
        initial = CaptureExpansion(limitsOpen = true),
        top = tagged(TestTags.CAPTURE_LIMITS),
    )

    // ---------------------------------------------------------------- 挑应用的页面

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun picker_list_light_zh() = picker("picker_list_light_zh", dark = false)

    @Test
    @Config(fontScale = 2.0f)
    fun picker_list_dark_en_font200() = picker("picker_list_dark_en_font200", dark = true)

    /** 桌面上没有图标的那一组，和没有名称、只有包名的应用。 */
    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun picker_hidden_dark_zh_font200() =
        picker("picker_hidden_dark_zh_font200", dark = true, top = tagged(TestTags.PICKER_APP) and says("Suite Mail", exact = true))

    @Test
    fun picker_hidden_light_en() = picker("picker_hidden_light_en", dark = false, top = tagged(TestTags.PICKER_APP) and says("Suite Calendar", exact = true))

    /** 挑不抓的应用: 标题、搜索框下面的一句话、"不抓几个"都是这一种的说法。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun picker_except_light_zh() = picker("picker_except_light_zh", dark = false, state = CaptureSamples.pickerExcept())

    @Test
    @Config(fontScale = 2.0f)
    fun picker_except_dark_en_font200() = picker("picker_except_dark_en_font200", dark = true, state = CaptureSamples.pickerExcept())

    @Test
    fun picker_no_match_light_en() =
        picker("picker_no_match_light_en", dark = false, state = CaptureSamples.picker().copy(apps = emptyList(), hidden = emptyList()), query = "zzz")

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun picker_empty_dark_zh() = picker("picker_empty_dark_zh", dark = true, state = PickerUiState(loading = false))

    // ---------------------------------------------------------------- 抓包页，以前的抓包

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun history_light_zh() = history("capture_history_light_zh", dark = false)

    @Test
    @Config(fontScale = 2.0f)
    fun history_dark_en_font200() = history("capture_history_dark_en_font200", dark = true)

    @Test
    fun history_light_en() = history("capture_history_light_en", dark = false)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun history_dark_zh_font200() = history("capture_history_dark_zh_font200", dark = true)

    // ---------------------------------------------------------------- 抓包结果页

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun result_light_zh() = session("session_result_light_zh", dark = false)

    @Test
    fun result_dark_en() = session("session_result_dark_en", dark = true)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun result_light_zh_font200() = session("session_result_light_zh_font200", dark = false)

    /** 还在进行的那一次: 标题写"目前记到的连接"，持续时间写还在进行，右上角没有删除。 */
    @Test
    fun live_light_en() = session("session_live_light_en", dark = false, state = CaptureSamples.session(CaptureSamples.LIVE, live = true))

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun live_dark_zh() = session("session_live_dark_zh", dark = true, state = CaptureSamples.session(CaptureSamples.LIVE, live = true))

    @Test
    @Config(fontScale = 2.0f)
    fun live_dark_en_font200() =
        session("session_live_dark_en_font200", dark = true, state = CaptureSamples.session(CaptureSamples.LIVE, live = true))

    /** 正在抓，抓包开始以后还没有往库里写过。 */
    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun live_unwritten_light_zh_font200() = session("session_live_unwritten_light_zh_font200", dark = false, state = CaptureSamples.liveUnwritten())

    // ---------------------------------------------------------------- 全部应用里去掉了几个的那一次

    @Test
    fun except_light_en() = session("session_except_light_en", dark = false, state = CaptureSamples.session(excluded = CaptureSamples.FOUR_EXCLUDED))

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun except_dark_zh_font200() =
        session("session_except_dark_zh_font200", dark = true, state = CaptureSamples.session(excluded = CaptureSamples.FOUR_EXCLUDED))

    // ---------------------------------------------------------------- 排序

    private val sortRow get() = tagged(TestTags.SESSION_SORT)

    /** 按名称排: 按钮上写着现在的排法，下面的应用是照名称排的。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun sort_name_light_zh() =
        session("session_sort_name_light_zh", dark = false, state = CaptureSamples.session(sort = SessionSort.NAME), top = sortRow)

    @Test
    @Config(fontScale = 2.0f)
    fun sort_connections_dark_en_font200() =
        session("session_sort_connections_dark_en_font200", dark = true, state = CaptureSamples.session(sort = SessionSort.CONNECTIONS), top = sortRow)

    private fun sortMenu(name: String, dark: Boolean, sort: SessionSort) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                SessionScreen(state = CaptureSamples.session(sort = sort), actions = SessionActions(), initial = SessionExpansion(sorting = true))
            }
        }
        // 菜单跟着按钮: 字大的时候按钮在第一屏的下面，还没有排出来，先滚到它。
        scrollToTop(TestTags.SESSION_LIST, tagged(TestTags.SESSION_SORT))
        composeRule.captureMenu(name)
    }

    /** 点开排序的菜单: 三个选项，现在用的那个前面有一个勾。 */
    @Test
    fun sort_menu_light_en() = sortMenu("session_sort_menu_light_en", dark = false, sort = SessionSort.TRAFFIC)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun sort_menu_dark_zh_font200() = sortMenu("session_sort_menu_dark_zh_font200", dark = true, sort = SessionSort.CONNECTIONS)

    // ---------------------------------------------------------------- 浏览器

    private val chatOpen = SessionExpansion(apps = setOf(CaptureSamples.CHAT))

    /** 聊天是浏览器: 展开以后，去详情页的入口下面多一句话。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun browser_light_zh() = session(
        "session_browser_light_zh",
        dark = false,
        state = CaptureSamples.session(browsers = setOf(CaptureSamples.CHAT)),
        initial = chatOpen,
        top = app("Example Chat"),
    )

    @Test
    @Config(fontScale = 2.0f)
    fun browser_dark_en_font200() = session(
        "session_browser_dark_en_font200",
        dark = true,
        state = CaptureSamples.session(browsers = setOf(CaptureSamples.CHAT)),
        initial = chatOpen,
        top = app("Example Chat"),
    )

    /** 不限时、开得比保留期还久的一次: 概况里在合计的上面多一句说明。一张是还在进行的，一张是后来停了的。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun retention_light_zh() = session("session_retention_light_zh", dark = false, state = CaptureSamples.outlasting(live = true))

    @Test
    fun retention_dark_en() = session("session_retention_dark_en", dark = true, state = CaptureSamples.outlasting(live = false))

    /** 几个应用共用一个内部编号的那一组展开着: 先说明分不清是哪一个，列出名称，下面是连接。 */
    private val sharedOpen = SessionExpansion(apps = setOf(SessionExpansion.sharedKey(CaptureSamples.SUITE_UID)))

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun shared_light_zh() =
        session("session_shared_light_zh", dark = false, state = CaptureSamples.shared(), initial = sharedOpen, top = app("分不清是其中哪一个应用"))

    @Test
    @Config(fontScale = 2.0f)
    fun shared_dark_en_font200() =
        session("session_shared_dark_en_font200", dark = true, state = CaptureSamples.shared(), initial = sharedOpen, top = app("Can't tell which of these apps"))

    /** 收着的时候: 分不清是哪一个的那一组排在认得出的应用后面、认不出的前面；认不出的那一组下面有一行为什么认不出。 */
    @Test
    fun shared_collapsed_light_en() =
        session("session_shared_collapsed_light_en", dark = false, state = CaptureSamples.shared(), top = app("Example Chat"))

    /** 没有正常结束、只抓了选中的应用的那一次。 */
    @Test
    fun unfinished_light_en() = session("session_unfinished_light_en", dark = false, state = CaptureSamples.session(CaptureSamples.UNFINISHED))

    /** 一个应用展开，它下面的一个域名也展开: 从这个应用那一行拍起。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun expanded_light_zh() = session("session_expanded_light_zh", dark = false, initial = expanded, top = app("Example Chat"))

    @Test
    fun expanded_dark_en() = session("session_expanded_dark_en", dark = true, initial = expanded, top = app("Example Chat"))

    @Test
    @Config(fontScale = 2.0f)
    fun expanded_dark_en_font200() = session("session_expanded_dark_en_font200", dark = true, initial = expanded, top = app("Example Chat"))

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun expanded_light_zh_font200() = session("session_expanded_light_zh_font200", dark = false, initial = expanded, top = app("Example Chat"))

    /** 只有地址的那一段，和下面认不出是哪个应用的那一组。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun addresses_dark_zh() = session(
        "session_addresses_dark_zh",
        dark = true,
        initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT, SessionExpansion.UNKNOWN_APP)),
        top = hasTestTag(TestTags.SESSION_LINE) and says("api.example.net", exact = true),
    )

    @Test
    fun addresses_light_en() = session(
        "session_addresses_light_en",
        dark = false,
        initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT, SessionExpansion.UNKNOWN_APP)),
        top = hasTestTag(TestTags.SESSION_LINE) and says("api.example.net", exact = true),
    )

    /** 很长的域名和写全的 IPv6 地址都展开着: 看它们放不下一行时在哪里断开。 */
    private val longExpanded = SessionExpansion(
        apps = setOf(CaptureSamples.CHAT),
        lines = setOf(
            SessionExpansion.lineKey(CaptureSamples.CHAT, CaptureSamples.LONG_HOST),
            SessionExpansion.lineKey(CaptureSamples.CHAT, CaptureSamples.LONG_ADDRESS, addressOnly = true),
        ),
    )

    private fun lineNamed(name: String) = hasTestTag(TestTags.SESSION_LINE) and says(name, exact = true)

    /** 从很长的域名那一行拍起: 域名，和它下面写全的地址。 */
    @Test
    @Config(fontScale = 2.0f)
    fun long_light_en_font200() = session(
        "session_long_light_en_font200",
        dark = false,
        state = CaptureSamples.longNames(),
        initial = longExpanded,
        top = lineNamed(CaptureSamples.LONG_HOST),
    )

    /** 从不知道域名的那个地址拍起: 标题就是写全的地址。 */
    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun long_dark_zh_font200() = session(
        "session_long_dark_zh_font200",
        dark = true,
        state = CaptureSamples.longNames(),
        initial = longExpanded,
        top = lineNamed(CaptureSamples.LONG_ADDRESS),
    )

    /** 最下面的说明: 抓包看得到什么、看不到什么。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun limits_light_zh() = session("session_limits_light_zh", dark = false, top = app("认不出是哪个应用"))

    @Test
    @Config(fontScale = 2.0f)
    fun limits_dark_en_font200() = session("session_limits_dark_en_font200", dark = true, top = says("What a capture can and can't see", exact = true))

    /** 一条连接都没有记到的那一次。 */
    @Test
    fun empty_light_en() = session("session_empty_light_en", dark = false, state = CaptureSamples.session(CaptureSamples.EMPTY))

    /** 库里没有这一次。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun missing_dark_zh() = session("session_missing_dark_zh", dark = true, state = SessionUiState(sessionId = 9, loading = false))

    // ---------------------------------------------------------------- 删除前的确认

    private fun deleteDialog(name: String, dark: Boolean) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                SessionScreen(state = CaptureSamples.session(), actions = SessionActions(), initial = SessionExpansion(deleting = true))
            }
        }
        composeRule.captureDialog(name)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun delete_light_zh() = deleteDialog("session_delete_light_zh", dark = false)

    @Test
    @Config(fontScale = 2.0f)
    fun delete_dark_en_font200() = deleteDialog("session_delete_dark_en_font200", dark = true)
}
