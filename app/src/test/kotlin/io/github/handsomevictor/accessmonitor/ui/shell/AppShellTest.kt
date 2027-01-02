package io.github.handsomevictor.accessmonitor.ui.shell

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onRoot
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.performTouchInput
import kotlin.math.abs
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.TextButton
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheckReport
import io.github.handsomevictor.accessmonitor.data.diag.StoreStatus
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import io.github.handsomevictor.accessmonitor.ui.nav.Navigator
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewActions
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewSamples
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewScreen
import io.github.handsomevictor.accessmonitor.ui.settings.SettingsActions
import io.github.handsomevictor.accessmonitor.ui.settings.AppLanguage
import io.github.handsomevictor.accessmonitor.ui.settings.SettingsScreen
import io.github.handsomevictor.accessmonitor.ui.settings.SettingsUiState
import io.github.handsomevictor.accessmonitor.ui.settings.UpdateRow
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithTag
import io.github.handsomevictor.accessmonitor.ui.TestTags

/** 外壳: 点标签真的换页，进设置底部导航收起，诊断页打开时才去跑诊断。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class AppShellTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var selfChecks = 0
    private val report = SelfCheckReport(
        time = 0,
        sdk = 37,
        grants = Grants(appOpsStats = false, usageAccess = false, notifications = false),
        items = emptyList(),
        job = null,
        store = StoreStatus(apps = 0, snapshots = 0, lastSnapshotTime = null, lastSnapshotTrigger = null, findings = 0),
    )

    private fun show(
        navigator: Navigator,
        grants: Grants? = null,
        apps: @Composable () -> Unit = { Text("apps page") },
        feed: @Composable (ShellNav) -> Unit = { Text("feed page") },
        detail: @Composable (String) -> Unit = { packageName -> Text("detail of $packageName") },
        capturing: Boolean = false,
        inAppUpdates: Boolean = false,
    ) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                AppShell(
                    navigator = navigator,
                    runSelfCheck = { selfChecks++; report },
                    // 总览用真的界面: 右上角的设置入口和"有新版本"横幅的位置都在它上面。
                    overview = { nav ->
                        OverviewScreen(
                            state = OverviewSamples.state(),
                            actions = OverviewActions(onSettings = nav.openSettings),
                            notice = { TextButton(onClick = nav.openUpdate) { Text("update notice") } },
                        )
                    },
                    capturing = capturing,
                    inAppUpdates = inAppUpdates,
                    apps = { apps() },
                    feed = { nav -> feed(nav) },
                    detail = { packageName, _ -> detail(packageName) },
                    onboarding = { step, _ -> Text("onboarding at $step") },
                    // 设置页用真的界面: 从它去别的页面的那几条路都要走得通。
                    settings = { nav ->
                        SettingsScreen(
                            state = SettingsUiState(
                                settings = UserSettings(),
                                grants = grants,
                                storageBytes = 0,
                                trustCount = 0,
                                language = AppLanguage.SYSTEM,
                                update = UpdateRow(current = "0.1.0", available = null),
                            ),
                            actions = SettingsActions(
                                onBack = nav.back,
                                onGrant = nav.openOnboarding,
                                onTrustList = nav.openTrustList,
                                onUpdate = nav.openUpdate,
                                onHowItWorks = nav.openHowItWorks,
                                onDiagnostics = nav.openDiagnostics,
                                onAbout = nav.openAbout,
                            ),
                        )
                    },
                    trustList = { nav -> TextButton(onClick = { nav.openApp("com.example.trusted") }) { Text("trust list page") } },
                    update = { nav -> TextButton(onClick = nav.back) { Text("update page") } },
                )
            }
        }
    }

    // ---------------------------------------------------------------- 进出页面的动画

    // 这两条测试不看像素，看的是排版位置和"点下去谁接到":
    // 像素的做法（截图看颜色）在整套测试连着跑时不可靠，界面已经排好了，截到的图却偶尔整张是底色
    // （整套测试连跑时会遇到）。位置和点击是界面自己算出来的，每次都一样。

    /** 最近一次点下去，接到的是哪一页。 */
    private val touched = mutableListOf<String>()

    /** 一个整页的占位页: 记下自己有没有被点到。 */
    @Composable
    private fun Page(tag: String) {
        Box(
            Modifier.fillMaxSize().testTag(tag).pointerInput(tag) {
                awaitEachGesture {
                    val _ = awaitFirstDown()
                    touched += tag
                }
            },
        )
    }

    private fun showPages(navigator: Navigator) = show(navigator, apps = { Page(PAGE_APPS) }, detail = { Page(PAGE_DETAIL) })

    /** 一页现在的样子。[left] 是它左边缘的位置（可以在屏幕外面）；[scaled] 是它有没有被缩放。 */
    private data class Placed(val left: Float, val width: Float, val scaled: Boolean) {
        val right get() = left + width
    }

    private fun placed(tag: String): Placed? {
        val node = composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull() ?: return null
        // boundsInRoot 算上了缩放（也会被屏幕边缘裁掉，所以只比高度）；size 是排版时的大小，不算缩放。
        // 整页都在屏幕外面时 boundsInRoot 是空的，这时没法比，也不用比。
        val bounds = node.boundsInRoot
        val scaled = bounds.width > 0f && abs(bounds.height - node.size.height) > 1f
        return Placed(left = node.positionInRoot.x, width = node.size.width.toFloat(), scaled = scaled)
    }

    /** 在横向 [x] 处点一下（竖向正中间），返回接到的那一页。没有页面接到时是 null。 */
    private fun touch(x: Float): String? {
        touched.clear()
        composeRule.onRoot().performTouchInput {
            down(Offset(x, height / 2f))
            up()
        }
        return touched.lastOrNull()
    }

    /** 动画里的一帧: 两页各在哪；两页重叠的地方点下去谁接到；只有下面那一页露出来的地方点下去谁接到。 */
    private data class Step(val apps: Placed?, val detail: Placed?, val onOverlap: String?, val beside: String?)

    /**
     * 先停住时钟，再做 [navigate]，然后一帧一帧地推进，记下每一帧。
     *
     * 不取"第多少毫秒"的某一帧来判断: 动画要过几帧才开始动，开头又慢，哪一帧算"一半"不可靠。
     */
    private fun stepsOf(navigate: () -> Unit): List<Step> {
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        navigate()
        val steps = mutableListOf<Step>()
        repeat(MAX_FRAMES) {
            composeRule.mainClock.advanceTimeByFrame()
            val apps = placed(PAGE_APPS)
            val detail = placed(PAGE_DETAIL)
            var onOverlap: String? = null
            var beside: String? = null
            // 详情页滑到一半: 它左边露出应用页，右边两页叠在一起。
            if (apps != null && detail != null && detail.left > MARGIN && detail.left < apps.right - MARGIN) {
                onOverlap = touch((detail.left + apps.right) / 2)
                beside = touch(detail.left / 2)
            }
            steps += Step(apps, detail, onOverlap, beside)
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        return steps
    }

    private fun describe(steps: List<Step>) = steps.joinToString("\n") { it.toString() }

    /** 两个方向都要成立的: 页面不缩放；滑到一半时详情页在上面，它左边露出来的是应用页。 */
    private fun assertPushed(steps: List<Step>) {
        val all = describe(steps)
        assertTrue("页面只移动，不缩放\n$all", steps.none { it.apps?.scaled == true || it.detail?.scaled == true })
        val halfWay = steps.filter { it.onOverlap != null }
        assertTrue("中间有几帧详情页滑到一半\n$all", halfWay.size >= 2)
        assertTrue("两页叠在一起的地方，详情页在上面\n$all", halfWay.all { it.onOverlap == PAGE_DETAIL })
        assertTrue("详情页左边露出来的是应用页\n$all", halfWay.all { it.beside == PAGE_APPS })
        // 应用页只退一小段（视差），不会整页滑走。
        val width = steps.firstNotNullOf { it.apps }.width
        assertTrue("应用页最多退四分之一\n$all", steps.mapNotNull { it.apps }.all { it.left <= 0f && it.left >= -width / 4 - 1 })
    }

    @Test
    fun `进详情 - 新页面从右边滑进来，盖在原来的页面上面`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Apps))
        showPages(navigator)
        composeRule.waitForIdle()
        assertEquals("进去以前只有应用页", 0f to null, placed(PAGE_APPS)?.left to placed(PAGE_DETAIL))

        val steps = stepsOf { navigator.open(Route.AppDetail("com.example.app")) }

        assertPushed(steps)
        val lefts = steps.mapNotNull { it.detail?.left }
        assertTrue("详情页一开始在右边的屏幕外面附近\n${describe(steps)}", lefts.first() > steps.firstNotNullOf { it.detail }.width / 2)
        assertEquals("详情页一路向左，不回头\n${describe(steps)}", lefts.sortedDescending(), lefts)
        assertEquals("最后只剩详情页，停在原位", null to 0f, placed(PAGE_APPS) to placed(PAGE_DETAIL)?.left)
    }

    @Test
    fun `从详情返回 - 详情页向右滑出去，它在上面，下面的应用页露出来；页面不缩小`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Apps, Route.AppDetail("com.example.app")))
        showPages(navigator)
        composeRule.waitForIdle()
        assertEquals("返回以前只有详情页", null to 0f, placed(PAGE_APPS) to placed(PAGE_DETAIL)?.left)

        val steps = stepsOf { assertTrue(navigator.back()) }

        assertPushed(steps)
        val lefts = steps.mapNotNull { it.detail?.left }
        assertEquals("详情页一路向右，不回头\n${describe(steps)}", lefts.sorted(), lefts)
        assertTrue("详情页滑过了大半个屏幕\n${describe(steps)}", lefts.last() > steps.firstNotNullOf { it.detail }.width / 2)
        assertEquals("最后只剩应用页，停在原位", 0f to null, placed(PAGE_APPS)?.left to placed(PAGE_DETAIL))
    }

    private fun tab(label: String) = composeRule.onNode(hasText(label) and hasClickAction())

    @Test
    fun `一开始在总览，四个标签都在`() {
        show(Navigator())
        for (label in listOf("Overview", "Apps", "Activity", "Capture")) tab(label).assertIsDisplayed()
        tab("Overview").assertIsSelected()
        // 总览的内容在: 最上面的状态和第一张卡片。
        composeRule.onNodeWithText("Watching 128 apps").assertIsDisplayed()
        composeRule.onNodeWithText("Needs attention").assertIsDisplayed()
        assertEquals("没进诊断页就不跑诊断", 0, selfChecks)
    }

    @Test
    fun `点标签换页，导航状态跟着变`() {
        val navigator = Navigator()
        show(navigator)

        tab("Apps").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Apps, navigator.current)
        tab("Apps").assertIsSelected()
        composeRule.onNodeWithText("apps page").assertIsDisplayed()

        tab("Capture").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
        composeRule.onNodeWithText("See where your apps connect").assertIsDisplayed()
        composeRule.onNodeWithText("Start capture").assertIsDisplayed()
    }

    @Test
    fun `正在抓包 - 抓包标签上有一个小点，在别的页面上也看得到；读屏时念正在抓包`() {
        val navigator = Navigator()
        show(navigator, capturing = true)
        assertEquals(Route.Overview, navigator.current)
        composeRule.onNodeWithTag(TestTags.TAB_CAPTURE_DOT, useUnmergedTree = true).assertIsDisplayed()
        assertEquals("Capture in progress", tab("Capture").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        // 别的标签上没有。
        for (label in listOf("Overview", "Apps", "Activity")) {
            assertEquals(null, tab(label).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        }
    }

    @Test
    fun `没有在抓包 - 抓包标签上没有小点`() {
        show(Navigator())
        composeRule.onAllNodesWithTag(TestTags.TAB_CAPTURE_DOT, useUnmergedTree = true).assertCountEquals(0)
        assertEquals(null, tab("Capture").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun `挑应用的页面 - 是抓包页上面的一页，底部导航收起，返回回到抓包页`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Capture))
        show(navigator)
        navigator.open(Route.CapturePicker)
        composeRule.waitForIdle()
        assertEquals(Route.CapturePicker, navigator.current)
        assertFalse(navigator.showsTabs)
        assertTrue(navigator.back())
        composeRule.waitForIdle()
        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
    }

    @Test
    fun `动态标签 - 显示动态页；从里面点一条变化进那个应用的详情，返回回到动态`() {
        val navigator = Navigator()
        show(navigator, feed = { nav -> TextButton(onClick = { nav.openApp("com.example.changed") }) { Text("feed page") } })

        tab("Activity").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Route.Overview, Route.Feed), navigator.backStack)
        tab("Activity").assertIsSelected()

        composeRule.onNodeWithText("feed page").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.AppDetail("com.example.changed"), navigator.current)
        composeRule.onNodeWithText("detail of com.example.changed").assertIsDisplayed()
        assertFalse(navigator.showsTabs)

        assertTrue(navigator.back())
        composeRule.waitForIdle()
        assertEquals(Route.Feed, navigator.current)
        composeRule.onNodeWithText("feed page").assertIsDisplayed()
    }

    @Test
    fun `从总览进设置，底部导航收起，返回箭头回到总览`() {
        val navigator = Navigator()
        show(navigator)

        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Settings, navigator.current)
        assertFalse(navigator.showsTabs)
        composeRule.onNodeWithText("Permissions & setup").assertIsDisplayed()
        tab("Apps").assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Overview, navigator.current)
        tab("Apps").assertIsDisplayed()
    }

    @Test
    fun `从设置进诊断页，跑一次诊断`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Settings))
        show(navigator)

        // 设置页比一屏长，诊断在下面: 先滚到它。
        composeRule.onNodeWithText("Diagnostics").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Diagnostics, navigator.current)
        assertEquals(1, selfChecks)
    }

    @Test
    fun `从设置进已信任的提示，再从里面进一个 App 的详情，一路返回`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Settings))
        show(navigator)

        composeRule.onNode(hasText("Trusted alerts") and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(Route.TrustList, navigator.current)
        assertFalse(navigator.showsTabs)

        composeRule.onNodeWithText("trust list page").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("detail of com.example.trusted").assertIsDisplayed()

        assertTrue(navigator.back())
        assertTrue(navigator.back())
        composeRule.waitForIdle()
        assertEquals(Route.Settings, navigator.current)
    }

    @Test
    fun `从设置进更新页，再返回设置`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Settings))
        show(navigator)

        composeRule.onNode(hasText("Updates") and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Update, navigator.current)
        assertFalse(navigator.showsTabs)

        composeRule.onNodeWithText("update page").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Settings, navigator.current)
    }

    @Test
    fun `总览上的更新横幅 - 点了去更新页，按返回回到总览`() {
        val navigator = Navigator(listOf(Route.Overview))
        show(navigator)

        composeRule.onNodeWithText("update notice").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Update, navigator.current)
        composeRule.onNodeWithText("update page").assertIsDisplayed()

        assertTrue(navigator.back())
        composeRule.waitForIdle()
        assertEquals(Route.Overview, navigator.current)
    }

    @Test
    fun `从设置进关于页，返回箭头回到设置`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Settings))
        show(navigator)

        composeRule.onNode(hasText("About") and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(Route.About, navigator.current)
        assertFalse(navigator.showsTabs)
        composeRule.onNodeWithText("View the source on GitHub").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Settings, navigator.current)
    }

    @Test
    fun `从设置进说明页，底部导航收起，返回箭头回到设置`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Settings))
        show(navigator)

        composeRule.onNode(hasText("How Watchful works") and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(Route.HowItWorks, navigator.current)
        assertFalse(navigator.showsTabs)
        composeRule.onNodeWithText("What it reads").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Settings, navigator.current)
    }

    @Test
    fun `从关于页进说明页，返回回到关于页`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Settings, Route.About))
        show(navigator)

        composeRule.onNode(hasText("How Watchful works") and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Route.Overview, Route.Settings, Route.About, Route.HowItWorks), navigator.backStack.toList())
        composeRule.onNodeWithText("What it reads").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.About, navigator.current)
        composeRule.onNodeWithText("View the source on GitHub").assertIsDisplayed()
    }

    @Test
    fun `说明页和关于页 - 什么时候联网那几句跟着这个版本有没有应用内更新走`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Settings, Route.HowItWorks))
        show(navigator, inAppUpdates = true)
        composeRule.onNode(hasText("It uses the network in only two cases:", substring = true)).performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("It uses the network in only one case:", substring = true)).assertDoesNotExist()

        val _ = navigator.back()
        navigator.open(Route.About)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("Watchful uses the network in only two cases:", substring = true)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `没有应用内更新的版本 - 说明页只说抓包这一种时候联网`() {
        show(Navigator(listOf(Route.Overview, Route.Settings, Route.HowItWorks)))
        composeRule.onNode(hasText("It uses the network in only one case:", substring = true)).performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("two cases", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `诊断页的返回箭头回到设置`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Settings, Route.Diagnostics))
        show(navigator)
        composeRule.waitForIdle()
        assertFalse(navigator.showsTabs)

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Settings, navigator.current)
    }

    @Test
    fun `冒烟测试用的启动方式 - 直接落在诊断页并跑诊断`() {
        show(Navigator(listOf(Route.Overview, Route.Settings, Route.Diagnostics)))
        composeRule.waitForIdle()
        assertEquals(1, selfChecks)
        composeRule.onNodeWithText("Reads each kind of data once to see whether it works.", substring = true).assertIsDisplayed()
    }

    @Test
    fun `详情页拿到的是要看的那个包名`() {
        show(Navigator(listOf(Route.Overview, Route.Apps, Route.AppDetail("com.example.app"))))
        composeRule.onNodeWithText("detail of com.example.app").assertIsDisplayed()
    }

    @Test
    fun `设置页 - 列出三项授权现在的状态`() {
        show(Navigator(listOf(Route.Overview, Route.Settings)), Grants(appOpsStats = false, usageAccess = true, notifications = false))
        composeRule.onNodeWithText("Permissions & setup").assertIsDisplayed()
        row("Usage access", "On").assertIsDisplayed()
        row("Access records", "Not granted yet").assertIsDisplayed()
        row("Notifications (optional)", "Not allowed yet").assertIsDisplayed()
    }

    @Test
    fun `设置页 - 还没看过授权状态时写正在检查，不写成没有`() {
        show(Navigator(listOf(Route.Overview, Route.Settings)), grants = null)
        // 三项授权各一行。（页面上别的还没读出来的项也写"正在查看"，不算在这里。）
        for (grant in listOf("Usage access", "Access records", "Notifications (optional)")) row(grant, "Checking…").assertIsDisplayed()
        composeRule.onNodeWithText("Not granted yet").assertDoesNotExist()
    }

    @Test
    fun `设置页 - 点一项授权，打开引导里对应的那一步，返回回到设置`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Settings))
        show(navigator, Grants(appOpsStats = false, usageAccess = false, notifications = false))
        val steps = listOf("Usage access" to "USAGE", "Access records" to "ACCESS", "Notifications (optional)" to "NOTIFICATIONS")
        for ((title, step) in steps) {
            composeRule.onNode(hasText(title) and hasClickAction()).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("onboarding at $step").assertIsDisplayed()
            assertFalse(navigator.showsTabs)
            assertTrue(navigator.back())
            composeRule.waitForIdle()
            assertEquals(Route.Settings, navigator.current)
        }
    }

    @Test
    fun `引导 - 整页显示，没有底部导航`() {
        show(Navigator(listOf(Route.Overview, Route.Onboarding())))
        composeRule.onNodeWithText("onboarding at INTRO").assertIsDisplayed()
        tab("Apps").assertDoesNotExist()
    }

    /** 设置页的一行: 标题和状态合在一个能点的节点里。 */
    private fun row(title: String, status: String) = composeRule.onNode(hasText(title) and hasText(status) and hasClickAction())

    private companion object {
        /** 动画一共 320 毫秒（20 帧），多推一些帧保证它走完。 */
        const val MAX_FRAMES = 60

        const val PAGE_APPS = "test-page-apps"
        const val PAGE_DETAIL = "test-page-detail"

        /** 详情页离两头至少这么多像素，才算"滑到一半"（太靠边时没有地方可点）。 */
        const val MARGIN = 40f
    }
}
