package io.github.handsomevictor.accessmonitor.ui.overview

import androidx.compose.ui.test.hasTestTag
import org.junit.Assert.assertTrue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.overview.TrafficRange
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 总览页: 显示什么，点了以后通知谁。状态是直接给的，不经过数据库。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class OverviewScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = OverviewActions(
        onRefresh = { events += "refresh" },
        onSettings = { events += "settings" },
        onOpenApp = { events += "open:$it" },
        onToggleAlerts = { events += "toggle" },
        onToggleNoted = { events += "noted" },
        onShowAccessed = { events += "accessed:$it" },
        onSelectRange = { events += "range:$it" },
        onOpenFeed = { events += "feed" },
        onSetUp = { events += "setup:$it" },
    )
    private val zone = TimeZone.getDefault()

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(state: OverviewUiState) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                OverviewScreen(state = state, actions = actions, notice = { Text("update notice") })
            }
        }
    }

    private fun list() = composeRule.onNodeWithTag(TestTags.OVERVIEW_LIST)

    /** 把符合 [matcher] 的那一项滚到屏幕上。 */
    private fun scrollTo(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        list().performScrollToNode(matcher)
        return composeRule.onNode(matcher)
    }

    private fun scrollToText(text: String) = scrollTo(hasText(text, substring = true))

    private fun heading(text: String) = hasText(text) and isHeading()

    // 英文里时间的"AM"前面是一个窄空格。
    private fun String.plain() = replace('\u202f', ' ')

    private fun SemanticsNodeInteraction.textsOf(): List<String> =
        fetchSemanticsNode().config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text.plain() }

    private val cardTitles = listOf("Needs attention", "Sensitive access in the last 24 hours", "Top 5 by background data", "Recent changes")

    // ---- 状态 ----

    @Test
    fun `最上面 - 监控着多少个应用、上次什么时候检查的；横幅的位置在内容上面`() {
        show(OverviewSamples.state())
        composeRule.onNode(heading("Watching 128 apps")).assertIsDisplayed()
        assertEquals(listOf("Last checked: today at 11:48 AM"), composeRule.onNode(hasText("Last checked", substring = true)).textsOf())
        composeRule.onNodeWithText("update notice").assertIsDisplayed()
        // 不缺授权、都读得到时，不说缺什么。
        composeRule.onNode(hasText("missing", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("Can't read", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `上次检查 - 昨天的写昨天，再早的写日期和时间；只有一个应用时用单数`() {
        show(OverviewSamples.state(appCount = 1, lastRefresh = OverviewSamples.NOW - 26 * 3_600_000L, lastRefreshDay = OverviewSamples.TODAY - 1))
        composeRule.onNode(heading("Watching 1 app")).assertIsDisplayed()
        assertEquals(listOf("Last checked: yesterday at 10:00 AM"), composeRule.onNode(hasText("Last checked", substring = true)).textsOf())
    }

    @Test
    fun `上次检查 - 这一周里的写星期几`() {
        show(OverviewSamples.state(lastRefresh = OverviewSamples.NOW - 5 * 24 * 3_600_000L, lastRefreshDay = OverviewSamples.TODAY - 5))
        assertEquals(listOf("Last checked: Wednesday at 12:00 PM"), composeRule.onNode(hasText("Last checked", substring = true)).textsOf())
    }

    @Test
    fun `上次检查 - 一周以前的写日期，今年的不带年份`() {
        show(OverviewSamples.state(lastRefresh = OverviewSamples.NOW - 20 * 24 * 3_600_000L, lastRefreshDay = OverviewSamples.TODAY - 20))
        assertEquals(listOf("Last checked: May 26 at 12:00 PM"), composeRule.onNode(hasText("Last checked", substring = true)).textsOf())
    }

    @Test
    fun `四张卡片都在，标题读成标题`() {
        show(OverviewSamples.state())
        for (title in cardTitles) scrollTo(heading(title)).assertIsDisplayed()
    }

    @Test
    fun `右上角的设置 - 点了通知出去`() {
        show(OverviewSamples.state())
        composeRule.onNodeWithContentDescription("Settings").performClick()
        assertEquals(listOf("settings"), events)
    }

    @Test
    fun `刷新失败 - 说出来，带重试`() {
        show(OverviewSamples.state(refreshFailed = true))
        composeRule.onNodeWithText("Couldn't refresh.").assertIsDisplayed()
        composeRule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("refresh"), events)
    }

    // ---- 需要关注 ----

    @Test
    fun `需要关注 - 每条有应用名、规则的标题和严重程度的文字；点了去那个应用的详情`() {
        show(OverviewSamples.state())
        val first = composeRule.onNode(hasText("Example Chat") and hasText("Its signature changed") and hasClickAction())
        first.assertIsDisplayed()
        assertEquals(listOf("Example Chat", "Its signature changed", "High"), first.textsOf())
        first.performClick()
        scrollToText("Not opened for a week, yet uploads in the background almost daily").performClick()
        assertEquals(listOf("open:com.example.chat", "open:com.example.service"), events)
        // 界面上不出现规则的编号。
        composeRule.onNode(hasText("R04", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `需要关注 - 多于 5 条时只显示 5 条，带展开全部；点了通知出去`() {
        show(OverviewSamples.state())
        scrollToText("Show all 7 alerts").assertIsDisplayed()
        composeRule.onNode(hasText("Can display over other apps")).assertDoesNotExist()
        composeRule.onNode(hasText("Can see how you use other apps")).assertDoesNotExist()
        composeRule.onNodeWithText("Show all 7 alerts").performClick()
        assertEquals(listOf("toggle"), events)
    }

    @Test
    fun `需要关注 - 展开以后全部都在，按钮变成收起`() {
        show(OverviewSamples.state(alerts = OverviewSamples.alerts, alertsExpanded = true))
        scrollToText("Can display over other apps").assertIsDisplayed()
        scrollTo(hasText("Can see how you use other apps") and hasText("Medium")).assertIsDisplayed()
        composeRule.onNodeWithText("Show all 7 alerts").assertDoesNotExist()
        scrollToText("Show fewer").performClick()
        assertEquals(listOf("toggle"), events)
    }

    // ---- 其他（知道就行）----

    @Test
    fun `低和信息的提示另成一组 - 默认收着，只写有几条；点了通知出去`() {
        show(OverviewSamples.state())
        val header = scrollTo(hasTestTag(TestTags.OVERVIEW_NOTED))
        header.assertIsDisplayed()
        assertEquals(listOf("Also noted (good to know) · 2"), header.textsOf())
        header.assert(hasStateDescription("Collapsed"))
        // 收着的时候，这两条不在页面上。
        composeRule.onNode(hasText("Can see the list of installed apps")).assertDoesNotExist()
        composeRule.onNode(hasText("Not installed from an app store")).assertDoesNotExist()
        // "需要关注"里数的只有高和中的那几条。
        composeRule.onNodeWithText("Show all 7 alerts").assertIsDisplayed()
        header.performClick()
        assertEquals(listOf("noted"), events)
    }

    @Test
    fun `低和信息的那一组展开以后 - 每条照样有应用名、是什么事、级别，点了去详情；排在需要关注的下面`() {
        show(OverviewSamples.state(notedExpanded = true))
        scrollTo(hasTestTag(TestTags.OVERVIEW_NOTED)).assert(hasStateDescription("Expanded"))
        val low = scrollTo(hasText("Example Weather") and hasText("Can see the list of installed apps") and hasClickAction())
        assertEquals(listOf("Example Weather", "Can see the list of installed apps", "Low"), low.textsOf())
        low.performClick()
        scrollTo(hasText("Not installed from an app store") and hasText("Info")).assertIsDisplayed()
        assertEquals(listOf("open:com.example.weather"), events)
        // 这一组在"展开全部"的下面、"这些级别是什么意思"的上面。
        scrollTo(hasTestTag(TestTags.OVERVIEW_NOTED))
        val more = composeRule.onNodeWithText("Show all 7 alerts").fetchSemanticsNode().positionInRoot.y
        val noted = composeRule.onNodeWithTag(TestTags.OVERVIEW_NOTED).fetchSemanticsNode().positionInRoot.y
        assertTrue(more < noted)
    }

    @Test
    fun `只有低和信息的提示时 - 上面照样说没有需要关注的事，下面是收着的那一组`() {
        show(OverviewSamples.state(alerts = emptyList(), alertCount = 0))
        composeRule.onNodeWithText("Nothing needs your attention right now.").assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.OVERVIEW_ALERT).assertCountEquals(0)
        scrollTo(hasTestTag(TestTags.OVERVIEW_NOTED)).assertIsDisplayed()
        // 有提示（哪怕只是低的），就有级别要解释。
        scrollTo(hasTestTag(TestTags.OVERVIEW_LEVELS)).assertIsDisplayed()
    }

    @Test
    fun `没有低和信息的提示时 - 没有那一组`() {
        show(OverviewSamples.state(noted = emptyList()))
        scrollTo(hasTestTag(TestTags.OVERVIEW_LEVELS))
        composeRule.onNodeWithTag(TestTags.OVERVIEW_NOTED).assertDoesNotExist()
    }

    @Test
    fun `需要关注 - 不多于 5 条时没有展开的按钮`() {
        show(OverviewSamples.state(alerts = OverviewSamples.alerts.take(5), alertCount = 5))
        composeRule.onAllNodesWithTag(TestTags.OVERVIEW_ALERT).assertCountEquals(5)
        scrollTo(heading("Sensitive access in the last 24 hours"))
        composeRule.onNode(hasText("Show all", substring = true)).assertDoesNotExist()
        composeRule.onNodeWithText("Show fewer").assertDoesNotExist()
    }

    @Test
    fun `需要关注 - 卡片最下面有一行这些级别是什么意思，平时收着；点开是四个级别各一句，重的在前`() {
        show(OverviewSamples.state(alerts = OverviewSamples.alerts.take(5), alertCount = 5))
        val notes = listOf(
            "High: worth a look now",
            "Medium: a powerful ability, check you meant to allow it",
            "Low: good to know",
            "Info: just a fact",
        )
        scrollTo(hasTestTag(TestTags.OVERVIEW_LEVELS))
        val row = composeRule.onNode(hasText("What the levels mean") and hasClickAction())
        row.assertIsDisplayed()
        for (note in notes) composeRule.onNodeWithText(note).assertDoesNotExist()
        row.performClick()
        val tops = notes.map { scrollToText(it).fetchSemanticsNode().positionInRoot.y }
        // 滚动会改变位置，所以再量一次: 这时四句都在屏幕上。
        val settled = notes.map { composeRule.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.size, settled.toSet().size)
        assertEquals(settled.sorted(), settled)
        scrollToText("What the levels mean").performClick()
        for (note in notes) composeRule.onNodeWithText(note).assertDoesNotExist()
        // 点它不算点了哪一条提示，也不算展开全部。
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `需要关注 - 多于 5 条时，级别的说明排在展开全部的下面`() {
        show(OverviewSamples.state())
        scrollTo(hasTestTag(TestTags.OVERVIEW_LEVELS))
        val more = composeRule.onNodeWithText("Show all 7 alerts").fetchSemanticsNode().positionInRoot.y
        val levels = composeRule.onNodeWithText("What the levels mean").fetchSemanticsNode().positionInRoot.y
        assertTrue(more < levels)
    }

    @Test
    fun `需要关注 - 没有提示、都读得到时说一句让人放心的话`() {
        show(OverviewSamples.allClear)
        composeRule.onNodeWithText("Nothing needs your attention right now.").assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.OVERVIEW_ALERT).assertCountEquals(0)
        // 一条提示都没有时，没有级别可解释。
        composeRule.onNodeWithTag(TestTags.OVERVIEW_LEVELS).assertDoesNotExist()
    }

    @Test
    fun `需要关注 - 没有提示但有数据读不到时，不说得那么满`() {
        show(OverviewSamples.state(alerts = emptyList(), alertCount = 0, noted = emptyList(), accessUnreadable = Reading.Reason.NOT_GRANTED))
        composeRule.onNodeWithText("Nothing needs your attention right now.").assertDoesNotExist()
        composeRule.onNode(hasText("Some data can't be read, so alerts that rely on it can't appear.", substring = true)).assertIsDisplayed()
    }

    @Test
    fun `读不到应用列表、一个应用都没有时 - 不写 0 个，不说没有需要关注的事`() {
        show(OverviewSamples.state(alerts = emptyList(), alertCount = 0, noted = emptyList(), appCount = 0, appsUnreadable = Reading.Reason.FAILED, changes = emptyList()))
        composeRule.onNode(hasText("Watching", substring = true)).assertDoesNotExist()
        composeRule.onNode(heading("Couldn't read the app list this time")).assertIsDisplayed()
        // 从没读成过: 没有"上次检查"可说。
        composeRule.onNode(hasText("Showing results from the last check", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("Last checked", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("there is no telling yet whether anything needs attention", substring = true)).assertIsDisplayed()
        composeRule.onNode(hasText("Nothing needs your attention", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `这次没读到应用列表 - 只说一处 - 标题、上次检查的时间、一个重试；不再另写监控着几个、上次检查、刷新失败`() {
        show(
            OverviewSamples.state(
                appsUnreadable = Reading.Reason.FAILED,
                appsLastOk = OverviewSamples.NOW - 3 * 3_600_000L,
                refreshFailed = true,
            ),
        )
        composeRule.onNode(heading("Couldn't read the app list this time")).assertIsDisplayed()
        assertEquals(
            listOf("Showing results from the last check (today at 9:00 AM)"),
            composeRule.onNode(hasText("Showing results from the last check", substring = true)).textsOf(),
        )
        composeRule.onNode(hasText("Watching", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("Last checked", substring = true)).assertDoesNotExist()
        composeRule.onNodeWithText("Couldn't refresh.").assertDoesNotExist()
        // 重试只有一个。
        composeRule.onAllNodes(hasText("Try again")).assertCountEquals(1)
        composeRule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("refresh"), events)
        // 上次读到的提示照常列着。
        composeRule.onAllNodesWithTag(TestTags.OVERVIEW_ALERT).onFirst().assertExists()
    }

    // ---- 敏感访问 ----

    @Test
    fun `敏感访问 - 每类数据写几个应用；点了通知出去是哪一类`() {
        show(OverviewSamples.state())
        val location = scrollTo(hasText("Location") and hasText("3 apps") and hasClickAction())
        location.assertIsDisplayed()
        location.performClick()
        scrollTo(hasText("Camera") and hasText("1 app") and hasClickAction()).assertIsDisplayed()
        scrollTo(hasText("Clipboard") and hasText("4 apps") and hasClickAction()).performClick()
        assertEquals(listOf("accessed:LOCATION", "accessed:CLIPBOARD"), events)
    }

    private val accessNote = "A use isn't a problem by itself; a maps app using location counts too. Tap a row to see which apps."

    @Test
    fun `敏感访问 - 有行可列时，标题下面说一句用了不等于有问题、点一类看是谁`() {
        show(OverviewSamples.state())
        scrollToText(accessNote).assertIsDisplayed()
        // 滚动会改变位置: 滚到第一行以后再一起量。标题和这一句就在它上面，这时都还在列表里。
        scrollTo(hasText("Location") and hasText("3 apps") and hasClickAction())
        val title = composeRule.onNode(heading("Sensitive access in the last 24 hours")).fetchSemanticsNode().positionInRoot.y
        val note = composeRule.onNodeWithText(accessNote).fetchSemanticsNode().positionInRoot.y
        val row = composeRule.onNode(hasText("Location") and hasText("3 apps") and hasClickAction()).fetchSemanticsNode().positionInRoot.y
        assertTrue("$title $note $row", title < note && note < row)
    }

    @Test
    fun `敏感访问 - 没有行可列时（没有访问、没授权、读不到）不写那一句`() {
        val states = listOf(
            OverviewSamples.state(access = emptyList()),
            OverviewSamples.noGrants,
            OverviewSamples.state(accessUnreadable = Reading.Reason.UNSUPPORTED),
        )
        var state by mutableStateOf(states[0])
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { OverviewScreen(state = state, actions = OverviewActions()) }
        }
        for (next in states) {
            state = next
            composeRule.waitForIdle()
            scrollTo(heading("Sensitive access in the last 24 hours"))
            composeRule.onNode(hasText("A use isn't a problem by itself", substring = true)).assertDoesNotExist()
        }
    }

    @Test
    fun `敏感访问 - 没授权时说要哪一项授权，带去设置，不显示成 0`() {
        show(OverviewSamples.noGrants)
        scrollToText("Watchful needs the access-records permission").assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.OVERVIEW_ACCESS).assertCountEquals(0)
        composeRule.onNode(hasText("0 apps", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("no record of any app using", substring = true)).assertDoesNotExist()
        // 流量那张卡片也有一个"去设置"，在下面: 上面的这个是访问记录的。
        composeRule.onAllNodes(hasText("Set up") and hasClickAction()).onFirst().performClick()
        assertEquals(listOf("setup:ACCESS"), events)
    }

    @Test
    fun `敏感访问 - 因为别的原因读不到时说原因，没有去设置`() {
        show(OverviewSamples.state(accessUnreadable = Reading.Reason.UNSUPPORTED))
        scrollToText("Can't read recent access: not supported on this system").assertIsDisplayed()
        composeRule.onNodeWithText("Set up").assertDoesNotExist()
        composeRule.onAllNodesWithTag(TestTags.OVERVIEW_ACCESS).assertCountEquals(0)
    }

    @Test
    fun `敏感访问 - 读得到、一条都没有时说手机没有记到，不说成没有应用用过`() {
        show(OverviewSamples.state(access = emptyList()))
        scrollToText("The phone has no record of any app using your location, camera, microphone or other sensitive data in the last 24 hours.").assertIsDisplayed()
        // 手机的记录不保证齐全: 不把"没记到"说成"没用过"。
        composeRule.onNode(hasText("No app used", substring = true)).assertDoesNotExist()
    }

    // ---- 后台流量 ----

    @Test
    fun `后台流量 - 每行有名称、后台用了多少、占全部的百分之几；点了去那个应用的详情`() {
        show(OverviewSamples.state())
        val maps = scrollTo(hasText("Example Maps") and hasText("412\u00a0MB in the background · 86% of all its data") and hasClickAction())
        maps.assertIsDisplayed()
        maps.performClick()
        scrollTo(hasText("示例笔记") and hasText("18\u00a0MB in the background · 100% of all its data")).assertIsDisplayed()
        scrollTo(hasText("Example Weather") and hasText("640\u00a0KB in the background · 1% of all its data")).assertIsDisplayed()
        assertEquals(listOf("open:com.example.maps"), events)
        assertEquals(5, OverviewSamples.traffic.size)
    }

    @Test
    fun `后台流量 - 几个应用记在一起的写成一行，说明分不开，不出现 UID 这个词`() {
        show(OverviewSamples.state())
        val shared = scrollTo(hasText("Example Chat and 2 other apps") and hasClickAction())
        shared.assertIsDisplayed()
        assertEquals(
            listOf("Example Chat and 2 other apps", "120\u00a0MB in the background · 34% of all its data", "The phone counts these apps' data together, so it can't be split between them."),
            shared.textsOf(),
        )
        // 别的行没有这句话。
        assertEquals(2, scrollTo(hasText("Example Maps") and hasText("412\u00a0MB", substring = true)).textsOf().size)
        composeRule.onNode(hasText("UID", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `后台流量 - 三个时间范围，选中的那个标着；点了通知出去`() {
        show(OverviewSamples.state())
        scrollTo(heading("Top 5 by background data"))
        composeRule.onNode(hasText("7 days") and hasClickAction()).assertIsSelected()
        composeRule.onNode(hasText("24 hours") and hasClickAction()).assertIsNotSelected()
        composeRule.onNode(hasText("30 days") and hasClickAction()).performClick()
        composeRule.onNode(hasText("24 hours") and hasClickAction()).performClick()
        assertEquals(listOf("range:MONTH", "range:DAY"), events)
    }

    @Test
    fun `后台流量 - 下面写明从什么时候算起`() {
        show(OverviewSamples.state())
        assertEquals(listOf("Total since Tuesday at 12:00 AM."), scrollToText("Total since").textsOf())
    }

    private val backgroundNote = "Background: not on screen and not running with an ongoing notification. Wi-Fi and mobile data both count."

    @Test
    fun `后台流量 - 从什么时候算起的下面，说后台是什么意思、算哪些网络`() {
        show(OverviewSamples.state())
        val since = scrollToText("Total since").fetchSemanticsNode().positionInRoot.y
        val note = scrollToText(backgroundNote).assertIsDisplayed()
        assertEquals(listOf(backgroundNote), note.textsOf())
        assertTrue(since < note.fetchSemanticsNode().positionInRoot.y)
    }

    @Test
    fun `后台流量 - 读不到流量时不解释后台`() {
        show(OverviewSamples.state(trafficUnreadable = Reading.Reason.NOT_GRANTED, missingGrants = MissingGrants(usageAccess = true, accessRecords = false)))
        scrollToText("turn on usage access for Watchful").assertIsDisplayed()
        composeRule.onNode(hasText("Background: not on screen", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `后台流量 - 24 小时那一档说明流量按天记、实际从什么时候算起`() {
        show(OverviewSamples.state(range = TrafficRange.DAY, trafficSince = (OverviewSamples.TODAY - 1) * 86_400_000L))
        scrollTo(heading("Top 5 by background data"))
        composeRule.onNode(hasText("24 hours") and hasClickAction()).assertIsSelected()
        composeRule.onNode(hasText("7 days") and hasClickAction()).assertIsNotSelected()
        assertEquals(
            listOf("Data usage is recorded per day, not per hour. This is the total since yesterday at 12:00 AM, a little more than 24 hours."),
            scrollToText("recorded per day").textsOf(),
        )
    }

    @Test
    fun `后台流量 - 记录开始得比范围晚时说记录从什么时候才开始`() {
        show(OverviewSamples.state(range = TrafficRange.MONTH, trafficSince = (OverviewSamples.TODAY - 29) * 86_400_000L, trafficRecordedSince = (OverviewSamples.TODAY - 3) * 86_400_000L))
        assertEquals(
            listOf("The data-usage records only go back to Friday at 12:00 AM. This is the total since then."),
            scrollToText("records only go back").textsOf(),
        )
    }

    @Test
    fun `后台流量 - 没打开使用情况访问时说要打开它，带去设置，没有时间范围可选`() {
        show(OverviewSamples.state(trafficUnreadable = Reading.Reason.NOT_GRANTED, missingGrants = MissingGrants(usageAccess = true, accessRecords = false)))
        scrollToText("turn on usage access for Watchful").assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.OVERVIEW_TRAFFIC).assertCountEquals(0)
        composeRule.onNode(hasText("7 days") and hasClickAction()).assertDoesNotExist()
        composeRule.onNode(hasText("Total since", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("No app used data in the background", substring = true)).assertDoesNotExist()
        composeRule.onNodeWithText("Set up").performClick()
        assertEquals(listOf("setup:USAGE"), events)
    }

    @Test
    fun `后台流量 - 因为别的原因读不到时说原因`() {
        show(OverviewSamples.state(trafficUnreadable = Reading.Reason.FAILED))
        scrollToText("Can't read data usage: reading failed").assertIsDisplayed()
        composeRule.onNodeWithText("Set up").assertDoesNotExist()
    }

    @Test
    fun `后台流量 - 读得到、确实没有时才说没有，时间范围还能换`() {
        show(OverviewSamples.state(traffic = emptyList()))
        scrollToText("No app used data in the background in this period.").assertIsDisplayed()
        composeRule.onNode(hasText("30 days") and hasClickAction()).performClick()
        assertEquals(listOf("range:MONTH"), events)
    }

    // ---- 最近变化 ----

    @Test
    fun `最近变化 - 和动态页一样的一句话，右边是时间；点一条或者点查看全部都去动态页`() {
        show(OverviewSamples.state())
        val update = scrollTo(hasText("Example Maps") and hasText("Updated from 4.1 to 4.2") and hasClickAction())
        assertEquals(listOf("Example Maps", "Updated from 4.1 to 4.2", "11:00 AM"), update.textsOf())
        update.performClick()
        // 昨天的那一条右边写"昨天"。它同时对应着一条提示，带着那条提示的级别，和动态页上一样。
        val older = scrollTo(hasText("Turned on: Accessibility service") and hasClickAction())
        assertEquals(listOf("Example Chat", "Turned on: Accessibility service", "Medium", "Yesterday"), older.textsOf())
        scrollToText("See all").performClick()
        assertEquals(listOf("feed", "feed"), events)
    }

    @Test
    fun `最近变化 - 这一周里的右边写星期几`() {
        show(OverviewSamples.state(changes = listOf(OverviewSamples.oldChange)))
        val row = scrollTo(hasText("Newly granted: Read contacts") and hasClickAction())
        assertEquals("Wed", row.textsOf().last())
    }

    @Test
    fun `最近变化 - 更早的右边写日期，今年的不带年份`() {
        show(OverviewSamples.state(changes = listOf(OverviewSamples.oldChange.copy(day = OverviewSamples.TODAY - 20))))
        val row = scrollTo(hasText("Newly granted: Read contacts") and hasClickAction())
        assertEquals("May 26", row.textsOf().last())
    }

    @Test
    fun `最近变化 - 没有时说一句，没有查看全部`() {
        show(OverviewSamples.state(changes = emptyList()))
        scrollToText("No changes recorded yet.").assertIsDisplayed()
        composeRule.onNodeWithText("See all").assertDoesNotExist()
    }

    // ---- 缺授权、没检查过、还在加载 ----

    @Test
    fun `缺授权 - 最上面说缺什么、因此读不到什么；两张卡片各有自己的去设置`() {
        show(OverviewSamples.noGrants)
        composeRule.onNodeWithText("Two permissions are missing: recent access, data usage and screen time can't be read.").assertIsDisplayed()
        scrollToText("turn on usage access for Watchful")
        composeRule.onAllNodes(hasText("Set up") and hasClickAction()).assertCountEquals(2)
    }

    @Test
    fun `一次都没检查过 - 整页只说还没有检查过，带刷新，没有四张卡片`() {
        show(OverviewSamples.unchecked)
        composeRule.onNode(heading("Nothing checked yet")).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.OVERVIEW_LIST).assertDoesNotExist()
        for (title in cardTitles) composeRule.onNodeWithText(title).assertDoesNotExist()
        composeRule.onNode(hasText("Watching", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("Nothing needs your attention", substring = true)).assertDoesNotExist()
        composeRule.onNodeWithText("Refresh").performClick()
        assertEquals(listOf("refresh"), events)
        // 设置的入口和横幅还在。
        composeRule.onNodeWithContentDescription("Settings").assertIsDisplayed()
        composeRule.onNodeWithText("update notice").assertIsDisplayed()
    }

    @Test
    fun `还在加载、或者第一次检查正在进行 - 不下任何结论`() {
        show(OverviewSamples.unchecked.copy(refreshing = true))
        composeRule.onNodeWithText("Nothing checked yet").assertDoesNotExist()
        composeRule.onNodeWithTag(TestTags.OVERVIEW_LIST).assertDoesNotExist()
        composeRule.onNode(hasText("Nothing needs your attention", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `数据库的第一批结果还没到 - 不下任何结论`() {
        show(OverviewUiState())
        composeRule.onNodeWithText("Nothing checked yet").assertDoesNotExist()
        composeRule.onNodeWithTag(TestTags.OVERVIEW_LIST).assertDoesNotExist()
    }
}
