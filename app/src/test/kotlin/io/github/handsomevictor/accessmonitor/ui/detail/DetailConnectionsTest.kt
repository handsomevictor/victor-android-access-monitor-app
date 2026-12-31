package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.capture.AppConnections
import io.github.handsomevictor.accessmonitor.core.capture.CaptureViews
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureSamples
import io.github.handsomevictor.accessmonitor.ui.capture.says
import io.github.handsomevictor.accessmonitor.ui.capture.spoken
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.DAY
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.NOW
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
 * 详情页的"连接记录"分区在有抓包记录时: 列出什么、先列几条、点了以后通知谁。
 * 没有记录时的那一句说明在 AppDetailChartSectionsTest 里。状态是直接给的，不经过数据库。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class DetailConnectionsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = DetailActions(onOpenSession = { events += "session:$it" })
    private val zone = TimeZone.getDefault()

    private companion object {
        /** 顶栏下面一点的位置（像素）。 */
        const val CLEAR_OF_TOP_BAR = 400f
    }

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(connections: AppConnections = CaptureSamples.connections(), removedAt: Long? = null, initial: DetailExpansion = DetailExpansion()) {
        val state = DetailSamples.state(removedAt = removedAt).copy(connections = connections)
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { AppDetailScreen(state = state, actions = actions, initial = initial) }
        }
    }

    private val list get() = composeRule.onNodeWithTag(TestTags.DETAIL_LIST)

    /** 把列表滚到符合 [matcher] 的那一项，再返回它。太靠上（可能被顶栏盖住）的再往下挪一点。 */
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

    private fun row(name: String) = hasTestTag(TestTags.DETAIL_CONNECTION) and says(name, exact = true)

    /** 只有地址、不知道域名的那一行。 */
    private fun address(name: String) = row("$name (domain name unknown)")

    private fun indexOf(key: String): Int = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key)

    private fun SemanticsNodeInteraction.spokenTexts(): List<String> = spoken(fetchSemanticsNode().config)

    @Test
    fun `有记录 - 原来那句说明换成列表，写明来自几次抓包，先列前五条，最下面说明这不是全部连接`() {
        show()
        scrollTo(says("Connections", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo(says("Connections recorded in 2 captures, most recent first.", exact = true)).assertIsDisplayed()
        // 最近连过的在前。
        val shown = listOf("api.example.net", "198.51.100.7", "example.com", "198.51.100.8", "cdn.example.org")
        val order = shown.map { name ->
            scrollTo(if (name[0].isDigit()) address(name) else row(name)).assertIsDisplayed()
            indexOf("connection:${if (name[0].isDigit()) "a" else "h"}:$name")
        }
        assertEquals(order.sorted(), order)
        nowhere(row("login.example.org"))
        scrollTo(says("Only connections recorded during a capture are listed here, not everything this app connects to.", exact = true)).assertIsDisplayed()

        assertEquals(-1, indexOf("connections"))
        // 有记录了: 没有"还没有记录、去抓一次"的那一句，也没有那个按钮。
        nowhere(says("No connections have been recorded for this app yet"))
        nowhere(hasTestTag(TestTags.DETAIL_CONNECTIONS_GO))
        // 分区还在原来的位置: 使用时长后面、应用信息前面。
        assertTrue(indexOf("h-usage") < indexOf("h-connections"))
        assertTrue(indexOf("h-connections") < indexOf("h-info"))
    }

    @Test
    fun `每一行读成一句 - 域名，下面两行；几次连接、收发多少；最近一次、在几次抓包里见过`() {
        show(initial = DetailExpansion(connections = true))
        // 只在一次抓包里见过的: 不写见过几次，也不写是哪一次（点进去就是那一次）。
        assertEquals(
            listOf(
                "api.example.net",
                "3 connections · 300 KB sent, 150 KB received\nLast seen today at 10:29 AM",
                "api.example.net\n3 connections · 300 KB sent, 150 KB received\nLast seen today at 10:29 AM",
            ),
            scrollTo(row("api.example.net")).spokenTexts(),
        )
        // 两次抓包里都见过的合成一行: 数是加起来的，接着写见过几次。
        assertEquals(
            "24 connections · 172 KB sent, 3.4 MB received\nLast seen today at 10:25 AM · Seen in 2 captures",
            scrollTo(row("example.com")).spokenTexts()[1],
        )
        // 不知道域名的: 写在标题里，不另起一行。
        assertEquals(
            listOf(
                "198.51.100.7 (domain name unknown)",
                "7 connections · 8.1 KB sent, 12 KB received\nLast seen today at 10:29 AM · Seen in 2 captures",
                "198.51.100.7 (domain name unknown)\n7 connections · 8.1 KB sent, 12 KB received\nLast seen today at 10:29 AM · Seen in 2 captures",
            ),
            scrollTo(address("198.51.100.7")).spokenTexts(),
        )
        assertEquals(
            "1 connection · 900 B sent, 1.5 KB received\nLast seen yesterday at 9:02 AM",
            scrollTo(row("login.example.org")).spokenTexts()[1],
        )
        // 每一行的摘要最多两行；是哪次抓包不写在行里。
        for (node in composeRule.onAllNodesWithTag(TestTags.DETAIL_CONNECTION).fetchSemanticsNodes()) {
            assertEquals(2, spoken(node.config)[1].lines().size)
        }
        nowhere(says("the capture that started"))
    }

    @Test
    fun `查看全部 - 就地展开列出其余的，再点收起`() {
        show()
        val more = hasTestTag(TestTags.DETAIL_CONNECTIONS_MORE)
        scrollTo(more).assert(says("Show all 6 entries", exact = true)).assert(hasClickAction()).assertHeightIsAtLeast(48.dp)
        assertEquals("Collapsed", composeRule.onNode(more).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        composeRule.onNode(more).performClick()
        composeRule.waitForIdle()

        scrollTo(row("login.example.org")).assertIsDisplayed()
        scrollTo(more).assert(says("Show fewer", exact = true))
        assertEquals("Expanded", composeRule.onNode(more).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        composeRule.onNode(more).performClick()
        composeRule.waitForIdle()
        nowhere(row("login.example.org"))
        scrollTo(more).assert(says("Show all 6 entries", exact = true))
    }

    @Test
    fun `不到五条 - 全部列出来，没有查看全部`() {
        show(CaptureSamples.connections(CaptureSamples.MAPS))
        scrollTo(says("Connections recorded in 1 capture, most recent first.", exact = true)).assertIsDisplayed()
        scrollTo(row("tiles.example.com")).assertIsDisplayed()
        scrollTo(row("www.example.org")).assertIsDisplayed()
        assertEquals(-1, indexOf("connections-more"))
    }

    @Test
    fun `点一行 - 去看最近见到它的那次抓包`() {
        show(initial = DetailExpansion(connections = true))
        scrollTo(row("example.com")).assert(hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
        scrollTo(row("login.example.org")).performClick()
        assertEquals(listOf("session:${CaptureSamples.RECENT}", "session:${CaptureSamples.UNFINISHED}"), events)
    }

    @Test
    fun `那次抓包读不出来 - 写的内容一样，这一行不能点`() {
        show(CaptureViews.connectionsOf(CaptureSamples.CHAT, CaptureSamples.flows, sessions = emptyList()))
        val node = scrollTo(row("example.com"))
        assertEquals("24 connections · 172 KB sent, 3.4 MB received\nLast seen today at 10:25 AM · Seen in 2 captures", node.spokenTexts()[1])
        assertEquals(
            "3 connections · 300 KB sent, 150 KB received\nLast seen today at 10:29 AM",
            scrollTo(row("api.example.net")).spokenTexts()[1],
        )
        composeRule.onAllNodes(hasTestTag(TestTags.DETAIL_CONNECTION) and hasClickAction()).fetchSemanticsNodes().let { assertEquals(emptyList<Any>(), it) }
    }

    @Test
    fun `卸载了的应用 - 以前抓到的连接照常列出来`() {
        show(removedAt = NOW - DAY)
        assertTrue(indexOf("h-connections") >= 0)
        scrollTo(row("example.com")).assertIsDisplayed()
    }

    @Test
    fun `连过几百个地方 - 展开以后也只生成屏幕上看得到的那些行，滚得到最后一行`() {
        val many = CaptureViews.connectionsOf(CaptureSamples.CHAT, CaptureSamples.manyFlows(300), CaptureSamples.sessions)
        assertEquals(300, many.lines.size)
        show(many, initial = DetailExpansion(connections = true))
        list.performScrollToNode(hasTestTag(TestTags.DETAIL_CONNECTION))
        composeRule.waitForIdle()
        val composed = composeRule.onAllNodesWithTag(TestTags.DETAIL_CONNECTION).fetchSemanticsNodes().size
        assertTrue("生成了 $composed 行", composed in 1..40)
        scrollTo(row(many.lines.last().name)).assertIsDisplayed()
        scrollTo(hasTestTag(TestTags.DETAIL_CONNECTIONS_MORE)).assert(says("Show fewer", exact = true))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 说明、每一行、查看全部`() {
        show()
        scrollTo(says("连接记录", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo(says("在 2 次抓包里记到的连接，最近连过的在前。", exact = true)).assertIsDisplayed()
        assertEquals(
            "24 次连接 · 发出 172 KB，收到 3.4 MB\n最近一次：今天 10:25 · 在 2 次抓包里见过",
            scrollTo(row("example.com")).spokenTexts()[1],
        )
        assertEquals(
            "3 次连接 · 发出 300 KB，收到 150 KB\n最近一次：今天 10:29",
            scrollTo(row("api.example.net")).spokenTexts()[1],
        )
        assertEquals(
            "7 次连接 · 发出 8.1 KB，收到 12 KB\n最近一次：今天 10:29 · 在 2 次抓包里见过",
            scrollTo(row("198.51.100.7（不知道域名）")).spokenTexts()[1],
        )
        scrollTo(hasTestTag(TestTags.DETAIL_CONNECTIONS_MORE)).assert(says("查看全部 6 条", exact = true))
        scrollTo(says("这里只有抓包期间记到的连接，不是这个应用的全部连接。", exact = true)).assertIsDisplayed()
    }
}
