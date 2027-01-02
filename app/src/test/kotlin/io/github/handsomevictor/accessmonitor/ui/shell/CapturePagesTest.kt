package io.github.handsomevictor.accessmonitor.ui.shell

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.capture.CaptureRequest
import io.github.handsomevictor.accessmonitor.capture.CaptureState
import io.github.handsomevictor.accessmonitor.capture.StartRefusal
import io.github.handsomevictor.accessmonitor.capture.StartResult
import io.github.handsomevictor.accessmonitor.capture.StopReason
import io.github.handsomevictor.accessmonitor.core.capture.SessionSort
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
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.repo.CaptureRepository
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.stopAndWait
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.capture.CapturePhase
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureViewModel
import io.github.handsomevictor.accessmonitor.ui.capture.FakeCaptureControl
import io.github.handsomevictor.accessmonitor.ui.capture.ScopeMode
import io.github.handsomevictor.accessmonitor.ui.capture.says
import io.github.handsomevictor.accessmonitor.ui.nav.Navigator
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingStep
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.flow.MutableStateFlow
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
 * 抓包页、挑应用的页面和抓包结果页接上 ViewModel 和导航以后: 从点"开始抓包"一路到看结果；从库里的记录一路到屏幕上，
 * 点出去各自到了哪里，删除真的删掉了。
 *
 * 用的是真的 ViewModel 和内存里的数据库。抓包的服务用 [FakeCaptureControl] 顶替，系统的"允许建 VPN"确认框用一个假的
 * 登记处顶替（记下请求了什么，马上回答）。别的页面用一行字代替。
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
    private val control = FakeCaptureControl()
    private val grants = MutableStateFlow<Grants?>(null)

    /** 系统的确认框被请求弹出时带的东西，一次一个。 */
    private val consentAsked = ArrayList<Intent>()

    /** 假的确认框怎么回答。 */
    private var consentAnswer = Activity.RESULT_OK

    /** 顶替系统的"启动另一个界面等结果": 记下来，马上回答。 */
    private val registryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                consentAsked += input as Intent
                val _ = dispatchResult(requestCode, consentAnswer, null)
            }
        }
    }

    private val chat = "com.example.chat"
    private val maps = "com.example.maps"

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
        viewModel = CaptureViewModel(captures, repository, control, grants, clock = { now }, zone = { ZoneId.of("UTC") })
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

    private fun app(name: String, uid: Int, label: String) = AppState(
        AppRecord(name, uid, label, 1, "1", isSystem = false, hasLauncher = true, installer = null, signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = 1, lastUpdate = 1),
        emptyMap(),
    )

    /** 应用列表里有聊天和地图。 */
    private fun install() = runBlocking {
        packages.result = Reading.Ok(listOf(app(chat, 10_002, "Chat"), app(maps, 10_001, "Maps")))
        val _ = repository.refresh(RefreshTrigger.MANUAL)
    }

    /** 两次抓包，都抓到了聊天: 第一次 10:00 开始、10 分钟；第二次 12:00 开始，没有结束。 */
    private fun seed(): Pair<Long, Long> = runBlocking {
        install()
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
                // 和 MainActivity 里一样: 抓包标签上的小点跟着抓包的状态。
                val captureState by control.state.collectAsStateWithLifecycle()
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                AppShell(
                    navigator = navigator,
                    capturing = captureState.busy,
                    capturePicker = { nav -> CapturePickerPage(viewModel = viewModel, nav = nav) },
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

    private val list get() = composeRule.onNodeWithTag(TestTags.CAPTURE_LIST)

    /** 抓包页的列表里符合 [matcher] 的那一项: 先滚到它（屏幕外面的项还没有画出来），再返回它。 */
    private fun inList(matcher: SemanticsMatcher) = composeRule.onNode(matcher).also {
        val _ = list.performScrollToNode(matcher)
        composeRule.waitForIdle()
    }

    /** 开始按钮固定在抓包页的底部，不在列表里: 不用滚。 */
    private fun startButton() = composeRule.onNodeWithTag(TestTags.CAPTURE_START)

    private fun button(text: String) = says(text, exact = true) and hasClickAction()

    /** 以前的抓包里的一行。 */
    private fun sessionRow(title: String) = hasTestTag(TestTags.CAPTURE_SESSION) and says(title, exact = true)

    private fun sessionsListed(count: Int) = await("$count 次以前的抓包") { !viewModel.page.value.loading && viewModel.page.value.sessions.size == count }

    private fun phase(what: String, done: (CapturePhase) -> Boolean) = await(what) { done(viewModel.page.value.phase) }

    /** 抓包的服务那边: 在库里开一次会话，说"开始抓了"。返回会话的编号。 */
    private fun serviceStarts(endsAt: Long? = now + 30 * minute): Long {
        val request = control.requests.last()
        val id = runBlocking { captures.start(request.scope) }
        control.current.value = CaptureState.Running(id, now, endsAt, request.scope)
        return id
    }

    /** 抓包的服务那边: 收完尾了。 */
    private fun serviceStops(id: Long, reason: StopReason) {
        runBlocking { check(captures.end(id)) }
        control.current.value = CaptureState.Stopped(reason, id)
    }

    // ---------------------------------------------------------------- 开始和停止

    @Test
    fun `从开始到看结果 - 先说明，再弹系统的确认框，同意以后开始；正在抓；停止；停了以后去看这次的结果`() {
        install()
        show()
        control.answer = StartResult.NeedsConsent
        startButton().assertIsEnabled().performClick()
        phase("先说明") { it == CapturePhase.Consent }
        assertEquals("说明还没看完，不弹系统的确认框", emptyList<Intent>(), consentAsked)
        inList(hasTestTag(TestTags.CAPTURE_CONSENT)).assertIsDisplayed()

        // 点了继续才弹；同意以后接着开始，不用再点一次。
        control.answer = StartResult.Started
        inList(button("Continue")).performClick()
        assertEquals(listOf(control.consent), consentAsked)
        phase("正在开始") { it == CapturePhase.Starting }
        assertEquals(listOf(CaptureRequest(CaptureScope.All, 30), CaptureRequest(CaptureScope.All, 30)), control.requests)
        startButton().assertIsNotEnabled()

        val id = serviceStarts()
        phase("正在抓") { it is CapturePhase.Running }
        composeRule.onNode(says("Capture in progress", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("When it stops", exact = true) and says("By itself, today at 10:30 AM", exact = true)).assertIsDisplayed()
        composeRule.onNode(says("Recorded so far", exact = true) and says("Nothing yet", exact = true)).assertIsDisplayed()
        // 底部的抓包标签上有小点；正在进行的这一次不算以前的抓包。
        composeRule.onNodeWithTag(TestTags.TAB_CAPTURE_DOT, useUnmergedTree = true).assertIsDisplayed()
        assertFalse(exists(says("Earlier captures")))
        assertFalse(exists(says("Didn't end normally")))

        // 记到了连接: 页面自己跟着变。
        runBlocking { check(captures.recordRows(id, listOf(row("example.com", "192.0.2.10", up = 1_000, down = 20_000)))) }
        await("目前记到的变了") { exists(says("Recorded so far", exact = true) and says("1 app · 1 domain name", exact = true)) }

        composeRule.onNodeWithTag(TestTags.CAPTURE_STOP).assertIsEnabled().performClick()
        assertEquals(1, control.stops)
        phase("正在停止") { it == CapturePhase.Stopping }
        composeRule.onNodeWithTag(TestTags.CAPTURE_STOP).assertIsNotEnabled()
        composeRule.onNode(says("Stopping…", exact = true) and isHeading()).assertIsDisplayed()

        now += 5 * minute
        serviceStops(id, StopReason.USER)
        await("停了") { exists(hasTestTag(TestTags.CAPTURE_ENDED)) }
        composeRule.onNode(says("You stopped it.", exact = true)).assertIsDisplayed()
        assertFalse("小点没有了", exists(hasTestTag(TestTags.TAB_CAPTURE_DOT)))
        sessionsListed(1)

        composeRule.onNodeWithTag(TestTags.CAPTURE_VIEW_RESULT).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.CaptureSession(id), navigator.current)
        await("这次的结果") { exists(hasTestTag(TestTags.SESSION_APP) and says("Chat", exact = true)) }
        composeRule.onNode(says("5 min", exact = true)).assertIsDisplayed()
    }

    @Test
    fun `在系统的确认框里没同意 - 回到抓包页，写明没开始和为什么，开始按钮还在；再点一次可以重来`() {
        show()
        control.answer = StartResult.NeedsConsent
        consentAnswer = Activity.RESULT_CANCELED
        startButton().performClick()
        phase("先说明") { it == CapturePhase.Consent }
        inList(button("Continue")).performClick()
        await("没同意") { viewModel.page.value.problem != null }
        assertEquals(1, consentAsked.size)
        assertEquals("没同意就不再去开始", 1, control.requests.size)
        inList(hasTestTag(TestTags.CAPTURE_PROBLEM))
        composeRule.onNode(says("The capture didn't start", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("and it wasn't allowed. Nothing on the phone was changed.")).assertIsDisplayed()

        startButton().assertIsEnabled().performClick()
        phase("又到了说明") { it == CapturePhase.Consent }
        assertFalse(exists(hasTestTag(TestTags.CAPTURE_PROBLEM)))
    }

    @Test
    fun `没有联网的权限 - 没开始，说明下面的按钮打开系统里本应用的应用信息页，只打开这一个页面`() {
        show()
        control.answer = StartResult.Refused(StartRefusal.NO_NETWORK_PERMISSION)
        startButton().performClick()
        await("没能开始") { exists(hasTestTag(TestTags.CAPTURE_PROBLEM)) }
        composeRule.onNode(says("Tap the button below, allow the network permission for Watchful again on that page, then try again.")).assertIsDisplayed()

        composeRule.onNodeWithTag(TestTags.CAPTURE_OPEN_APP_INFO).performClick()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val started = shadowOf(application).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals("package:${application.packageName}", started.dataString)
        assertEquals("只打开了一个页面", null, shadowOf(application).nextStartedActivity)
        // 说明还在，回来以后可以再点开始。
        composeRule.onNodeWithTag(TestTags.CAPTURE_PROBLEM).assertIsDisplayed()
        startButton().assertIsEnabled()
    }

    @Test
    fun `看完说明点取消 - 不弹系统的确认框，回到可以开始`() {
        show()
        control.answer = StartResult.NeedsConsent
        startButton().performClick()
        phase("先说明") { it == CapturePhase.Consent }
        inList(button("Cancel")).performClick()
        phase("可以开始") { it == CapturePhase.Ready }
        assertEquals(emptyList<Intent>(), consentAsked)
        startButton().assertIsEnabled()
    }

    @Test
    fun `系统已经允许过 - 点开始直接开始，没有说明，也不弹确认框`() {
        show()
        startButton().performClick()
        phase("正在开始") { it == CapturePhase.Starting }
        assertEquals(emptyList<Intent>(), consentAsked)
        assertFalse(exists(hasTestTag(TestTags.CAPTURE_CONSENT)))
    }

    @Test
    fun `到时间自己停了 - 页面上说明是到时间了，可以去看结果`() {
        show()
        startButton().performClick()
        val id = serviceStarts()
        phase("正在抓") { it is CapturePhase.Running }
        now += 30 * minute
        serviceStops(id, StopReason.TIME_UP)
        await("停了") { exists(hasTestTag(TestTags.CAPTURE_ENDED)) }
        composeRule.onNode(says("It reached the time you set and stopped by itself.", exact = true)).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.CAPTURE_VIEW_RESULT).assertIsDisplayed()
        // 关掉说明以后不再显示。
        composeRule.onNode(button("Dismiss")).performClick()
        await("关掉了") { !exists(hasTestTag(TestTags.CAPTURE_ENDED)) }
    }

    @Test
    fun `正在抓的时候看目前记到的连接 - 结果页写着还在进行，不能删除`() {
        install()
        show()
        startButton().performClick()
        val id = serviceStarts(endsAt = null)
        runBlocking { check(captures.recordRows(id, listOf(row("example.com", "192.0.2.10", up = 1_000, down = 20_000)))) }
        phase("正在抓") { it is CapturePhase.Running }
        composeRule.onNode(says("No time limit. It keeps running, and keeps using battery, until you stop it.", exact = true)).assertIsDisplayed()

        inList(hasTestTag(TestTags.CAPTURE_VIEW_LIVE)).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.CaptureSession(id), navigator.current)
        await("目前的结果") { exists(hasTestTag(TestTags.SESSION_APP) and says("Chat", exact = true)) }
        composeRule.onNode(says("Still running. The duration is known once the capture stops.", exact = true)).assertIsDisplayed()
        assertFalse(exists(hasTestTag(TestTags.SESSION_DELETE)))
    }

    // ---------------------------------------------------------------- 挑应用

    @Test
    fun `只抓我选的应用 - 没选时不能开始；去挑一个，回来写着选了谁；开始时只抓它`() {
        install()
        show()
        composeRule.onNodeWithTag(TestTags.CAPTURE_SCOPE_SELECTED).performClick()
        await("只抓选中的") { viewModel.page.value.setup.mode == ScopeMode.ONLY }
        startButton().assertIsNotEnabled()
        composeRule.onNode(says("You haven't chosen any apps, so the capture can't start.")).assertIsDisplayed()

        inList(hasTestTag(TestTags.CAPTURE_PICK)).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.CapturePicker, navigator.current)
        assertFalse(navigator.showsTabs)
        await("应用列表") { composeRule.onAllNodes(hasTestTag(TestTags.PICKER_APP)).fetchSemanticsNodes().size == 2 }
        composeRule.onNode(says("No apps chosen yet", exact = true)).assertIsDisplayed()
        val chatRow = hasTestTag(TestTags.PICKER_APP) and says("Chat", exact = true)
        composeRule.onNode(chatRow).assertIsOff().performClick()
        await("选上了") { viewModel.picker.value.selected == 1 }
        composeRule.onNode(chatRow).assertIsOn()
        composeRule.onNode(says("1 app chosen", exact = true)).assertIsDisplayed()

        composeRule.onNodeWithTag(TestTags.PICKER_DONE).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
        await("选了聊天") { viewModel.page.value.setup.selectedNames == listOf("Chat") }
        inList(hasTestTag(TestTags.CAPTURE_PICK) and says("1 app chosen\nChat", exact = true)).assertIsDisplayed()

        startButton().assertIsEnabled().performClick()
        assertEquals(listOf(CaptureRequest(CaptureScope.Selected(setOf(chat)), 30)), control.requests)
    }

    @Test
    fun `全部应用除了我选的 - 没选时不能开始；去挑一个不抓的，回来写着不抓谁；开始时交给抓包的是不抓的那几个`() {
        install()
        show()
        inList(hasTestTag(TestTags.CAPTURE_SCOPE_EXCEPT)).performClick()
        await("除了选中的") { viewModel.page.value.setup.mode == ScopeMode.EXCEPT }
        startButton().assertIsNotEnabled()
        composeRule.onNode(says("You haven't chosen any apps to leave out, so the capture can't start.")).assertIsDisplayed()

        inList(hasTestTag(TestTags.CAPTURE_PICK)).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.CapturePicker, navigator.current)
        await("应用列表") { composeRule.onAllNodes(hasTestTag(TestTags.PICKER_APP)).fetchSemanticsNodes().size == 2 }
        composeRule.onNode(says("Apps left out", exact = true)).assertIsDisplayed()
        composeRule.onNode(says("The apps you check here are left out. All other apps are captured.", exact = true)).assertIsDisplayed()
        val chatRow = hasTestTag(TestTags.PICKER_APP) and says("Chat", exact = true)
        composeRule.onNode(chatRow).assertIsOff().performClick()
        await("选上了") { viewModel.picker.value.selected == 1 }
        composeRule.onNode(chatRow).assertIsOn()
        composeRule.onNode(says("1 app left out", exact = true)).assertIsDisplayed()

        composeRule.onNodeWithTag(TestTags.PICKER_DONE).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
        await("不抓聊天") { viewModel.page.value.setup.selectedNames == listOf("Chat") }
        inList(hasTestTag(TestTags.CAPTURE_PICK) and says("1 app left out\nChat", exact = true)).assertIsDisplayed()
        // 换成只抓我选的: 那一份清单是空的，刚才挑的没有带过去。
        inList(hasTestTag(TestTags.CAPTURE_SCOPE_SELECTED)).performClick()
        await("只抓选中的") { viewModel.page.value.setup.mode == ScopeMode.ONLY }
        startButton().assertIsNotEnabled()
        inList(hasTestTag(TestTags.CAPTURE_SCOPE_EXCEPT)).performClick()
        await("除了选中的") { viewModel.page.value.setup.let { it.mode == ScopeMode.EXCEPT && it.selected == 1 } }

        startButton().assertIsEnabled().performClick()
        assertEquals(listOf(CaptureRequest(CaptureScope.AllExcept(setOf(chat)), 30)), control.requests)
    }

    @Test
    fun `正在抓的时候 - 抓包页和结果页都写着上次更新；点刷新让抓包马上写库，时刻跟着变；结果页能换排序`() {
        install()
        show()
        startButton().performClick()
        val id = serviceStarts()
        runBlocking { check(captures.recordRows(id, listOf(row("example.com", "192.0.2.10", up = 1_000, down = 20_000)))) }
        phase("正在抓") { it is CapturePhase.Running }
        inList(hasTestTag(TestTags.CAPTURE_UPDATED)).assert(says("Not updated yet", exact = true))

        // 10:00:07 写进库的。
        control.writtenAt = now + 7_000
        inList(hasTestTag(TestTags.CAPTURE_REFRESH)).performClick()
        await("抓包页上的时刻") { exists(hasTestTag(TestTags.CAPTURE_UPDATED) and says("Updated 10:00:07 AM", exact = true)) }
        assertEquals(1, control.writes)

        inList(hasTestTag(TestTags.CAPTURE_VIEW_LIVE)).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.CaptureSession(id), navigator.current)
        await("目前的结果") { exists(hasTestTag(TestTags.SESSION_APP) and says("Chat", exact = true)) }
        composeRule.onNodeWithTag(TestTags.CAPTURE_UPDATED).assert(says("Updated 10:00:07 AM", exact = true))

        control.writtenAt = now + 21_000
        composeRule.onNodeWithTag(TestTags.CAPTURE_REFRESH).performClick()
        await("结果页上的时刻") { exists(hasTestTag(TestTags.CAPTURE_UPDATED) and says("Updated 10:00:21 AM", exact = true)) }
        assertEquals(2, control.writes)

        composeRule.onNodeWithTag(TestTags.SESSION_LIST).performScrollToNode(hasTestTag(TestTags.SESSION_SORT))
        composeRule.onNodeWithTag(TestTags.SESSION_SORT).assert(says("Sort: Data", exact = true)).performClick()
        composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + "NAME").performClick()
        await("按名称排") { exists(hasTestTag(TestTags.SESSION_SORT) and says("Sort: Name", exact = true)) }
        assertEquals(SessionSort.NAME, viewModel.session.value.sort)

        // 停了以后: 没有上次更新，也没有刷新按钮。
        serviceStops(id, StopReason.USER)
        await("停了") { !exists(hasTestTag(TestTags.CAPTURE_UPDATED)) }
        assertFalse(exists(hasTestTag(TestTags.CAPTURE_REFRESH)))
    }

    @Test
    fun `挑应用时搜索 - 只剩搜到的；搜不到时说搜不到；全部取消以后一个都没选`() {
        install()
        viewModel.toggleApp(chat)
        viewModel.toggleApp(maps)
        show()
        navigator.open(Route.CapturePicker)
        await("应用列表") { composeRule.onAllNodes(hasTestTag(TestTags.PICKER_APP)).fetchSemanticsNodes().size == 2 }
        composeRule.onNode(says("2 apps chosen", exact = true)).assertIsDisplayed()

        composeRule.onNodeWithTag(TestTags.PICKER_SEARCH).performTextInput("map")
        await("只剩地图") { composeRule.onAllNodes(hasTestTag(TestTags.PICKER_APP)).fetchSemanticsNodes().size == 1 }
        composeRule.onNode(hasTestTag(TestTags.PICKER_APP) and says("Maps", exact = true)).assertIsOn()
        // 选了几个不跟着搜索变。
        composeRule.onNode(says("2 apps chosen", exact = true)).assertIsDisplayed()

        composeRule.onNodeWithTag(TestTags.PICKER_SEARCH).performTextInput("zzz")
        await("搜不到") { exists(says("No app matches “mapzzz”.", exact = true)) }

        composeRule.onNodeWithTag(TestTags.PICKER_CLEAR).performClick()
        await("全部取消") { viewModel.picker.value.selected == 0 }
        composeRule.onNode(says("No apps chosen yet", exact = true)).assertIsDisplayed()
        assertFalse(exists(hasTestTag(TestTags.PICKER_CLEAR)))
    }

    // ---------------------------------------------------------------- 通知

    @Test
    fun `不能发通知 - 抓包页写明要回到这一页来停；入口去引导里允许通知的那一步；照样能开始`() {
        grants.value = Grants(appOpsStats = false, usageAccess = false, notifications = false)
        show()
        await("知道不能发通知") { exists(hasTestTag(TestTags.CAPTURE_NOTIFY)) || viewModel.page.value.notification.name == "BLOCKED" }
        inList(hasTestTag(TestTags.CAPTURE_NOTIFY))
        composeRule.onNode(says("To stop a capture, come back to this page.")).assertIsDisplayed()
        startButton().assertIsEnabled()

        inList(button("Allow notifications")).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.Onboarding(OnboardingStep.NOTIFICATIONS.ordinal), navigator.current)
        composeRule.onNodeWithText("onboarding at ${OnboardingStep.NOTIFICATIONS}").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 以前的抓包和结果

    @Test
    fun `库里没有抓包记录 - 抓包页是可以开始的样子，没有以前的抓包`() {
        show()
        await("读完了") { !viewModel.page.value.loading }
        composeRule.onNode(says("See where your apps connect", exact = true) and isHeading()).assertIsDisplayed()
        startButton().assertIsEnabled()
        assertFalse(exists(hasTestTag(TestTags.TAB_CAPTURE_DOT)))
        assertFalse(exists(says("Earlier captures")))
        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
    }

    @Test
    fun `库里有记录 - 列出来；点一次进它的结果，底部导航收起；展开应用，去它的详情，一路返回`() {
        val (first, _) = seed()
        show()
        sessionsListed(2)
        // 现在没有在抓: 没有结束时间的那一次是没有正常结束。
        // 只抓了选中的应用: 写出是谁。
        inList(sessionRow("Today at 12:00 PM")).assertIsDisplayed()
        await("范围写出了名称") { exists(sessionRow("Today at 12:00 PM") and says("Didn't end normally\nScope: Chat\n")) }

        inList(sessionRow("Today at 10:00 AM")).performClick()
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
        sessionsListed(2)
        inList(sessionRow("Today at 10:00 AM")).performClick()
        composeRule.waitForIdle()
        assertEquals(Route.CaptureSession(first), navigator.current)
        await("第一次的结果") { exists(hasTestTag(TestTags.SESSION_APP)) }
        assertFalse(exists(hasTestTag(TestTags.SESSION_LINE)))
    }

    @Test
    fun `在结果页删除 - 确认以后回到抓包页，那一次不在了，库里也删掉了；别的那一次还在`() {
        val (first, second) = seed()
        show()
        sessionsListed(2)
        inList(sessionRow("Today at 10:00 AM")).performClick()
        await("第一次的结果") { exists(hasTestTag(TestTags.SESSION_DELETE)) }

        composeRule.onNodeWithTag(TestTags.SESSION_DELETE).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(says("capture that started today at 10:00 AM") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        composeRule.onNode(says("Delete", exact = true) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Route.Overview, Route.Capture), navigator.backStack)
        sessionsListed(1)
        inList(sessionRow("Today at 12:00 PM")).assertIsDisplayed()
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
