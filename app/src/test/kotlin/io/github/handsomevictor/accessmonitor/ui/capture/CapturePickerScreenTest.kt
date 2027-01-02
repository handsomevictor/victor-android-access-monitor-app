package io.github.handsomevictor.accessmonitor.ui.capture

import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 挑应用的页面: 列表、勾选、搜索、选了几个、空的时候。状态是直接给的。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class CapturePickerScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = PickerActions(
        onBack = { events += "back" },
        onQuery = { events += "query:$it" },
        onToggle = { events += "toggle:$it" },
        onClear = { events += "clear" },
    )

    private fun show(state: PickerUiState = CaptureSamples.picker(), query: String = "") {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { CapturePickerScreen(state = state, query = query, actions = actions) }
        }
    }

    private val list get() = composeRule.onNodeWithTag(TestTags.PICKER_LIST)

    private fun app(name: String) = hasTestTag(TestTags.PICKER_APP) and says(name)

    private fun scrollTo(matcher: SemanticsMatcher) = composeRule.onNode(matcher).also { val _ = list.performScrollToNode(matcher) }

    @Test
    fun `列表 - 每个应用一行，能勾选；选上的是勾着的；上面写着选了几个`() {
        show()
        composeRule.onNode(says("Choose apps", exact = true)).assertIsDisplayed()
        composeRule.onNode(says("2 apps chosen", exact = true)).assertIsDisplayed()
        composeRule.onNode(app("Example Chat")).assertIsDisplayed().assertIsOn().assertHeightIsAtLeast(48.dp)
        composeRule.onNode(app("Example Maps")).assertIsDisplayed().assertIsOff()
        scrollTo(app("Suite Calendar")).assertIsOn()
        scrollTo(app("Suite Mail")).assertIsOff()
        // 读屏时是一个能勾选的项，念的是名称。
        assertEquals(listOf("Example Chat"), spoken(composeRule.onNode(app("Example Chat")).fetchSemanticsNode().config))
    }

    @Test
    fun `点一行 - 选上或者取消的是那个应用`() {
        show()
        composeRule.onNode(app("Example Maps")).performClick()
        composeRule.onNode(app("Example Chat")).performClick()
        assertEquals(listOf("toggle:${CaptureSamples.MAPS}", "toggle:${CaptureSamples.CHAT}"), events)
    }

    @Test
    fun `同名的应用 - 名称下面写包名，分得清是哪一个；读屏念原来的包名`() {
        show()
        val notes = composeRule.onAllNodes(hasTestTag(TestTags.PICKER_APP) and says("Notes", exact = true))
        notes.assertCountEquals(2)
        val spoken = notes.fetchSemanticsNodes().map { spoken(it.config) }
        assertTrue(spoken.any { "Notes\ncom.example.notes" in it })
        assertTrue(spoken.any { "Notes\ncom.example.vendor.notes.workprofile" in it })
        // 不同名的不写包名。
        assertEquals(listOf("Example Maps"), spoken(composeRule.onNode(app("Example Maps")).fetchSemanticsNode().config))
    }

    @Test
    fun `桌面上没有图标的应用 - 单独一组放在后面，写明多半是系统自带的、不认识的可以不选；没有名称的写包名和一句这是什么`() {
        show()
        scrollTo(says("Apps without a home screen icon", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo(says("These are mostly parts of the system. You can leave the ones you don't recognize unchecked.", exact = true)).assertIsDisplayed()
        scrollTo(app("System WebView")).assertIsDisplayed()
        // 有名称的不带那句说明。
        assertEquals(listOf("System WebView"), spoken(composeRule.onNode(app("System WebView")).fetchSemanticsNode().config))
        val unnamed = scrollTo(app("com.example.system.provider.downloads")).assertIsDisplayed()
        val note = "A system component with no name. The text above is its internal name."
        composeRule.onNode(says(note, exact = true)).assertIsDisplayed()
        // 读屏念原来的包名，再念这句说明。
        assertTrue("com.example.system.provider.downloads\n$note" in spoken(unnamed.fetchSemanticsNode().config))
        val index = { key: String -> list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key) }
        assertTrue(index("app:${CaptureSamples.SUITE_MAIL}") < index("h-hidden"))
        assertTrue(index("h-hidden") < index("app:com.example.system.webview"))
    }

    @Test
    fun `桌面上有图标而没有名称的应用 - 只写包名，不说它是系统部件`() {
        val state = CaptureSamples.picker().let { it.copy(apps = it.apps + PickerApp("com.example.unnamed", "com.example.unnamed", 1, selected = false, showPackage = true)) }
        show(state)
        val row = scrollTo(app("com.example.unnamed")).assertIsDisplayed()
        assertEquals(listOf("com.example.unnamed"), spoken(row.fetchSemanticsNode().config).distinct())
        composeRule.onAllNodes(says("A system component with no name.")).assertCountEquals(1)
    }

    @Test
    fun `系统导航栏 - 整个列表在导航键上面，最后一行滑得到导航键上面`() {
        val inset = 96
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                CapturePickerScreen(state = CaptureSamples.picker(), query = "", actions = actions)
            }
        }
        composeRule.waitForIdle()
        val before = list.fetchSemanticsNode().boundsInRoot.bottom
        composeRule.runOnIdle { showNavigationBar(view, inset) }
        composeRule.waitForIdle()
        assertEquals("列表让出了导航栏的高度", before - inset, list.fetchSemanticsNode().boundsInRoot.bottom)
        val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val last = app("System WebView")
        val _ = list.performScrollToNode(last)
        composeRule.waitForIdle()
        val bounds = composeRule.onNode(last).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("最后一行的下沿 ${bounds.bottom} 在导航栏 ${root.bottom - inset} 上面", bounds.bottom <= root.bottom - inset)
        assertTrue(list.fetchSemanticsNode().boundsInRoot.bottom <= root.bottom - inset)
    }

    @Test
    fun `搜索 - 打的字交出去；全部取消、完成和返回各是各的`() {
        show()
        composeRule.onNodeWithTag(TestTags.PICKER_SEARCH).performTextInput("map")
        composeRule.onNodeWithTag(TestTags.PICKER_CLEAR).performClick()
        composeRule.onNodeWithTag(TestTags.PICKER_DONE).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNode(says("Back", exact = true) and hasClickAction()).performClick()
        assertEquals(listOf("query:map", "clear", "back", "back"), events)
    }

    @Test
    fun `一个都没选 - 写还没有选，没有全部取消`() {
        show(CaptureSamples.picker().let { state -> state.copy(apps = state.apps.map { it.copy(selected = false) }, selected = 0) })
        composeRule.onNode(says("No apps chosen yet", exact = true)).assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.PICKER_CLEAR).assertCountEquals(0)
    }

    @Test
    fun `搜不到 - 写明没有搜到什么；搜索框和选了几个还在`() {
        show(CaptureSamples.picker().copy(apps = emptyList(), hidden = emptyList()), query = " zzz ")
        composeRule.onNode(says("No app matches “zzz”.", exact = true)).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.PICKER_SEARCH).assertIsDisplayed()
        composeRule.onNode(says("2 apps chosen", exact = true)).assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.PICKER_APP).assertCountEquals(0)
    }

    @Test
    fun `应用列表是空的 - 写明还没读到、去哪里刷新；不是搜不到`() {
        show(PickerUiState(loading = false))
        composeRule.onNode(says("The app list hasn't been read yet", exact = true) and isHeading()).assertIsDisplayed()
        composeRule.onNode(says("Open the Apps tab and refresh, then come back to choose.", exact = true)).assertIsDisplayed()
        composeRule.onAllNodesWithTag(TestTags.PICKER_SEARCH).assertCountEquals(0)
        composeRule.onAllNodes(says("No app matches")).assertCountEquals(0)
    }

    @Test
    fun `还在读 - 不说空，也不说搜不到`() {
        show(PickerUiState())
        composeRule.onAllNodes(says("The app list hasn't been read yet")).assertCountEquals(0)
        composeRule.onAllNodes(says("No app matches")).assertCountEquals(0)
        composeRule.onNodeWithTag(TestTags.PICKER_SEARCH).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 标题、选了几个、没有图标的那一组`() {
        show()
        composeRule.onNode(says("选择要抓的应用", exact = true)).assertIsDisplayed()
        composeRule.onNode(says("已选 2 个应用", exact = true)).assertIsDisplayed()
        composeRule.onNode(says("全部取消", exact = true) and hasClickAction()).assertIsDisplayed()
        composeRule.onNode(says("完成", exact = true) and hasClickAction()).assertIsDisplayed()
        scrollTo(says("桌面上没有图标的应用", exact = true) and isHeading()).assertIsDisplayed()
        scrollTo(says("多半是系统自带的部件。不认识的可以不选。", exact = true)).assertIsDisplayed()
        val unnamed = scrollTo(app("com.example.system.provider.downloads")).assertIsDisplayed()
        composeRule.onNode(says("没有名称的系统部件，上面是它在系统里的内部名字", exact = true)).assertIsDisplayed()
        assertTrue("com.example.system.provider.downloads\n没有名称的系统部件，上面是它在系统里的内部名字" in spoken(unnamed.fetchSemanticsNode().config))
    }

    // ---------------------------------------------------------------- 挑不抓的应用

    @Test
    fun `挑不抓的应用 - 标题、搜索框下面的一句话、选了几个都换成不抓的说法；勾选和全部取消照旧`() {
        show(CaptureSamples.pickerExcept())
        // 标题要短: 字放到最大时顶栏里放不下长的，会被截掉。
        composeRule.onNode(says("Apps left out", exact = true)).assertIsDisplayed()
        composeRule.onAllNodes(says("Choose apps", exact = true)).assertCountEquals(0)
        composeRule.onNode(says("The apps you check here are left out. All other apps are captured.", exact = true)).assertIsDisplayed()
        composeRule.onNode(says("2 apps left out", exact = true)).assertIsDisplayed()
        composeRule.onAllNodes(says("2 apps chosen", exact = true)).assertCountEquals(0)
        composeRule.onNode(app("Example Chat")).assertIsOn()
        composeRule.onNode(app("Example Maps")).assertIsOff().performClick()
        composeRule.onNode(says("Clear all", exact = true) and hasClickAction()).performClick()
        assertEquals(listOf("toggle:${CaptureSamples.MAPS}", "clear"), events)
    }

    @Test
    fun `挑要抓的应用 - 没有那句勾选的不抓`() {
        show()
        composeRule.onAllNodes(says("are left out")).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 挑不抓的应用`() {
        show(CaptureSamples.pickerExcept())
        composeRule.onNode(says("选择不抓的应用", exact = true)).assertIsDisplayed()
        composeRule.onNode(says("在这里勾选的应用不抓，其余的都抓。", exact = true)).assertIsDisplayed()
        composeRule.onNode(says("不抓 2 个应用", exact = true)).assertIsDisplayed()
    }
}
