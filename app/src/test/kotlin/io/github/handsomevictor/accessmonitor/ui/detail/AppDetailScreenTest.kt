package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.ui.TestTags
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

/** 详情页: 显示什么，点了以后通知谁。状态是直接给的，不经过数据库。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class AppDetailScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = DetailActions(
        onBack = { events += "back" },
        onCopyPackage = { events += "copy:$it" },
        onSetTrusted = { rule, trusted -> events += "trust:$rule:$trusted" },
        onLoadComponents = { events += "components" },
        onOpenSettings = { events += "settings:$it" },
        onSetUpAccess = { events += "setup" },
    )
    private val zone = TimeZone.getDefault()

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(state: AppDetailUiState) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { AppDetailScreen(state = state, actions = actions) }
        }
    }

    /** 把列表滚到写着 [text] 的那一项，再返回它。 */
    private fun scrollTo(text: String, substring: Boolean = false) =
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = substring)).let {
            composeRule.onNodeWithText(text, substring = substring)
        }

    /** 现在屏幕上（和紧挨着屏幕的地方）没有。只适合查刚滚到的位置附近: 列表里离得远的项本来就还没生成。 */
    private fun gone(text: String, substring: Boolean = false) = composeRule.onNodeWithText(text, substring = substring).assertDoesNotExist()

    /** 整个列表里哪儿都没有: 把列表从头滚到尾去找。查完列表停在最下面。 */
    private fun nowhere(text: String, substring: Boolean = false) {
        val found = try {
            composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = substring))
            true
        } catch (_: AssertionError) {
            false
        }
        assertFalse("不应该有: $text", found)
    }

    @Test
    fun `头部 - 名称、包名、标签；版本、安装来源和时间在下面的应用信息里`() {
        show(DetailSamples.state())
        composeRule.onNodeWithText("Example Chat").assertIsDisplayed()
        composeRule.onNodeWithText("com.example.chat").assertIsDisplayed()
        composeRule.onNodeWithText("User app").assertIsDisplayed()
        gone("No home-screen icon")
        scrollTo("App info").assertIsDisplayed()
        scrollTo("4.12.0 (4120)").assertIsDisplayed()
        scrollTo("com.example.store").assertIsDisplayed()
        scrollTo("May 11, 2025, 12:00", substring = true).assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 摘要

    @Test
    fun `摘要 - 在头部下面、一打开就看得到 - 几条提示、最严重的一条、拿到了哪几类数据`() {
        show(DetailSamples.state())
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assertIsDisplayed()
        val open = DetailSamples.findings.count { !it.trusted }
        val top = DetailSamples.state().summary.top!!
        summary.assert(hasAnyDescendant(hasText(if (open == 1) "1 alert" else "$open alerts")))
        summary.assert(hasAnyDescendant(hasText("Most serious: ", substring = true)))
        summary.assert(hasAnyDescendant(hasText(top.severity.name, ignoreCase = true)))
        summary.assert(hasAnyDescendant(hasText("Can access: ", substring = true)))
        // 摘要在"提示"分区的上面。
        val summaryTop = summary.fetchSemanticsNode().boundsInRoot.top
        val alertsTop = composeRule.onNodeWithText("Alerts").fetchSemanticsNode().boundsInRoot.top
        assertTrue(summaryTop < alertsTop)
    }

    @Test
    fun `摘要 - 没有提示、没有敏感权限时照实写，不写安全`() {
        show(DetailSamples.state(findings = emptyList(), permissions = emptyMap(), ops = emptyMap(), special = emptyList()))
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assert(hasAnyDescendant(hasText("No alerts")))
        summary.assert(hasAnyDescendant(hasText("No access to sensitive data granted")))
        gone("Most serious", substring = true)
        gone("safe", substring = true)
    }

    @Test
    fun `摘要 - 读不到访问记录时在摘要里就说，不让没有提示被当成查过了`() {
        show(DetailSamples.state(findings = emptyList(), ops = null, accessUnreadable = Reading.Reason.NOT_GRANTED))
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assert(hasAnyDescendant(hasText("No alerts")))
        summary.assert(hasAnyDescendant(hasText("Recent access can't be read, so alerts that rely on it can't appear.")))
    }

    @Test
    fun `摘要 - 读得到访问记录时没有这一句`() {
        show(DetailSamples.state())
        gone("Recent access can't be read", substring = true)
    }

    @Test
    fun `摘要 - 信任的提示不算进条数，单独写一句`() {
        val trusted = DetailSamples.findings.map { it.copy(trusted = true) }
        show(DetailSamples.state(findings = trusted))
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assert(hasAnyDescendant(hasText("No alerts")))
        summary.assert(hasAnyDescendant(hasText("${trusted.size} alerts you trust are not counted")))
        gone("Most serious", substring = true)
    }

    @Test
    fun `摘要 - 卸载了的 App 查不到权限，不写拿到了什么`() {
        show(DetailSamples.state(removedAt = NOW))
        composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY).assertIsDisplayed()
        gone("Can access", substring = true)
        gone("No access to sensitive data granted")
    }

    @Test
    fun `系统应用、没有桌面图标、没有版本名、没有安装来源 - 都写明`() {
        show(DetailSamples.state(app = DetailSamples.app.copy(isSystem = true, hasLauncher = false, versionName = null, installer = null, label = "")))
        composeRule.onNodeWithText("System app").assertIsDisplayed()
        composeRule.onNodeWithText("No home-screen icon").assertIsDisplayed()
        // 没有名称时用包名当标题，所以包名出现两次。
        assertEquals(2, composeRule.onAllNodes(hasText("com.example.chat")).fetchSemanticsNodes().size)
        scrollTo("4120").assertIsDisplayed()
        scrollTo("Not recorded by the system (normal for preinstalled apps)").assertIsDisplayed()
    }

    @Test
    fun `包名 - 长按复制，旁边的按钮也能复制`() {
        show(DetailSamples.state())
        composeRule.onNodeWithText("com.example.chat").performTouchInput { longClick() }
        composeRule.onNodeWithContentDescription("Copy package name").performClick()
        assertEquals(listOf("copy:com.example.chat", "copy:com.example.chat"), events)
    }

    @Test
    fun `返回按钮`() {
        show(DetailSamples.state())
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("back"), events)
    }

    @Test
    fun `提示 - 默认收着；点开看到依据和首次发现的时间`() {
        show(DetailSamples.state())
        val title = scrollTo("Permission is off, yet access was recorded")
        gone("Camera is not granted", substring = true)
        title.performClick()
        scrollTo("• Camera is not granted (seen off since May 26, 2026, 12:00", substring = true).assertIsDisplayed()
        scrollTo("• Camera in the background, Jun 15, 2026, 9:00", substring = true).assertIsDisplayed()
        scrollTo("First noticed Jun 15, 2026, 10:00", substring = true).assertIsDisplayed()
        nowhere("Lowered because", substring = true)
        scrollTo("Permission is off, yet access was recorded").performClick()
        gone("Camera is not granted", substring = true)
    }

    @Test
    fun `提示 - 我信任的开关通知出去；已信任的标出来并且开关是开着的`() {
        show(DetailSamples.state())
        scrollTo("Permission is off, yet access was recorded").performClick()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(isToggleable())
        composeRule.onNode(isToggleable()).assertIsOff().performClick()
        assertEquals(listOf("trust:R19:true"), events)
        scrollTo("Permission is off, yet access was recorded").performClick()
        events.clear()
        scrollTo("Can see the list of installed apps (trusted)").performClick()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(isToggleable())
        composeRule.onNode(isToggleable()).assertIsOn().performClick()
        assertEquals(listOf("trust:R15:false"), events)
    }

    @Test
    fun `级别被调低的提示 - 展开后写明`() {
        show(DetailSamples.state(findings = listOf(DetailSamples.findings[1].copy(downgraded = true))))
        scrollTo("Used location, camera or microphone in the background in the last 24 hours").performClick()
        scrollTo("Lowered because this is a preinstalled system component").assertIsDisplayed()
    }

    @Test
    fun `没有提示 - 写明没有`() {
        show(DetailSamples.state(findings = emptyList()))
        scrollTo("No alerts for this app.").assertIsDisplayed()
        nowhere("I trust this", substring = true)
    }

    @Test
    fun `权限 - 按类别分组，写着授予情况和访问记录`() {
        show(DetailSamples.state())
        scrollTo("Precise location").assertIsDisplayed()
        scrollTo("Granted · only while in use\nLast use in the foreground: Jun 14, 2026, 10:00", substring = true).assertIsDisplayed()
        scrollTo("Location in the background").assertIsDisplayed()
        // 相机: 没授予，却有后台访问，还有被系统拒绝的记录。三样都是事实，都列出来。
        scrollTo("Not granted (seen off since May 26, 2026, 12:00", substring = true).assertIsDisplayed()
        scrollTo("Last blocked by the system: Jun 13, 2026, 10:00", substring = true).assertIsDisplayed()
        // 麦克风: 授予了，访问记录里只有前台的。
        scrollTo("Granted\nLast use in the foreground: Jun 13, 2026, 12:00", substring = true).assertIsDisplayed()
        // 大致位置和通讯录: 授予了，没有访问记录。
        // 一行的标题和状态读成一项，所以能按"这一行里两样都有"来找。
        for (title in listOf("Approximate location", "Read contacts")) {
            composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title))
            composeRule.onNode(hasText(title) and hasText("Granted\nNo use on record")).assertIsDisplayed()
        }
    }

    @Test
    fun `不需要权限的访问（剪贴板）也列出来`() {
        show(DetailSamples.state())
        scrollTo("Clipboard · read_clipboard").assertIsDisplayed()
        scrollTo("Access without a matching permission\nLast use in the foreground: Jun 15, 2026, 6:00", substring = true).assertIsDisplayed()
    }

    @Test
    fun `归不了类但要用户同意的权限单独一组`() {
        show(DetailSamples.state())
        scrollTo("Other permissions that need your consent").assertIsDisplayed()
        scrollTo("POST_NOTIFICATIONS").assertIsDisplayed()
    }

    @Test
    fun `其余权限 - 默认折叠，点开才列出来`() {
        show(DetailSamples.state())
        val row = scrollTo("Other permissions (4)")
        gone("INTERNET")
        row.performClick()
        scrollTo("INTERNET").assertIsDisplayed()
        scrollTo("com.example.chat.permission.INTERNAL").assertIsDisplayed()
        scrollTo("Other permissions (4)").performClick()
        gone("INTERNET")
    }

    @Test
    fun `特殊权限 - 开着的列出来；一个都没开时写明`() {
        show(DetailSamples.state())
        scrollTo("Notification access").assertIsDisplayed()
        scrollTo("Display over other apps").assertIsDisplayed()
    }

    @Test
    fun `特殊权限一个都没开 - 写明没有`() {
        show(DetailSamples.state(special = emptyList()))
        scrollTo("No special access is on.").assertIsDisplayed()
    }

    @Test
    fun `读不到的特殊权限 - 写明是哪一项、为什么，并且不说没有开着的`() {
        show(
            DetailSamples.state(
                special = emptyList(),
                specialUnreadable = listOf(SpecialUnreadableUi(SpecialAccessType.ACCESSIBILITY, Reading.Reason.UNSUPPORTED)),
            ),
        )
        scrollTo("Can't read \"Accessibility service\": not supported on this system").assertIsDisplayed()
        nowhere("No special access is on.")
    }

    @Test
    fun `读不到访问记录 - 写明原因，权限照常列，不写没有访问记录`() {
        show(DetailSamples.state(ops = null, accessUnreadable = Reading.Reason.NOT_GRANTED))
        scrollTo("Can't read recent access: not authorised", substring = true).assertIsDisplayed()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Not granted (seen off since", substring = true))
        // 分区标题和权限的名称都叫 Camera。
        assertEquals(2, composeRule.onAllNodes(hasText("Camera")).fetchSemanticsNodes().size)
        nowhere("No use on record", substring = true)
        nowhere("Last use", substring = true)
        nowhere("Last blocked", substring = true)
    }

    @Test
    fun `没有申请任何权限 - 写明`() {
        show(DetailSamples.state(permissions = emptyMap(), ops = emptyMap()))
        scrollTo("This app requests no permissions.").assertIsDisplayed()
        nowhere("Other permissions", substring = true)
    }

    @Test
    fun `技术信息 - 默认折叠；点开时才去读组件，并列出各项`() {
        show(DetailSamples.state())
        val row = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details")).let { composeRule.onNode(expandRow("Technical details")) }
        gone("UID")
        assertEquals(emptyList<String>(), events)
        row.performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("components"), events)
        scrollTo("UID").assertIsDisplayed()
        scrollTo("10234").assertIsDisplayed()
        scrollTo("Target SDK").assertIsDisplayed()
        scrollTo("Shared user ID").assertIsDisplayed()
        scrollTo("0f1e2d3c4b5a69788796a5b4c3d2e1f00f1e2d3c4b5a69788796a5b4c3d2e1f0").assertIsDisplayed()
        scrollTo("Declared services (2)").assertIsDisplayed()
        scrollTo("com.example.chat.push.PushService\ncom.example.chat.sync.SyncService").assertIsDisplayed()
        scrollTo("Receivers that start at boot (1)").assertIsDisplayed()
    }

    @Test
    fun `技术信息 - 组件还在读、读不到、一个都没有，三种情况分得清`() {
        show(DetailSamples.state(components = ComponentsUi.Unreadable(Reading.Reason.FAILED)))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details"))
        composeRule.onNode(expandRow("Technical details")).performClick()
        scrollTo("Can't read declared components: the call failed", substring = true).assertIsDisplayed()
        nowhere("Declared services", substring = true)
        nowhere("Receivers that start at boot", substring = true)
    }

    @Test
    fun `技术信息 - 正在读`() {
        show(DetailSamples.state(components = ComponentsUi.Loading))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details"))
        composeRule.onNode(expandRow("Technical details")).performClick()
        scrollTo("Reading…").assertIsDisplayed()
    }

    @Test
    fun `技术信息 - 一个组件都没声明时写 0 个`() {
        show(DetailSamples.state(components = ComponentsUi.Loaded(AppComponents(emptyList(), emptyList()))))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details"))
        composeRule.onNode(expandRow("Technical details")).performClick()
        scrollTo("Declared services (0)").assertIsDisplayed()
        scrollTo("Receivers that start at boot (0)").assertIsDisplayed()
    }

    @Test
    fun `在系统设置中打开 - 通知出去，带着包名`() {
        show(DetailSamples.state())
        scrollTo("Open in system settings").performClick()
        assertEquals(listOf("settings:com.example.chat"), events)
    }

    @Test
    fun `卸载了的 App - 写明已卸载；不列权限，也没有打开系统设置的按钮；提示和技术信息还在`() {
        show(DetailSamples.state(removedAt = NOW - DetailSamples.DAY))
        composeRule.onNodeWithText("Uninstalled Jun 14, 2026, 12:00", substring = true).assertIsDisplayed()
        scrollTo("This app has been uninstalled.", substring = true).assertIsDisplayed()
        scrollTo("Permission is off, yet access was recorded").assertIsDisplayed()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details"))
        composeRule.onNode(expandRow("Technical details")).performClick()
        scrollTo("UID").assertIsDisplayed()
        nowhere("Permissions")
        // 以前的访问还在时间线上（那里有"Camera"这一行），所以看权限列表里才有的那一项。
        nowhere("Read contacts")
        nowhere("Special access")
        nowhere("Open in system settings")
        nowhere("Declared services", substring = true)
        nowhere("Reading…")
        composeRule.waitForIdle()
        assertEquals("卸载了就不去读组件", emptyList<String>(), events)
    }

    @Test
    fun `数据库里没有这个 App - 写明没有记录`() {
        show(AppDetailUiState(packageName = "com.example.unknown", loading = false))
        composeRule.onNodeWithText("There is no record of this app.").assertIsDisplayed()
    }

    @Test
    fun `还在加载 - 不显示任何内容，也不说没有记录`() {
        show(AppDetailUiState(packageName = "com.example.chat"))
        gone("There is no record of this app.")
        gone("Alerts")
        composeRule.onNodeWithText("App details").assertIsDisplayed()
    }

    /** "技术信息"出现两次（分区标题和能点的那一行）: 这里要的是能点的那一行。 */
    private fun expandRow(text: String): SemanticsMatcher =
        hasText(text) and androidx.compose.ui.test.hasClickAction()

    @Test
    fun `读不到访问记录是因为没授权 - 给一个去设置的入口`() {
        show(DetailSamples.state(ops = null, accessUnreadable = Reading.Reason.NOT_GRANTED))
        scrollTo("Set up").performClick()
        assertEquals(listOf("setup"), events)
    }

    @Test
    fun `读不到访问记录是别的原因 - 没有去设置的入口，用户做不了什么`() {
        show(DetailSamples.state(ops = null, accessUnreadable = Reading.Reason.UNSUPPORTED))
        scrollTo("Can't read recent access: not supported on this system", substring = true).assertIsDisplayed()
        nowhere("Set up")
    }

    @Test
    fun `访问记录读得到 - 没有去设置的入口`() {
        show(DetailSamples.state())
        nowhere("Set up")
    }
}
