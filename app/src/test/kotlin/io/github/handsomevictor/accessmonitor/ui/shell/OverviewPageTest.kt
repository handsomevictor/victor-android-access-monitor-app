package io.github.handsomevictor.accessmonitor.ui.shell

import android.content.Context
import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.GrantMonitor
import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.rules.AppFacts
import io.github.handsomevictor.accessmonitor.data.db.InMemoryDatabase
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeComponentGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.stopAndWait
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.apps.AppsViewModel
import io.github.handsomevictor.accessmonitor.ui.nav.Navigator
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingStep
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewViewModel
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 总览页接上导航以后: 从四张卡片点出去，各自到了哪里。
 *
 * 总览页和应用页用的是真的 ViewModel 和内存里的数据库（假网关），所以"总览上数出来几个应用，
 * 点过去应用页就列出那几个"是两个页面一起验的。别的页面用一行字代替。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class OverviewPageTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val hour = 3_600_000L
    private val day = 24 * hour
    private var now = 20_000 * day + 10 * hour
    private val packages = FakePackageGateway()
    private val appOps = FakeAppOpsGateway()
    private val net = FakeNetStatsGateway()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: InMemoryDatabase
    private lateinit var repository: MonitorRepository
    private lateinit var overview: OverviewViewModel
    private lateinit var apps: AppsViewModel
    private val navigator = Navigator()

    private val maps = "com.example.maps"
    private val chat = "com.example.chat"
    private val notes = "com.example.notes"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = InMemoryDatabase(context)
        // 规则换成固定的: 聊天有一条"高"。这里测的是页面，不是规则。
        val rules = { facts: AppFacts ->
            if (facts.state.packageName == chat) listOf(Finding(chat, RuleId.R01, Severity.HIGH, listOf(Evidence.KnownCollector("x", "basis")))) else emptyList()
        }
        val pipeline = RefreshPipeline(db.database, packages, FakeSpecialAccessGateway(), appOps, net, FakeUsageGateway(), rules = rules, clock = { now })
        repository = MonitorRepository(db.database, pipeline, FakeComponentGateway(), clock = { now })
        val refresher = Refresher(repository, scope)
        val grants = GrantMonitor(scope = scope, read = { Grants(appOpsStats = true, usageAccess = true, notifications = false) }, onGained = {}, dispatcher = Dispatchers.Main)
        overview = OverviewViewModel(repository, refresher, grants, clock = { now })
        apps = AppsViewModel(repository, refresher, grants, clock = { now })
    }

    @After
    fun close() {
        // 先等协程都停了再关数据库，见 stopAndWait 的说明。
        overview.stopAndWait()
        apps.stopAndWait()
        scope.stopAndWait()
        db.close()
    }

    private fun app(name: String, uid: Int, label: String) = AppState(
        AppRecord(name, uid, label, 1, "1", isSystem = false, hasLauncher = true, installer = null, signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = 1, lastUpdate = 1),
        emptyMap(),
    )

    private fun refresh() = runBlocking { val _ = repository.refresh(RefreshTrigger.MANUAL) }

    /** 三个应用: 地图和聊天最近用过位置，笔记没有；地图今天有后台流量；第二次检查时多了一个新装的。 */
    private fun seed(accessReadable: Boolean = true) {
        packages.result = Reading.Ok(listOf(app(maps, 10_001, "Maps"), app(chat, 10_002, "Chat"), app(notes, 10_003, "Notes")))
        appOps.result = if (accessReadable) {
            Reading.Ok(
                mapOf(
                    maps to mapOf(OpCatalog.FINE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessBackground = now - hour)),
                    chat to mapOf(OpCatalog.COARSE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - 2 * hour)),
                    notes to mapOf(OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessForeground = now - 3 * day)),
                ),
            )
        } else {
            Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        }
        val today = now / day * day
        net.result = Reading.Ok(listOf(NetUsage(10_001, today + hour, today + 2 * hour, NetworkType.WIFI, txBackground = 7_000_000)))
        refresh()
        now += hour
        packages.result = Reading.Ok((packages.result as Reading.Ok).value + app("com.example.fresh", 10_004, "Fresh"))
        refresh()
    }

    private fun show() {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                AppShell(
                    navigator = navigator,
                    runSelfCheck = { error("这里不进诊断页") },
                    overview = { nav -> OverviewPage(viewModel = overview, nav = nav, onShowAccessed = apps::showAccessed) },
                    apps = { nav -> AppsPage(viewModel = apps, nav = nav) },
                    feed = { Text("feed page") },
                    detail = { packageName, _ -> Text("detail of $packageName") },
                    onboarding = { step, _ -> Text("onboarding at $step") },
                    settings = { Text("settings page") },
                    trustList = { Text("trust list page") },
                )
            }
        }
        await("总览的内容") { exists(hasText("Watching 4 apps")) }
    }

    private fun exists(matcher: SemanticsMatcher) = composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /**
     * 等后台线程上的查询做完、结果回到主线程、界面跟上。
     * 按次数等，不按时钟等: 这里的系统时钟是模拟的。
     */
    private fun await(what: String, done: () -> Boolean) {
        repeat(WAIT_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            if (done()) return
            Thread.sleep(WAIT_STEP_MS)
        }
        throw AssertionError("等不到: $what")
    }

    /** 把总览里符合 [matcher] 的那一项滚到屏幕上，再点它。 */
    private fun tapInOverview(matcher: SemanticsMatcher) {
        composeRule.onNodeWithTag(TestTags.OVERVIEW_LIST).performScrollToNode(matcher)
        composeRule.onNode(matcher).performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `点一条提示 - 进那个应用的详情；返回回到总览`() {
        seed()
        show()
        tapInOverview(hasText("Chat") and hasText("On the list of known data collectors") and hasClickAction())
        assertEquals(Route.AppDetail(chat), navigator.current)
        composeRule.onNodeWithText("detail of $chat").assertIsDisplayed()
        assertEquals(true, navigator.back())
        composeRule.waitForIdle()
        assertEquals(Route.Overview, navigator.current)
    }

    @Test
    fun `点一类敏感数据 - 到应用页，只列出最近访问过这一类的应用，个数和总览上写的一样`() {
        seed()
        show()
        tapInOverview(hasText("Location") and hasText("2 apps") and hasClickAction())
        assertEquals(listOf(Route.Overview, Route.Apps), navigator.backStack)
        await("应用页筛好了") { exists(hasText("Accessed in 24 h: Location")) && composeRule.onAllNodesWithTag(TestTags.APP_ROW).fetchSemanticsNodes().size == 2 }
        composeRule.onNode(hasText("Maps") and hasClickAction()).assertIsDisplayed()
        composeRule.onNode(hasText("Chat") and hasClickAction()).assertIsDisplayed()
        composeRule.onNode(hasText("Notes") and hasClickAction()).assertDoesNotExist()
        // 原来在应用页上选的别的筛选和搜索都清掉了，不然列出来的会比总览上写的少。
        assertEquals("", apps.query)
        // 按返回回到总览。
        assertEquals(true, navigator.back())
        composeRule.waitForIdle()
        assertEquals(Route.Overview, navigator.current)
    }

    @Test
    fun `点一类敏感数据 - 应用页原来的搜索和筛选不留着`() {
        seed()
        apps.onQuery("notes")
        apps.toggleWithFindings()
        show()
        tapInOverview(hasText("Location") and hasText("2 apps") and hasClickAction())
        await("应用页筛好了") { composeRule.onAllNodesWithTag(TestTags.APP_ROW).fetchSemanticsNodes().size == 2 }
        assertEquals("", apps.query)
    }

    @Test
    fun `点后台流量里的一行 - 进那个应用的详情`() {
        seed()
        show()
        tapInOverview(hasText("Maps") and hasText("7.0\u00a0MB in the background · 100% of all its data") and hasClickAction())
        assertEquals(Route.AppDetail(maps), navigator.current)
    }

    @Test
    fun `点最近变化里的一条，或者点查看全部 - 到动态页`() {
        seed()
        show()
        tapInOverview(hasText("Fresh") and hasText("Newly installed (version 1)") and hasClickAction())
        assertEquals(listOf(Route.Overview, Route.Feed), navigator.backStack)
        composeRule.onNodeWithText("feed page").assertIsDisplayed()

        navigator.selectTab(Route.Overview)
        // 回来时列表还停在刚才滚到的地方，最上面的那一项可能不在屏幕上，所以认列表本身。
        await("回到总览") { composeRule.onAllNodesWithTag(TestTags.OVERVIEW_LIST).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf<Route>(Route.Overview), navigator.backStack)
        tapInOverview(hasText("See all") and hasClickAction())
        assertEquals(listOf(Route.Overview, Route.Feed), navigator.backStack)
    }

    @Test
    fun `缺访问记录的授权 - 卡片上说要授权；点去设置，打开引导里的那一步`() {
        seed(accessReadable = false)
        show()
        composeRule.onNodeWithTag(TestTags.OVERVIEW_LIST).performScrollToNode(hasText("Watchful needs the access-records permission", substring = true))
        composeRule.onNodeWithText("Set up").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Onboarding(OnboardingStep.ACCESS.ordinal), navigator.current)
        composeRule.onNodeWithText("onboarding at ACCESS").assertIsDisplayed()
    }

    @Test
    fun `右上角的设置 - 进设置页`() {
        seed()
        show()
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Settings, navigator.current)
        composeRule.onNodeWithText("settings page").assertIsDisplayed()
    }

    private companion object {
        const val WAIT_ROUNDS = 1000
        const val WAIT_STEP_MS = 10L
    }
}
