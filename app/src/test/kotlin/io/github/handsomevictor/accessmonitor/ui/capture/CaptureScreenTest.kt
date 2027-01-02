package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.capture.CaptureDefaults
import io.github.handsomevictor.accessmonitor.capture.StopReason
import io.github.handsomevictor.accessmonitor.ui.TestTags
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
 * 抓包页: 开始之前的选择、系统询问之前的说明、没能开始的每一种原因、正在抓、正在停止、停了以后，和下面以前的抓包。
 * 状态是直接给的，不经过数据库，也不碰抓包的服务。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class CaptureScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = CaptureActions(
        onOpenSession = { events += "open:$it" },
        onDuration = { events += "duration:$it" },
        onScope = { events += "scope:$it" },
        onPickApps = { events += "pick" },
        onStart = { events += "start" },
        onStop = { events += "stop" },
        onConsentContinue = { events += "continue" },
        onConsentCancel = { events += "cancel" },
        onDismiss = { events += "dismiss" },
        onSetUpNotifications = { events += "notify:$it" },
        onOpenAppInfo = { events += "appInfo" },
        onRefresh = { events += "refresh" },
    )
    private val zone = TimeZone.getDefault()

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(state: CaptureUiState, initial: CaptureExpansion = CaptureExpansion()) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CaptureScreen(state = state, actions = actions, initial = initial) }
        }
    }

    private fun list() = composeRule.onNodeWithTag(TestTags.CAPTURE_LIST)

    private fun rows() = composeRule.onAllNodesWithTag(TestTags.CAPTURE_SESSION)

    private fun row(title: String) = composeRule.onNode(says(title, exact = true) and hasClickAction())

    /** 把写着这段字的那一项滚进屏幕，再返回它。 */
    private fun scrollTo(matcher: SemanticsMatcher) = composeRule.onNode(matcher).also { val _ = list().performScrollToNode(matcher) }

    private fun scrollTo(text: String) = scrollTo(says(text, exact = true))

    private fun nowhere(matcher: SemanticsMatcher) = composeRule.onAllNodes(matcher).assertCountEquals(0)

    private fun button(text: String) = says(text, exact = true) and hasClickAction()

    private fun chip(minutes: Int) = composeRule.onNodeWithTag(TestTags.CAPTURE_DURATION + minutes)

    private fun string(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id).plain()

    private fun start() = composeRule.onNodeWithTag(TestTags.CAPTURE_START)

    /** 列表里某一项排第几。没有这一项时是 -1。 */
    private fun index(key: String): Int = list().fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key)

    // ---------------------------------------------------------------- 开始之前

    @Test
    fun `一次都没抓过 - 抓包是什么、抓多久、抓哪些应用、开始按钮；没有以前的抓包`() {
        show(CaptureSamples.ready())
        composeRule.onNode(says("See where your apps connect", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("While a capture is running, your apps' traffic passes through Watchful first.")).assertIsDisplayed()
        // 它不做什么: 不发给服务器、不解密、不保存内容。它读的只有每条连接开头的域名，照实写。
        composeRule.onNode(
            says(
                "Everything happens on this phone. Nothing is sent to any server, nothing is decrypted, and no content is saved. " +
                    "Watchful only reads the domain name at the start of each connection.",
                exact = true,
            ),
        ).assertIsDisplayed()
        nowhere(says("never looks at the content"))
        composeRule.onNode(says("How long", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("Which apps", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.CAPTURE_START).assertIsDisplayed().assertIsEnabled()
        composeRule.onNode(button("Start capture")).assertIsDisplayed()
        nowhere(says("Earlier captures"))
        rows().assertCountEquals(0)
        // 没有要说的事时不出现任何说明。
        for (tag in listOf(TestTags.CAPTURE_PROBLEM, TestTags.CAPTURE_ENDED, TestTags.CAPTURE_CONSENT, TestTags.CAPTURE_NOTIFY, TestTags.CAPTURE_RUNNING)) {
            composeRule.onAllNodesWithTag(tag).assertCountEquals(0)
        }
    }

    @Test
    fun `数据库的结果还没到 - 开始区已经能用，不等它`() {
        show(CaptureUiState())
        composeRule.onNodeWithTag(TestTags.CAPTURE_START).assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag(TestTags.CAPTURE_START).performClick()
        assertEquals(listOf("start"), events)
    }

    @Test
    fun `抓多久 - 四个选项只能选一个，默认 30 分钟，到时间自动停止；点一个就选它`() {
        show(CaptureSamples.ready())
        assertEquals(listOf(10, 30, 60, CaptureDefaults.UNLIMITED), CaptureDefaults.DURATION_OPTIONS_MINUTES)
        val labels = mapOf(10 to "10 min", 30 to "30 min", 60 to "60 min", CaptureDefaults.UNLIMITED to "No time limit")
        for ((minutes, label) in labels) {
            val node = chip(minutes).assertIsDisplayed()
            assertEquals(listOf(label), spoken(node.fetchSemanticsNode().config))
            // 读屏时是"几个里选一个"。
            assertEquals(Role.RadioButton, node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
            if (minutes == 30) node.assertIsSelected() else node.assertIsNotSelected()
        }
        composeRule.onNode(says("The capture stops by itself when the time is up.", exact = true)).assertIsDisplayed()
        nowhere(says("keeps using battery, until you stop it yourself"))

        chip(CaptureDefaults.UNLIMITED).performClick()
        chip(10).performClick()
        assertEquals(listOf("duration:${CaptureDefaults.UNLIMITED}", "duration:10"), events)
    }

    @Test
    fun `选了不限时 - 写明会一直运行、一直耗电，直到手动停止；连接记录保留多久跟着设置走`() {
        show(CaptureSamples.ready().copy(setup = CaptureSetup(durationMinutes = CaptureDefaults.UNLIMITED)))
        chip(CaptureDefaults.UNLIMITED).assertIsSelected()
        chip(30).assertIsNotSelected()
        composeRule.onNode(
            says(
                "The capture keeps running, and keeps using battery, until you stop it yourself. " +
                    "Connection records are kept for the period set in Settings → Keep history for.",
                exact = true,
            ),
        ).assertIsDisplayed()
        nowhere(says("stops by itself when the time is up"))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 选了不限时`() {
        show(CaptureSamples.ready().copy(setup = CaptureSetup(durationMinutes = CaptureDefaults.UNLIMITED)))
        composeRule.onNode(says("会一直运行并持续耗电，直到你手动停止。连接记录按“设置 → 历史记录保留多久”里选的时间保留。", exact = true)).assertIsDisplayed()
    }

    @Test
    fun `抓哪些应用 - 默认全部应用；这时没有去挑应用的那一行`() {
        show(CaptureSamples.ready())
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_ALL).assertIsSelected()
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_SELECTED).assertIsNotSelected()
        assertEquals(listOf("All apps"), spoken(composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_ALL).fetchSemanticsNode().config))
        assertEquals(listOf("Only apps I choose"), spoken(composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_SELECTED).fetchSemanticsNode().config))
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_PICK).assertCountEquals(0)

        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_SELECTED).performClick()
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_ALL).performClick()
        assertEquals(listOf("scope:ONLY", "scope:ALL"), events)
    }

    @Test
    fun `只抓我选的、一个都没选 - 开始按钮点不了，它上面写明为什么、怎么办`() {
        show(CaptureSamples.picked(0))
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_SELECTED).assertIsSelected()
        assertEquals(listOf("Choose apps", "No apps chosen yet"), spoken(composeRule.onNodeWithTag(TestTags.CAPTURE_PICK).fetchSemanticsNode().config))
        val reason = composeRule.onNode(
            says("You haven't chosen any apps, so the capture can't start. Choose at least one, or switch to “All apps”.", exact = true),
        ).assertIsDisplayed()
        start().assertIsDisplayed().assertIsNotEnabled()
        // 原因和按钮在一起，都在列表外面: 列表滚到哪里它们都在。
        assertTrue(reason.fetchSemanticsNode().boundsInRoot.bottom <= start().fetchSemanticsNode().boundsInRoot.top)
        assertTrue(reason.fetchSemanticsNode().boundsInRoot.top >= list().fetchSemanticsNode().boundsInRoot.bottom)
        start().performClick()
        assertEquals("点不了", emptyList<String>(), events)

        composeRule.onNodeWithTag(TestTags.CAPTURE_PICK).performClick()
        assertEquals(listOf("pick"), events)
    }

    @Test
    fun `只抓我选的、选了两个 - 写着几个、是谁；可以开始`() {
        show(CaptureSamples.picked(2))
        assertEquals(
            listOf("Choose apps", "2 apps chosen\nExample Chat, Example Maps"),
            spoken(composeRule.onNodeWithTag(TestTags.CAPTURE_PICK).fetchSemanticsNode().config),
        )
        nowhere(says("You haven't chosen any apps"))
        start().assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(listOf("start"), events)
    }

    @Test
    fun `选了很多个 - 只写前三个的名称，后面写还有几个`() {
        show(CaptureSamples.picked(3).let { it.copy(setup = it.setup.copy(selected = 12)) })
        assertEquals(
            listOf("Choose apps", "12 apps chosen\nExample Chat, Example Maps, Suite Calendar and 9 more"),
            spoken(composeRule.onNodeWithTag(TestTags.CAPTURE_PICK).fetchSemanticsNode().config),
        )
    }

    @Test
    fun `已经点了开始、VPN 还没建好 - 按钮写着正在开始，不能再点`() {
        show(CaptureSamples.ready().copy(phase = CapturePhase.Starting))
        val start = composeRule.onNodeWithTag(TestTags.CAPTURE_START).assertIsDisplayed().assertIsNotEnabled()
        assertEquals(listOf("Starting…"), spoken(start.fetchSemanticsNode().config))
        start.performClick()
        assertEquals(emptyList<String>(), events)
    }

    // ---------------------------------------------------------------- 系统询问之前的说明

    @Test
    fun `系统还没允许建 VPN - 先说明接下来手机会问什么、这个 VPN 只在手机上；继续和取消各是各的`() {
        show(CaptureSamples.ready().copy(phase = CapturePhase.Consent))
        // 在页面最上面: 点开始的按钮固定在底部，列表停在哪里都有可能，最上面一定看得到。
        assertEquals(0, index("consent"))
        composeRule.onNode(says("The phone will ask you one question first", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("the phone will ask whether to let Watchful set up a VPN connection")).assertIsDisplayed()
        composeRule.onNode(says("a VPN that stays on this phone")).assertIsDisplayed()
        composeRule.onNode(says("It is not sent to any server.")).assertIsDisplayed()
        // 系统的框上那两句让人犹豫的话事先说明；按钮叫的是系统框上的名字。
        composeRule.onNode(
            says(
                "The phone's dialog tells you that this VPN can monitor network traffic, and to accept only if you trust it. " +
                    "The phone says this about every VPN. Tap OK there and the capture starts. If you tap Cancel, nothing on the phone changes.",
                exact = true,
            ),
        ).assertIsDisplayed()
        // 这时开始按钮让位给"继续"。
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_START).assertCountEquals(0)
        nowhere(says("The capture didn't start"))

        scrollTo(button("Continue")).performClick()
        composeRule.onNode(button("Cancel")).performClick()
        assertEquals(listOf("continue", "cancel"), events)
    }

    // ---------------------------------------------------------------- 没能开始

    @Test
    fun `没能开始 - 每一种原因各有一句大白话，写在页面最上面，开始按钮还在，可以重试`() {
        val sentences = mapOf(
            StartProblem.ALREADY_RUNNING to "A capture is already running. To start a new one, stop it first.",
            StartProblem.NO_NETWORK_PERMISSION to
                "Watchful doesn't have permission to use the network, so it can't pass apps' traffic along. Starting a capture now would cut every app off " +
                "from the network, so it didn't start. Tap the button below, allow the network permission for Watchful again on that page, then try again.",
            StartProblem.OTHER_VPN_ACTIVE to
                "Another VPN is connected. A phone can only have one VPN at a time, and a capture would disconnect the other one, so it didn't start. " +
                "To capture, disconnect that VPN in its own app, then tap Start again. Reconnect it yourself when the capture is over.",
            StartProblem.NO_NETWORK to
                "The phone isn't connected to any network right now, so there is nothing to capture. Connect to Wi-Fi or mobile data, then try again.",
            StartProblem.NO_APP_TO_CAPTURE to "None of the apps you chose is installed on this phone anymore. Choose apps again, or switch to “All apps”.",
            StartProblem.NOT_IN_FOREGROUND to
                "Watchful wasn't on screen at that moment, so the system didn't let the capture start. Stay on this page and tap Start again.",
            StartProblem.CONSENT_DECLINED to
                "The phone asked whether to allow the VPN connection, and it wasn't allowed. Nothing on the phone was changed. " +
                "To capture, tap Start again and tap OK when the phone asks.",
            StartProblem.CONSENT_UNAVAILABLE to
                "This phone didn't show its question about allowing a VPN connection, so a capture can't start. This usually means the phone's system " +
                "doesn't support apps setting up a VPN, or doesn't allow it. The rest of Watchful works as usual.",
        )
        assertEquals("每一种原因都要有一句话", StartProblem.entries.toSet(), sentences.keys)
        var state by mutableStateOf(CaptureSamples.ready())
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CaptureScreen(state = state, actions = actions) }
        }
        for ((problem, sentence) in sentences) {
            // 先把列表滚到最下面: 说明一出现，列表自己回到最上面。
            scrollTo(hasTestTag(TestTags.CAPTURE_LIMITS))
            state = CaptureSamples.ready().copy(problem = problem)
            composeRule.waitForIdle()
            composeRule.onNode(says("The capture didn't start", exact = true) and isHeading()).assertIsDisplayed()
            composeRule.onNode(says(sentence, exact = true)).assertIsDisplayed()
            assertEquals("写在页面最上面", 0, index("problem"))
            start().assertIsDisplayed().assertIsEnabled()
            // 只有"没有联网权限"带着去应用信息页的按钮。
            composeRule.onAllNodesWithTag(TestTags.CAPTURE_OPEN_APP_INFO).assertCountEquals(if (problem == StartProblem.NO_NETWORK_PERMISSION) 1 else 0)
        }
    }

    @Test
    fun `没有联网权限 - 说明下面有一个按钮，去系统里访问监控的应用信息页`() {
        show(CaptureSamples.ready().copy(problem = StartProblem.NO_NETWORK_PERMISSION))
        composeRule.onNodeWithTag(TestTags.CAPTURE_OPEN_APP_INFO).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNode(button("Open Watchful's app info")).performClick()
        composeRule.onNode(button("Dismiss")).performClick()
        assertEquals(listOf("appInfo", "dismiss"), events)
    }

    @Test
    fun `同一个原因连着出现两次 - 点开始的时候列表也回到最上面，说明看得到`() {
        show(CaptureSamples.history().copy(problem = StartProblem.NO_NETWORK))
        scrollTo("Earlier captures").assertIsDisplayed()
        start().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(says("The capture didn't start", exact = true) and isHeading()).assertIsDisplayed()
        assertEquals(listOf("start"), events)
    }

    @Test
    fun `没能开始的说明 - 出现时读屏会念；可以关掉`() {
        show(CaptureSamples.ready().copy(problem = StartProblem.OTHER_VPN_ACTIVE))
        val announced = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and says("Another VPN is connected.")
        composeRule.onNode(announced, useUnmergedTree = false).assertIsDisplayed()
        composeRule.onNode(button("Dismiss")).performClick()
        assertEquals(listOf("dismiss"), events)
    }

    // ---------------------------------------------------------------- 开始以后会怎样

    private fun after() = spokenLines(TestTags.CAPTURE_AFTER)

    /** 这一块里从上到下的每一段文字。 */
    private fun spokenLines(tag: String): List<String> {
        list().performScrollToNode(hasTestTag(tag))
        return composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().children.flatMap { spoken(it.config) }
    }

    @Test
    fun `开始以后 - 一直显示的四条 - 屏幕顶上的图标和通知、费电、别的 VPN、到时间自动停`() {
        show(CaptureSamples.ready())
        scrollTo(says("After you start", exact = true) and isHeading()).assertIsDisplayed()
        assertEquals(
            listOf(
                "A small VPN icon (usually a key) appears at the top of the screen, and a “Capture in progress” notification is shown. " +
                    "That is the phone telling you a VPN is on. It is expected.",
                "The phone uses more battery than usual during this time.",
                "If another VPN is connected, the capture can't start until you disconnect it.",
                "When the time is up the capture stops, the VPN icon goes away, and the phone is back to normal.",
            ),
            after(),
        )
        // 通知的名字和抓包模块里通知的标题是同一个。
        assertEquals("Capture in progress", string(io.github.handsomevictor.accessmonitor.capture.R.string.capture_notification_title))
        // 排在两个选择的下面、"抓包要知道的几件事"的上面，不在折叠里。
        assertTrue(index("scope") < index("after"))
        assertTrue(index("after") < index("limits"))
    }

    @Test
    fun `开始以后、选了不限时 - 最后一条写它不会自己停`() {
        show(CaptureSamples.ready().copy(setup = CaptureSetup(durationMinutes = CaptureDefaults.UNLIMITED)))
        assertEquals("A capture with no time limit doesn't stop by itself. You have to stop it.", after().last())
        nowhere(says("When the time is up the capture stops"))
    }

    @Test
    fun `开始以后、通知发不出来 - 不提通知`() {
        show(CaptureSamples.ready().copy(notification = StopNotification.BLOCKED))
        assertEquals(
            "A small VPN icon (usually a key) appears at the top of the screen. That is the phone telling you a VPN is on. It is expected.",
            after().first(),
        )
        assertEquals(4, after().size)
    }

    // ---------------------------------------------------------------- 固定在底部的开始按钮

    @Test
    fun `开始按钮固定在页面底部 - 不在列表里，列表滚到最下面它也在`() {
        show(CaptureSamples.history())
        assertEquals("不是列表里的一项", -1, index("start"))
        val before = start().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        scrollTo(says("Captures are deleted automatically.")).assertIsDisplayed()
        val after = start().assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
        assertEquals("不跟着内容滚动", before, after)
        // 内容在它上面滚动，不被它盖住。
        assertTrue(list().fetchSemanticsNode().boundsInRoot.bottom <= after.top)
        start().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `点了开始 - 列表回到最上面，下一步出现在那里`() {
        show(CaptureSamples.history())
        scrollTo("Earlier captures").assertIsDisplayed()
        start().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(says("See where your apps connect", exact = true) and isHeading()).assertIsDisplayed()
        assertEquals(listOf("start"), events)
    }

    // ---------------------------------------------------------------- 通知

    @Test
    fun `不能发通知 - 写明后果是要回到这一页来停，给一个入口；开始按钮照样能点`() {
        show(CaptureSamples.ready().copy(notification = StopNotification.BLOCKED))
        scrollTo(hasTestTag(TestTags.CAPTURE_NOTIFY))
        composeRule.onNode(
            says(
                "Watchful can't send notifications right now, so a running capture has no notification with a Stop button. To stop a capture, come back to this page.",
                exact = true,
            ),
        ).assertIsDisplayed()
        // 这张说明排在开始之前: 写明不处理也能开始。
        scrollTo("The capture still starts, and still stops by itself when the time is up.").assertIsDisplayed()
        scrollTo(button("Allow notifications")).performClick()
        start().assertIsEnabled().performClick()
        assertEquals(listOf("notify:BLOCKED", "start"), events)
    }

    @Test
    fun `不能发通知、选了不限时 - 只说照样能开始，不说到时间自动停止`() {
        show(CaptureSamples.ready().copy(notification = StopNotification.BLOCKED, setup = CaptureSetup(durationMinutes = CaptureDefaults.UNLIMITED)))
        scrollTo("The capture still starts.").assertIsDisplayed()
        nowhere(says("still stops by itself when the time is up"))
    }

    @Test
    fun `只是正在抓包这一类通知被关掉 - 说的是这一类，入口带着这个原因`() {
        show(CaptureSamples.ready().copy(notification = StopNotification.CHANNEL_OFF))
        scrollTo(hasTestTag(TestTags.CAPTURE_NOTIFY))
        composeRule.onNode(says("The “Capture in progress” notification is turned off in the phone's settings")).assertIsDisplayed()
        // 通知的名字和抓包模块里那一类通知的名字是同一个。
        assertTrue(string(io.github.handsomevictor.accessmonitor.capture.R.string.capture_channel_name) in string(R.string.capture_notify_channel_off))
        scrollTo("The capture still starts, and still stops by itself when the time is up.").assertIsDisplayed()
        scrollTo(button("Allow notifications")).performClick()
        assertEquals(listOf("notify:CHANNEL_OFF"), events)
    }

    // ---------------------------------------------------------------- 正在抓

    private fun fact(label: String, value: String) = says(label, exact = true) and says(value, exact = true)

    @Test
    fun `正在抓、限时 - 什么时候开始的、什么时候停、抓哪些应用、目前记到了什么；可以停止，没有开始按钮`() {
        show(CaptureSamples.running())
        composeRule.onNode(says("Capture in progress", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(fact("Started", "Today at 11:40 AM")).assertIsDisplayed()
        composeRule.onNode(fact("When it stops", "By itself, today at 12:10 PM")).assertIsDisplayed()
        composeRule.onNode(fact("Apps being captured", "All apps")).assertIsDisplayed()
        composeRule.onNode(fact("Recorded so far", "2 apps · 3 domain names · 1 address without a domain name")).assertIsDisplayed()
        composeRule.onNode(says("You can leave this page now and use the apps you want to check. The capture keeps going after you leave.", exact = true))
            .assertIsDisplayed()
        // 离开以后怎么停、这段时间别做什么。两个按钮的名字和按钮上写的一样。
        composeRule.onNode(
            says(
                "To stop early, tap Stop capture here, or Stop on the notification. Don't connect another VPN during this time. If you do, this capture ends.",
                exact = true,
            ),
        ).assertIsDisplayed()
        assertEquals("Stop", string(io.github.handsomevictor.accessmonitor.capture.R.string.capture_notification_stop))
        assertEquals("Stop capture", string(R.string.capture_stop))
        nowhere(says("in the background"))
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_START).assertCountEquals(0)
        nowhere(says("How long", exact = true))

        composeRule.onNodeWithTag(TestTags.CAPTURE_STOP).assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        composeRule.onNode(button("Stop capture")).performClick()
        assertEquals(listOf("stop"), events)
    }

    @Test
    fun `点了开始以后 - 列表从下面的开始按钮那里回到最上面，正在抓包这一块看得到`() {
        var state by mutableStateOf(CaptureSamples.history())
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CaptureScreen(state = state, actions = actions) }
        }
        scrollTo("Earlier captures").assertIsDisplayed()
        state = CaptureSamples.running()
        composeRule.waitForIdle()
        composeRule.onNode(says("Capture in progress", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.CAPTURE_STOP).assertIsDisplayed()
    }

    @Test
    fun `正在抓、不限时、只抓选中的 - 写明没有时限、一直耗电；范围写出选中的是谁`() {
        show(CaptureSamples.running(endsAt = null, selected = setOf(CaptureSamples.MAPS, CaptureSamples.CHAT)))
        // 标签不写"自动停止": 下面的回答是"不限时"，连起来读会以为它会自己停。
        composeRule.onNode(fact("When it stops", "No time limit. It keeps running, and keeps using battery, until you stop it.")).assertIsDisplayed()
        composeRule.onNode(fact("Apps being captured", "Example Chat, Example Maps")).assertIsDisplayed()
    }

    @Test
    fun `正在抓、选中的应用很多 - 写前三个的名称，后面写还有几个；查不到名称的写包名`() {
        show(CaptureSamples.running(selected = CaptureSamples.FIVE_SELECTED))
        composeRule.onNode(fact("Apps being captured", "com.example.old, Example Chat, Example Maps and 2 more")).assertIsDisplayed()
    }

    @Test
    fun `正在抓、一条都还没记到 - 写还没有，不写 0 个`() {
        show(CaptureSamples.running(recorded = false))
        composeRule.onNode(fact("Recorded so far", "Nothing yet")).assertIsDisplayed()
    }

    @Test
    fun `正在抓、库里还没有这一次 - 目前记到的也写还没有`() {
        show(CaptureSamples.running().copy(live = null))
        composeRule.onNode(fact("Recorded so far", "Nothing yet")).assertIsDisplayed()
    }

    @Test
    fun `正在抓 - 可以去看目前记到的连接；正在进行的那一次不在以前的抓包里`() {
        show(CaptureSamples.running())
        scrollTo(button("See what has been recorded so far")).performClick()
        assertEquals(listOf("open:${CaptureSamples.LIVE}"), events)
        // 以前的抓包还是那三次。
        for (title in listOf("Today at 10:00 AM", "Yesterday at 9:00 AM", "Jun 6 at 12:00 PM")) scrollTo(title)
        nowhere(says("Today at 11:40 AM", exact = true) and hasTestTag(TestTags.CAPTURE_SESSION))
    }

    @Test
    fun `正在抓、不能发通知 - 也写着要回到这一页来停`() {
        show(CaptureSamples.running().copy(notification = StopNotification.BLOCKED))
        // 没有那条通知: 不提"通知上的停止"。
        composeRule.onNode(
            says("To stop early, tap Stop capture here. Don't connect another VPN during this time. If you do, this capture ends.", exact = true),
        ).assertIsDisplayed()
        nowhere(says("on the notification"))
        scrollTo(hasTestTag(TestTags.CAPTURE_NOTIFY))
        composeRule.onNode(says("To stop a capture, come back to this page.")).assertIsDisplayed()
        // 已经在抓了: 不再说"照样能开始"。
        nowhere(says("The capture still starts"))
    }

    @Test
    fun `正在停止 - 写明在做什么，按钮是灰的，点不了`() {
        show(CaptureSamples.history().copy(phase = CapturePhase.Stopping))
        composeRule.onNode(says("Stopping…", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("Disconnecting and saving the last records. The phone's network goes back to normal right away.", exact = true)).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.CAPTURE_STOP).assertIsDisplayed().assertIsNotEnabled().performClick()
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_START).assertCountEquals(0)
        assertEquals(emptyList<String>(), events)
    }

    // ---------------------------------------------------------------- 停了以后

    @Test
    fun `停了以后 - 每一种结束的方式各有一句大白话，在页面最上面；又可以开始`() {
        val sentences = mapOf(
            StopReason.USER to "You stopped it.",
            StopReason.TIME_UP to "It reached the time you set and stopped by itself.",
            StopReason.REVOKED to
                "The system disconnected it. That usually means another VPN connected, or the capture was turned off in the phone's VPN settings. " +
                "A phone can only have one VPN at a time. Everything recorded before that was kept.",
            StopReason.START_FAILED to
                "The system didn't let Watchful set up its VPN, so the capture never started. Nothing on the phone was changed. You can try again. " +
                "If it keeps failing, another VPN may be set to always-on in the phone's VPN settings, so look there.",
            StopReason.TUNNEL_ERROR to
                "Something went wrong partway through and the capture stopped by itself. The phone's network is back to normal. " +
                "Everything recorded before that was kept.",
            StopReason.STORAGE_ERROR to
                "The records couldn't be saved (the phone may be out of storage space), so the capture stopped. What was saved before that was kept.",
            StopReason.RECORD_DELETED to
                "This capture's record was cleared while it was running, so the capture stopped. That happens when “Clear all data” is used in Settings.",
            StopReason.SERVICE_DESTROYED to
                "The system ended the capture. The phone may have been closing running apps to free up memory. " +
                "Everything recorded before that was kept. You can start another one.",
        )
        // 设置项的名字和设置页上的一样。
        assertEquals("Clear all data", string(R.string.settings_clear))
        assertEquals("每一种结束的方式都要有一句话", StopReason.entries.toSet(), sentences.keys)
        var state by mutableStateOf(CaptureSamples.ready())
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CaptureScreen(state = state, actions = actions) }
        }
        for ((reason, sentence) in sentences) {
            state = CaptureSamples.ended(reason)
            composeRule.waitForIdle()
            // 没建起来的那一次没开始过，标题不写"已经停止"。
            val title = if (reason == StopReason.START_FAILED) "The capture didn't start" else "The capture has stopped"
            composeRule.onNode(says(title, exact = true) and isHeading()).assertIsDisplayed()
            composeRule.onNode(says(sentence, exact = true)).assertIsDisplayed()
            assertEquals(0, index("ended"))
            start().assertIsDisplayed().assertIsEnabled()
            // 下一轮之前把列表滚到下面: 说明一出现，列表自己回到最上面。
            scrollTo(hasTestTag(TestTags.CAPTURE_LIMITS))
        }
    }

    @Test
    fun `停了以后 - 可以直接去看这次的结果；可以关掉说明`() {
        show(CaptureSamples.ended(StopReason.TIME_UP))
        composeRule.onNodeWithTag(TestTags.CAPTURE_VIEW_RESULT).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNode(button("See this capture's result")).performClick()
        composeRule.onNode(button("Dismiss")).performClick()
        assertEquals(listOf("open:${CaptureSamples.LIVE}", "dismiss"), events)
    }

    @Test
    fun `没有结果可看的 - 没建起来的、记录被删掉的 - 不给去看结果的入口`() {
        show(CaptureSamples.ended(StopReason.START_FAILED, sessionId = null))
        composeRule.onNodeWithTag(TestTags.CAPTURE_ENDED).assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_VIEW_RESULT).assertCountEquals(0)
    }

    @Test
    fun `没建起来但已经留下了一条空记录 - 有编号也不给入口`() {
        show(CaptureSamples.ended(StopReason.START_FAILED))
        composeRule.onNodeWithTag(TestTags.CAPTURE_ENDED).assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_VIEW_RESULT).assertCountEquals(0)
    }

    @Test
    fun `记录在抓的时候被删掉 - 有编号也不给入口`() {
        show(CaptureSamples.ended(StopReason.RECORD_DELETED))
        composeRule.onNodeWithTag(TestTags.CAPTURE_ENDED).assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_VIEW_RESULT).assertCountEquals(0)
    }

    // ---------------------------------------------------------------- 限制

    @Test
    fun `抓包要知道的几件事 - 平时收着；点开是七条，每一条都在`() {
        show(CaptureSamples.ready())
        val toggle = scrollTo(hasTestTag(TestTags.CAPTURE_LIMITS))
        assertEquals("Collapsed", toggle.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        nowhere(says("A phone can only have one VPN at a time. If you use another VPN"))

        toggle.performClick()
        assertEquals("Expanded", toggle.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        val limits = listOf(
            "A phone can only have one VPN at a time. If you use another VPN, disconnect it first. If another VPN connects during a capture, the capture ends.",
            "Capture is the only feature in Watchful that uses a noticeable amount of battery. It only runs when you start it.",
            "If your network looks up names in encrypted form (encrypted DNS, such as Private DNS), some connections show only an address, or only the " +
                "domain name seen when the encrypted connection was set up. Watchful doesn't interfere with that to see more.",
            "Some apps share one internal ID on the phone (apps from the same maker, for example). A capture can't tell which of them made a connection, " +
                "so the result lists them together.",
            "Some parts of the system have special privileges and can bypass a capture, so their connections may not show up.",
            "A connection that closes almost as soon as it opens may be recorded before Watchful can tell which app made it. " +
                "The result lists it under “App not identified”.",
            "While a capture runs, “ping” (a connection test that some network tools use) doesn't get through. Ordinary browsing and apps work as usual.",
        )
        for (limit in limits) scrollTo(limit).assertIsDisplayed()
        // 提到的那一组的名字和结果页上的一样。
        assertTrue("“${string(R.string.capture_unknown_app)}”" in string(R.string.capture_limit_brief))
    }

    @Test
    fun `正在抓的时候也能点开那几件事`() {
        show(CaptureSamples.running(), initial = CaptureExpansion(limitsOpen = true))
        scrollTo(says("A phone can only have one VPN at a time. If you use another VPN")).assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 以前的抓包

    @Test
    fun `有抓包 - 开始区还在上面，下面是以前的抓包，新的在前`() {
        show(CaptureSamples.history())
        composeRule.onNode(says("See where your apps connect", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo(says("Earlier captures", exact = true) and isHeading()).assertIsDisplayed()

        val titles = listOf("Today at 10:00 AM", "Yesterday at 9:00 AM", "Jun 6 at 12:00 PM")
        for (title in titles) {
            list().performScrollToNode(says(title, exact = true))
            row(title).assertIsDisplayed()
        }
        // 从上到下是新的在前，都在开始区下面。
        val order = listOf("after", "session:${CaptureSamples.RECENT}", "session:${CaptureSamples.UNFINISHED}", "session:${CaptureSamples.EMPTY}").map(::index)
        assertEquals(order.sorted(), order)
    }

    @Test
    fun `每一行读成一句 - 什么时候、多久、抓了谁、记到了什么、多少流量`() {
        show(CaptureSamples.history())
        list().performScrollToNode(says("Today at 10:00 AM", exact = true))
        assertEquals(
            listOf("Today at 10:00 AM", "Lasted 30 min · Scope: all apps\n3 apps made connections · 7 domain names · 3 addresses without a domain name\nData: 18 MB"),
            spoken(row("Today at 10:00 AM").fetchSemanticsNode().config),
        )
        // 没有结束时间、现在又没有在抓的: 写没有正常结束，不写成正在进行。
        list().performScrollToNode(says("Yesterday at 9:00 AM", exact = true))
        assertEquals(
            listOf(
                "Yesterday at 9:00 AM",
                // 只抓了选中的应用: 写出是谁，单独一行。
                "Didn't end normally\nScope: Example Chat, Example Maps\n1 app made connections · 2 domain names · 1 address without a domain name\nData: 213 KB",
            ),
            spoken(row("Yesterday at 9:00 AM").fetchSemanticsNode().config),
        )
        // 一条连接都没有记到的: 不写 0 个应用、0 B。
        list().performScrollToNode(says("Jun 6 at 12:00 PM"))
        assertEquals(
            listOf("Jun 6 at 12:00 PM", "Lasted 5 min · Scope: all apps\nNo connections recorded"),
            spoken(row("Jun 6 at 12:00 PM").fetchSemanticsNode().config),
        )
    }

    @Test
    fun `列表下面写明记录会按设置里的保留期自动删除 - 设置项的名字和设置页上的一样`() {
        show(CaptureSamples.history())
        val note = "Captures are deleted automatically. Each one is removed in full once it is older than the period set in Settings → Keep history for."
        scrollTo(note).assertIsDisplayed()
        // 排在最后一次抓包的下面。
        assertTrue(index("session:${CaptureSamples.EMPTY}") < index("retention"))
        assertTrue(string(R.string.settings_retention) in note)
    }

    @Test
    fun `点一行 - 去看那一次的结果`() {
        show(CaptureSamples.history())
        list().performScrollToNode(says("Yesterday at 9:00 AM", exact = true))
        row("Yesterday at 9:00 AM").performClick()
        list().performScrollToNode(says("Today at 10:00 AM", exact = true))
        row("Today at 10:00 AM").performClick()
        assertEquals(listOf("open:${CaptureSamples.UNFINISHED}", "open:${CaptureSamples.RECENT}"), events)
    }

    @Test
    fun `能点的东西都够高，手指点得到`() {
        show(CaptureSamples.picked(2))
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_ALL).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_SELECTED).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(TestTags.CAPTURE_PICK).assertHeightIsAtLeast(48.dp)
        start().assertHeightIsAtLeast(48.dp)
        scrollTo(hasTestTag(TestTags.CAPTURE_LIMITS)).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `有抓包时每一行也够高`() {
        show(CaptureSamples.history())
        list().performScrollToNode(says("Today at 10:00 AM", exact = true))
        row("Today at 10:00 AM").assertHeightIsAtLeast(48.dp)
    }

    // ---------------------------------------------------------------- 中文

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 开始之前`() {
        show(CaptureSamples.picked(0).copy(notification = StopNotification.BLOCKED, problem = StartProblem.OTHER_VPN_ACTIVE))
        // 每一项都先滚到再看。
        scrollTo(
            "有别的 VPN 正连着。手机同一时间只能有一个 VPN，开始抓包会把那一个挤掉，所以没有开始。" +
                "想抓包的话，先在那个 VPN 自己的应用里把它断开，再点一次开始。抓完以后要你自己把它重新连上。",
        ).assertIsDisplayed()
        scrollTo(says("看看每个应用连到了哪里", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo("全程只在这部手机上完成，不发给任何服务器。不解密，也不保存任何内容；只在每条连接刚开始时读出它要去的域名。").assertIsDisplayed()
        assertEquals(listOf("30 分钟"), spoken(scrollTo(hasTestTag(TestTags.CAPTURE_DURATION + 30)).fetchSemanticsNode().config))
        assertEquals(listOf("不限时"), spoken(chip(CaptureDefaults.UNLIMITED).fetchSemanticsNode().config))
        scrollTo("到时间自动停止。").assertIsDisplayed()
        assertEquals(listOf("选择应用", "还没有选"), spoken(scrollTo(hasTestTag(TestTags.CAPTURE_PICK)).fetchSemanticsNode().config))
        composeRule.onNode(says("还没有选应用，所以不能开始。先选至少一个，或者改成“全部应用”。", exact = true)).assertIsDisplayed()
        scrollTo(says("开始以后", exact = true) and isHeading()).assertIsDisplayed()
        // 通知发不出来: 第一条不提通知。
        assertEquals(
            listOf(
                "屏幕顶上会出现一个 VPN 的小图标（通常是一把钥匙）。这是手机在提示有 VPN 开着，是正常的。",
                "这段时间比平时费电。",
                "手机上有别的 VPN 连着时开始不了，要先断开它。",
                "到时间自动停止，VPN 的小图标消失，手机恢复原样。",
            ),
            after(),
        )
        scrollTo("访问监控现在不能发通知，所以抓包期间通知栏里不会有那条带“停止”按钮的通知。要停止抓包，得回到这一页。").assertIsDisplayed()
        scrollTo("抓包照样能开始，到时间也照样自动停止。").assertIsDisplayed()
        scrollTo(button("去允许通知")).assertIsDisplayed()
        assertEquals(listOf("开始抓包"), spoken(start().assertIsDisplayed().fetchSemanticsNode().config))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 开始以后、不限时；通知发得出来时写出通知的名字`() {
        show(CaptureSamples.ready().copy(setup = CaptureSetup(durationMinutes = CaptureDefaults.UNLIMITED)))
        assertEquals(
            listOf(
                "屏幕顶上会出现一个 VPN 的小图标（通常是一把钥匙），通知里有一条“正在抓包”。这是手机在提示有 VPN 开着，是正常的。",
                "这段时间比平时费电。",
                "手机上有别的 VPN 连着时开始不了，要先断开它。",
                "不限时的抓包不会自己停，要你手动停止。",
            ),
            after(),
        )
        assertEquals("正在抓包", string(io.github.handsomevictor.accessmonitor.capture.R.string.capture_notification_title))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 系统询问之前的说明、没能开始的几种原因`() {
        var state by mutableStateOf(CaptureSamples.ready().copy(phase = CapturePhase.Consent))
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CaptureScreen(state = state, actions = actions) }
        }
        composeRule.onNode(
            says(
                "手机的那个框里会提醒你：这个 VPN 能监控网络流量，只有信任它才接受。这是手机对所有 VPN 的统一提醒。" +
                    "在那里点“确定”，抓包就开始；点“取消”，手机上什么都不会变。",
                exact = true,
            ),
        ).assertIsDisplayed()
        val sentences = mapOf(
            StartProblem.NO_NETWORK_PERMISSION to
                "访问监控没有联网的权限，没法替各个应用把流量转发出去。这时开始抓包会让所有应用断网，所以没有开始。" +
                "请点下面的按钮，在那里把联网（网络）权限重新允许，再试一次。",
            StartProblem.CONSENT_DECLINED to
                "手机询问是否允许建立 VPN 连接时，没有允许。手机上什么都没变。想抓包的话，再点一次开始，并在手机询问时点“确定”。",
            StartProblem.CONSENT_UNAVAILABLE to
                "这部手机没有弹出“是否允许建立 VPN 连接”的询问，所以开始不了抓包。这通常说明这部手机的系统不支持或者不允许应用建立 VPN。" +
                "访问监控的其他功能不受影响。",
        )
        for ((problem, sentence) in sentences) {
            state = CaptureSamples.ready().copy(problem = problem)
            composeRule.waitForIdle()
            composeRule.onNode(says(sentence, exact = true)).assertIsDisplayed()
            composeRule.onAllNodes(button("打开访问监控的应用信息")).assertCountEquals(if (problem == StartProblem.NO_NETWORK_PERMISSION) 1 else 0)
        }
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 正在抓和以前的抓包`() {
        show(CaptureSamples.running(endsAt = null, selected = CaptureSamples.FIVE_SELECTED))
        composeRule.onNode(says("正在抓包", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(fact("开始时间", "今天 11:40")).assertIsDisplayed()
        composeRule.onNode(fact("什么时候停", "不限时。在你手动停止之前会一直运行、一直耗电。")).assertIsDisplayed()
        composeRule.onNode(fact("正在抓哪些应用", "com.example.old、Example Chat、Example Maps，还有 2 个")).assertIsDisplayed()
        composeRule.onNode(fact("目前记到", "2 个应用 · 3 个域名 · 1 个不知道域名的地址")).assertIsDisplayed()
        composeRule.onNode(says("现在可以离开这一页，去用一用你想看的应用。离开以后抓包照常继续。", exact = true)).assertIsDisplayed()
        composeRule.onNode(
            says("想提前停，点这里的“停止抓包”，或者通知上的“停止”。这段时间别去连别的 VPN，一连上这次抓包就结束了。", exact = true),
        ).assertIsDisplayed()
        assertEquals("停止", string(io.github.handsomevictor.accessmonitor.capture.R.string.capture_notification_stop))
        composeRule.onNode(button("停止抓包")).assertIsDisplayed()

        scrollTo(says("以前的抓包", exact = true) and isHeading()).assertIsDisplayed()
        list().performScrollToNode(says("今天 10:00", exact = true))
        assertEquals(
            listOf("今天 10:00", "持续 30 分钟 · 范围：全部应用\n3 个应用有连接 · 7 个域名 · 3 个不知道域名的地址\n流量：18 MB"),
            spoken(row("今天 10:00").fetchSemanticsNode().config),
        )
        list().performScrollToNode(says("昨天 09:00", exact = true))
        assertEquals(
            listOf("昨天 09:00", "没有正常结束\n范围：Example Chat、Example Maps\n1 个应用有连接 · 2 个域名 · 1 个不知道域名的地址\n流量：213 KB"),
            spoken(row("昨天 09:00").fetchSemanticsNode().config),
        )
        val note = "抓包记录会自动删除：一次抓包结束以后，过了“设置 → 历史记录保留多久”里选的时间，整次的记录一起删掉。"
        scrollTo(note).assertIsDisplayed()
        assertTrue(string(R.string.settings_retention) in note)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 停了以后`() {
        show(CaptureSamples.ended(StopReason.REVOKED))
        composeRule.onNode(says("抓包已经停止", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(
            says("它被系统断开了。通常是因为另一个 VPN 连上了，或者它在手机的 VPN 设置里被关掉了。手机同一时间只能有一个 VPN。断开之前记到的连接都还在。", exact = true),
        ).assertIsDisplayed()
        // 不说"有人": 读起来像别人动过这部手机。
        nowhere(says("有人"))
        composeRule.onNode(button("查看这次的结果")).assertIsDisplayed()
        assertFalse(events.contains("open:${CaptureSamples.LIVE}"))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 没说清原因的三种结束方式 - 写了可能的原因和接下来能做什么`() {
        val sentences = mapOf(
            StopReason.START_FAILED to
                "系统没有让访问监控把 VPN 建起来，所以抓包没能开始。手机上什么都没变，可以再试一次。" +
                "再试还是不行的话，可能是手机的 VPN 设置里有别的 VPN 设成了“始终开启”，可以去看一下。",
            StopReason.RECORD_DELETED to "这次抓包的记录在抓的时候被清除了，所以抓包也停了。在设置里点“清除所有数据”会这样。",
            StopReason.SERVICE_DESTROYED to
                "系统把抓包结束了，可能是手机为了腾出内存在关掉正在运行的应用。结束之前记到的连接都还在，可以再开始一次。",
        )
        assertEquals("清除所有数据", string(R.string.settings_clear))
        var state by mutableStateOf(CaptureSamples.ready())
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CaptureScreen(state = state, actions = actions) }
        }
        for ((reason, sentence) in sentences) {
            state = CaptureSamples.ended(reason)
            composeRule.waitForIdle()
            composeRule.onNode(says(sentence, exact = true)).assertIsDisplayed()
        }
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 抓包要知道的几件事里 - 共用内部编号的说法`() {
        show(CaptureSamples.ready(), initial = CaptureExpansion(limitsOpen = true))
        scrollTo("有些应用在手机里共用一个内部编号（比如同一家出的一套应用）。抓包分不清一条连接是其中哪一个发起的，结果里会把它们列在一起。").assertIsDisplayed()
        assertTrue("“${string(R.string.capture_unknown_app)}”" in string(R.string.capture_limit_brief))
    }

    // ---------------------------------------------------------------- 字体放得很大

    @Test
    @Config(fontScale = 2.0f)
    fun `字体放到 200 - 并排的几项各占一行，不用分隔点`() {
        show(CaptureSamples.running())
        composeRule.onNode(fact("Recorded so far", "2 apps\n3 domain names\n1 address without a domain name")).assertIsDisplayed()
        list().performScrollToNode(says("Today at 10:00 AM", exact = true))
        assertEquals(
            listOf("Today at 10:00 AM", "Lasted 30 min\nScope: all apps\n3 apps made connections\n7 domain names\n3 addresses without a domain name\nData: 18 MB"),
            spoken(row("Today at 10:00 AM").fetchSemanticsNode().config),
        )
    }

    @Test
    @Config(fontScale = 2.0f)
    fun `字体放到 200 - 开始按钮和不能开始的原因还在页面底部，上面的内容区比它们高`() {
        show(CaptureSamples.picked(0))
        val bar = start().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val reason = composeRule.onNode(says("You haven't chosen any apps, so the capture can't start.")).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val content = list().fetchSemanticsNode().boundsInRoot
        assertTrue("原因在按钮上面", reason.bottom <= bar.top)
        assertTrue("内容区 ${content.height} 比底部那一块 ${bar.bottom - reason.top} 高", content.height > bar.bottom - reason.top)
    }

    // ---------------------------------------------------------------- 全部应用，除了选中的

    @Test
    fun `抓哪些应用 - 第三个选项是全部应用除了我选的；点它就通知`() {
        show(CaptureSamples.ready())
        val except = composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_EXCEPT)
        except.assertIsDisplayed().assertIsNotSelected().assertHeightIsAtLeast(48.dp)
        assertEquals(listOf("All apps except the ones I choose"), spoken(except.fetchSemanticsNode().config))
        // 三个选项从上到下: 全部、只抓选中的、除了选中的。
        val tops = listOf(TestTags.CAPTURE_SCOPE_ALL, TestTags.CAPTURE_SCOPE_SELECTED, TestTags.CAPTURE_SCOPE_EXCEPT)
            .map { composeRule.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
        nowhere(says("Apps you leave out connect as usual"))

        except.performClick()
        assertEquals(listOf("scope:EXCEPT"), events)
    }

    @Test
    fun `除了我选的、一个都没选 - 开始按钮点不了，它上面写明是还没有选不抓的应用`() {
        show(CaptureSamples.excepting(0))
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_EXCEPT).assertIsSelected()
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_ALL).assertIsNotSelected()
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_SELECTED).assertIsNotSelected()
        assertEquals(
            listOf("Choose apps to leave out", "No apps chosen yet"),
            spoken(scrollTo(hasTestTag(TestTags.CAPTURE_PICK)).fetchSemanticsNode().config),
        )
        val reason = composeRule.onNode(
            says("You haven't chosen any apps to leave out, so the capture can't start. Choose at least one, or switch to “All apps”.", exact = true),
        ).assertIsDisplayed()
        nowhere(says("You haven't chosen any apps, so the capture can't start."))
        start().assertIsDisplayed().assertIsNotEnabled()
        assertTrue(reason.fetchSemanticsNode().boundsInRoot.bottom <= start().fetchSemanticsNode().boundsInRoot.top)
        start().performClick()
        assertEquals("点不了", emptyList<String>(), events)

        scrollTo(hasTestTag(TestTags.CAPTURE_PICK)).performClick()
        assertEquals(listOf("pick"), events)
    }

    @Test
    fun `除了我选的、选了两个 - 写着不抓几个、是谁；下面一句说不抓的应用会怎样；可以开始`() {
        show(CaptureSamples.excepting(2))
        assertEquals(
            listOf("Choose apps to leave out", "2 apps left out\nExample Chat, Example Maps"),
            spoken(scrollTo(hasTestTag(TestTags.CAPTURE_PICK)).fetchSemanticsNode().config),
        )
        scrollTo(
            "Apps you leave out connect as usual. Their traffic doesn't pass through Watchful, so it isn't recorded.",
        ).assertIsDisplayed()
        nowhere(says("You haven't chosen any apps"))
        start().assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(listOf("start"), events)
    }

    @Test
    fun `只抓我选的 - 没有那句不抓的应用会怎样`() {
        show(CaptureSamples.picked(2))
        nowhere(says("Apps you leave out"))
        nowhere(says("left out"))
    }

    @Test
    fun `正在抓、除了几个应用 - 范围写全部应用里去掉了几个，下一项写不抓的是谁`() {
        show(CaptureSamples.running(excluded = CaptureSamples.FOUR_EXCLUDED))
        composeRule.onNode(fact("Apps being captured", "All apps except the ones left out")).assertIsDisplayed()
        composeRule.onNode(fact("Apps left out", "com.example.old, Suite Calendar, Suite Mail and 1 more")).assertIsDisplayed()
    }

    @Test
    fun `正在抓、别的范围 - 没有不抓的应用那一项`() {
        show(CaptureSamples.running(selected = setOf(CaptureSamples.CHAT)))
        nowhere(says("Apps left out", exact = true))
    }

    // ---------------------------------------------------------------- 上次更新和刷新

    @Test
    fun `正在抓 - 目前记到的下面写着这些数是什么时候的，旁边有刷新按钮，点了就通知`() {
        show(CaptureSamples.running())
        val inCard = hasAnyAncestor(hasTestTag(TestTags.CAPTURE_RUNNING))
        val updated = composeRule.onNode(hasTestTag(TestTags.CAPTURE_UPDATED) and inCard)
        updated.assertIsDisplayed().assert(says("Updated 11:59:42 AM", exact = true))
        val recorded = composeRule.onNode(fact("Recorded so far", "2 apps · 3 domain names · 1 address without a domain name"))
        assertTrue("紧接在目前记到的下面", updated.fetchSemanticsNode().boundsInRoot.top >= recorded.fetchSemanticsNode().boundsInRoot.bottom)

        val button = composeRule.onNode(hasTestTag(TestTags.CAPTURE_REFRESH) and inCard)
        button.assertIsDisplayed().assert(hasClickAction()).assert(says("Refresh", exact = true))
        // 按钮本身可以小一点，系统会把它周围也算进能点的范围。
        val least = with(composeRule.density) { 48.dp.toPx() }
        val touch = button.fetchSemanticsNode().touchBoundsInRoot
        assertTrue("刷新按钮: $touch", touch.width >= least - 0.5f && touch.height >= least - 0.5f)
        button.performClick()
        assertEquals(listOf("refresh"), events)
    }

    @Test
    fun `正在抓、还没有往库里写过 - 写还没有更新`() {
        show(CaptureSamples.running(recorded = false))
        composeRule.onNodeWithTag(TestTags.CAPTURE_UPDATED).assert(says("Not updated yet", exact = true))
        composeRule.onNodeWithTag(TestTags.CAPTURE_REFRESH).assertIsDisplayed()
    }

    @Test
    fun `没有在抓 - 没有上次更新，也没有刷新按钮`() {
        show(CaptureSamples.history())
        nowhere(hasTestTag(TestTags.CAPTURE_UPDATED))
        nowhere(hasTestTag(TestTags.CAPTURE_REFRESH))
    }

    @Test
    fun `正在停止 - 没有上次更新，也没有刷新按钮`() {
        show(CaptureSamples.history().copy(phase = CapturePhase.Stopping))
        nowhere(hasTestTag(TestTags.CAPTURE_UPDATED))
        nowhere(hasTestTag(TestTags.CAPTURE_REFRESH))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 全部应用除了我选的`() {
        show(CaptureSamples.excepting(2))
        assertEquals(listOf("全部应用，除了我选的"), spoken(composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_EXCEPT).fetchSemanticsNode().config))
        assertEquals(
            listOf("选择不抓的应用", "不抓 2 个应用\nExample Chat、Example Maps"),
            spoken(scrollTo(hasTestTag(TestTags.CAPTURE_PICK)).fetchSemanticsNode().config),
        )
        scrollTo("不抓的应用照常联网。它们的流量不经过访问监控，所以不会被记录。").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 除了我选的、一个都没选`() {
        show(CaptureSamples.excepting(0))
        composeRule.onNode(says("还没有选不抓的应用，所以不能开始。先选至少一个，或者改成“全部应用”。", exact = true)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 正在抓时不抓的是谁、上次更新`() {
        show(CaptureSamples.running(excluded = setOf(CaptureSamples.SUITE_MAIL, CaptureSamples.OLD)))
        composeRule.onNode(fact("正在抓哪些应用", "全部应用，除了不抓的")).assertIsDisplayed()
        composeRule.onNode(fact("不抓的应用", "com.example.old、Suite Mail")).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.CAPTURE_UPDATED).assert(says("上次更新 11:59:42", exact = true))
        composeRule.onNodeWithTag(TestTags.CAPTURE_REFRESH).assert(says("刷新", exact = true))
    }
}
