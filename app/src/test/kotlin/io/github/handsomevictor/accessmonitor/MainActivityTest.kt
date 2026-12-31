package io.github.handsomevictor.accessmonitor

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.db.SnapshotEntity
import io.github.handsomevictor.accessmonitor.data.job.SnapshotSchedule
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.notify.SnapshotNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 整个 App 接起来以后: 第一次打开看到引导；走完、跳过或按返回离开以后，下次打开不再出现。
 *
 * 这里用的是真的容器（真的 DataStore 文件、真的数据库），只有系统是假的。
 */
@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val container: AppContainer get() = (app as MonitorApp).container

    /** 打开 App 时可能起了一次刷新（在后台线程上读写数据库）: 等它跑完，再让测试框架收拾数据库。 */
    @After
    fun settle() = await { !container.refresher.state.value.running }

    private fun launch(intent: Intent = Intent(app, MainActivity::class.java)): ActivityScenario<MainActivity> {
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        // "引导看过没有"要从文件里读（在后台线程上）: 等页面画出来。
        await { container.userSettings.value != null }
        composeRule.waitForIdle()
        return scenario
    }

    /**
     * 等后台线程上的事做完、结果回到主线程。
     *
     * 按次数等，不按时钟等: 这里的系统时钟是模拟的，按时钟算的超时不可靠。
     */
    private fun await(done: () -> Boolean) {
        repeat(WAIT_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            // 让界面跟上刚到的结果。测试里界面的"下一帧"只在这里推进: 不推的话，后台的结果比上一次推进晚到时，
            // 界面永远不会重画，等多久都等不到（这不是"机器忙时超时"，把等待加长也没用）。
            composeRule.waitForIdle()
            if (done()) return
            Thread.sleep(WAIT_STEP_MS)
        }
        throw AssertionError("等了 ${WAIT_ROUNDS * WAIT_STEP_MS} 毫秒还没等到")
    }

    /** 引导页底下的按钮固定在屏幕底部，不在滚动的内容里: 不用（也不能）先滑过去。 */
    private val pinned = setOf("Get started", "Not now", "Next", "Done")

    private fun tap(label: String) {
        val node = composeRule.onNode(hasText(label) and hasClickAction())
        if (label in pinned) node.performClick() else node.performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    /**
     * 往下走一步。这一步的授权没有时按钮叫"以后再说"，有时叫"下一步"；这里用的是真的授权状态
     * （假系统里有的默认是开的），所以两种都接受。
     */
    private fun advance() {
        val skip = composeRule.onAllNodes(hasText("Not now") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        tap(if (skip) "Not now" else "Next")
    }

    /**
     * 总览页的标记: 右上角的设置按钮。只有总览页有它，而且不管总览里现在是什么内容
     * （还在加载、还没检查过、四张卡片），它都在。
     */
    private fun overview() = composeRule.onNodeWithContentDescription("Settings")

    /** 等"看过了"真的写进文件。 */
    private fun awaitDone() = await { container.userSettings.value?.onboardingDone == true }

    private fun stored(): Boolean = runBlocking { container.settings.settings.first().onboardingDone }

    @Test
    fun `第一次打开 - 直接是引导，没有底部导航`() {
        launch().use {
            composeRule.onNodeWithText("Step 1 of 4").assertIsDisplayed()
            composeRule.onNodeWithText("What Watchful does").assertIsDisplayed()
            composeRule.onNode(hasText("Apps") and hasClickAction()).assertDoesNotExist()
            assertEquals("还没离开引导，不能记成看过", false, stored())
        }
    }

    @Test
    fun `四步全部跳过 - 到总览，记下看过了，再打开不再出现`() {
        launch().use {
            tap("Get started")
            advance()
            advance()
            assertEquals("走到最后一步还没完成", false, stored())
            tap("Done")
            overview().assertIsDisplayed()
            composeRule.onNode(hasText("Apps") and hasClickAction()).assertIsDisplayed()
            awaitDone()
            assertEquals(true, stored())
        }
        launch().use {
            overview().assertIsDisplayed()
            composeRule.onNodeWithText("Step 1 of 4").assertDoesNotExist()
        }
    }

    @Test
    fun `在第一步上按返回 - 也算跳过，到总览，记下看过了`() {
        launch().use {
            composeRule.onNodeWithContentDescription("Back").performClick()
            composeRule.waitForIdle()
            overview().assertIsDisplayed()
            awaitDone()
            assertEquals(true, stored())
        }
    }

    @Test
    fun `系统的返回手势 - 在第一步上也是退出引导，记下看过了`() {
        launch().use { scenario ->
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitForIdle()
            overview().assertIsDisplayed()
            awaitDone()
        }
    }

    @Test
    fun `转屏 - 引导还在原来那一步，没有被记成看过`() {
        launch().use { scenario ->
            tap("Get started")
            advance()
            composeRule.onNodeWithText("Step 3 of 4").assertIsDisplayed()
            scenario.recreate()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Step 3 of 4").assertIsDisplayed()
            assertEquals(false, stored())
        }
    }

    @Test
    fun `看过以后从设置页再进引导 - 能进，离开后回到设置页`() {
        runBlocking { container.settings.update { it.copy(onboardingDone = true) } }
        launch().use {
            composeRule.onNodeWithContentDescription("Settings").performClick()
            composeRule.waitForIdle()
            tap("Access records")
            composeRule.onNodeWithText("Step 3 of 4").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Back").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Permissions & setup").assertIsDisplayed()
        }
    }

    @Test
    fun `冒烟测试的启动参数 - 直接到诊断页，不被引导挡住`() {
        launch(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_SELFCHECK, true)).use {
            composeRule.onNodeWithText("Step 1 of 4").assertDoesNotExist()
            composeRule.onNodeWithText("Diagnostics").assertIsDisplayed()
        }
    }

    @Test
    fun `看过引导以后带冒烟测试的启动参数 - 也是直接到诊断页，不是总览`() {
        runBlocking { container.settings.update { it.copy(onboardingDone = true) } }
        launch(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_SELFCHECK, true)).use {
            composeRule.onNodeWithText("Diagnostics").assertIsDisplayed()
            overview().assertDoesNotExist()
        }
    }

    // ---------------------------------------------------------------- 设置真的起作用

    private val scheduler: JobScheduler get() = app.getSystemService(JobScheduler::class.java)

    private fun snapshotJob() = scheduler.getPendingJob(SnapshotSchedule.JOB_ID)

    /** 跳过引导，直接打开设置页。 */
    private fun launchIntoSettings(): ActivityScenario<MainActivity> {
        runBlocking { container.settings.update { it.copy(onboardingDone = true) } }
        val scenario = launch()
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitForIdle()
        return scenario
    }

    private fun shows(text: String): Boolean = composeRule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `定时快照 - 默认登记着；在设置里关掉就取消；再打开就重新登记`() {
        launchIntoSettings().use {
            await { snapshotJob() != null }
            tap("Automatic checks")
            await { snapshotJob() == null }
            assertEquals(false, runBlocking { container.settings.settings.first().snapshotEnabled })
            composeRule.onNodeWithText("Off. Data is refreshed only when you open the app.").assertIsDisplayed()

            tap("Automatic checks")
            await { snapshotJob() != null }
            assertEquals(6 * 60 * 60 * 1000L, snapshotJob()!!.intervalMillis)
            assertEquals(1, scheduler.allPendingJobs.size)
        }
    }

    @Test
    fun `主题 - 选了深色就存下来，状态栏上的图标换成浅色的；改回浅色再换回来`() {
        launchIntoSettings().use { scenario ->
            fun lightStatusBarIcons(): Boolean {
                var light = false
                scenario.onActivity { activity ->
                    light = WindowCompat.getInsetsController(activity.window, activity.window.decorView).isAppearanceLightStatusBars
                }
                return light
            }
            // 假系统是浅色的: 跟随系统时，状态栏上是深色图标（"浅色状态栏"）。
            await { lightStatusBarIcons() }

            tap("Theme")
            tap("Dark")
            await { container.userSettings.value?.themeMode == ThemeMode.DARK }
            await { !lightStatusBarIcons() }
            composeRule.onNode(hasText("Theme") and hasText("Dark")).assertIsDisplayed()

            tap("Theme")
            tap("Light")
            await { container.userSettings.value?.themeMode == ThemeMode.LIGHT }
            await { lightStatusBarIcons() }
        }
    }

    @Test
    fun `占用空间 - 打开设置页时看一次数据库有多大`() {
        launchIntoSettings().use {
            await { shows("used by Watchful's records") }
        }
    }

    @Test
    fun `联网权限 - 打开设置页时看一次；在系统设置里关掉以后回到设置页，跟着变`() {
        fun status(text: String): Boolean =
            composeRule.onAllNodes(hasText("Network permission") and hasText(text)).fetchSemanticsNodes().isNotEmpty()
        shadowOf(app).grantPermissions(Manifest.permission.INTERNET)
        launchIntoSettings().use { scenario ->
            await { status("Allowed") }
            // 用户去系统设置里把访问监控的联网权限关了，然后回来。
            scenario.moveToState(Lifecycle.State.CREATED)
            shadowOf(app).denyPermissions(Manifest.permission.INTERNET)
            scenario.moveToState(Lifecycle.State.RESUMED)
            // 测试里装的是没有应用内更新的版本: 只说抓包用不了。
            await { status("Not allowed. Captures won't work; everything else works as usual.") }
        }
        shadowOf(app).grantPermissions(Manifest.permission.INTERNET)
    }

    @Test
    fun `已信任的提示 - 设置页写着条数；进去能移除；移除后设置页写没有`() {
        // 一个本 App 没有记录的包: 这里测的是页面接没接上，不是规则。
        runBlocking { container.repository.setTrusted("com.example.gone", RuleId.R17, trusted = true) }
        launchIntoSettings().use {
            await { shows("1 alert") }
            tap("Trusted alerts")
            await { shows("com.example.gone") }
            tap("Remove")
            await { shows("Nothing here yet.") }
            assertEquals(emptyList<Any>(), runBlocking { container.repository.trusts.first() })

            composeRule.onNodeWithContentDescription("Back").performClick()
            composeRule.waitForIdle()
            await { shows("None") }
        }
    }

    /** 在数据库里放一条 [daysAgo] 天前的快照记录，返回它的时间。 */
    private fun seedOldSnapshot(daysAgo: Int): Long = runBlocking(Dispatchers.IO) {
        val time = System.currentTimeMillis() - daysAgo * DAY
        val _ = container.database.feedDao().insertSnapshot(SnapshotEntity(time = time, trigger = "manual"))
        time
    }

    private fun snapshotCount(): Int = runBlocking(Dispatchers.IO) { container.database.feedDao().snapshotCount() }

    private fun cleanedOnce(): Boolean =
        runBlocking(Dispatchers.IO) { container.database.stateDao().readStates().any { it.source == Sources.RETENTION } }

    @Test
    fun `打开 App - 清一次超出保留期的历史，用的是设置里的保留期（定时快照关着也会清）`() {
        runBlocking { container.settings.update { it.copy(onboardingDone = true, snapshotEnabled = false, retention = RetentionPeriod.DAYS_30) } }
        val old = seedOldSnapshot(daysAgo = 40)
        launch().use {
            await { cleanedOnce() && !container.refresher.state.value.running }
            // 打开时刷新了一次，多了一条新的；40 天前的那条按 30 天的保留期删掉了。
            val latest = runBlocking(Dispatchers.IO) { container.database.feedDao().latestSnapshot()!!.time }
            assertEquals(1, snapshotCount())
            assertTrue("留下的是新的那条", latest > old)
        }
    }

    @Test
    fun `打开 App - 保留期内的历史不动（默认 90 天）`() {
        runBlocking { container.settings.update { it.copy(onboardingDone = true) } }
        val _ = seedOldSnapshot(daysAgo = 40)
        launch().use {
            await { cleanedOnce() && !container.refresher.state.value.running }
            assertEquals("40 天前的那条还在，加上打开时新刷的一条", 2, snapshotCount())
        }
    }

    @Test
    fun `定时快照里的清理 - 用的也是设置里的保留期`() {
        runBlocking { container.settings.update { it.copy(retention = RetentionPeriod.DAYS_30) } }
        val _ = seedOldSnapshot(daysAgo = 40)
        val report = runBlocking { container.snapshotWork.run() }
        assertEquals(1, report.cleanedRows)
    }

    // ---------------------------------------------------------------- 通知、清除

    @Test
    fun `点通知进来 - 直接到动态页；按返回回到总览`() {
        runBlocking { container.settings.update { it.copy(onboardingDone = true) } }
        launch(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_FEED, true)).use { scenario ->
            overview().assertDoesNotExist()
            // 底部导航在，亮着的是动态。
            composeRule.onNode(hasText("Activity") and hasClickAction()).assertIsSelected()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitForIdle()
            overview().assertIsDisplayed()
        }
    }

    @Test
    fun `还没看过引导时点通知进来 - 还是先看引导`() {
        launch(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_FEED, true)).use {
            composeRule.onNodeWithText("Step 1 of 4").assertIsDisplayed()
        }
    }

    @Test
    fun `启动应用 - 通知类别已经建好，但不会自己发通知`() {
        val manager = app.getSystemService(NotificationManager::class.java)
        await { manager.getNotificationChannel(SnapshotNotifier.CHANNEL_ID) != null }
        launch().use {
            await { !container.refresher.state.value.running }
            assertEquals("打开应用时的刷新不发通知", 0, shadowOf(manager).allNotifications.size)
        }
    }

    @Test
    fun `清除所有数据 - 点取消什么都不删；点全部清除后数据库清空，设置留着，页面还能用`() {
        runBlocking { container.settings.update { it.copy(retention = RetentionPeriod.DAYS_30) } }
        runBlocking { container.repository.setTrusted("com.example.gone", RuleId.R17, trusted = true) }
        launchIntoSettings().use {
            await { !container.refresher.state.value.running && snapshotCount() > 0 }
            val before = snapshotCount()

            // 确认框里的按钮不在能滚动的内容里，直接点。
            fun press(label: String) {
                composeRule.onNode(hasText(label) and hasClickAction()).performClick()
                composeRule.waitForIdle()
            }
            tap("Clear all data")
            press("Cancel")
            assertEquals(before, snapshotCount())
            assertEquals(1, runBlocking { container.repository.trusts.first() }.size)

            tap("Clear all data")
            press("Clear everything")
            await { shows("Cleared. The next check starts again from scratch.") }
            assertEquals(0, snapshotCount())
            assertEquals(0, runBlocking(Dispatchers.IO) { container.database.stateDao().apps().size })
            assertEquals(emptyList<Any>(), runBlocking { container.repository.trusts.first() })
            await { shows("None") }
            // 设置没有被重置。
            val settings = runBlocking { container.settings.settings.first() }
            assertEquals(true to RetentionPeriod.DAYS_30, settings.onboardingDone to settings.retention)

            // 回到总览: 不崩，是"还没检查过"的样子。
            composeRule.onNodeWithContentDescription("Back").performClick()
            composeRule.waitForIdle()
            overview().assertIsDisplayed()
        }
    }

    private fun allowNotifications(allowed: Boolean) {
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(allowed)
    }

    private fun awaitNotifications(expected: Boolean) =
        await { container.grantMonitor.state.value?.notifications == expected }

    @Test
    fun `打开应用 - 看一次授权状态；从别处回到应用 - 再看一次`() {
        allowNotifications(false)
        launch().use { scenario ->
            awaitNotifications(false)
            // 用户去系统设置里改了，然后回来。
            scenario.moveToState(Lifecycle.State.CREATED)
            allowNotifications(true)
            scenario.moveToState(Lifecycle.State.RESUMED)
            awaitNotifications(true)
        }
    }

    @Test
    fun `系统弹窗关掉、窗口重新拿到焦点 - 看一次授权状态；失去焦点时不看`() {
        allowNotifications(false)
        launch().use { scenario ->
            awaitNotifications(false)
            allowNotifications(true)
            scenario.onActivity { it.onWindowFocusChanged(false) }
            composeRule.waitForIdle()
            Thread.sleep(SETTLE_MS)
            composeRule.waitForIdle()
            assertEquals("失去焦点时不看", false, container.grantMonitor.state.value?.notifications)
            scenario.onActivity { it.onWindowFocusChanged(true) }
            awaitNotifications(true)
        }
    }

    private companion object {
        /** 给后台线程一点时间: 如果（错误地）去看了授权，这段时间足够结果回来。 */
        const val SETTLE_MS = 300L

        // 最多等 20 秒。原来是 5 秒: 和发布版构建、Lint 一起跑、机器很忙时不够用，
        // 不等的话偶尔会失败（单独跑又能过）。等到了就马上往下走，所以平时不会变慢。
        const val WAIT_ROUNDS = 2000
        const val WAIT_STEP_MS = 10L
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
