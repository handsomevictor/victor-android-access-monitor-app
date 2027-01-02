package io.github.handsomevictor.accessmonitor.ui.shell

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.GrantMonitor
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingStep
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 引导页接上授权状态以后: 一步一步怎么走、返回怎么退、点了按钮以后真的做了什么。 */
@RunWith(AndroidJUnit4::class)
class OnboardingPageTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(Job())
    private var current = Grants(appOpsStats = false, usageAccess = false, notifications = false)
    private var reads = 0
    private var refreshes = 0
    private var closed = 0

    private val monitor = GrantMonitor(
        scope = scope,
        read = {
            reads++
            current
        },
        onGained = { refreshes++ },
        dispatcher = Dispatchers.Main,
    )

    @After
    fun close() = scope.cancel()

    private fun show(start: OnboardingStep = OnboardingStep.INTRO, updates: Boolean = true) {
        monitor.check()
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                OnboardingPage(grants = monitor, updates = updates, start = start, onClose = { closed++ })
            }
        }
        composeRule.waitForIdle()
    }

    /** 底下的按钮固定在屏幕底部，不在滚动的内容里: 不用（也不能）先滑过去。 */
    private val pinned = setOf("Get started", "Not now", "Next", "Done")

    private fun tap(label: String) {
        val node = composeRule.onNode(hasText(label) and hasClickAction())
        if (label in pinned) node.performClick() else node.performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun onStep(number: Int) = composeRule.onNodeWithText("Step $number of 4").assertIsDisplayed()

    private fun systemBack() {
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    @Test
    fun `全部跳过 - 四步走完才关闭，中间不关`() {
        show()
        onStep(1)
        tap("Get started")
        onStep(2)
        tap("Not now")
        onStep(3)
        tap("Not now")
        onStep(4)
        assertEquals(0, closed)
        tap("Done")
        assertEquals(1, closed)
    }

    @Test
    fun `第 1 步里什么时候联网 - 跟着这个版本有没有应用内更新走`() {
        show(updates = false)
        composeRule.onNode(hasText("It uses the network in only one case:", substring = true)).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("two cases", substring = true).assertCountEquals(0)
    }

    @Test
    fun `顶栏的返回 - 先退一步，退到打开时的那一步再按才关闭`() {
        show()
        tap("Get started")
        tap("Not now")
        onStep(3)
        composeRule.onNodeWithContentDescription("Back").performClick()
        onStep(2)
        composeRule.onNodeWithContentDescription("Back").performClick()
        onStep(1)
        assertEquals(0, closed)
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun `系统的返回 - 走过几步以后先退一步，不直接退出引导`() {
        show()
        tap("Get started")
        tap("Not now")
        onStep(3)
        systemBack()
        onStep(2)
        systemBack()
        onStep(1)
        assertEquals(0, closed)
    }

    @Test
    fun `从横幅或设置页进来 - 停在指定的那一步，在这一步上按返回就关闭`() {
        show(start = OnboardingStep.ACCESS)
        onStep(3)
        tap("Not now")
        onStep(4)
        composeRule.onNodeWithContentDescription("Back").performClick()
        onStep(3)
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun `命令里是这个应用自己的包名，复制出来的和显示的一样`() {
        show(start = OnboardingStep.ACCESS)
        val packageName = composeRule.activity.packageName
        val command = "adb shell pm grant $packageName android.permission.GET_APP_OPS_STATS"
        composeRule.onNodeWithText(command).performScrollTo().assertIsDisplayed()
        tap("Copy command")
        val clipboard = composeRule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(command, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun `点检查 - 真的去看一次；还没有就提示，有了就变成已授权并触发刷新`() {
        show(start = OnboardingStep.ACCESS)
        val before = reads
        composeRule.onAllNodesWithText("Not detected yet", substring = true).assertCountEquals(0)
        tap("Check")
        assertEquals(before + 1, reads)
        composeRule.onNodeWithText("Not detected yet", substring = true).performScrollTo().assertIsDisplayed()
        assertEquals(0, refreshes)

        current = current.copy(appOpsStats = true)
        tap("Check")
        composeRule.onNodeWithText("Granted").assertIsDisplayed()
        composeRule.onAllNodesWithText("Not detected yet", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("adb shell", substring = true).assertCountEquals(0)
        assertEquals(1, refreshes)
        composeRule.onNode(hasText("Next") and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun `回到应用时授权变了 - 页面跟着变，不用点任何东西`() {
        show(start = OnboardingStep.USAGE)
        composeRule.onNodeWithText("Not on yet").assertIsDisplayed()
        current = current.copy(usageAccess = true)
        // 主界面在回到前台时会调这个。
        monitor.check()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("On").assertIsDisplayed()
        composeRule.onNode(hasText("Next") and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun `打开系统设置 - 只是打开使用情况访问的页面`() {
        show(start = OnboardingStep.USAGE)
        tap("Open system settings")
        val started = shadowOf(composeRule.activity.application).nextStartedActivity
        assertEquals(Settings.ACTION_USAGE_ACCESS_SETTINGS, started.action)
        assertEquals("package:${composeRule.activity.packageName}", started.dataString)
        assertNull("只打开了一个页面", shadowOf(composeRule.activity.application).nextStartedActivity)
    }

    /** 系统的询问弹窗关掉了，结果是这个。走的是和真的弹窗一样的路: 结果交给页面登记的那个回调。 */
    private fun answerNotificationRequest(granted: Boolean) {
        val asked = shadowOf(composeRule.activity).lastRequestedPermission
        val result = Intent()
            .putExtra(ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS, asked.requestedPermissions)
            .putExtra(
                ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS,
                intArrayOf(if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED),
            )
        composeRule.runOnUiThread {
            assertTrue("结果没有人接", composeRule.activity.activityResultRegistry.dispatchResult(asked.requestCode, Activity.RESULT_OK, result))
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `通知 - 一开始只有允许通知；没有允许，按钮换成打开通知设置，只是打开本应用的通知页面`() {
        show(start = OnboardingStep.NOTIFICATIONS)
        composeRule.onAllNodesWithText("Open notification settings").assertCountEquals(0)
        tap("Allow notifications")
        answerNotificationRequest(granted = false)
        composeRule.onAllNodesWithText("Allow notifications").assertCountEquals(0)
        tap("Open notification settings")
        val started = shadowOf(composeRule.activity.application).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started.action)
        assertEquals(composeRule.activity.packageName, started.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun `允许通知 - 向系统申请的是通知权限，别的不申请`() {
        show(start = OnboardingStep.NOTIFICATIONS)
        tap("Allow notifications")
        val asked = shadowOf(composeRule.activity).lastRequestedPermission
        assertTrue("申请了 ${asked?.requestedPermissions?.toList()}", asked.requestedPermissions.contentEquals(arrayOf("android.permission.POST_NOTIFICATIONS")))
    }
}
