package io.github.handsomevictor.accessmonitor.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 通用组件的行为（长什么样由 ComponentsScreenshotTest 的基准图管）。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class ComponentsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { content() } }
    }

    @Test
    fun `一行在一组里的位置`() {
        assertEquals(GroupPosition.ONLY, GroupPosition.of(0, 1))
        assertEquals(listOf(GroupPosition.FIRST, GroupPosition.LAST), (0 until 2).map { GroupPosition.of(it, 2) })
        assertEquals(
            listOf(GroupPosition.FIRST, GroupPosition.MIDDLE, GroupPosition.MIDDLE, GroupPosition.LAST),
            (0 until 4).map { GroupPosition.of(it, 4) },
        )
    }

    @Test
    fun `提示标记总是带文字 - 四个严重程度的文字各不相同`() {
        show { Column { Severity.entries.forEach { SeverityBadge(it) } } }
        for (label in listOf("High", "Medium", "Low", "Info")) composeRule.onNodeWithText(label).assertIsDisplayed()
    }

    @Test
    fun `四个严重程度的图标各不相同`() {
        assertEquals(Severity.entries.size, Severity.entries.map { it.icon }.toSet().size)
    }

    @Test
    fun `列表项整行可点，名称和摘要读成一句`() {
        var clicks = 0
        show { ListRow(title = "Example app", summary = "Background location", position = GroupPosition.ONLY, onClick = { clicks++ }) }

        // 合并后的整行是一个节点，上面同时有名称和摘要。
        val row = composeRule.onNode(hasClickAction())
        row.assertIsDisplayed()
        val texts = row.fetchSemanticsNode().config
            .getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }
            .map { it.text }
        assertEquals(listOf("Example app", "Background location"), texts)

        row.performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun `横幅 - 去处理和关闭各走各的`() {
        var actions = 0
        var dismissals = 0
        show { Banner(text = "Usage access is off.", actionLabel = "Fix", onAction = { actions++ }, onDismiss = { dismissals++ }) }

        composeRule.onNodeWithText("Usage access is off.").assertIsDisplayed()
        composeRule.onNodeWithText("Fix").performClick()
        assertEquals(1 to 0, actions to dismissals)
        composeRule.onNodeWithContentDescription("Dismiss").performClick()
        assertEquals(1 to 1, actions to dismissals)
    }

    @Test
    fun `空状态 - 给了按钮才显示按钮`() {
        var actions = 0
        show {
            Column {
                EmptyState(text = "Nothing here yet.")
                EmptyState(text = "No apps match.", actionLabel = "Clear filters", onAction = { actions++ })
            }
        }
        composeRule.onNodeWithText("Nothing here yet.").assertIsDisplayed()
        composeRule.onNodeWithText("Clear filters").performClick()
        assertEquals(1, actions)
    }

    @Test
    fun `整页的空状态 - 标题读成标题，说明在下面；给了按钮才显示按钮`() {
        var actions = 0
        val withAction = mutableStateOf(false)
        show {
            EmptyPage(
                icon = AppIcons.Feed,
                title = "No changes yet",
                text = "Changes show up here.",
                actionLabel = if (withAction.value) "Refresh" else null,
                onAction = { actions++ },
            )
        }
        composeRule.onNode(hasText("No changes yet") and isHeading()).assertIsDisplayed()
        composeRule.onNodeWithText("Changes show up here.").assertIsDisplayed()
        composeRule.onNode(hasClickAction()).assertDoesNotExist()

        withAction.value = true
        composeRule.onNodeWithText("Refresh").performClick()
        assertEquals(1, actions)
    }

    @Test
    fun `整页的空状态 - 在中间偏上，左右居中`() {
        show { EmptyPage(icon = AppIcons.Feed, title = "No changes yet", text = "Changes show up here.") }
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val title = composeRule.onNodeWithText("No changes yet").fetchSemanticsNode().boundsInRoot
        val text = composeRule.onNodeWithText("Changes show up here.").fetchSemanticsNode().boundsInRoot
        assertEquals("左右居中", root.center.x, title.center.x, 1f)
        // 上面的空白比下面的少，但不是贴着顶。
        val above = title.top - root.top
        val below = root.bottom - text.bottom
        assertTrue("上面 $above，下面 $below", above > root.height * 0.2f && above < below)
    }

    @Test
    @Config(qualifiers = "w320dp-h320dp-xxhdpi", fontScale = 2.0f)
    fun `整页的空状态 - 屏幕矮、字又大时能滚动，最后一句也看得到`() {
        show {
            EmptyPage(
                icon = AppIcons.Feed,
                title = "No changes yet",
                text = "Access Monitor records changes from the moment it was installed. When an app is installed or updated, it shows up here.",
                actionLabel = "Refresh",
                onAction = {},
            )
        }
        composeRule.onNodeWithText("Refresh").assertIsNotDisplayed()
        composeRule.onNodeWithText("Refresh").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `列表项 - 摘要下面可以再放一排东西`() {
        show {
            ListRow(title = "Example app", summary = "Uninstalled", position = GroupPosition.ONLY, below = { Tag("Uninstalled app") }, onClick = {})
        }
        val summary = composeRule.onNodeWithText("Uninstalled", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val tag = composeRule.onNodeWithText("Uninstalled app", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(tag.top >= summary.bottom)
    }

    @Test
    fun `出错 - 就地一句话加重试`() {
        var retries = 0
        show { ErrorLine(text = "Couldn't refresh.", onRetry = { retries++ }) }
        composeRule.onNodeWithText("Couldn't refresh.").assertIsDisplayed()
        composeRule.onNodeWithText("Try again").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun `骨架屏 - 300 毫秒之内不出现，之后才出现`() {
        composeRule.mainClock.autoAdvance = false
        show { SkeletonList() }

        composeRule.mainClock.advanceTimeBy(SKELETON_DELAY_MS - 50)
        composeRule.onAllNodesWithContentDescription("Loading").assertCountEquals(0)

        composeRule.mainClock.advanceTimeBy(100)
        composeRule.onAllNodesWithContentDescription("Loading").assertCountEquals(1)
    }

    @Test
    fun `读不到的说明显示原文`() {
        show { UnreadableNote("Can't read recent access: not authorised") }
        composeRule.onNodeWithText("Can't read recent access: not authorised").assertIsDisplayed()
    }

    @Test
    fun `分区标题读屏时算标题`() {
        show { Column { SectionTitle("Permissions"); Text("body") } }
        val node = composeRule.onNodeWithText("Permissions").fetchSemanticsNode()
        assertEquals(true, node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Heading))
    }
}
