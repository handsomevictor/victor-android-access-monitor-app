package io.github.handsomevictor.accessmonitor.ui.capture

import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.handsomevictor.accessmonitor.core.capture.SessionSort
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 抓包结果页: 概况、按应用分组、展开和收起、去详情页、删除前的确认、最下面的说明。
 * 状态是直接给的，不经过数据库。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class SessionScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = SessionActions(
        onBack = { events += "back" },
        onOpenApp = { events += "app:$it" },
        onDelete = { events += "delete" },
        onSort = { events += "sort:$it" },
        onRefresh = { events += "refresh" },
    )
    private val zone = TimeZone.getDefault()

    private companion object {
        /** 顶栏下面一点的位置（像素）。 */
        const val CLEAR_OF_TOP_BAR = 400f
    }

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(state: SessionUiState = CaptureSamples.session(), initial: SessionExpansion = SessionExpansion()) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SessionScreen(state = state, actions = actions, initial = initial) }
        }
    }

    private val list get() = composeRule.onNodeWithTag(TestTags.SESSION_LIST)

    /**
     * 把列表滚到符合 [matcher] 的那一项，再返回它。
     *
     * 列表是铺到顶栏下面的，"滚到看得见"只管它在不在列表的范围里，可能正好被顶栏盖住。
     * 所以滚到以后，太靠上的再往下挪一点，点的时候才点得到它。
     */
    private fun scrollTo(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        list.performScrollToNode(matcher)
        val top = composeRule.onNode(matcher).fetchSemanticsNode().boundsInRoot.top
        if (top < CLEAR_OF_TOP_BAR) list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> val _ = scroll(0f, top - CLEAR_OF_TOP_BAR) }
        composeRule.waitForIdle()
        return composeRule.onNode(matcher)
    }

    /** 整个列表里哪儿都没有: 把列表从头滚到尾去找。 */
    private fun nowhere(matcher: SemanticsMatcher) {
        val found = try {
            list.performScrollToNode(matcher)
            true
        } catch (_: AssertionError) {
            false
        }
        assertFalse("不应该有: ${matcher.description}", found)
    }

    private fun tagged(tag: String, text: String): SemanticsMatcher = hasTestTag(tag) and says(text, exact = true)

    private fun app(name: String) = tagged(TestTags.SESSION_APP, name)

    private fun line(name: String) = tagged(TestTags.SESSION_LINE, name)

    private fun SemanticsNodeInteraction.stateText(): String = fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun SemanticsNodeInteraction.spokenTexts(): List<String> = spoken(fetchSemanticsNode().config)

    // ---------------------------------------------------------------- 概况

    @Test
    fun `概况 - 什么时候开始、多久、抓了谁、多少流量、记到了什么；每一项读成一句`() {
        show()
        composeRule.onNode(says("Capture result", exact = true)).assertIsDisplayed()
        composeRule.onAllNodes(says("Recorded so far", exact = true)).assertCountEquals(0)
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        val facts = listOf(
            listOf("Started", "Today at 10:00 AM"),
            listOf("Duration", "30 min"),
            listOf("Apps captured", "All apps"),
            listOf("Data", "18 MB in total (537 KB sent, 17 MB received)"),
            listOf("What was recorded", "3 apps · 7 domain names · 3 addresses without a domain name"),
        )
        for (fact in facts) {
            val node = composeRule.onNode(says(fact[0], exact = true) and inOverview)
            node.assertIsDisplayed()
            assertEquals(fact, node.spokenTexts())
        }
    }

    @Test
    fun `没有正常结束的 - 写不知道持续了多久，不写成正在进行；只抓了选中的应用，写出是谁`() {
        show(CaptureSamples.session(CaptureSamples.UNFINISHED))
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        assertEquals(
            listOf("Duration", "Not known. This capture was cut off before it could finish, so the record may be incomplete."),
            composeRule.onNode(says("Duration", exact = true) and inOverview).spokenTexts(),
        )
        assertEquals(
            listOf("Apps captured", "Example Chat, Example Maps"),
            composeRule.onNode(says("Apps captured", exact = true) and inOverview).spokenTexts(),
        )
        assertEquals(listOf("Started", "Yesterday at 9:00 AM"), composeRule.onNode(says("Started", exact = true) and inOverview).spokenTexts())
    }

    @Test
    fun `一条连接都没有记到 - 写明没有，下面的说明还在，没有应用`() {
        show(CaptureSamples.session(CaptureSamples.EMPTY))
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        assertEquals(
            listOf(
                "What was recorded",
                "No connections were recorded in this capture. Either the captured apps didn't go online during this time, " +
                    "or their connections are ones a capture can't see (see below).",
            ),
            composeRule.onNode(says("What was recorded", exact = true) and inOverview).spokenTexts(),
        )
        // 流量那一项只会是三个零: 不放。
        composeRule.onAllNodes(says("Data", exact = true) and inOverview).assertCountEquals(0)
        composeRule.onAllNodesWithTag(TestTags.SESSION_APP).assertCountEquals(0)
        composeRule.onAllNodes(says("By app", exact = true)).assertCountEquals(0)
        scrollTo(says("What a capture can and can't see", exact = true) and isHeading()).assertIsDisplayed()
    }

    @Test
    fun `还在进行的这一次 - 标题写目前记到的连接，持续时间写还在进行，不写成被打断；不能删除`() {
        show(CaptureSamples.session(CaptureSamples.LIVE, live = true))
        // 还没有结果: 标题不叫"抓包结果"。
        composeRule.onNode(says("Recorded so far", exact = true)).assertIsDisplayed()
        composeRule.onAllNodes(says("Capture result", exact = true)).assertCountEquals(0)
        composeRule.onNode(says("Duration", exact = true) and says("Still running. The duration is known once the capture stops.", exact = true)).assertIsDisplayed()
        nowhere(says("This capture was cut off"))
        composeRule.onAllNodesWithTag(TestTags.SESSION_DELETE).assertCountEquals(0)
        // 已经记到的照常列出来。
        scrollTo(hasTestTag(TestTags.SESSION_APP) and says("Example Maps", exact = true)).assertIsDisplayed()
    }

    @Test
    fun `还在进行的这一次 - 就算删除的确认框本来开着也不显示`() {
        show(CaptureSamples.session(CaptureSamples.LIVE, live = true), initial = SessionExpansion(deleting = true))
        composeRule.onAllNodes(isDialog()).assertCountEquals(0)
    }

    // ---------------------------------------------------------------- 开得比保留期还久

    private val retentionNote get() = composeRule.onNodeWithTag(TestTags.SESSION_RETENTION_NOTE)

    @Test
    fun `开得比保留期还久、还在进行的 - 概况里写明更早的记录会按保留期删、合计里没有已删除的，写在合计的上面`() {
        show(CaptureSamples.outlasting(live = true))
        composeRule.onNode(says("Recorded so far", exact = true)).assertIsDisplayed()
        retentionNote.assertIsDisplayed()
        // 保留期的写法和设置页一样（"30 days"）。
        retentionNote.assert(
            says(
                "This capture ran longer than 30 days. Older connection records are deleted under your retention setting, " +
                    "and the totals below leave out any that were deleted.",
                exact = true,
            ),
        )
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        retentionNote.assert(inOverview)
        fun top(label: String): Float = composeRule.onNode(says(label, exact = true) and inOverview).fetchSemanticsNode().boundsInRoot.top
        val note = retentionNote.fetchSemanticsNode().boundsInRoot.top
        assertTrue("在抓了哪些应用的下面", top("Apps captured") < note)
        assertTrue("在流量的上面", note < top("Data"))
        assertTrue(top("Data") < top("What was recorded"))
    }

    @Test
    fun `开得比保留期还久、已经停了的 - 那句说明还在`() {
        show(CaptureSamples.outlasting(live = false))
        composeRule.onNode(says("Capture result", exact = true)).assertIsDisplayed()
        retentionNote.assertIsDisplayed().assert(says("This capture ran longer than 30 days."))
    }

    @Test
    fun `没有开得比保留期还久的 - 没有那句说明`() {
        show()
        composeRule.onAllNodesWithTag(TestTags.SESSION_RETENTION_NOTE).assertCountEquals(0)
        nowhere(says("retention setting"))
    }

    @Test
    fun `没有开得比保留期还久、还在进行的 - 没有那句说明`() {
        show(CaptureSamples.session(CaptureSamples.LIVE, live = true))
        composeRule.onAllNodesWithTag(TestTags.SESSION_RETENTION_NOTE).assertCountEquals(0)
        nowhere(says("retention setting"))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 开得比保留期还久的`() {
        show(CaptureSamples.outlasting(live = true))
        retentionNote.assertIsDisplayed().assert(says("这次抓包开了超过 30 天。更早的连接记录会按保留期删除，下面的合计不包含已删除的记录。", exact = true))
    }

    @Test
    fun `分不清是哪一个应用的 - 单独一组，写着是哪几个；排在认得出的应用后面、认不出的前面`() {
        show(CaptureSamples.shared())
        val shared = hasTestTag(TestTags.SESSION_APP) and says("Can't tell which of these apps", exact = true)
        val row = scrollTo(shared).assertIsDisplayed()
        assertEquals(
            listOf("Can't tell which of these apps", "Suite Calendar, Suite Mail, Suite Tasks\n2 domain names · 1 address without a domain name\nData: 334 KB"),
            spoken(row.fetchSemanticsNode().config),
        )
        val index = { key: String -> list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) }
        val key = SessionExpansion.sharedKey(CaptureSamples.SUITE_UID)
        assertTrue(index("app:${CaptureSamples.OLD}") < index("app:$key"))
        assertTrue(index("app:$key") < index("app:${SessionExpansion.UNKNOWN_APP}"))
        // 认不出的那一组还在，它里面没有这几条。
        scrollTo(hasTestTag(TestTags.SESSION_APP) and says("App not identified", exact = true)).assertIsDisplayed()
    }

    @Test
    fun `分不清是哪一个应用的 - 展开以后先说明为什么分不清，列出名称；没有去详情页的入口；下面是连接`() {
        val key = SessionExpansion.sharedKey(CaptureSamples.SUITE_UID)
        show(CaptureSamples.shared(), initial = SessionExpansion(apps = setOf(key), focus = key))
        val note = composeRule.onNodeWithTag(TestTags.SESSION_SHARED_NOTE).assertIsDisplayed()
        assertEquals(
            listOf(
                "The phone tells apps apart by an internal ID. Apps from the same maker, and some built-in parts of the system, sometimes share one ID. " +
                    "The phone only told Watchful the connections came from that ID, so there is no telling which of these apps made them:",
                "Suite Calendar, Suite Mail, Suite Tasks",
            ),
            spoken(note.fetchSemanticsNode().config),
        )
        scrollTo(hasTestTag(TestTags.SESSION_LINE) and says("sync.example.org", exact = true)).assertIsDisplayed()
        scrollTo(hasTestTag(TestTags.SESSION_LINE) and says("198.51.100.50", exact = true)).assertIsDisplayed()
        // 这一组不是一个应用，没有"查看这个应用的详情"。
        composeRule.onAllNodes(says("See this app's details", exact = true)).assertCountEquals(0)
        // 也不是"手机没有告诉是哪个应用"的那种。
        composeRule.onAllNodes(says("The phone didn't tell Watchful which app made these connections")).assertCountEquals(0)
    }

    @Test
    fun `分不清的那一组里应用很多 - 收着时只写前三个，展开以后最多列二十个，后面写还有几个`() {
        val names = (1..30).map { "Part %02d".format(it) }
        val state = CaptureSamples.shared().let { state ->
            state.copy(apps = state.apps.map { if (it.shared) it.copy(sharedNames = names) else it })
        }
        val key = SessionExpansion.sharedKey(CaptureSamples.SUITE_UID)
        show(state, initial = SessionExpansion(apps = setOf(key), focus = key))
        val row = composeRule.onNode(hasTestTag(TestTags.SESSION_APP) and says("Can't tell which of these apps", exact = true))
        assertEquals("Part 01, Part 02, Part 03 and 27 more", spoken(row.fetchSemanticsNode().config)[1].substringBefore("\n"))
        val listed = spoken(composeRule.onNodeWithTag(TestTags.SESSION_SHARED_NOTE).fetchSemanticsNode().config)[1]
        assertEquals(names.take(20).joinToString(", ") + " and 10 more", listed)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 还在进行的那一次`() {
        show(CaptureSamples.session(CaptureSamples.LIVE, live = true))
        composeRule.onNode(says("目前记到的连接", exact = true)).assertIsDisplayed()
        composeRule.onAllNodes(says("抓包结果", exact = true)).assertCountEquals(0)
        composeRule.onNode(says("持续时间", exact = true) and says("还在进行。停止以后才知道持续了多久。", exact = true)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 分不清是哪一个应用的那一组、认不出的那一组、只抓了选中的应用`() {
        val key = SessionExpansion.sharedKey(CaptureSamples.SUITE_UID)
        show(CaptureSamples.shared(), initial = SessionExpansion(apps = setOf(key)))
        val row = scrollTo(hasTestTag(TestTags.SESSION_APP) and says("分不清是其中哪一个应用", exact = true))
        assertEquals("Suite Calendar、Suite Mail、Suite Tasks", spoken(row.fetchSemanticsNode().config)[1].substringBefore("\n"))
        assertEquals(
            listOf(
                "手机用一个内部编号来区分应用。同一家出的一套应用，或者系统自带的一些部件，有时共用一个编号。" +
                    "手机只告诉访问监控连接来自这个编号，分不清是下面哪一个发起的：",
                "Suite Calendar、Suite Mail、Suite Tasks",
            ),
            spoken(scrollTo(hasTestTag(TestTags.SESSION_SHARED_NOTE)).fetchSemanticsNode().config),
        )
        nowhere(says("身份"))
        // 认不出的那一组收着: 多一行为什么认不出。
        assertEquals(
            "手机没说是哪个应用发起的，系统自己的连接常常这样",
            scrollTo(app("认不出是哪个应用")).spokenTexts()[1].substringBefore("\n"),
        )
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 只抓了选中的应用 - 写出是谁`() {
        show(CaptureSamples.session(CaptureSamples.UNFINISHED))
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        assertEquals(
            listOf("抓了哪些应用", "Example Chat、Example Maps"),
            composeRule.onNode(says("抓了哪些应用", exact = true) and inOverview).spokenTexts(),
        )
    }

    @Test
    fun `库里没有这一次 - 整页的空状态写明找不到，没有删除按钮`() {
        show(SessionUiState(sessionId = 9, loading = false))
        val title = composeRule.onNode(says("This capture's record can't be found", exact = true) and isHeading())
        title.assertIsDisplayed()
        composeRule.onNode(says("It may have been deleted.", exact = true)).assertIsDisplayed()
        // 放在页面中间偏上，不是贴着顶栏的一行小字。
        val bar = composeRule.onNodeWithTag(TestTags.TOP_BAR).fetchSemanticsNode().boundsInRoot.bottom
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot.height
        val top = title.fetchSemanticsNode().boundsInRoot.top
        assertTrue("标题在 $top，顶栏到 $bar，页面高 $root", top > bar + root * 0.15f && top < root * 0.6f)
        composeRule.onAllNodesWithTag(TestTags.SESSION_DELETE).assertCountEquals(0)
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("back"), events)
    }

    @Test
    fun `还在读 - 不说找不到`() {
        show(SessionUiState(sessionId = 9))
        composeRule.onAllNodes(says("can't be found")).assertCountEquals(0)
        composeRule.onAllNodesWithTag(TestTags.SESSION_DELETE).assertCountEquals(0)
    }

    // ---------------------------------------------------------------- 按应用分组

    @Test
    fun `按应用分组 - 流量多的在前，认不出的在最后；一开始都收着`() {
        show()
        composeRule.onNode(says("By app", exact = true) and isHeading()).assertIsDisplayed()
        val unnamed = "Name not found. The app may have been uninstalled.\n1 domain name\nData: 1.2 KB"
        val expected = listOf(
            listOf("Example Maps", "2 domain names\nData: 9.1 MB"),
            listOf("Example Chat", "3 domain names · 2 addresses without a domain name\nData: 8.9 MB"),
            // 查不到名称的: 标题是包名，先写一行说明；读屏念不带断行位置的包名。
            listOf("com.example.old", unnamed, "com.example.old\n$unnamed"),
            // 认不出的那一组收着时多一行: 为什么认不出。不用点开才知道这不是出了问题。
            listOf(
                "App not identified",
                "The phone didn't say which app made these. That is common for the system's own connections.\n" +
                    "1 domain name · 1 address without a domain name\nData: 5.2 KB",
            ),
        )
        val tops = expected.map { texts ->
            val node = scrollTo(app(texts[0]))
            assertEquals(texts, node.spokenTexts())
            assertEquals("Collapsed", node.stateText())
            node.assert(hasClickAction())
            list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]("app:" + keyOf(texts[0])).toFloat()
        }
        assertEquals("从上到下的顺序", tops.sorted(), tops)
        nowhere(hasTestTag(TestTags.SESSION_LINE))
        nowhere(says("See this app's details"))
    }

    @Test
    fun `按应用看的标题下面 - 一段话说明这些是什么、连到好几个服务器是常事；怎么排的写在排序的按钮上，这里不说`() {
        show()
        val note = scrollTo(says("These are the servers each app connected to during the capture. A domain name is"))
        note.assertIsDisplayed()
        note.assert(says("A domain name is a server's name (such as example.com) and often shows which company runs it."))
        // 页面上到处是"地址": 这里说一次它长什么样。
        note.assert(says("A server with no name shows only its address, a string of numbers (such as 192.0.2.10)."))
        note.assert(says("It is normal for one app to connect to several servers"))
        val index = { key: String -> list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) }
        assertEquals(index("h-apps") + 1, index("apps-note"))
        // 说明的下面是排序的按钮，再下面才是第一个应用。
        assertEquals(index("apps-note") + 1, index("apps-sort"))
        assertEquals(index("apps-sort") + 1, index("app:" + CaptureSamples.MAPS))
    }

    @Test
    fun `一条连接都没有记到 - 没有那段说明`() {
        show(CaptureSamples.session(CaptureSamples.EMPTY))
        nowhere(says("These are the servers"))
    }

    /** 写着 [text] 的那段文字用的是什么字体。 */
    private fun fontOf(text: String): FontFamily? {
        val matcher = SemanticsMatcher("文字是 '$text'") { node ->
            SemanticsActions.GetTextLayoutResult in node.config && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.plain() == text }
        }
        val results = ArrayList<TextLayoutResult>()
        val action = composeRule.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        assertTrue(action?.invoke(results) == true)
        return results.single().layoutInput.style.fontFamily
    }

    @Test
    fun `查不到名称的应用 - 包名用等宽字，放不下时在点后面断；查得到名称的不是等宽字`() {
        show()
        val row = scrollTo(app("com.example.old"))
        assertEquals(FontFamily.Monospace, fontOf("com.example.old"))
        val shown = row.fetchSemanticsNode().config[SemanticsProperties.Text].first().text
        assertEquals("com.\u200Bexample.\u200Bold", shown)
        scrollTo(app("Example Chat")).assertIsDisplayed()
        assertNotEquals(FontFamily.Monospace, fontOf("Example Chat"))
    }

    private fun keyOf(name: String): String = when (name) {
        "Example Maps" -> CaptureSamples.MAPS
        "Example Chat" -> CaptureSamples.CHAT
        "App not identified" -> SessionExpansion.UNKNOWN_APP
        else -> name
    }

    @Test
    fun `点一个应用 - 展开它连过的域名，流量多的在前；再点收起`() {
        show()
        scrollTo(app("Example Chat")).performClick()
        composeRule.waitForIdle()
        assertEquals("Expanded", scrollTo(app("Example Chat")).stateText())

        assertEquals(
            listOf(
                // 域名是建立连接时看到的: 最常见，不另外写一行。
                "cdn.example.org",
                "2 connections · 10 KB sent, 5.0 MB received\nToday at 10:05 AM to 10:06 AM",
                "cdn.example.org\n2 connections · 10 KB sent, 5.0 MB received\nToday at 10:05 AM to 10:06 AM",
            ),
            scrollTo(line("cdn.example.org")).spokenTexts(),
        )
        // 同一个域名的三个地址和端口合成一行: 次数和字节数是加起来的，时间从最早到最晚。
        assertEquals(
            "20 connections · 162 KB sent, 3.2 MB received\nToday at 10:01 AM to 10:25 AM",
            scrollTo(line("example.com")).spokenTexts()[1],
        )
        // 推断出来的域名: 写明是推断的，可能不准。
        assertEquals(
            "3 connections · 300 KB sent, 150 KB received\nToday at 10:01 AM to 10:29 AM\n" +
                "Domain name inferred from name lookups during the capture, so it may be wrong",
            scrollTo(line("api.example.net")).spokenTexts()[1],
        )
        nowhere(says("seen when the connection was set up"))
        val order = listOf("cdn.example.org", "example.com", "api.example.net").map { name ->
            list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]("line:" + SessionExpansion.lineKey(CaptureSamples.CHAT, name))
        }
        assertEquals(order.sorted(), order)
        // 别的应用还收着。
        nowhere(line("tiles.example.com"))

        scrollTo(app("Example Chat")).performClick()
        composeRule.waitForIdle()
        assertEquals("Collapsed", scrollTo(app("Example Chat")).stateText())
        nowhere(hasTestTag(TestTags.SESSION_LINE))
    }

    @Test
    fun `没加密的网页请求里看到的域名 - 写明是从哪看到的`() {
        show(initial = SessionExpansion(apps = setOf(CaptureSamples.MAPS)))
        assertEquals(
            "1 connection · 3.0 KB sent, 40 KB received\nToday at 10:04 AM\nDomain name seen in an unencrypted web request",
            scrollTo(line("www.example.org")).spokenTexts()[1],
        )
    }

    @Test
    fun `点一个域名 - 展开它具体连了哪些地址和端口；再点收起`() {
        show(initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT)))
        nowhere(hasTestTag(TestTags.SESSION_ENDPOINT))
        assertEquals("Collapsed", scrollTo(line("example.com")).stateText())
        scrollTo(line("example.com")).performClick()
        composeRule.waitForIdle()
        assertEquals("Expanded", scrollTo(line("example.com")).stateText())

        val endpoints = listOf(
            "192.0.2.10, port 443 (TCP)\n14 connections · 120 KB sent, 2.4 MB received\nToday at 10:01 AM to 10:25 AM",
            "192.0.2.11, port 443 (TCP)\n5 connections · 40 KB sent, 800 KB received\nToday at 10:02 AM to 10:20 AM",
            "192.0.2.10, port 80 (TCP)\n1 connection · 2.0 KB sent, 30 KB received\nToday at 10:03 AM",
        )
        for (endpoint in endpoints) scrollTo(hasTestTag(TestTags.SESSION_ENDPOINT) and says(endpoint, exact = true)).assertIsDisplayed()
        // 第一个地址上面写明这些是技术信息: 只写一次，不并进地址那一句里。
        val note = says("Technical details: the exact addresses behind this name", exact = true)
        scrollTo(note).assertIsDisplayed()
        composeRule.onAllNodes(note).assertCountEquals(1)
        composeRule.onAllNodes(hasTestTag(TestTags.SESSION_ENDPOINT) and says("Technical details")).assertCountEquals(0)
        val index = { key: String -> list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) }
        val lineKey = SessionExpansion.lineKey(CaptureSamples.CHAT, "example.com")
        assertEquals(index("line:$lineKey") + 1, index("target:$lineKey|192.0.2.10|443|TCP"))
        assertTrue(composeRule.onNode(note).fetchSemanticsNode().boundsInRoot.bottom <= composeRule.onNode(says(endpoints[0], exact = true)).fetchSemanticsNode().boundsInRoot.top)
        // 别的域名没有跟着展开。
        nowhere(says("203.0.113.20, port 443 (TCP)"))

        scrollTo(line("example.com")).performClick()
        composeRule.waitForIdle()
        nowhere(hasTestTag(TestTags.SESSION_ENDPOINT))
    }

    @Test
    fun `不知道域名的连接 - 单独列在一起，写明为什么只有地址；行上不再写域名的来源`() {
        show(initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT)))
        scrollTo(says("Address only, domain name unknown", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo(says("No domain name could be seen for these connections."))
            .assert(says("Usually the app looked the name up in encrypted form (the Private DNS setting does this), or connected straight to the address"))
        nowhere(says("encrypted DNS"))
        assertEquals(
            listOf(
                "198.51.100.7",
                "6 connections · 8.0 KB sent, 12 KB received\nToday at 10:00 AM to 10:29 AM",
                "198.51.100.7\n6 connections · 8.0 KB sent, 12 KB received\nToday at 10:00 AM to 10:29 AM",
            ),
            scrollTo(line("198.51.100.7")).spokenTexts(),
        )
        scrollTo(line("198.51.100.8")).performClick()
        composeRule.waitForIdle()
        scrollTo(hasTestTag(TestTags.SESSION_ENDPOINT) and says("198.51.100.8, port 443 (TCP)")).assertIsDisplayed()
        // 展开的是一个地址: 说的是端口，不说"这个域名背后"。
        scrollTo(says("Technical details: the ports used at this address", exact = true)).assertIsDisplayed()
        nowhere(says("behind this name"))
        // 说明排在有域名的行后面、只有地址的行前面。
        val index = { key: String -> list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) }
        val note = index("addresses-note:" + CaptureSamples.CHAT)
        assertTrue(index("line:" + SessionExpansion.lineKey(CaptureSamples.CHAT, "api.example.net")) < note)
        assertTrue(note < index("line:" + SessionExpansion.lineKey(CaptureSamples.CHAT, "198.51.100.7", addressOnly = true)))
    }

    @Test
    fun `认不出是哪个应用的 - 展开以后先说明为什么，没有去详情页的入口`() {
        show()
        scrollTo(app("App not identified")).performClick()
        composeRule.waitForIdle()
        scrollTo(says("The phone didn't tell Watchful which app made these connections.")).assertIsDisplayed()
        // 展开以后下面有完整的说明: 行上那句短的不重复。
        assertEquals(
            listOf("App not identified", "1 domain name · 1 address without a domain name\nData: 5.2 KB"),
            scrollTo(app("App not identified")).spokenTexts(),
        )
        scrollTo(line("time.example.net")).assertIsDisplayed()
        scrollTo(line("203.0.113.53")).assertIsDisplayed()
        nowhere(says("See this app's details"))
    }

    @Test
    fun `从一个应用去它的详情页 - 应用列表里没有的也能去`() {
        show(initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT)))
        scrollTo(says("See this app's details", exact = true) and hasClickAction()).performClick()
        assertEquals(listOf("app:com.example.chat"), events)
    }

    @Test
    fun `应用列表里没有的应用 - 照样能展开、能去详情页`() {
        show(initial = SessionExpansion(apps = setOf(CaptureSamples.OLD)))
        scrollTo(line("legacy.example.net")).assertIsDisplayed()
        scrollTo(says("See this app's details", exact = true) and hasClickAction()).performClick()
        assertEquals(listOf("app:com.example.old"), events)
    }

    // ---------------------------------------------------------------- 很长的列表

    @Test
    fun `一个应用连了几百个域名 - 只生成屏幕上看得到的那些行，滚得到最后一行`() {
        show(CaptureSamples.manyHosts(300), initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT)))
        val composed = composeRule.onAllNodesWithTag(TestTags.SESSION_LINE).fetchSemanticsNodes().size
        assertTrue("生成了 $composed 行", composed in 1..40)
        // 流量最少的排在最后。
        scrollTo(line("h1.example.com")).assertIsDisplayed()
        scrollTo(says("What a capture can and can't see", exact = true)).assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 从详情页进来

    private fun topBarBottom(): Float = composeRule.onNodeWithTag(TestTags.TOP_BAR).fetchSemanticsNode().boundsInRoot.bottom

    @Test
    fun `打开时指定了一个应用 - 它展开着，那一行就在顶栏下面；它前面展开着的应用也算进去`() {
        show(initial = SessionExpansion(apps = setOf(CaptureSamples.MAPS, CaptureSamples.CHAT), focus = CaptureSamples.CHAT))
        composeRule.waitForIdle()
        val row = composeRule.onNode(app("Example Chat"))
        row.assertIsDisplayed()
        assertEquals("Expanded", row.stateText())
        // 这一行自己上面留了一点空，所以不是正好贴着顶栏。
        val gap = row.fetchSemanticsNode().boundsInRoot.top - topBarBottom()
        assertTrue("离顶栏 $gap 像素", gap >= 0f && gap <= with(composeRule.density) { 16.dp.toPx() })
        // 它连过的域名不用再滚就看得到。
        composeRule.onNode(line("cdn.example.org")).assertIsDisplayed()
    }

    @Test
    fun `打开时指定的应用不在这次抓包里 - 不滚，从最上面看起`() {
        show(initial = SessionExpansion(apps = setOf("com.example.absent"), focus = "com.example.absent"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TestTags.SESSION_OVERVIEW).assertIsDisplayed()
        composeRule.onNode(says("Started", exact = true)).assertIsDisplayed()
    }

    @Test
    fun `只在刚打开时滚一次 - 用户滚回最上面以后，页面重建也不再滚过去`() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                SessionScreen(
                    state = CaptureSamples.session(),
                    actions = actions,
                    initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT), focus = CaptureSamples.CHAT),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(app("Example Chat")).assertIsDisplayed()
        list.performScrollToNode(hasTestTag(TestTags.SESSION_OVERVIEW))
        composeRule.waitForIdle()
        composeRule.onNode(says("Started", exact = true)).assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNode(says("Started", exact = true)).assertIsDisplayed()
        // 展开的还展开着。
        assertEquals("Expanded", scrollTo(app("Example Chat")).stateText())
    }

    // ---------------------------------------------------------------- 删除

    @Test
    fun `删除 - 先问一句，写明删的是哪一次、不动什么；取消就什么都不做`() {
        show()
        composeRule.onNodeWithContentDescription("Delete this capture's record").performClick()
        composeRule.waitForIdle()
        val inDialog = hasAnyAncestor(isDialog())
        composeRule.onNode(says("Delete this capture's record?", exact = true) and inDialog).assertIsDisplayed()
        composeRule.onNode(
            says("This deletes every connection recorded in the capture that started today at 10:00 AM. It can't be undone.", exact = true) and inDialog,
        ).assertIsDisplayed()
        composeRule.onNode(
            says(
                "Connections from this capture also disappear from each app's details page. " +
                    "Your other captures and the rest of Watchful's data aren't affected.",
                exact = true,
            ) and inDialog,
        ).assertIsDisplayed()
        composeRule.onNode(says("Cancel", exact = true) and hasClickAction() and inDialog).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `删除 - 用键盘操作时焦点一开始在取消上，不在删除上`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        show()
        composeRule.onNodeWithTag(TestTags.SESSION_DELETE).performClick()
        composeRule.waitForIdle()
        val inDialog = hasAnyAncestor(isDialog())
        composeRule.onNode(says("Cancel", exact = true) and hasClickAction() and inDialog).assertIsFocused()
        composeRule.onNode(says("Delete", exact = true) and hasClickAction() and inDialog).assertIsNotFocused()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `删除 - 确认以后才通知删除，确认框关掉`() {
        show()
        composeRule.onNodeWithTag(TestTags.SESSION_DELETE).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(says("Delete", exact = true) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("delete"), events)
        composeRule.onAllNodes(isDialog()).assertCountEquals(0)
    }

    // ---------------------------------------------------------------- 最下面的说明

    @Test
    fun `最下面写明抓包看得到什么、看不到什么`() {
        show()
        scrollTo(says("What a capture can and can't see", exact = true) and isHeading()).assertIsDisplayed()
        val sentences = listOf(
            "It can see which address each app connects to, the domain names apps look up",
            "It doesn't keep what is sent in any connection, and it can't see inside encrypted connections at all.",
            "When the phone looks up domain names in encrypted form (the Private DNS setting does this), many connections show only an address and no domain name.",
            "Some parts of the system can bypass a capture, so their connections don't appear here and their data isn't in the totals above. " +
                "It is still counted under Data usage on each app's details page.",
            // 域名不认识怎么办，访问监控自己不评价。
            "Watchful doesn't judge whether a server is good or bad. If you don't recognize a domain name, you can search for it to see who runs it.",
        )
        for (sentence in sentences) scrollTo(says(sentence)).assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 系统导航栏

    @Test
    fun `系统导航栏 - 列表画到导航键下面，但最后一行滑得到导航键上面`() {
        val inset = 96
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SessionScreen(state = CaptureSamples.session(), actions = actions) }
        }
        val last = says("Some parts of the system can bypass a capture")

        /** 滚到最底以后，最后一段说明的下沿在哪。 */
        fun bottomAtEnd(): Float {
            val _ = list.performScrollToNode(last)
            list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> val _ = scroll(0f, 100_000f) }
            composeRule.waitForIdle()
            return composeRule.onNode(last).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.bottom
        }
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val before = bottomAtEnd()
        composeRule.runOnIdle { showNavigationBar(view, inset) }
        composeRule.waitForIdle()
        val after = bottomAtEnd()
        // 最后一段正好多让出导航栏那么高: 不被导航键盖住，也不多留。
        assertEquals(before - inset, after)
        assertTrue("最后一段的下沿 $after 在导航栏 ${root.bottom - inset} 上面", after <= root.bottom - inset)
        // 列表本身还是铺到屏幕最下面，内容从导航键下面滚过去。
        assertEquals(root.bottom, list.fetchSemanticsNode().boundsInRoot.bottom)
    }

    // ---------------------------------------------------------------- 无障碍

    @Test
    fun `能点的地方都够大 - 应用、域名、去详情页、删除`() {
        show(initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT)))
        // 删除按钮本身可以小一点，系统会把它周围也算进能点的范围。
        val least = with(composeRule.density) { 48.dp.toPx() }
        val touch = composeRule.onNodeWithTag(TestTags.SESSION_DELETE).fetchSemanticsNode().touchBoundsInRoot
        assertTrue("删除按钮: $touch", touch.width >= least - 0.5f && touch.height >= least - 0.5f)
        scrollTo(app("Example Chat")).assertHeightIsAtLeast(48.dp)
        scrollTo(says("See this app's details", exact = true) and hasClickAction()).assertHeightIsAtLeast(48.dp)
        scrollTo(line("example.com")).assertHeightIsAtLeast(48.dp)
    }

    // ---------------------------------------------------------------- 中文

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 概况、应用、域名、说明、删除`() {
        show(initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT), lines = setOf(SessionExpansion.lineKey(CaptureSamples.CHAT, "example.com"))))
        composeRule.onNode(says("抓包结果", exact = true)).assertIsDisplayed()
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        val facts = listOf(
            listOf("开始时间", "今天 10:00"),
            listOf("持续时间", "30 分钟"),
            listOf("抓了哪些应用", "全部应用"),
            listOf("流量", "共 18 MB（发出 537 KB，收到 17 MB）"),
            listOf("记到了什么", "3 个应用 · 7 个域名 · 3 个不知道域名的地址"),
        )
        for (fact in facts) assertEquals(fact, composeRule.onNode(says(fact[0], exact = true) and inOverview).spokenTexts())

        composeRule.onNode(says("按应用看", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo(says("下面是抓包期间每个应用连过的服务器。域名是")).assert(says("一个应用连到好几个服务器是常事"))
        scrollTo(hasTestTag(TestTags.SESSION_SORT)).assert(says("排序：流量", exact = true))
        scrollTo(says("没有名字的服务器只显示地址，是一串数字（比如 192.0.2.10）。")).assertIsDisplayed()
        assertEquals(listOf("Example Chat", "3 个域名 · 2 个不知道域名的地址\n流量：8.9 MB"), scrollTo(app("Example Chat")).spokenTexts())
        assertEquals("已展开", scrollTo(app("Example Chat")).stateText())
        scrollTo(says("查看这个应用的详情", exact = true) and hasClickAction()).assertIsDisplayed()
        assertEquals(
            "20 次连接 · 发出 162 KB，收到 3.2 MB\n今天 10:01 到 10:25",
            scrollTo(line("example.com")).spokenTexts()[1],
        )
        scrollTo(says("技术信息：这个域名背后具体连到的地址", exact = true)).assertIsDisplayed()
        scrollTo(hasTestTag(TestTags.SESSION_ENDPOINT) and says("192.0.2.10，端口 80（TCP）\n1 次连接 · 发出 2.0 KB，收到 30 KB\n今天 10:03", exact = true)).assertIsDisplayed()
        assertEquals(
            "3 次连接 · 发出 300 KB，收到 150 KB\n今天 10:01 到 10:29\n域名是根据抓包期间的域名查询推断的，可能不准",
            scrollTo(line("api.example.net")).spokenTexts()[1],
        )
        scrollTo(says("只有地址，不知道域名", exact = true)).assertIsDisplayed()
        scrollTo(says("抓包看得到什么，看不到什么", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo(says("不保存任何连接里传的内容。加密连接里的内容本来也看不到。", exact = true)).assertIsDisplayed()
        scrollTo(says("看得到：每个应用连到了哪个地址、查过哪些域名、建立加密连接时写明的域名")).assertIsDisplayed()
        nowhere(says("地址和端口"))
        scrollTo(says("系统自己的一些部件可以绕过抓包：它们的连接这里看不到，流量也不在上面的数里。应用详情页的“流量”里仍然有。", exact = true)).assertIsDisplayed()
        nowhere(says("握手"))

        composeRule.onNodeWithContentDescription("删除这次抓包的记录").performClick()
        composeRule.waitForIdle()
        val inDialog = hasAnyAncestor(isDialog())
        composeRule.onNode(says("删除这次抓包的记录？", exact = true) and inDialog).assertIsDisplayed()
        composeRule.onNode(says("今天 10:00 开始的这次抓包，记到的连接会全部删掉。删了就找不回来。", exact = true) and inDialog).assertIsDisplayed()
        composeRule.onNode(
            says("各个应用详情页里来自这次抓包的连接记录也会一起消失。别的抓包记录和访问监控的其他数据不受影响。", exact = true) and inDialog,
        ).assertIsDisplayed()
        composeRule.onNode(says("删除", exact = true) and hasClickAction() and inDialog).assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 排序

    /** 应用从上到下的顺序（每一组的固定名字）。 */
    private fun appOrder(vararg keys: String): List<String> {
        val index = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        return keys.sortedBy { index("app:$it") }
    }

    @Test
    fun `排序 - 应用上面的按钮写着现在的排法；点开是三个选项，现在用的那个标着选中`() {
        show()
        val button = scrollTo(hasTestTag(TestTags.SESSION_SORT))
        button.assert(says("Sort: Data", exact = true)).assert(hasClickAction()).assertHeightIsAtLeast(48.dp)
        composeRule.onAllNodesWithTag(TestTags.SESSION_SORT_OPTION + "NAME").assertCountEquals(0)

        button.performClick()
        val options = listOf("TRAFFIC" to "Data", "NAME" to "Name", "CONNECTIONS" to "Connections")
        for ((sort, label) in options) {
            composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + sort).assert(says(label, exact = true)).assert(hasClickAction())
        }
        composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + "TRAFFIC").assertIsSelected()
        composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + "NAME").assertIsNotSelected()
        composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + "CONNECTIONS").assertIsNotSelected()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `排序 - 选一个就通知，菜单关上；选现在用的那个也一样`() {
        show()
        scrollTo(hasTestTag(TestTags.SESSION_SORT)).performClick()
        composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + "CONNECTIONS").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("sort:CONNECTIONS"), events)
        composeRule.onAllNodesWithTag(TestTags.SESSION_SORT_OPTION + "CONNECTIONS").assertCountEquals(0)

        composeRule.onNodeWithTag(TestTags.SESSION_SORT).performClick()
        composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + "TRAFFIC").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("sort:CONNECTIONS", "sort:TRAFFIC"), events)
    }

    @Test
    fun `排序 - 按名称排时按钮写名称，应用照状态里给的顺序排；认不出的还是在最后`() {
        show(CaptureSamples.session(sort = SessionSort.NAME))
        scrollTo(hasTestTag(TestTags.SESSION_SORT)).assert(says("Sort: Name", exact = true))
        // 查不到名称的那个按包名排，所以在最前面。
        assertEquals(
            listOf(CaptureSamples.OLD, CaptureSamples.CHAT, CaptureSamples.MAPS, SessionExpansion.UNKNOWN_APP),
            appOrder(CaptureSamples.MAPS, CaptureSamples.CHAT, CaptureSamples.OLD, SessionExpansion.UNKNOWN_APP),
        )
        scrollTo(hasTestTag(TestTags.SESSION_SORT)).performClick()
        composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + "NAME").assertIsSelected()
        composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + "TRAFFIC").assertIsNotSelected()
    }

    @Test
    fun `排序 - 按连接数排`() {
        show(CaptureSamples.session(sort = SessionSort.CONNECTIONS))
        scrollTo(hasTestTag(TestTags.SESSION_SORT)).assert(says("Sort: Connections", exact = true))
        // 聊天 32 次，地图 9 次，查不到名称的 1 次。按流量排时地图在聊天前面。
        assertEquals(
            listOf(CaptureSamples.CHAT, CaptureSamples.MAPS, CaptureSamples.OLD, SessionExpansion.UNKNOWN_APP),
            appOrder(CaptureSamples.MAPS, CaptureSamples.OLD, SessionExpansion.UNKNOWN_APP, CaptureSamples.CHAT),
        )
        // 照连接数排，每一组就写出它有几次连接: 不写的话看不出为什么是这个顺序。
        assertEquals(
            listOf("Example Chat", "32 connections · 3 domain names · 2 addresses without a domain name\nData: 8.9 MB"),
            scrollTo(app("Example Chat")).spokenTexts(),
        )
        assertEquals(listOf("Example Maps", "9 connections · 2 domain names\nData: 9.1 MB"), scrollTo(app("Example Maps")).spokenTexts())
    }

    @Test
    fun `排序 - 别的排法下，每一组不写连接次数`() {
        show(CaptureSamples.session(sort = SessionSort.NAME))
        assertEquals(listOf("Example Maps", "2 domain names\nData: 9.1 MB"), scrollTo(app("Example Maps")).spokenTexts())
        assertFalse(scrollTo(app("Example Chat")).spokenTexts().any { "connections" in it })
    }

    @Test
    fun `排序 - 排法写在按钮上，上面那段话里不再说流量多的在前`() {
        show()
        nowhere(says("largest data use first"))
    }

    @Test
    fun `排序 - 一条连接都没有记到时没有这个按钮`() {
        show(CaptureSamples.session(CaptureSamples.EMPTY))
        nowhere(hasTestTag(TestTags.SESSION_SORT))
    }

    // ---------------------------------------------------------------- 上次更新和刷新

    /** 在列表上往下拉。从屏幕中间拉起: 列表的最上面压在顶栏下面，从那里拉碰到的是顶栏。 */
    private fun pullDown() {
        list.performTouchInput { swipeDown(startY = centerY, endY = bottom) }
        composeRule.waitForIdle()
    }

    @Test
    fun `正在抓的这一次 - 概况最上面写着上次更新的时刻，旁边有刷新按钮，点了就通知`() {
        show(CaptureSamples.session(CaptureSamples.LIVE, live = true))
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        composeRule.onNode(hasTestTag(TestTags.CAPTURE_UPDATED) and inOverview).assertIsDisplayed().assert(says("Updated 11:59:42 AM", exact = true))
        val button = composeRule.onNode(hasTestTag(TestTags.CAPTURE_REFRESH) and inOverview)
        button.assertIsDisplayed().assert(hasClickAction()).assert(says("Refresh", exact = true))
        // 按钮本身可以小一点，系统会把它周围也算进能点的范围。
        val least = with(composeRule.density) { 48.dp.toPx() }
        val touch = button.fetchSemanticsNode().touchBoundsInRoot
        assertTrue("刷新按钮: $touch", touch.width >= least - 0.5f && touch.height >= least - 0.5f)
        // 在"开始时间"的上面。
        val updatedTop = composeRule.onNodeWithTag(TestTags.CAPTURE_UPDATED).fetchSemanticsNode().boundsInRoot.top
        val startedTop = composeRule.onNode(says("Started", exact = true) and inOverview).fetchSemanticsNode().boundsInRoot.top
        assertTrue("上次更新在开始时间的上面", updatedTop < startedTop)

        button.performClick()
        button.performClick()
        assertEquals(listOf("refresh", "refresh"), events)
    }

    @Test
    fun `正在抓的这一次 - 还没有往库里写过时写还没有更新，刷新按钮照样在`() {
        show(CaptureSamples.liveUnwritten())
        composeRule.onNodeWithTag(TestTags.CAPTURE_UPDATED).assert(says("Not updated yet", exact = true))
        composeRule.onNodeWithTag(TestTags.CAPTURE_REFRESH).assertIsDisplayed()
        // 还在抓: 不写"这次抓包没有记到任何连接"那一句（那是已经结束的一次用的）。
        composeRule.onNode(says("No connections recorded yet. Once an app goes online, it usually shows up here within a few seconds."))
            .assertExists()
        composeRule.onAllNodes(says("No connections were recorded in this capture")).assertCountEquals(0)
    }

    @Test
    fun `正在抓的这一次 - 下拉也是刷新；做完的次数变了以后还能再拉`() {
        var state by mutableStateOf(CaptureSamples.session(CaptureSamples.LIVE, live = true))
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SessionScreen(state = state, actions = actions) }
        }
        pullDown()
        assertEquals(listOf("refresh"), events)

        // 这一次刷新做完了（没有新记录，时刻不变）。
        state = state.copy(refreshes = state.refreshes + 1)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TestTags.CAPTURE_UPDATED).assert(says("Updated 11:59:42 AM", exact = true))
        pullDown()
        assertEquals(listOf("refresh", "refresh"), events)
    }

    @Test
    fun `已经结束的抓包 - 没有上次更新，没有刷新按钮，下拉也不刷新`() {
        for (state in listOf(CaptureSamples.session(), CaptureSamples.session(CaptureSamples.UNFINISHED))) {
            assertFalse(state.refreshable)
        }
        show()
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_UPDATED).assertCountEquals(0)
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_REFRESH).assertCountEquals(0)
        nowhere(says("Updated"))
        list.performScrollToNode(hasTestTag(TestTags.SESSION_OVERVIEW))
        pullDown()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `正在收尾的那一次 - 还算在进行，但已经不能刷新`() {
        // 状态是"正在停止"时: 标题还是"目前记到的连接"，但最后一批已经在写，没有可刷新的。
        show(CaptureSamples.session(CaptureSamples.LIVE, live = true).copy(refreshable = false, lastWrittenAt = null))
        composeRule.onNode(says("Recorded so far", exact = true)).assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_UPDATED).assertCountEquals(0)
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_REFRESH).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 上次更新、刷新、排序的选项`() {
        show(CaptureSamples.session(CaptureSamples.LIVE, live = true))
        composeRule.onNodeWithTag(TestTags.CAPTURE_UPDATED).assert(says("上次更新 11:59:42", exact = true))
        composeRule.onNodeWithTag(TestTags.CAPTURE_REFRESH).assert(says("刷新", exact = true))
        scrollTo(hasTestTag(TestTags.SESSION_SORT)).assert(says("排序：流量", exact = true)).performClick()
        for ((sort, label) in listOf("TRAFFIC" to "流量", "NAME" to "名称", "CONNECTIONS" to "连接数")) {
            composeRule.onNodeWithTag(TestTags.SESSION_SORT_OPTION + sort).assert(says(label, exact = true))
        }
    }

    // ---------------------------------------------------------------- 全部应用，除了选中的

    @Test
    fun `除了几个应用的那一次 - 概况里写明是全部应用里去掉了几个，下一项写没有抓的是谁`() {
        show(CaptureSamples.session(excluded = CaptureSamples.FOUR_EXCLUDED))
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        assertEquals(
            listOf("Apps captured", "All apps except the ones left out"),
            composeRule.onNode(says("Apps captured", exact = true) and inOverview).spokenTexts(),
        )
        // 按名称排，最多三个，后面写还有几个；已经卸载的写包名。
        assertEquals(
            listOf("Apps not captured", "com.example.old, Suite Calendar, Suite Mail and 1 more"),
            composeRule.onNode(says("Apps not captured", exact = true) and inOverview).spokenTexts(),
        )
        val scopeTop = composeRule.onNode(says("Apps captured", exact = true) and inOverview).fetchSemanticsNode().boundsInRoot.top
        val excludedTop = composeRule.onNode(says("Apps not captured", exact = true) and inOverview).fetchSemanticsNode().boundsInRoot.top
        assertTrue("没有抓的应用紧接在范围下面", excludedTop > scopeTop)
    }

    @Test
    fun `别的范围 - 没有没有抓的应用那一项`() {
        show()
        composeRule.onAllNodes(says("Apps not captured", exact = true)).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 除了几个应用的那一次`() {
        show(CaptureSamples.session(excluded = setOf(CaptureSamples.SUITE_MAIL, CaptureSamples.OLD)))
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        assertEquals(
            listOf("抓了哪些应用", "全部应用，除了不抓的"),
            composeRule.onNode(says("抓了哪些应用", exact = true) and inOverview).spokenTexts(),
        )
        assertEquals(
            listOf("这次没有抓的应用", "com.example.old、Suite Mail"),
            composeRule.onNode(says("这次没有抓的应用", exact = true) and inOverview).spokenTexts(),
        )
    }

    // ---------------------------------------------------------------- 浏览器

    @Test
    fun `浏览器那一组 - 展开以后在去详情页的入口下面、域名上面多一句说明；别的应用没有`() {
        show(
            CaptureSamples.session(browsers = setOf(CaptureSamples.CHAT)),
            initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT, CaptureSamples.MAPS)),
        )
        scrollTo(hasTestTag(TestTags.SESSION_BROWSER_NOTE))
            .assertIsDisplayed()
            .assert(says("Some apps use the browser to show web pages. Those connections are recorded here.", exact = true))
        composeRule.onAllNodesWithTag(TestTags.SESSION_BROWSER_NOTE).assertCountEquals(1)
        val index = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        val note = index("browser-note:${CaptureSamples.CHAT}")
        assertEquals(index("open:${CaptureSamples.CHAT}") + 1, note)
        // 它下面才是连过的域名。
        val lines = listOf("example.com", "cdn.example.org").map { index("line:" + SessionExpansion.lineKey(CaptureSamples.CHAT, it)) }
        assertEquals(note + 1, lines.min())
        // 地图也展开着，它不是浏览器。
        assertEquals(-1, index("browser-note:${CaptureSamples.MAPS}"))
    }

    @Test
    fun `浏览器那一组 - 收着的时候没有那句说明；不是浏览器的展开了也没有`() {
        show(CaptureSamples.session(browsers = setOf(CaptureSamples.CHAT)))
        nowhere(hasTestTag(TestTags.SESSION_BROWSER_NOTE))
    }

    @Test
    fun `没有一个应用是浏览器 - 展开哪个都没有那句说明`() {
        show(initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT, CaptureSamples.MAPS, CaptureSamples.OLD, SessionExpansion.UNKNOWN_APP)))
        nowhere(hasTestTag(TestTags.SESSION_BROWSER_NOTE))
        nowhere(says("use the browser"))
    }

    @Test
    fun `打开时指定的应用前面有展开着的浏览器 - 浏览器的说明也算一项，那一行还是在顶栏下面`() {
        // 地图按流量排在聊天前面，展开着，又是浏览器: 它下面多一块说明。算滚到哪里时少算这一块的话，聊天那一行会差一项。
        show(
            CaptureSamples.session(browsers = setOf(CaptureSamples.MAPS)),
            initial = SessionExpansion(apps = setOf(CaptureSamples.MAPS, CaptureSamples.CHAT), focus = CaptureSamples.CHAT),
        )
        composeRule.waitForIdle()
        val row = composeRule.onNode(app("Example Chat"))
        row.assertIsDisplayed()
        val gap = row.fetchSemanticsNode().boundsInRoot.top - topBarBottom()
        assertTrue("离顶栏 $gap 像素", gap >= 0f && gap <= with(composeRule.density) { 16.dp.toPx() })
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 浏览器那一组的说明`() {
        show(CaptureSamples.session(browsers = setOf(CaptureSamples.CHAT)), initial = SessionExpansion(apps = setOf(CaptureSamples.CHAT)))
        scrollTo(hasTestTag(TestTags.SESSION_BROWSER_NOTE)).assert(says("有些应用用浏览器显示网页，它们的连接会记在这里。", exact = true))
    }
}
