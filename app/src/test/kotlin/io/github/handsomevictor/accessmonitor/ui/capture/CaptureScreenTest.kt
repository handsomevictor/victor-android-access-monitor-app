package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 抓包页: 没有抓包时和原来一样只有一段说明；有抓包时下面多一个列表。状态是直接给的，不经过数据库。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class CaptureScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = CaptureActions(onOpenSession = { events += "open:$it" })
    private val zone = TimeZone.getDefault()

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(state: CaptureUiState) {
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CaptureScreen(state = state, actions = actions) } }
    }

    private fun rows() = composeRule.onAllNodesWithTag(TestTags.CAPTURE_SESSION)

    private fun row(title: String) = composeRule.onNode(says(title, exact = true) and hasClickAction())

    @Test
    fun `一次都没抓过 - 只有原来那段说明，没有列表`() {
        show(CaptureUiState(loading = false))
        composeRule.onNode(says("Capture isn't ready yet") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("It will show which servers each app connects to. It arrives in a later version.").assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_LIST).assertCountEquals(0)
        composeRule.onAllNodes(says("Earlier captures")).assertCountEquals(0)
        rows().assertCountEquals(0)
    }

    @Test
    fun `数据库的结果还没到 - 先画成一次都没抓过的样子`() {
        show(CaptureUiState())
        composeRule.onNode(says("Capture isn't ready yet") and isHeading()).assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.CAPTURE_LIST).assertCountEquals(0)
    }

    @Test
    fun `有抓包 - 那段说明还在，下面是以前的抓包，新的在前`() {
        show(CaptureSamples.history())
        composeRule.onNode(says("Capture isn't ready yet") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("It will show which servers each app connects to. It arrives in a later version.").assertIsDisplayed()
        composeRule.onNode(says("Earlier captures", exact = true) and isHeading()).assertIsDisplayed()

        val list = composeRule.onNodeWithTag(TestTags.CAPTURE_LIST)
        val titles = listOf("Today at 10:00 AM", "Yesterday at 9:00 AM", "Jun 6 at 12:00 PM")
        for (title in titles) {
            list.performScrollToNode(says(title, exact = true))
            row(title).assertIsDisplayed()
        }
        rows().assertCountEquals(3)
        // 从上到下是新的在前。
        val tops = titles.map { row(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
    }

    @Test
    fun `每一行读成一句 - 什么时候、多久、抓了谁、记到了什么、多少流量`() {
        show(CaptureSamples.history())
        assertEquals(
            listOf("Today at 10:00 AM", "Lasted 30 min · Scope: all apps\n3 apps made connections · 7 domain names · 3 addresses without a domain name\nData: 18 MB"),
            spoken(row("Today at 10:00 AM").fetchSemanticsNode().config),
        )
        // 没有结束时间的: 写没有正常结束，不写成正在进行。
        assertEquals(
            listOf("Yesterday at 9:00 AM", "Didn't end normally · Scope: 2 selected apps\n1 app made connections · 2 domain names · 1 address without a domain name\nData: 213 KB"),
            spoken(row("Yesterday at 9:00 AM").fetchSemanticsNode().config),
        )
        // 一条连接都没有记到的: 不写 0 个应用、0 B。
        composeRule.onNodeWithTag(TestTags.CAPTURE_LIST).performScrollToNode(says("Jun 6 at 12:00 PM"))
        assertEquals(
            listOf("Jun 6 at 12:00 PM", "Lasted 5 min · Scope: all apps\nNo connections recorded"),
            spoken(row("Jun 6 at 12:00 PM").fetchSemanticsNode().config),
        )
    }

    @Test
    fun `列表下面写明记录会按设置里的保留期自动删除 - 设置项的名字和设置页上的一样`() {
        show(CaptureSamples.history())
        val note = "Capture records are deleted automatically. A whole capture is removed once it ended longer ago than the period chosen in Settings → Keep history for."
        val list = composeRule.onNodeWithTag(TestTags.CAPTURE_LIST)
        list.performScrollToNode(says(note, exact = true))
        composeRule.onNode(says(note, exact = true)).assertIsDisplayed()
        // 排在最后一次抓包的下面。
        val index = { key: String -> list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) }
        assertTrue(index("session:${CaptureSamples.EMPTY}") < index("retention"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.getString(R.string.settings_retention) in note)
    }

    @Test
    fun `点一行 - 去看那一次的结果`() {
        show(CaptureSamples.history())
        row("Yesterday at 9:00 AM").performClick()
        row("Today at 10:00 AM").performClick()
        assertEquals(listOf("open:${CaptureSamples.UNFINISHED}", "open:${CaptureSamples.RECENT}"), events)
    }

    @Test
    fun `每一行都够高，手指点得到`() {
        show(CaptureSamples.history())
        row("Today at 10:00 AM").assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 标题和每一行`() {
        show(CaptureSamples.history())
        composeRule.onNode(says("抓包还没做好") and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("以前的抓包", exact = true) and isHeading()).assertIsDisplayed()
        assertEquals(
            listOf("今天 10:00", "持续 30 分钟 · 范围：全部应用\n3 个应用有连接 · 7 个域名 · 3 个不知道域名的地址\n流量：18 MB"),
            spoken(row("今天 10:00").fetchSemanticsNode().config),
        )
        assertEquals(
            listOf("昨天 09:00", "没有正常结束 · 范围：选中的 2 个应用\n1 个应用有连接 · 2 个域名 · 1 个不知道域名的地址\n流量：213 KB"),
            spoken(row("昨天 09:00").fetchSemanticsNode().config),
        )
        val note = "抓包记录会自动删除：一次抓包结束以后，过了“设置 → 历史记录保留多久”里选的时间，整次的记录一起删掉。"
        composeRule.onNodeWithTag(TestTags.CAPTURE_LIST).performScrollToNode(says(note, exact = true))
        composeRule.onNode(says(note, exact = true)).assertIsDisplayed()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.getString(R.string.settings_retention) in note)
    }
}
