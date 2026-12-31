package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
    fun `没有正常结束的 - 写不知道持续了多久，不写成正在进行；只抓了选中的应用`() {
        show(CaptureSamples.session(CaptureSamples.UNFINISHED))
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        assertEquals(
            listOf("Duration", "Not known. This capture didn't end normally."),
            composeRule.onNode(says("Duration", exact = true) and inOverview).spokenTexts(),
        )
        assertEquals(listOf("Apps captured", "2 selected apps"), composeRule.onNode(says("Apps captured", exact = true) and inOverview).spokenTexts())
        assertEquals(listOf("Started", "Yesterday at 9:00 AM"), composeRule.onNode(says("Started", exact = true) and inOverview).spokenTexts())
    }

    @Test
    fun `一条连接都没有记到 - 写明没有，下面的说明还在，没有应用`() {
        show(CaptureSamples.session(CaptureSamples.EMPTY))
        val inOverview = hasAnyAncestor(hasTestTag(TestTags.SESSION_OVERVIEW))
        assertEquals(
            listOf("What was recorded", "No connections were recorded in this capture."),
            composeRule.onNode(says("What was recorded", exact = true) and inOverview).spokenTexts(),
        )
        // 流量那一项只会是三个零: 不放。
        composeRule.onAllNodes(says("Data", exact = true) and inOverview).assertCountEquals(0)
        composeRule.onAllNodesWithTag(TestTags.SESSION_APP).assertCountEquals(0)
        composeRule.onAllNodes(says("By app", exact = true)).assertCountEquals(0)
        scrollTo(says("What a capture can and can't see", exact = true) and isHeading()).assertIsDisplayed()
    }

    @Test
    fun `库里没有这一次 - 写明找不到，没有删除按钮；还在读时不这么写`() {
        show(SessionUiState(sessionId = 9, loading = false))
        composeRule.onNode(says("This capture's record can't be found. It may have been deleted.", exact = true)).assertIsDisplayed()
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
        val expected = listOf(
            listOf("Example Maps", "2 domain names · 9.1 MB"),
            listOf("Example Chat", "3 domain names · 2 addresses without a domain name · 8.9 MB"),
            listOf("com.example.old", "1 domain name · 1.2 KB"),
            listOf("App not identified", "1 domain name · 1 address without a domain name · 5.2 KB"),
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
                "cdn.example.org",
                "2 connections · 10 KB sent, 5.0 MB received\nToday at 10:05 AM to 10:06 AM\nDomain name seen when the connection was set up",
                "cdn.example.org\n2 connections · 10 KB sent, 5.0 MB received\nToday at 10:05 AM to 10:06 AM\nDomain name seen when the connection was set up",
            ),
            scrollTo(line("cdn.example.org")).spokenTexts(),
        )
        // 同一个域名的三个地址和端口合成一行: 次数和字节数是加起来的，时间从最早到最晚。
        assertEquals(
            "20 connections · 162 KB sent, 3.2 MB received\nToday at 10:01 AM to 10:25 AM\nDomain name seen when the connection was set up",
            scrollTo(line("example.com")).spokenTexts()[1],
        )
        assertEquals(
            "3 connections · 300 KB sent, 150 KB received\nToday at 10:01 AM to 10:29 AM\nDomain name inferred from name lookups during the capture",
            scrollTo(line("api.example.net")).spokenTexts()[1],
        )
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
        scrollTo(says("No domain name could be seen for these connections.")).assert(says("encrypted DNS (such as Private DNS)"))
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
    fun `应用列表里没有的应用 - 写包名，照样能展开、能去详情页`() {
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
        composeRule.onNode(says("Your other captures aren't touched, and neither is the rest of Watchful's data.", exact = true) and inDialog).assertIsDisplayed()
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
            "It can see which address and port each app connects to",
            "It can't see what is sent inside encrypted connections.",
            "When the phone uses encrypted DNS, such as Private DNS, many connections show only an address and no domain name.",
            "Privileged system components can bypass a capture, so their connections don't appear here.",
        )
        for (sentence in sentences) scrollTo(says(sentence)).assertIsDisplayed()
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
        assertEquals(listOf("Example Chat", "3 个域名 · 2 个不知道域名的地址 · 8.9 MB"), scrollTo(app("Example Chat")).spokenTexts())
        assertEquals("已展开", scrollTo(app("Example Chat")).stateText())
        scrollTo(says("查看这个应用的详情", exact = true) and hasClickAction()).assertIsDisplayed()
        assertEquals(
            "20 次连接 · 发出 162 KB，收到 3.2 MB\n今天 10:01 到 10:25\n域名是从连接握手里看到的",
            scrollTo(line("example.com")).spokenTexts()[1],
        )
        scrollTo(hasTestTag(TestTags.SESSION_ENDPOINT) and says("192.0.2.10，端口 80（TCP）\n1 次连接 · 发出 2.0 KB，收到 30 KB\n今天 10:03", exact = true)).assertIsDisplayed()
        assertEquals(
            "3 次连接 · 发出 300 KB，收到 150 KB\n今天 10:01 到 10:29\n域名是从抓包期间的域名查询推断的",
            scrollTo(line("api.example.net")).spokenTexts()[1],
        )
        scrollTo(says("只有地址，不知道域名", exact = true)).assertIsDisplayed()
        scrollTo(says("抓包看得到什么，看不到什么", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo(says("看不到加密连接里传的内容。", exact = true)).assertIsDisplayed()

        composeRule.onNodeWithContentDescription("删除这次抓包的记录").performClick()
        composeRule.waitForIdle()
        val inDialog = hasAnyAncestor(isDialog())
        composeRule.onNode(says("删除这次抓包的记录？", exact = true) and inDialog).assertIsDisplayed()
        composeRule.onNode(says("这会删掉 今天 10:00 开始的这次抓包记到的全部连接。删了就找不回来。", exact = true) and inDialog).assertIsDisplayed()
        composeRule.onNode(says("不会动别的抓包记录，也不会动访问监控的其他数据。", exact = true) and inDialog).assertIsDisplayed()
        composeRule.onNode(says("删除", exact = true) and hasClickAction() and inDialog).assertIsDisplayed()
    }
}
