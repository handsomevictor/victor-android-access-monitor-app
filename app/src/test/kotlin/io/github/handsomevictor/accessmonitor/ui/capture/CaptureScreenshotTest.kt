package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureDialog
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
 * 有记录时的抓包页，和抓包结果页的截图。图标是占位块（截图里不加载真的图标）。
 * 例子里的应用、域名和地址都是编的。一次都没抓过时的抓包页带着外壳拍，在 ShellScreenshotTest 里。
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

    private fun history(name: String, dark: Boolean) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { CaptureScreen(state = CaptureSamples.history(), actions = CaptureActions()) }
        }
        composeRule.captureScreen(name)
    }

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
        if (top != null) {
            val list = composeRule.onNodeWithTag(TestTags.SESSION_LIST)
            list.performScrollToNode(top)
            val bar = composeRule.onNodeWithTag(TestTags.TOP_BAR).fetchSemanticsNode().boundsInRoot.bottom
            val y = composeRule.onNode(top).fetchSemanticsNode().boundsInRoot.top
            list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> val _ = scroll(0f, y - bar - GAP_BELOW_BAR) }
        }
        composeRule.captureScreen(name)
    }

    private fun app(name: String) = hasTestTag(TestTags.SESSION_APP) and says(name, exact = true)

    // ---------------------------------------------------------------- 抓包页，有以前的抓包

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
