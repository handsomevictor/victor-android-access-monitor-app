package io.github.handsomevictor.accessmonitor.ui.feed

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.feed.FeedKind
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.ui.TestTags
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

/** 动态页: 显示什么，点了以后通知谁。状态是直接给的，不经过数据库。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class FeedScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = FeedActions(
        onToggleKind = { events += "kind:$it" },
        onSelectApp = { events += "app:$it" },
        onClearFilters = { events += "clear" },
        onRefresh = { events += "refresh" },
        onOpenApp = { events += "open:$it" },
    )
    private val zone = TimeZone.getDefault()

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(state: FeedUiState) {
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { FeedScreen(state = state, actions = actions) } }
    }

    private fun chip(label: String) = composeRule.onNode(hasText(label) and hasClickAction())

    private fun list() = composeRule.onNodeWithTag(TestTags.FEED_LIST)

    /** 把写着 [sentence] 的那一行滚到屏幕上。一行是一个节点，上面有名称、句子和时间。 */
    private fun scrollTo(sentence: String) = list().performScrollToNode(hasText(sentence, substring = true))

    @Test
    fun `按天分组 - 今天、昨天、再早的写日期；每一行有名称、一句话和时间`() {
        show(FeedSamples.state())
        composeRule.onNode(hasText("Today") and isHeading()).assertIsDisplayed()
        // 一行读成一句: 名称、发生了什么、时间。
        val row = composeRule.onNode(hasText("Example Maps") and hasText("Updated from 4.1 to 4.2") and hasClickAction())
        row.assertIsDisplayed()
        assertEquals(listOf("Example Maps", "Updated from 4.1 to 4.2", "11:00 AM"), row.textsOf().map { it.replace('\u202f', ' ') })

        list().performScrollToNode(hasText("Yesterday") and isHeading())
        composeRule.onNode(hasText("Yesterday") and isHeading()).assertIsDisplayed()
        // 今年的不带年份。
        list().performScrollToNode(hasText("Wednesday, June 10") and isHeading())
        composeRule.onNode(hasText("Wednesday, June 10") and isHeading()).assertIsDisplayed()
    }

    @Test
    fun `每一种变化都有一句话`() {
        show(FeedSamples.state())
        val sentences = listOf(
            "Newly installed (version 2.0.1)",
            "Uninstalled",
            "Updated from 4.1 to 4.2",
            "Updated from 4.1 (409) to 4.1 (410)",
            "Updated or reinstalled, still version 4.1",
            // 六项里写四项的名称，写不下的两项合成"其他权限"；原始的权限名不出现。
            "New permission, already granted: Location in the background · Find Bluetooth devices · " +
                "Keep running with an ongoing notification · Network access · Other permissions (2)",
            "New permission requested, not granted yet: Camera",
            "Newly granted: Read contacts",
            "No longer granted: Microphone",
            "No longer requested: Read shared storage",
            "Android reclassified this permission (whether the app has it didn't change): Phone state and identity",
            "Turned on: Accessibility service",
            "Turned off: Device admin",
            // 签名的几种变化只说发生了什么，不写摘要。
            "Signature replaced. The new version may not come from the same developer.",
            "Part of the signature changed; the old and new ones still have a part in common",
            "Signature recorded for the first time, to compare against later",
            "The signature couldn't be read this time (this doesn't mean it changed)",
            "First background access on record: Location",
            "Renamed from “Example Map” to “Example Maps”\nNo longer has a home-screen icon (the app is still installed)",
            // 安装来源写的是那个商店的名称。
            "Install source changed to Example Store\nOther app details changed (current values are on the app's page)",
            "Now has a home-screen icon\nThe system no longer records where it was installed from",
        )
        for (sentence in sentences) {
            scrollTo(sentence)
            // 同一句话可以出现在两行里（例子里换签名的有两条），所以只要求至少有一行。
            composeRule.onAllNodes(hasText(sentence) and hasClickAction()).onFirst().assertIsDisplayed()
        }
    }

    @Test
    fun `换了签名的那一条标着严重程度，带文字，不只是颜色；别的不标`() {
        show(FeedSamples.state(days = listOf(FeedSamples.today)))
        composeRule.onNode(hasText("Signature replaced", substring = true) and hasText("High")).assertIsDisplayed()
        composeRule.onNode(hasText("Updated from 4.1 to 4.2") and hasText("High")).assertDoesNotExist()
    }

    @Test
    fun `已经卸载的应用 - 更早的记录标着已卸载；卸载那一条本身不重复标`() {
        show(FeedSamples.state(days = listOf(FeedSamples.yesterday, FeedSamples.earlier)))
        // 卸载那一条: 句子就是"Uninstalled"，只出现一次。
        val removal = composeRule.onNode(hasText("Example Old") and hasText("Uninstalled") and hasClickAction() and hasText("9:00 AM".narrow()))
        removal.assertIsDisplayed()
        assertEquals(1, removal.textsOf().count { it == "Uninstalled" })
        // 它更早的一条: 句子之外还有一个"Uninstalled"的标签。
        scrollTo("Newly granted: Read contacts")
        val earlier = composeRule.onNode(hasText("Example Old") and hasText("Newly granted: Read contacts"))
        assertEquals(1, earlier.textsOf().count { it == "Uninstalled" })
        // 还装着的应用没有这个标签。
        composeRule.onNode(hasText("Example Chat") and hasText("Turned on: Accessibility service") and hasText("Uninstalled")).assertDoesNotExist()
    }

    private fun String.narrow() = replace(' ', '\u202f')

    /** 一行里的每一段文字，按读的顺序。 */
    private fun SemanticsNodeInteraction.textsOf(): List<String> =
        fetchSemanticsNode().config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }

    @Test
    fun `点一条 - 打开那个应用的详情；已卸载的也能点`() {
        show(FeedSamples.state(days = listOf(FeedSamples.yesterday)))
        composeRule.onNode(hasText("Turned on: Accessibility service")).performClick()
        composeRule.onNode(hasText("Example Old") and hasClickAction()).performClick()
        assertEquals(listOf("open:com.example.chat", "open:com.example.old"), events)
    }

    @Test
    fun `类型筛选 - 每类一个标签，点了通知出去；选中的带勾`() {
        show(FeedSamples.state(kinds = setOf(FeedKind.PERMISSION)))
        chip("Permissions").assertIsSelected()
        // 标签那一排比屏幕宽，要横着滑: 点之前先滑到它。
        chip("Permissions").performScrollTo().performClick()
        chip("Updates").performScrollTo().performClick()
        chip("Signature").performScrollTo().performClick()
        assertEquals(listOf("kind:PERMISSION", "kind:UPDATE", "kind:SIGNATURE"), events)
        for (label in listOf("All apps", "Installs & removals", "Updates", "Permissions", "Signature", "Background access", "App info")) {
            chip(label).assertExists()
        }
    }

    @Test
    fun `筛选起作用 - 只给了权限类的行时，别的行不在`() {
        val permissionsOnly = FeedSamples.days.map { day -> day.copy(rows = day.rows.filter { it.change.kind == FeedKind.PERMISSION }) }
        show(FeedSamples.state(days = permissionsOnly, kinds = setOf(FeedKind.PERMISSION)))
        composeRule.onNode(hasText("New permission, already granted", substring = true)).assertIsDisplayed()
        composeRule.onNode(hasText("Updated from 4.1 to 4.2")).assertDoesNotExist()
        composeRule.onNode(hasText("Signature replaced", substring = true)).assertDoesNotExist()
        // 有筛选条件时多一个"清除筛选"。
        chip("Clear filters").performClick()
        assertEquals(listOf("clear"), events)
    }

    @Test
    fun `没有筛选条件时没有清除筛选`() {
        show(FeedSamples.state())
        chip("Clear filters").assertDoesNotExist()
    }

    @Test
    fun `选择要看的应用 - 点开是清单，选一个通知出去并关掉；已卸载的写明`() {
        show(FeedSamples.state())
        chip("All apps").performClick()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithText("Choose an app").assertIsDisplayed()
        composeRule.onNode(hasText("Example Old (uninstalled)")).assertIsDisplayed()
        composeRule.onNode(hasText("Example Chat") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("app:com.example.chat"), events)
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun `选择要看的应用 - 选了以后标签上写着它的名字；清单里可以换回全部`() {
        show(FeedSamples.state(days = listOf(FeedSamples.yesterday), app = FeedSamples.apps[1]))
        chip("All apps").assertDoesNotExist()
        composeRule.onNode(hasText("Example Chat") and hasClickAction() and !hasText("Turned on", substring = true) and !hasText("No longer granted", substring = true)).performClick()
        composeRule.onNode(hasText("All apps") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("app:null"), events)
    }

    @Test
    fun `选择框 - 取消不改筛选`() {
        show(FeedSamples.state())
        chip("All apps").performClick()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `检查过、没有变化 - 居中的说明，没有筛选标签，没有按钮`() {
        show(FeedSamples.state(days = emptyList()))
        composeRule.onNode(hasText("No changes yet") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("Watchful records changes from the moment it was installed.", substring = true).assertIsDisplayed()
        chip("All apps").assertDoesNotExist()
        chip("Permissions").assertDoesNotExist()
        composeRule.onNodeWithText("Refresh").assertDoesNotExist()
        composeRule.onNodeWithText("No changes match").assertDoesNotExist()
    }

    @Test
    fun `筛选以后没有 - 说的是没有符合条件的，不是没有变化；可以清除筛选`() {
        show(FeedSamples.state(days = emptyList(), hasRecords = true, kinds = setOf(FeedKind.SIGNATURE)))
        composeRule.onNode(hasText("No changes match") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("No changes yet").assertDoesNotExist()
        chip("Signature").assertIsSelected()
        // 筛选标签那一排和说明下面各有一个"清除筛选"。
        composeRule.onAllNodes(hasText("Clear filters") and hasClickAction()).assertCountEquals(2)
        composeRule.onAllNodes(hasText("Clear filters") and hasClickAction())[1].performClick()
        assertEquals(listOf("clear"), events)
    }

    @Test
    fun `从来没检查过 - 不说没有变化，说还没检查过，可以马上检查`() {
        show(FeedSamples.state(days = emptyList(), everRefreshed = false))
        composeRule.onNode(hasText("Nothing checked yet") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("No changes yet").assertDoesNotExist()
        composeRule.onNodeWithText("Refresh").performClick()
        assertEquals(listOf("refresh"), events)
    }

    @Test
    fun `正在加载、第一次检查正在进行 - 不显示任何一种没有`() {
        var state by mutableStateOf(FeedSamples.state(days = emptyList(), loading = true))
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { FeedScreen(state = state, actions = actions) } }
        val blanks = listOf("No changes yet", "Nothing checked yet", "No changes match")
        for (text in blanks) composeRule.onNodeWithText(text).assertDoesNotExist()

        state = FeedSamples.state(days = emptyList(), everRefreshed = false, refreshing = true)
        composeRule.waitForIdle()
        for (text in blanks) composeRule.onNodeWithText(text).assertDoesNotExist()
        // 骨架屏过一会儿才出现，读屏时读成"正在加载"。
        composeRule.mainClock.advanceTimeBy(400)
        composeRule.onNodeWithContentDescription("Loading").assertIsDisplayed()
    }

    @Test
    fun `读不到已装的应用、刷新失败 - 写在最上面；重试会刷新`() {
        show(FeedSamples.state(unreadable = Reading.Reason.FAILED, appsLastOk = FeedSamples.NOW - 3 * 3_600_000L, refreshFailed = true))
        // 只说一处: 标题、上次检查的时间、一个重试。不再另写一句"刷新失败"。
        composeRule.onNode(hasText("Couldn't read the app list this time") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("Showing results from the last check (today at 9:00", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Couldn't refresh.").assertDoesNotExist()
        composeRule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("refresh"), events)
    }

    @Test
    fun `应用列表读得到、只是刷新失败 - 照常写刷新失败，带重试`() {
        show(FeedSamples.state(refreshFailed = true))
        composeRule.onNodeWithText("Couldn't refresh.").assertIsDisplayed()
        composeRule.onNodeWithText("Couldn't read the app list this time").assertDoesNotExist()
        composeRule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("refresh"), events)
    }

    @Test
    fun `有对应提示的变化带着那条提示的级别；没有的不带`() {
        show(FeedSamples.state(days = listOf(FeedSamples.yesterday)))
        val on = composeRule.onNode(hasText("Example Chat") and hasText("Turned on: Accessibility service", substring = true) and hasClickAction())
        on.assert(hasText("Medium"))
        // 撤销权限没有对应的提示。
        val revoked = hasText("Example Chat") and hasText("No longer granted", substring = true) and hasClickAction()
        list().performScrollToNode(revoked)
        composeRule.onNode(revoked and hasText("Medium")).assertDoesNotExist()
        composeRule.onNode(revoked and hasText("High")).assertDoesNotExist()
    }

    @Test
    fun `没有变化时读不到也照样说出来`() {
        show(FeedSamples.state(days = emptyList(), unreadable = Reading.Reason.NOT_GRANTED))
        // 一次都没读成过: 没有"上次检查"可说。
        composeRule.onNodeWithText("Couldn't read the app list this time").assertIsDisplayed()
        composeRule.onNodeWithText("Showing results from the last check", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("No changes yet").assertIsDisplayed()
    }

    @Test
    fun `记录比一次读的多 - 列表最后写明只显示最近的`() {
        show(FeedSamples.state(truncated = true))
        list().performScrollToNode(hasText("Only the most recent 500 changes are shown.", substring = true))
        composeRule.onNodeWithText("Only the most recent 500 changes are shown.", substring = true).assertIsDisplayed()
    }

    @Test
    fun `没有超过上限时不写这一句`() {
        show(FeedSamples.state(days = listOf(FeedSamples.today)))
        composeRule.onNodeWithText("Only the most recent", substring = true).assertDoesNotExist()
    }

    @Test
    fun `标题和筛选标签固定在最上面 - 列表滑走了它们还在原位`() {
        show(FeedSamples.state())
        val title = composeRule.onNode(hasText("Activity") and isHeading().not())
        val top = chip("All apps").fetchSemanticsNode().boundsInRoot.top
        repeat(2) { list().performTouchInput { swipeUp() } }
        composeRule.waitForIdle()
        composeRule.onNode(hasText("Today") and isHeading()).assertDoesNotExist()
        title.assertIsDisplayed()
        assertEquals(top, chip("All apps").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun `每一行都有这个页面的固定名字`() {
        show(FeedSamples.state(days = listOf(FeedSamples.today)))
        composeRule.onAllNodesWithTag(TestTags.FEED_ROW).assertCountEquals(FeedSamples.today.rows.size)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 标题、分组、句子、筛选标签和空状态`() {
        var state by mutableStateOf(FeedSamples.state())
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { FeedScreen(state = state, actions = actions) } }
        composeRule.onNode(hasText("今天") and isHeading()).assertIsDisplayed()
        composeRule.onNode(hasText("示例笔记") and hasText("新安装（版本 2.0.1）")).assertIsDisplayed()
        composeRule.onNode(hasText("签名换了。新版本可能不是同一个开发者发布的。") and hasText("高")).assertIsDisplayed()
        for (label in listOf("全部应用", "安装和卸载", "更新", "权限", "签名", "后台访问", "应用信息")) chip(label).assertExists()

        state = FeedSamples.state(days = emptyList())
        composeRule.onNodeWithText("还没有变化").assertIsDisplayed()
        composeRule.onNodeWithText("访问监控从安装那一刻开始记录变化。以后有应用安装、更新、权限变了，会出现在这里。").assertIsDisplayed()

        state = FeedSamples.state(days = emptyList(), hasRecords = true, kinds = setOf(FeedKind.UPDATE))
        composeRule.onNodeWithText("没有符合条件的变化").assertIsDisplayed()
        composeRule.onAllNodes(hasText("清除筛选") and hasClickAction()).assertCountEquals(2)
    }
}
