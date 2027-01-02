package io.github.handsomevictor.accessmonitor.ui.onboarding

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import io.github.handsomevictor.accessmonitor.ui.TestTags
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 引导页每一步显示什么、按钮叫什么、点了以后通知谁。 */
@RunWith(AndroidJUnit4::class)
class OnboardingScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val none = Grants(appOpsStats = false, usageAccess = false, notifications = false)
    private val all = Grants(appOpsStats = true, usageAccess = true, notifications = true)
    private val command = "adb shell pm grant com.example.monitor android.permission.GET_APP_OPS_STATS"
    private val events = mutableListOf<String>()

    private val actions = OnboardingActions(
        onBack = { events += "back" },
        onNext = { events += "next" },
        onOpenUsageSettings = { events += "usage" },
        onOpenAppInfo = { events += "app-info" },
        onCopyCommand = { events += "copy:$it" },
        onCheck = { events += "check" },
        onRequestNotifications = { events += "ask" },
        onOpenNotificationSettings = { events += "notify-settings" },
    )

    private fun show(
        step: OnboardingStep,
        grants: Grants? = none,
        checkedWithoutGrant: Boolean = false,
        restrictedSettingsHint: Boolean = false,
        notificationsDenied: Boolean = false,
        updates: Boolean = true,
    ) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                OnboardingScreen(
                    OnboardingUiState(step, grants, command, checkedWithoutGrant, restrictedSettingsHint, notificationsDenied, updates),
                    actions,
                )
            }
        }
    }

    /**
     * 写着这些字的那一处在页面上的高低（像素）。不滚动: 整页内容都排过版，屏幕外面的也有位置。
     * 按钮上的字和正文里提到按钮的那句话可能重着（"检查"），所以先找正好是这几个字的按钮。
     */
    private fun offsetOf(text: String): Float {
        val buttons = composeRule.onAllNodes(hasText(text) and hasClickAction()).fetchSemanticsNodes()
        val node = buttons.singleOrNull() ?: composeRule.onNodeWithText(text, substring = true).fetchSemanticsNode()
        return node.positionInRoot.y
    }

    /** 这几段从上到下正好是这个顺序。 */
    private fun assertInOrder(vararg texts: String) {
        val offsets = texts.map { offsetOf(it) }
        assertEquals("从上到下的顺序不对: ${texts.zip(offsets)}", offsets.sorted(), offsets)
        assertEquals("有两段在同一个位置: ${texts.zip(offsets)}", offsets.size, offsets.toSet().size)
    }

    private fun button(label: String) = composeRule.onNode(hasText(label) and hasClickAction())

    private fun absent(text: String) = composeRule.onAllNodesWithText(text, substring = true).assertCountEquals(0)

    private fun present(text: String) = composeRule.onNodeWithText(text, substring = true).performScrollTo().assertIsDisplayed()

    @Test
    fun `说明 - 讲清楚做什么、不做什么、数据在哪，按钮是开始`() {
        show(OnboardingStep.INTRO)
        present("Step 1 of 4")
        present("It only looks.")
        present("Everything stays on this phone.")
        present("it says so instead of showing it as empty")
        // 联网的两种时候都写着: 查更新，和抓包时替别的应用转发。
        present("It uses the network in only two cases")
        present("to check for its own updates")
        present("while a capture you started is running")
        absent("one thing only")
        absent("only one case")
        present("You can say no to all three and still use the app")
        button("Get started").performClick()
        assertEquals(listOf("next"), events)
    }

    @Test
    fun `说明 - 没有应用内更新的版本 - 只说抓包这一种时候联网，不提更新`() {
        show(OnboardingStep.INTRO, updates = false)
        present("Everything stays on this phone.")
        present("It uses the network in only one case: while a capture you started is running")
        absent("two cases")
        absent("update")
        // 后半句不变: 关掉联网权限照样能用。
        present("you can block Watchful and everything else keeps working")
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `说明 - 联网那一句 - 中文也分有没有应用内更新`() {
        show(OnboardingStep.INTRO, updates = false)
        present("它只在一种时候联网：你开着抓包的时候")
        absent("两种时候")
        absent("新版本")
    }

    @Test
    fun `使用情况访问没打开 - 有去系统设置的按钮，写明跳过的后果，底下的按钮是跳过`() {
        show(OnboardingStep.USAGE)
        present("Step 2 of 4")
        present("Not on yet")
        present("It can't see anything inside your apps")
        present("The app still works. Permissions and most alerts are unaffected. Only data usage and screen time are missing")
        present("Settings → Permissions & setup → Usage access")
        button("Open system settings").performScrollTo().performClick()
        button("Not now").performClick()
        assertEquals(listOf("usage", "next"), events)
        absent("Next")
        absent("Restricted setting")
        absent("Open app info")
    }

    @Test
    fun `使用情况访问没打开，系统会限制这个开关 - 写明怎么解除，有去应用信息的按钮`() {
        show(OnboardingStep.USAGE, restrictedSettingsHint = true)
        present("Allow restricted settings")
        button("Open system settings").performScrollTo().performClick()
        button("Open app info").performScrollTo().performClick()
        assertEquals(listOf("usage", "app-info"), events)
    }

    @Test
    fun `使用情况访问已打开 - 怎么解除限制的说明也收起来`() {
        show(OnboardingStep.USAGE, grants = all, restrictedSettingsHint = true)
        absent("Allow restricted settings")
        absent("Open app info")
    }

    @Test
    fun `使用情况访问已打开 - 不再叫用户去设置，按钮变成下一步`() {
        show(OnboardingStep.USAGE, grants = all)
        composeRule.onNodeWithText("On").performScrollTo().assertIsDisplayed()
        absent("Not on yet")
        absent("Open system settings")
        absent("How to turn it on")
        absent("Not now")
        // 授权有了以后，它让 App 看到什么、看不到什么还留着。
        present("It can't see anything inside your apps")
        button("Next").performClick()
        assertEquals(listOf("next"), events)
    }

    @Test
    fun `访问记录没授权 - 显示完整的命令，能复制，能检查，写明只影响本应用`() {
        show(OnboardingStep.ACCESS)
        present("Step 3 of 4")
        present("Not granted yet")
        present(command)
        present("This step needs a computer. No computer, or not right now? Tap “Not now” below. Everything else still works.")
        present("Times only.")
        present("affects no other app")
        present("The app still works. Permissions, data usage and most alerts are unaffected.")
        present("the alert “permission is off, yet access was recorded”")
        // 做完以后 USB 调试可以关回去。
        present("You do it once, and again after reinstalling Watchful. Afterward you can usually turn “USB debugging” off again; the permission stays granted.")
        button("Copy command").performScrollTo().performClick()
        button("Check").performScrollTo().performClick()
        assertEquals(listOf("copy:$command", "check"), events)
        absent("Not detected yet")
        button("Not now").assertIsDisplayed()
    }

    @Test
    fun `访问记录没授权 - 怎么打开紧跟在状态后面，四步按顺序，复制命令在命令下面，检查在第四步下面`() = checkAccessOrder()

    @Test
    @Config(fontScale = 2.0f)
    fun `访问记录没授权 - 字体放大到两倍时顺序也一样，复制命令排在检查前面`() = checkAccessOrder()

    private fun checkAccessOrder() {
        show(OnboardingStep.ACCESS, checkedWithoutGrant = true)
        assertInOrder(
            "This step needs a computer.",
            "Which app used your camera, microphone or location, and when.",
            "Not granted yet",
            "How to turn it on",
            "1. Turn on Developer options: Settings → About phone → tap “Build number” 7 times.",
            "2. In Developer options, turn on “USB debugging”",
            "3. The computer needs adb (Google's free “Android SDK Platform-Tools”).",
            command,
            "Copy command",
            "4. Come back here and tap “Check”.",
            "Check",
            "Not detected yet",
            "With it",
            "It still can't",
            "Without it",
            "Why a computer",
            "To turn it on later",
        )
    }

    @Test
    fun `访问记录 - 点过检查还是没有，多一句提示`() {
        show(OnboardingStep.ACCESS, checkedWithoutGrant = true)
        present("Not detected yet. The command may not have run.")
    }

    @Test
    fun `访问记录已授权 - 命令和按钮都收起来`() {
        show(OnboardingStep.ACCESS, grants = all, checkedWithoutGrant = true)
        present("Granted")
        absent("adb shell")
        absent("Copy command")
        absent("Not detected yet")
        button("Next").assertIsDisplayed()
    }

    @Test
    fun `通知 - 写明只用来做什么、不是实时的；最后一步的按钮是完成`() {
        show(OnboardingStep.NOTIFICATIONS)
        present("Step 4 of 4")
        present("For one thing only")
        present("At most one notification per check")
        present("Notifications are not instant.")
        present("every 6 hours")
        present("Not allowed yet")
        // 只有一个按钮: 还没拒绝过，就是问系统的那一个。
        button("Allow notifications").performScrollTo().performClick()
        absent("Open notification settings")
        present("You can skip this. Just tap Done.")
        button("Done").performClick()
        assertEquals(listOf("ask", "next"), events)
        absent("Not now")
    }

    @Test
    fun `通知 - 刚才没有允许，按钮换成打开通知设置，还是只有一个`() {
        show(OnboardingStep.NOTIFICATIONS, notificationsDenied = true)
        present("Not allowed yet")
        absent("Allow notifications")
        button("Open notification settings").performScrollTo().performClick()
        present("You can skip this. Just tap Done.")
        assertEquals(listOf("notify-settings"), events)
        button("Done").assertIsDisplayed()
    }

    @Test
    fun `通知已允许 - 不再问，但不是实时的那句还在`() {
        show(OnboardingStep.NOTIFICATIONS, grants = all)
        present("Allowed")
        present("Notifications are not instant.")
        absent("Allow notifications")
        absent("Open notification settings")
        // 已经允许了，就不用再说"不允许也可以"。
        absent("You can skip this")
        button("Done").assertIsDisplayed()
    }

    @Test
    fun `还没看过授权状态 - 写正在检查，不写成没有`() {
        show(OnboardingStep.USAGE, grants = null)
        present("Checking…")
        absent("Not on yet")
        // 不知道的时候照样给出去设置的入口。
        button("Open system settings").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `换一步以后从最上面开始，顶栏重新展开`() {
        val step = mutableStateOf(OnboardingStep.NOTIFICATIONS)
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                OnboardingScreen(OnboardingUiState(step.value, none, command, checkedWithoutGrant = true), actions)
            }
        }
        fun top(label: String) = composeRule.onNodeWithText(label).getUnclippedBoundsInRoot().top
        val fresh = top("Step 4 of 4")

        // 回到第 3 步，往下滑: 顶栏收起，内容上移。
        step.value = OnboardingStep.ACCESS
        val before = top("Step 3 of 4")
        composeRule.onNodeWithTag(TestTags.ONBOARDING).performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        assertTrue("第 3 步没有滑动，这条测试测不出东西", top("Step 3 of 4") < before)

        step.value = OnboardingStep.NOTIFICATIONS
        assertEquals("第 4 步应该和直接打开时在同一个位置", fresh, top("Step 4 of 4"))
    }

    @Test
    fun `底下的按钮固定在屏幕底部，内容再长也不用滑动就能点`() {
        // 第 3 步内容最长，一屏放不下。
        show(OnboardingStep.ACCESS, checkedWithoutGrant = true)
        val root = composeRule.onRoot().getUnclippedBoundsInRoot()
        val before = button("Not now").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("按钮应该整个在屏幕里", before.bottom <= root.bottom)

        // 往下滑内容，按钮不动。
        composeRule.onNodeWithTag(TestTags.ONBOARDING).performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        val after = button("Not now").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertEquals(before.bottom, after.bottom)

        button("Not now").performClick()
        assertEquals(listOf("next"), events)
    }

    @Test
    fun `内容一屏放不下时，内容和按钮之间有分隔线`() {
        // 第 3 步内容最长，一屏放不下。
        show(OnboardingStep.ACCESS, checkedWithoutGrant = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TestTags.ONBOARDING_DIVIDER).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "+h2000dp")
    fun `内容一屏放得下时，没有分隔线`() {
        // 屏幕足够高，第 2 步（已经授权）的内容一屏放得下。
        show(OnboardingStep.USAGE, grants = all)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(TestTags.ONBOARDING_DIVIDER).assertCountEquals(0)
    }

    @Test
    fun `顶栏的返回通知外面`() {
        show(OnboardingStep.ACCESS)
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("back"), events)
    }

    @Test
    fun `每一步对应哪一项授权`() {
        assertNull(OnboardingStep.INTRO.granted(all))
        assertEquals(true, OnboardingStep.USAGE.granted(none.copy(usageAccess = true)))
        assertEquals(false, OnboardingStep.USAGE.granted(all.copy(usageAccess = false)))
        assertEquals(true, OnboardingStep.ACCESS.granted(none.copy(appOpsStats = true)))
        assertEquals(false, OnboardingStep.ACCESS.granted(all.copy(appOpsStats = false)))
        assertEquals(true, OnboardingStep.NOTIFICATIONS.granted(none.copy(notifications = true)))
        assertEquals(false, OnboardingStep.NOTIFICATIONS.granted(all.copy(notifications = false)))
        for (step in OnboardingStep.entries) assertNull(step.granted(null))
    }

    @Test
    fun `存下来的序号读回来，读不懂的当成第一步`() {
        for (step in OnboardingStep.entries) assertEquals(step, OnboardingStep.of(step.ordinal))
        assertEquals(OnboardingStep.INTRO, OnboardingStep.of(-1))
        assertEquals(OnboardingStep.INTRO, OnboardingStep.of(99))
        assertEquals(listOf(false, false, false, true), OnboardingStep.entries.map { it.isLast })
    }

    @Test
    fun `缺哪几项授权`() {
        assertNull("还没看过", MissingGrants.of(null))
        assertNull("都有", MissingGrants.of(all))
        assertNull("只缺通知不算: 通知不影响读数据", MissingGrants.of(all.copy(notifications = false)))
        assertEquals(MissingGrants(usageAccess = true, accessRecords = true), MissingGrants.of(none))
        assertEquals(MissingGrants(usageAccess = true, accessRecords = false), MissingGrants.of(all.copy(usageAccess = false)))
        assertEquals(MissingGrants(usageAccess = false, accessRecords = true), MissingGrants.of(all.copy(appOpsStats = false)))
        assertEquals(OnboardingStep.USAGE, MissingGrants(usageAccess = true, accessRecords = true).firstStep)
        assertEquals(OnboardingStep.USAGE, MissingGrants(usageAccess = true, accessRecords = false).firstStep)
        assertEquals(OnboardingStep.ACCESS, MissingGrants(usageAccess = false, accessRecords = true).firstStep)
    }
}
