package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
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
        onSelectedOnly = { events += "selectedOnly:$it" },
        onPickApps = { events += "pick" },
        onStart = { events += "start" },
        onStop = { events += "stop" },
        onConsentContinue = { events += "continue" },
        onConsentCancel = { events += "cancel" },
        onDismiss = { events += "dismiss" },
        onSetUpNotifications = { events += "notify:$it" },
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

    // ---------------------------------------------------------------- 开始之前

    @Test
    fun `一次都没抓过 - 抓包是什么、抓多久、抓哪些应用、开始按钮；没有以前的抓包`() {
        show(CaptureSamples.ready())
        composeRule.onNode(says("See where your apps connect", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("While a capture is running, your apps' traffic passes through Watchful first.")).assertIsDisplayed()
        // 它不做什么: 不发给服务器、不解密、不看内容。
        composeRule.onNode(
            says("Everything happens on this phone. Nothing is sent to any server, nothing is decrypted, and Watchful never looks at the content.", exact = true),
        ).assertIsDisplayed()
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
    fun `选了不限时 - 写明会一直运行、一直耗电，直到手动停止`() {
        show(CaptureSamples.ready().copy(setup = CaptureSetup(durationMinutes = CaptureDefaults.UNLIMITED)))
        chip(CaptureDefaults.UNLIMITED).assertIsSelected()
        chip(30).assertIsNotSelected()
        composeRule.onNode(says("The capture keeps running, and keeps using battery, until you stop it yourself.", exact = true)).assertIsDisplayed()
        nowhere(says("stops by itself when the time is up"))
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
        assertEquals(listOf("selectedOnly:true", "selectedOnly:false"), events)
    }

    @Test
    fun `只抓我选的、一个都没选 - 开始按钮点不了，旁边写明为什么、怎么办`() {
        show(CaptureSamples.picked(0))
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_SELECTED).assertIsSelected()
        assertEquals(listOf("Choose apps", "No apps chosen yet"), spoken(composeRule.onNodeWithTag(TestTags.CAPTURE_PICK).fetchSemanticsNode().config))
        composeRule.onNode(
            says("You haven't chosen any apps, so the capture can't start. Choose at least one, or switch to “All apps”.", exact = true),
        ).assertIsDisplayed()
        scrollTo(hasTestTag(TestTags.CAPTURE_START)).assertIsNotEnabled()
        composeRule.onNodeWithTag(TestTags.CAPTURE_START).performClick()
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
        scrollTo(hasTestTag(TestTags.CAPTURE_START)).assertIsEnabled().performClick()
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
        scrollTo(hasTestTag(TestTags.CAPTURE_CONSENT))
        composeRule.onNode(says("The phone will ask you one question first", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("the phone will ask whether to let Watchful set up a VPN connection")).assertIsDisplayed()
        composeRule.onNode(says("a VPN that stays on this phone")).assertIsDisplayed()
        composeRule.onNode(says("It is not sent to any server.")).assertIsDisplayed()
        composeRule.onNode(says("Allow it there and the capture starts. If you don't, nothing changes.")).assertIsDisplayed()
        // 这时开始按钮让位给"继续"。
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_START).assertCountEquals(0)
        nowhere(says("The capture didn't start"))

        scrollTo(button("Continue")).performClick()
        composeRule.onNode(button("Cancel")).performClick()
        assertEquals(listOf("continue", "cancel"), events)
    }

    // ---------------------------------------------------------------- 没能开始

    @Test
    fun `没能开始 - 每一种原因各有一句大白话，写在开始按钮上面，开始按钮还在，可以重试`() {
        val sentences = mapOf(
            StartProblem.ALREADY_RUNNING to "A capture is already running. To start a new one, stop it first.",
            StartProblem.NO_NETWORK_PERMISSION to
                "Watchful doesn't have permission to use the network, so it can't pass apps' traffic along. Starting a capture now would cut every app off " +
                "from the network. Turn network access back on for Watchful in the phone's settings, then try again.",
            StartProblem.OTHER_VPN_ACTIVE to
                "Another VPN is connected. A phone can only have one VPN at a time, and starting a capture would disconnect the other one. " +
                "Disconnect that VPN first, then try again.",
            StartProblem.NO_NETWORK to
                "The phone isn't connected to any network right now, so there is nothing to capture. Connect to Wi-Fi or mobile data, then try again.",
            StartProblem.NO_APP_TO_CAPTURE to "None of the apps you chose is installed on this phone anymore. Choose apps again, or switch to “All apps”.",
            StartProblem.NOT_IN_FOREGROUND to
                "Watchful wasn't on screen at that moment, so the system didn't let the capture start. Stay on this page and tap Start again.",
            StartProblem.CONSENT_DECLINED to
                "The phone asked whether to allow the VPN connection and the answer wasn't yes. Nothing on the phone was changed. " +
                "To capture, tap Start again and allow it when the phone asks.",
            StartProblem.CONSENT_UNAVAILABLE to "This phone didn't show its question about allowing a VPN connection, so a capture can't be started here.",
        )
        assertEquals("每一种原因都要有一句话", StartProblem.entries.toSet(), sentences.keys)
        var state by mutableStateOf(CaptureSamples.ready())
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CaptureScreen(state = state, actions = actions) }
        }
        val index = { key: String -> list().fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) }
        for ((problem, sentence) in sentences) {
            state = CaptureSamples.ready().copy(problem = problem)
            composeRule.waitForIdle()
            scrollTo(hasTestTag(TestTags.CAPTURE_PROBLEM))
            composeRule.onNode(says("The capture didn't start", exact = true) and isHeading()).assertIsDisplayed()
            composeRule.onNode(says(sentence, exact = true)).assertIsDisplayed()
            assertTrue("写在开始按钮上面", index("problem") < index("start"))
            scrollTo(hasTestTag(TestTags.CAPTURE_START)).assertIsEnabled()
        }
    }

    @Test
    fun `没能开始的说明 - 出现时读屏会念；可以关掉`() {
        show(CaptureSamples.ready().copy(problem = StartProblem.OTHER_VPN_ACTIVE))
        scrollTo(hasTestTag(TestTags.CAPTURE_PROBLEM))
        val announced = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and says("Another VPN is connected.")
        composeRule.onNode(announced, useUnmergedTree = false).assertIsDisplayed()
        scrollTo(button("Dismiss")).performClick()
        assertEquals(listOf("dismiss"), events)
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
        scrollTo(button("Set up notifications")).performClick()
        scrollTo(hasTestTag(TestTags.CAPTURE_START)).assertIsEnabled().performClick()
        assertEquals(listOf("notify:BLOCKED", "start"), events)
    }

    @Test
    fun `只是正在抓包这一类通知被关掉 - 说的是这一类，入口带着这个原因`() {
        show(CaptureSamples.ready().copy(notification = StopNotification.CHANNEL_OFF))
        scrollTo(hasTestTag(TestTags.CAPTURE_NOTIFY))
        composeRule.onNode(says("The “Capture in progress” notification is turned off in the phone's settings")).assertIsDisplayed()
        // 通知的名字和抓包模块里那一类通知的名字是同一个。
        assertTrue(string(io.github.handsomevictor.accessmonitor.capture.R.string.capture_channel_name) in string(R.string.capture_notify_channel_off))
        scrollTo(button("Set up notifications")).performClick()
        assertEquals(listOf("notify:CHANNEL_OFF"), events)
    }

    // ---------------------------------------------------------------- 正在抓

    private fun fact(label: String, value: String) = says(label, exact = true) and says(value, exact = true)

    @Test
    fun `正在抓、限时 - 什么时候开始的、什么时候自己停、抓哪些应用、目前记到了什么；可以停止，没有开始按钮`() {
        show(CaptureSamples.running())
        composeRule.onNode(says("Capture in progress", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(fact("Started", "Today at 11:40 AM")).assertIsDisplayed()
        composeRule.onNode(fact("Stops by itself", "Today at 12:10 PM")).assertIsDisplayed()
        composeRule.onNode(fact("Apps being captured", "All apps")).assertIsDisplayed()
        composeRule.onNode(fact("Recorded so far", "2 apps · 3 domain names · 1 address without a domain name")).assertIsDisplayed()
        composeRule.onNode(says("You can leave this page now and use the apps you want to check. The capture keeps going in the background.", exact = true))
            .assertIsDisplayed()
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
    fun `正在抓、不限时、只抓选中的 - 写明没有时限、一直耗电；范围写选中了几个`() {
        show(CaptureSamples.running(endsAt = null, selectedApps = 2))
        composeRule.onNode(fact("Stops by itself", "No time limit. It keeps running, and keeps using battery, until you stop it.")).assertIsDisplayed()
        composeRule.onNode(fact("Apps being captured", "2 selected apps")).assertIsDisplayed()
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
        scrollTo(hasTestTag(TestTags.CAPTURE_NOTIFY))
        composeRule.onNode(says("To stop a capture, come back to this page.")).assertIsDisplayed()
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
                "The system didn't let Watchful set up its VPN, so the capture never started. Nothing on the phone was changed. You can try again.",
            StopReason.TUNNEL_ERROR to
                "Something went wrong partway through and the capture stopped by itself. The phone's network is back to normal. " +
                "Everything recorded before that was kept.",
            StopReason.STORAGE_ERROR to
                "The records couldn't be saved (the phone may be out of storage space), so the capture stopped. What was saved before that was kept.",
            StopReason.RECORD_DELETED to "This capture's record was deleted while it was running, so the capture stopped.",
            StopReason.SERVICE_DESTROYED to "The system ended the capture. Everything recorded before that was kept.",
        )
        assertEquals("每一种结束的方式都要有一句话", StopReason.entries.toSet(), sentences.keys)
        var state by mutableStateOf(CaptureSamples.ready())
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CaptureScreen(state = state, actions = actions) }
        }
        for ((reason, sentence) in sentences) {
            state = CaptureSamples.ended(reason)
            composeRule.waitForIdle()
            // 上一轮把列表滚到了下面的开始按钮: 说明一出现，列表自己回到最上面。
            // 没建起来的那一次没开始过，标题不写"已经停止"。
            val title = if (reason == StopReason.START_FAILED) "The capture didn't start" else "The capture has stopped"
            composeRule.onNode(says(title, exact = true) and isHeading()).assertIsDisplayed()
            composeRule.onNode(says(sentence, exact = true)).assertIsDisplayed()
            assertEquals(0, list().fetchSemanticsNode().config[SemanticsProperties.IndexForKey]("ended"))
            scrollTo(hasTestTag(TestTags.CAPTURE_START)).assertIsEnabled()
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
            "When several apps share one identity on the phone, a capture can't tell which of them made a connection. The result lists them together.",
            "Some parts of the system have special privileges and can bypass a capture, so their connections may not show up.",
            "A connection that closes almost as soon as it opens may be listed without the app that made it.",
            "While a capture runs, “ping” (a connection test that some network tools use) doesn't get through. Ordinary browsing and apps work as usual.",
        )
        for (limit in limits) scrollTo(limit).assertIsDisplayed()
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
        val index = { key: String -> list().fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) }
        for (title in titles) {
            list().performScrollToNode(says(title, exact = true))
            row(title).assertIsDisplayed()
        }
        // 从上到下是新的在前，都在开始按钮下面。
        val order = listOf("start", "session:${CaptureSamples.RECENT}", "session:${CaptureSamples.UNFINISHED}", "session:${CaptureSamples.EMPTY}").map(index)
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
            listOf("Yesterday at 9:00 AM", "Didn't end normally · Scope: 2 selected apps\n1 app made connections · 2 domain names · 1 address without a domain name\nData: 213 KB"),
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
        val note = "Capture records are deleted automatically. A whole capture is removed once it ended longer ago than the period chosen in Settings → Keep history for."
        scrollTo(note).assertIsDisplayed()
        // 排在最后一次抓包的下面。
        val index = { key: String -> list().fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) }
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
        scrollTo(hasTestTag(TestTags.CAPTURE_START)).assertHeightIsAtLeast(48.dp)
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
        // 页面一出来就滚到了"没能开始"的说明那里，所以每一项都先滚到再看。
        scrollTo(says("看看每个应用连到了哪里", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo("全程只在这部手机上完成，不发给任何服务器；不解密，也不看内容。").assertIsDisplayed()
        assertEquals(listOf("30 分钟"), spoken(scrollTo(hasTestTag(TestTags.CAPTURE_DURATION + 30)).fetchSemanticsNode().config))
        assertEquals(listOf("不限时"), spoken(chip(CaptureDefaults.UNLIMITED).fetchSemanticsNode().config))
        scrollTo("到时间自动停止。").assertIsDisplayed()
        assertEquals(listOf("选择应用", "还没有选"), spoken(scrollTo(hasTestTag(TestTags.CAPTURE_PICK)).fetchSemanticsNode().config))
        scrollTo("还没有选应用，所以不能开始。先选至少一个，或者改成“全部应用”。").assertIsDisplayed()
        scrollTo("访问监控现在不能发通知，所以抓包期间通知栏里不会有那条带“停止”按钮的通知。要停止抓包，得回到这一页。").assertIsDisplayed()
        scrollTo("有别的 VPN 正连着。手机同一时间只能有一个 VPN，开始抓包会把那一个挤掉。先断开那个 VPN，再试一次。").assertIsDisplayed()
        assertEquals(listOf("开始抓包"), spoken(scrollTo(hasTestTag(TestTags.CAPTURE_START)).fetchSemanticsNode().config))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 正在抓和以前的抓包`() {
        show(CaptureSamples.running(endsAt = null, selectedApps = 2))
        composeRule.onNode(says("正在抓包", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(fact("开始时间", "今天 11:40")).assertIsDisplayed()
        composeRule.onNode(fact("自动停止", "不限时。在你手动停止之前会一直运行、一直耗电。")).assertIsDisplayed()
        composeRule.onNode(fact("正在抓哪些应用", "选中的 2 个应用")).assertIsDisplayed()
        composeRule.onNode(fact("目前记到", "2 个应用 · 3 个域名 · 1 个不知道域名的地址")).assertIsDisplayed()
        composeRule.onNode(button("停止抓包")).assertIsDisplayed()

        scrollTo(says("以前的抓包", exact = true) and isHeading()).assertIsDisplayed()
        list().performScrollToNode(says("今天 10:00", exact = true))
        assertEquals(
            listOf("今天 10:00", "持续 30 分钟 · 范围：全部应用\n3 个应用有连接 · 7 个域名 · 3 个不知道域名的地址\n流量：18 MB"),
            spoken(row("今天 10:00").fetchSemanticsNode().config),
        )
        list().performScrollToNode(says("昨天 09:00", exact = true))
        assertEquals(
            listOf("昨天 09:00", "没有正常结束 · 范围：选中的 2 个应用\n1 个应用有连接 · 2 个域名 · 1 个不知道域名的地址\n流量：213 KB"),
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
            says("它被系统断开了。通常是因为另一个 VPN 连上了，或者有人在手机的 VPN 设置里把它断开了。手机同一时间只能有一个 VPN。断开之前记到的连接都还在。", exact = true),
        ).assertIsDisplayed()
        composeRule.onNode(button("查看这次的结果")).assertIsDisplayed()
        assertFalse(events.contains("open:${CaptureSamples.LIVE}"))
    }
}
