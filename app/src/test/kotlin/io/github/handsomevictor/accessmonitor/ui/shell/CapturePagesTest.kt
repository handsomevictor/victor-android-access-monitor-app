package io.github.handsomevictor.accessmonitor.ui.shell

import android.content.Context
import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.data.db.InMemoryDatabase
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeComponentGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.repo.CaptureRepository
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.stopAndWait
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureViewModel
import io.github.handsomevictor.accessmonitor.ui.capture.says
import io.github.handsomevictor.accessmonitor.ui.nav.Navigator
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 抓包页和抓包结果页接上 ViewModel 和导航以后: 从库里的记录一路到屏幕上，点出去各自到了哪里，删除真的删掉了。
 *
 * 用的是真的 ViewModel 和内存里的数据库。别的页面用一行字代替。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class CapturePagesTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour
    private var now = 20_000 * day + 10 * hour
    private val packages = FakePackageGateway()
    private lateinit var db: InMemoryDatabase
    private lateinit var repository: MonitorRepository
    private lateinit var captures: CaptureRepository
    private lateinit var viewModel: CaptureViewModel
    private val navigator = Navigator()
    private val zone = TimeZone.getDefault()

    private val chat = "com.example.chat"

    @Before
    fun open() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val context: Context = ApplicationProvider.getApplicationContext()
        db = InMemoryDatabase(context)
        val pipeline = RefreshPipeline(
            db.database, packages, FakeSpecialAccessGateway(), FakeAppOpsGateway(), FakeNetStatsGateway(), FakeUsageGateway(),
            rules = { emptyList() }, clock = { now },
        )
        repository = MonitorRepository(db.database, pipeline, FakeComponentGateway(), clock = { now })
        captures = CaptureRepository(db.database, clock = { now })
        viewModel = CaptureViewModel(captures, repository, clock = { now }, zone = { ZoneId.of("UTC") })
    }

    @After
    fun close() {
        // 先等协程都停了再关数据库，见 stopAndWait 的说明。
        viewModel.stopAndWait()
        db.close()
        TimeZone.setDefault(zone)
    }

    private fun row(host: String, address: String, up: Long, down: Long) = MergedFlow(
        10_002, chat, FlowProtocol.TCP, IpAddress.parse(address)!!, 443, host, HostSource.SNI, up, down, now + minute, now + 2 * minute, 1,
    )

    /** 两次抓包，都抓到了聊天: 第一次 10:00 开始、10 分钟；第二次 12:00 开始，没有结束。 */
    private fun seed(): Pair<Long, Long> = runBlocking {
        packages.result = Reading.Ok(
            listOf(
                AppState(
                    AppRecord(chat, 10_002, "Chat", 1, "1", isSystem = false, hasLauncher = true, installer = null, signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = 1, lastUpdate = 1),
                    emptyMap(),
                ),
            ),
        )
        val _ = repository.refresh(RefreshTrigger.MANUAL)
        val first = captures.start(CaptureScope.All)
        check(captures.recordRows(first, listOf(row("example.com", "192.0.2.10", up = 1_000, down = 20_000), row("www.example.org", "192.0.2.20", up = 10, down = 20))))
        now += 10 * minute
        check(captures.end(first))
        now += 110 * minute
        val second = captures.start(CaptureScope.Selected(setOf(chat)))
        check(captures.recordRows(second, listOf(row("example.com", "192.0.2.10", up = 5, down = 5))))
        now += hour
        first to second
    }

    private fun show() {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                AppShell(
                    navigator = navigator,
                    runSelfCheck = { error("这里不进诊断页") },
                    overview = { Text("overview page") },
                    apps = { Text("apps page") },
                    feed = { Text("feed page") },
                    detail = { packageName, nav -> TextButton(onClick = nav.back) { Text("detail of $packageName") } },
                    onboarding = { step, _ -> Text("onboarding at $step") },
                    settings = { Text("settings page") },
                    trustList = { Text("trust list page") },
                    capture = { nav -> CapturePage(viewModel = viewModel, nav = nav) },
                    captureSession = { id, focusApp, nav -> CaptureSessionPage(viewModel = viewModel, sessionId = id, focusApp = focusApp, nav = nav) },
                )
            }
        }
        composeRule.onNode(says("Capture", exact = true) and hasClickAction()).performClick()
        composeRule.waitForIdle()
    }

    private fun exists(matcher: SemanticsMatcher) = composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** 数据库的查询在后台线程上，结果回到主线程再画出来: 等到 [done] 成立为止。 */
    private fun await(what: String, done: () -> Boolean) {
        repeat(WAIT_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            if (done()) return
            Thread.sleep(WAIT_STEP_MS)
        }
        throw AssertionError("等不到: $what")
    }

    private companion object {
        const val WAIT_ROUNDS = 1000
        const val WAIT_STEP_MS = 10L
    }

    @Test
    fun `库里没有抓包记录 - 抓包页和原来一样，只有那段说明`() {
        show()
        await("读完了") { !viewModel.history.value.loading }
        composeRule.onNode(says("Capture isn't ready yet") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("It will show which servers each app connects to. It arrives in a later version.").assertIsDisplayed()
        assertFalse(exists(hasTestTag(TestTags.CAPTURE_LIST)))
        assertFalse(exists(says("Earlier captures")))
        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
    }

    @Test
    fun `库里有记录 - 列出来；点一次进它的结果，底部导航收起；展开应用，去它的详情，一路返回`() {
        val (first, _) = seed()
        show()
        await("两次抓包") { composeRule.onAllNodes(hasTestTag(TestTags.CAPTURE_SESSION)).fetchSemanticsNodes().size == 2 }
        composeRule.onNode(says("Capture isn't ready yet") and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("Today at 12:00 PM", exact = true) and says("Didn't end normally · Scope: 1 selected app")).assertIsDisplayed()

        composeRule.onNode(says("Today at 10:00 AM", exact = true) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.CaptureSession(first), navigator.current)
        assertFalse(navigator.showsTabs)
        await("第一次的结果") { exists(hasTestTag(TestTags.SESSION_APP) and says("Chat", exact = true)) }
        composeRule.onNode(says("Capture result", exact = true)).assertIsDisplayed()
        composeRule.onNode(says("21 KB in total (1.0 KB sent, 20 KB received)")).assertIsDisplayed()
        composeRule.onNode(says("10 min", exact = true)).assertIsDisplayed()

        composeRule.onNode(hasTestTag(TestTags.SESSION_APP)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TestTags.SESSION_LIST).performScrollToNode(hasTestTag(TestTags.SESSION_LINE) and says("www.example.org", exact = true))
        composeRule.onNode(says("See this app's details", exact = true) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.AppDetail(chat), navigator.current)
        composeRule.onNodeWithText("detail of $chat").assertIsDisplayed()

        assertTrue(navigator.back())
        composeRule.waitForIdle()
        assertEquals(Route.CaptureSession(first), navigator.current)
        // 回来以后展开的还展开着。
        await("结果页回来了") { exists(hasTestTag(TestTags.SESSION_LINE)) }

        assertTrue(navigator.back())
        composeRule.waitForIdle()
        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
        assertTrue(navigator.showsTabs)
    }

    @Test
    fun `带着一个应用打开一次抓包（从它的详情页点一条连接进来）- 那个应用已经展开，不用再找`() {
        val (first, _) = seed()
        show()
        navigator.open(Route.CaptureSession(first, chat))
        await("第一次的结果，聊天展开着") { exists(hasTestTag(TestTags.SESSION_LINE) and says("example.com", exact = true)) }
        composeRule.onNode(hasTestTag(TestTags.SESSION_APP) and says("Chat", exact = true)).assertIsDisplayed()
        assertEquals(
            "Expanded",
            composeRule.onNode(hasTestTag(TestTags.SESSION_APP)).fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        // 从抓包页进同一次: 是另一个页面，全部收着。
        assertTrue(navigator.back())
        composeRule.waitForIdle()
        await("两次抓包") { composeRule.onAllNodes(hasTestTag(TestTags.CAPTURE_SESSION)).fetchSemanticsNodes().size == 2 }
        composeRule.onNode(says("Today at 10:00 AM", exact = true) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.CaptureSession(first), navigator.current)
        await("第一次的结果") { exists(hasTestTag(TestTags.SESSION_APP)) }
        assertFalse(exists(hasTestTag(TestTags.SESSION_LINE)))
    }

    @Test
    fun `在结果页删除 - 确认以后回到抓包页，那一次不在了，库里也删掉了；别的那一次还在`() {
        val (first, second) = seed()
        show()
        await("两次抓包") { composeRule.onAllNodes(hasTestTag(TestTags.CAPTURE_SESSION)).fetchSemanticsNodes().size == 2 }
        composeRule.onNode(says("Today at 10:00 AM", exact = true) and hasClickAction()).performClick()
        await("第一次的结果") { exists(hasTestTag(TestTags.SESSION_DELETE)) }

        composeRule.onNodeWithTag(TestTags.SESSION_DELETE).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(says("capture that started today at 10:00 AM") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        composeRule.onNode(says("Delete", exact = true) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
        await("只剩一次") { composeRule.onAllNodes(hasTestTag(TestTags.CAPTURE_SESSION)).fetchSemanticsNodes().size == 1 }
        composeRule.onNode(says("Today at 12:00 PM", exact = true) and hasClickAction()).assertIsDisplayed()
        assertFalse(exists(says("Today at 10:00 AM", exact = true)))
        assertEquals(listOf(second), runBlocking { captures.sessions.first() }.map { it.id })
        assertEquals(listOf(second), runBlocking { captures.allFlows.first() }.map { it.sessionId })
        assertTrue(first != second)
    }

    @Test
    fun `打开一次已经不在的抓包 - 写明找不到，返回回到抓包页`() {
        show()
        navigator.open(Route.CaptureSession(404))
        await("找不到") { exists(says("This capture's record can't be found", exact = true)) }
        composeRule.onNode(says("Back", exact = true) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
    }
}
