package io.github.handsomevictor.accessmonitor.ui.apps

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.list.AppFilter
import io.github.handsomevictor.accessmonitor.core.list.AppKind
import io.github.handsomevictor.accessmonitor.core.list.AppSort
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 应用页: 显示什么，点了以后通知谁。状态是直接给的，不经过数据库。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class AppsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = AppsActions(
        onQuery = { events += "query:$it" },
        onToggleKind = { events += "kind:$it" },
        onToggleWithFindings = { events += "alerts" },
        onToggleNoLauncher = { events += "nolauncher" },
        onToggleGranted = { events += "granted:$it" },
        onToggleAccessed = { events += "accessed:$it" },
        onClearFilters = { events += "clear" },
        onSort = { events += "sort:$it" },
        onRefresh = { events += "refresh" },
        onOpenApp = { events += "open:$it" },
        onSetUpGrant = { events += "setup:$it" },
        onDismissBanner = { events += "dismiss" },
    )
    private val zone = TimeZone.getDefault()

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(state: AppsUiState, query: String = "") {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { AppsScreen(state = state, query = query, actions = actions) }
        }
    }

    private fun chip(label: String) = composeRule.onNode(hasText(label) and hasClickAction())

    @Test
    fun `列表 - 每行有名称、摘要和提示标记，上面写着一共多少个`() {
        show(AppsSamples.state())
        composeRule.onNodeWithText("6 apps").assertIsDisplayed()
        composeRule.onNodeWithText("Example Maps").assertIsDisplayed()
        composeRule.onNodeWithText("Can access: Location, Camera · 120\u00a0MB in the background over 7 days").assertIsDisplayed()
        composeRule.onNodeWithText("High").assertIsDisplayed()
        composeRule.onNodeWithText("Can access: Camera, Microphone, Contacts, +2 · 3.4\u00a0MB in the background over 7 days").assertIsDisplayed()
        composeRule.onNodeWithText("1.2\u00a0GB in the background over 7 days (combined with other apps; the phone can't split it)").assertIsDisplayed()
    }

    @Test
    fun `标题和搜索框固定在最上面 - 列表滑到底，它们还在原来的位置`() {
        val many = (1..60).map { AppsSamples.row("Example %02d".format(it), "com.example.app$it") }
        show(AppsSamples.state(rows = many))
        // 标题那一行: 读屏时"Apps"是页面的标题。搜索框: 能输入文字的那一个。
        val title = composeRule.onNodeWithText("Apps")
        val search = composeRule.onNode(hasSetTextAction())
        val titleTop = title.fetchSemanticsNode().boundsInRoot.top
        val searchTop = search.fetchSemanticsNode().boundsInRoot.top
        assertTrue("标题应该在搜索框上面", titleTop < searchTop)

        // 用手指滑（不是直接跳到某一项）: 会收起的顶栏是跟着手指的滑动收起的。
        repeat(3) { composeRule.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp() } }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Example 01").assertDoesNotExist()
        title.assertIsDisplayed()
        search.assertIsDisplayed()
        assertEquals(titleTop, title.fetchSemanticsNode().boundsInRoot.top)
        assertEquals(searchTop, search.fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun `点一行 - 打开那个应用的详情`() {
        show(AppsSamples.state())
        composeRule.onNodeWithText("Example Chat").performClick()
        assertEquals(listOf("open:com.example.chat"), events)
    }

    @Test
    fun `筛选以后 - 写着几个中的几个`() {
        show(AppsSamples.state(rows = AppsSamples.rows.take(2), total = 6, filter = AppFilter(withFindings = true)))
        composeRule.onNodeWithText("2 of 6 apps").assertIsDisplayed()
    }

    @Test
    fun `搜索框 - 打字通知出去；有字的时候可以一键清掉`() {
        show(AppsSamples.state(), query = "")
        composeRule.onNode(hasSetTextAction()).performTextInput("map")
        assertEquals(listOf("query:map"), events)
        composeRule.onNodeWithContentDescription("Clear search").assertDoesNotExist()
    }

    @Test
    fun `搜索框有字 - 清除按钮把它清空`() {
        show(AppsSamples.state(filter = AppFilter(query = "map")), query = "map")
        composeRule.onNodeWithText("map").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Clear search").performClick()
        assertEquals(listOf("query:"), events)
    }

    @Test
    fun `筛选标签 - 点哪个通知哪个；选中的看得出来`() {
        show(AppsSamples.state(filter = AppFilter(kinds = setOf(AppKind.SYSTEM))))
        chip("System apps").assertIsSelected()
        chip("User apps").performClick()
        chip("With alerts").performClick()
        chip("No home-screen icon").performScrollTo().performClick()
        assertEquals(listOf("kind:USER", "alerts", "nolauncher"), events)
        events.clear()
        chip("Clear filters").performScrollTo().performClick()
        assertEquals(listOf("clear"), events)
    }

    @Test
    fun `没开筛选时 - 没有清除筛选`() {
        show(AppsSamples.state())
        chip("Clear filters").assertDoesNotExist()
    }

    @Test
    fun `按类别筛选 - 点开是清单，可以连着勾几项`() {
        show(AppsSamples.state(filter = AppFilter(granted = setOf(DataCategory.CAMERA))))
        chip("Permission: Camera").performScrollTo().performClick()
        composeRule.onNode(hasText("Camera") and hasClickAction()).assertIsSelected()
        composeRule.onNode(hasText("Location") and hasClickAction()).performClick()
        composeRule.onNode(hasText("Microphone") and hasClickAction()).performClick()
        assertEquals(listOf("granted:LOCATION", "granted:MICROPHONE"), events)
        // 剪贴板没有权限可查，不在"权限"的清单里。
        composeRule.onNode(hasText("Clipboard") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun `最近访问过的类别 - 选了几项写在标签上`() {
        show(AppsSamples.state(filter = AppFilter(accessed = setOf(DataCategory.CAMERA, DataCategory.CLIPBOARD))))
        chip("Accessed in 24 h · 2").performScrollTo().performClick()
        composeRule.onNode(hasText("Clipboard") and hasClickAction()).performScrollTo().assertIsSelected().performClick()
        assertEquals(listOf("accessed:CLIPBOARD"), events)
    }

    @Test
    fun `排序 - 菜单里五种排法，当前的那种是选中的，点了通知出去`() {
        show(AppsSamples.state(sort = AppSort.NAME))
        composeRule.onNodeWithContentDescription("Sort").performClick()
        for (label in listOf("Alert level", "Name", "Background data", "Last access", "Install date")) {
            composeRule.onNode(hasText(label) and hasClickAction()).assertIsDisplayed()
        }
        composeRule.onNode(hasText("Name") and hasClickAction()).assertIsSelected()
        composeRule.onNode(hasText("Background data") and hasClickAction()).performClick()
        assertEquals(listOf("sort:BACKGROUND_TRAFFIC"), events)
        composeRule.onNode(hasText("Install date") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun `读不到的数据 - 写明读不到什么、为什么`() {
        show(
            AppsSamples.state(
                unreadable = listOf(
                    UnreadableUi(UnreadableKind.ACCESS, Reading.Reason.NOT_GRANTED),
                    UnreadableUi(UnreadableKind.TRAFFIC, Reading.Reason.UNSUPPORTED),
                    UnreadableUi(UnreadableKind.APPS, Reading.Reason.FAILED),
                ),
            ),
        )
        composeRule.onNodeWithText("Can't read recent access: not authorized").assertIsDisplayed()
        composeRule.onNodeWithText("Can't read data usage: not supported on this system").assertIsDisplayed()
        // 应用列表读不到不写成这样的一句: 它有自己的一处说明。从没读成过的，不写"上次检查"。
        composeRule.onNodeWithText("Couldn't read the app list this time").assertIsDisplayed()
        composeRule.onNodeWithText("Showing results from the last check", substring = true).assertDoesNotExist()
    }

    @Test
    fun `这次没读到应用列表 - 只说一处 - 标题、上次检查的时间、重试；不再另写刷新失败`() {
        show(
            AppsSamples.state(
                unreadable = listOf(UnreadableUi(UnreadableKind.APPS, Reading.Reason.FAILED)),
                appsLastOk = AppsSamples.NOW - 3 * 3_600_000L,
                refreshFailed = true,
            ),
        )
        composeRule.onNodeWithText("Couldn't read the app list this time").assertIsDisplayed()
        composeRule.onNodeWithText("Showing results from the last check (today at 9:00", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Couldn't refresh.").assertDoesNotExist()
        composeRule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("refresh"), events)
    }

    @Test
    fun `刷新失败 - 就地一句话，可以重试`() {
        show(AppsSamples.state(refreshFailed = true))
        composeRule.onNodeWithText("Couldn't refresh.").assertIsDisplayed()
        composeRule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("refresh"), events)
    }

    @Test
    fun `一个应用都没有 - 说明加刷新按钮`() {
        show(AppsSamples.state(rows = emptyList()))
        composeRule.onNodeWithText("No apps on record yet.").assertIsDisplayed()
        composeRule.onNodeWithText("Refresh").performClick()
        assertEquals(listOf("refresh"), events)
    }

    @Test
    fun `筛选以后一个都不剩 - 说明加清除筛选的按钮`() {
        show(AppsSamples.state(rows = emptyList(), total = 6, filter = AppFilter(query = "zzz")), query = "zzz")
        composeRule.onNodeWithText("No apps match.").assertIsDisplayed()
        composeRule.onNode(hasText("Clear filters") and hasClickAction()).performClick()
        assertEquals(listOf("clear"), events)
    }

    @Test
    fun `还在加载 - 不显示没有应用，过 300 毫秒才出骨架屏`() {
        composeRule.mainClock.autoAdvance = false
        show(AppsSamples.state(rows = emptyList(), loading = true))
        composeRule.onNodeWithText("No apps on record yet.").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Loading").assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(400)
        composeRule.onNodeWithContentDescription("Loading").assertIsDisplayed()
    }

    // ---- 一行的摘要 ----

    private val resources = ApplicationProvider.getApplicationContext<android.content.Context>().resources

    @Test
    fun `摘要 - 没什么可写的时候是空的，不硬凑`() {
        assertNull(rowSummary(resources, AppsSamples.row("Example", "com.example.app"), AppSort.SEVERITY, AppsSamples.NOW))
        assertNull("流量是 0 不写", rowSummary(resources, AppsSamples.row("Example", "com.example.app", background = 0), AppSort.NAME, AppsSamples.NOW))
    }

    @Test
    fun `摘要 - 按最近访问排时先写是什么时候，没访问过也写明`() {
        val hour = 3_600_000L
        val row = AppsSamples.row("Example", "com.example.app", granted = listOf(DataCategory.CAMERA), latestAccess = AppsSamples.NOW - 2 * hour)
        assertEquals("Last access: today at 10:00 AM · Can access: Camera", rowSummary(resources, row, AppSort.LAST_ACCESS, AppsSamples.NOW)?.replace('\u202f', ' '))
        val earlier = AppsSamples.row("Example", "com.example.app", latestAccess = AppsSamples.NOW - 26 * hour)
        assertEquals("Last access: yesterday at 10:00 AM", rowSummary(resources, earlier, AppSort.LAST_ACCESS, AppsSamples.NOW)?.replace('\u202f', ' '))
        assertEquals("No access on record", rowSummary(resources, AppsSamples.row("Example", "com.example.app"), AppSort.LAST_ACCESS, AppsSamples.NOW))
    }

    @Test
    fun `按最近访问排、访问记录读不到 - 列表里的每一行都写读不到`() {
        show(
            AppsSamples.state(
                sort = AppSort.LAST_ACCESS,
                unreadable = listOf(UnreadableUi(UnreadableKind.ACCESS, Reading.Reason.NOT_GRANTED)),
            ),
        )
        val unreadable = composeRule.onAllNodesWithText("Last access: can't read", substring = true).fetchSemanticsNodes().size
        assertTrue("没有一行写读不到", unreadable > 0)
        composeRule.onAllNodesWithText("No access on record", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText(" ago", substring = true).assertCountEquals(0)
    }

    @Test
    fun `摘要 - 访问记录读不到时写读不到，不写成没有访问记录`() {
        val bare = AppsSamples.row("Example", "com.example.app", granted = listOf(DataCategory.CAMERA))
        assertEquals(
            "Last access: can't read · Can access: Camera",
            rowSummary(resources, bare, AppSort.LAST_ACCESS, AppsSamples.NOW, accessReadable = false),
        )
        // 数据库里还留着以前读到的时间也不拿出来写: 现在读不到，那个时间可能早就过时了。
        val stale = AppsSamples.row("Example", "com.example.app", latestAccess = AppsSamples.NOW - 3_600_000L)
        assertEquals("Last access: can't read", rowSummary(resources, stale, AppSort.LAST_ACCESS, AppsSamples.NOW, accessReadable = false))
        // 别的排序不提最近访问，读不到也不用写（列表上方已经有说明）。
        assertNull(rowSummary(resources, AppsSamples.row("Example", "com.example.app"), AppSort.NAME, AppsSamples.NOW, accessReadable = false))
    }

    @Test
    fun `摘要 - 按安装时间排时先写安装日期；今年的不带年份，往年的带`() {
        val row = AppsSamples.row("Example", "com.example.app", installed = AppsSamples.NOW)
        assertEquals("Installed Jun 15", rowSummary(resources, row, AppSort.INSTALLED, AppsSamples.NOW))
        val old = AppsSamples.row("Example", "com.example.app", installed = AppsSamples.NOW - 200 * 86_400_000L)
        assertEquals("Installed Nov 27, 2025", rowSummary(resources, old, AppSort.INSTALLED, AppsSamples.NOW))
    }

    @Test
    fun `缺授权 - 最上面一条横幅，写明缺什么、读不到什么；去设置会打开缺的第一步；可以关掉`() {
        show(AppsSamples.state(missingGrants = MissingGrants(usageAccess = true, accessRecords = true)))
        composeRule.onNodeWithText("Two permissions are missing: recent access, data usage and screen time can't be read.").assertIsDisplayed()
        composeRule.onNode(hasText("Set up") and hasClickAction()).performClick()
        composeRule.onNodeWithContentDescription("Dismiss").performClick()
        assertEquals(listOf("setup:USAGE", "dismiss"), events)
    }

    @Test
    fun `只缺一项 - 横幅只说那一项，去设置打开的是那一步`() {
        show(AppsSamples.state(missingGrants = MissingGrants(usageAccess = false, accessRecords = true)))
        composeRule.onNodeWithText("The access-records permission is missing: recent access can't be read.").assertIsDisplayed()
        composeRule.onNode(hasText("Set up") and hasClickAction()).performClick()
        assertEquals(listOf("setup:ACCESS"), events)
    }

    @Test
    fun `只缺使用情况访问 - 横幅说流量和使用时长`() {
        show(AppsSamples.state(missingGrants = MissingGrants(usageAccess = true, accessRecords = false)))
        composeRule.onNodeWithText("Usage access is off: data usage and screen time can't be read.").assertIsDisplayed()
    }

    @Test
    fun `不缺授权 - 没有横幅`() {
        show(AppsSamples.state())
        composeRule.onNodeWithText("Set up").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Dismiss").assertDoesNotExist()
    }

    @Test
    fun `横幅说过的不重复写；别的原因读不到的照常写；横幅关掉以后全部照常写`() {
        val unreadable = listOf(
            UnreadableUi(UnreadableKind.ACCESS, Reading.Reason.NOT_GRANTED),
            UnreadableUi(UnreadableKind.TRAFFIC, Reading.Reason.FAILED),
            UnreadableUi(UnreadableKind.APPS, Reading.Reason.NOT_GRANTED),
        )
        show(AppsSamples.state(unreadable = unreadable, missingGrants = MissingGrants(usageAccess = true, accessRecords = true)))
        composeRule.onNodeWithText("Two permissions are missing", substring = true).assertIsDisplayed()
        // 没授权读不到最近访问: 横幅已经说了。
        composeRule.onNodeWithText("Can't read recent access: not authorized").assertDoesNotExist()
        // 流量读不到是因为读取时出错，不是没授权: 横幅没说这个，要写。
        composeRule.onNodeWithText("Can't read data usage: reading failed").assertIsDisplayed()
        // 应用列表不归横幅管。
        composeRule.onNodeWithText("Couldn't read the app list this time").assertIsDisplayed()
    }

    @Test
    fun `横幅只说了一项时，另一项没授权读不到的照常写`() {
        val unreadable = listOf(
            UnreadableUi(UnreadableKind.ACCESS, Reading.Reason.NOT_GRANTED),
            UnreadableUi(UnreadableKind.TRAFFIC, Reading.Reason.NOT_GRANTED),
        )
        show(AppsSamples.state(unreadable = unreadable, missingGrants = MissingGrants(usageAccess = true, accessRecords = false)))
        composeRule.onNodeWithText("Can't read recent access: not authorized").assertIsDisplayed()
        composeRule.onNodeWithText("Can't read data usage: not authorized").assertDoesNotExist()
    }

    /** 页面已经在显示，之后状态变了。 */
    private fun showChanging(first: AppsUiState): MutableState<AppsUiState> {
        val current = mutableStateOf(first)
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { AppsScreen(state = current.value, query = "", actions = actions) }
        }
        composeRule.waitForIdle()
        return current
    }

    @Test
    fun `列表已经在显示，之后才发现缺授权 - 横幅要看得见，不能被挤到屏幕上方`() {
        // 列表会让原来的第一行留在原地，后插到最上面的横幅就跑到屏幕外面去了。
        val current = showChanging(AppsSamples.state())
        composeRule.onNodeWithText("6 apps").assertIsDisplayed()
        current.value = AppsSamples.state(missingGrants = MissingGrants(usageAccess = true, accessRecords = false))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Usage access is off: data usage and screen time can't be read.").assertWhollyVisible()
        composeRule.onNode(hasText("Set up") and hasClickAction()).assertWhollyVisible()
    }

    @Test
    fun `列表已经在显示，之后才有读不到的数据或刷新失败 - 那几句话也要看得见`() {
        val current = showChanging(AppsSamples.state())
        current.value = AppsSamples.state(unreadable = listOf(UnreadableUi(UnreadableKind.TRAFFIC, Reading.Reason.FAILED)), refreshFailed = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Can't read data usage: reading failed").assertWhollyVisible()
        composeRule.onNodeWithText("Couldn't refresh.").assertWhollyVisible()
    }

    /**
     * 整个都在屏幕里，没有被裁掉一部分。
     *
     * 不用 assertIsDisplayed: 它只要露出一点点就算通过。横幅被挤到屏幕上方、只露出 3 个像素时它也通过
     * （这样的问题就会漏掉）。
     */
    private fun SemanticsNodeInteraction.assertWhollyVisible() {
        val node = fetchSemanticsNode()
        val shown = node.boundsInRoot
        assertTrue("没有露出来", shown.height > 0f && shown.width > 0f)
        assertEquals("高度被裁掉了一部分", node.size.height.toFloat(), shown.height, 1f)
        assertEquals("宽度被裁掉了一部分", node.size.width.toFloat(), shown.width, 1f)
    }

    @Test
    fun `用户已经往下翻了很远，这时才发现缺授权 - 不把列表拽回最上面`() {
        val many = (1..60).map { AppsSamples.row("App $it", "com.example.app$it") }
        val current = showChanging(AppsSamples.state(rows = many))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("App 50"))
        composeRule.waitForIdle()
        current.value = AppsSamples.state(rows = many, missingGrants = MissingGrants(usageAccess = true, accessRecords = false))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("App 50").assertIsDisplayed()
        composeRule.onNodeWithText("Usage access is off", substring = true).assertDoesNotExist()
    }
}
