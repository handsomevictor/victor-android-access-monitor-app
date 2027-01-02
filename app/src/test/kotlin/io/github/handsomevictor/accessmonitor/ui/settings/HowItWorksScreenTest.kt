package io.github.handsomevictor.accessmonitor.ui.settings

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.font.FontWeight
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 说明页: 六节都在、顺序对、联网那一节跟着版本走、名词解释平时收着。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class HowItWorksScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = mutableListOf<String>()

    private fun show(updates: Boolean = true, termsOpen: Boolean = false) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                HowItWorksScreen(updates = updates, onBack = { events += "back" }, initialTermsOpen = termsOpen)
            }
        }
    }

    private fun says(text: String) = hasText(text, substring = true)

    private fun top(matcher: SemanticsMatcher): Float = composeRule.onNode(matcher).fetchSemanticsNode().positionInRoot.y

    private val sections = listOf(
        "What it reads",
        "When it reads, and battery use",
        "Where it keeps things",
        "Network use",
        "What it does during a capture",
        "What it can't see",
    )

    private val termsRow = hasText("What the terms mean") and hasClickAction()

    private fun collapsed() = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed")

    private fun expanded() = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded")

    @Test
    fun `六节都在，从上到下按顺序；小标题读屏时都算标题；名词解释在最下面`() {
        show()
        // 顶栏里的标题。大标题和收起后的小标题是两处，所以按"至少有一处"来看。
        assertTrue(composeRule.onAllNodes(hasText("How Watchful works")).fetchSemanticsNodes().isNotEmpty())
        for (title in sections) composeRule.onNode(hasText(title) and isHeading()).performScrollTo().assertIsDisplayed()
        val tops = sections.map { top(hasText(it) and isHeading()) } + top(termsRow)
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.toSet().size)
    }

    @Test
    fun `每一节里的话都在`() {
        show()
        val lines = listOf(
            "Which apps are installed, which permissions each one has and which are on",
            "Times only, never content.",
            "How much data each app used and how long you used it.",
            "It can't see inside your apps: no messages, photos, web pages or passwords. It never changes your other apps or system settings.",
            "It reads once when you open Watchful, unless it has just read, and again whenever you pull down to refresh.",
            "The rest of the time it does nothing and keeps no service running.",
            "Only on this phone, in a place only Watchful can read. Nothing is uploaded and there is no account.",
            "Nothing it records is sent anywhere. No analytics, no crash reporting, no ads.",
            "the phone sets up a VPN that stays on this phone",
            "Nothing is decrypted and no content is saved.",
            "Sensors that need no permission",
            "Access that gets around the system's checks.",
            "Lower-level communication between the phone and the cell network.",
            "Where some parts of the system itself connect: they can bypass a capture.",
            "So “no alerts” means nothing stood out in what could be read. It is not a guarantee.",
        )
        for (line in lines) composeRule.onNode(says(line)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `耗电 - 只写事实 - 最多每 6 小时一次、手机闲着且电量不低、没有常驻的服务、抓包开着时多耗电`() {
        show()
        composeRule.onNode(
            hasText(
                "In addition, an automatic check runs at most once every 6\u00A0hours, and only while the phone is idle and the battery isn't low. " +
                    "You can turn it off in Settings.",
            ),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            hasText("A capture uses extra battery while it is running, and it runs only when you start it."),
        ).performScrollTo().assertIsDisplayed()
        // 不拿抓包和别的功能比: "只有它耗电"等于说别的不耗电。
        composeRule.onNode(hasText("the only feature", substring = true, ignoreCase = true)).assertDoesNotExist()
        composeRule.onNode(hasText("noticeable", substring = true, ignoreCase = true)).assertDoesNotExist()
        // 不给耗电的数字，也不说"几乎不耗电"这类保证。
        composeRule.onNode(says("%")).assertDoesNotExist()
        composeRule.onNode(hasText("almost no", substring = true, ignoreCase = true)).assertDoesNotExist()
        composeRule.onNode(hasText("barely", substring = true, ignoreCase = true)).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `耗电 - 中文也只写事实`() {
        show()
        composeRule.onNode(hasText("另外每 6\u00A0小时最多自动检查一次，只在手机闲着并且电量不低时运行。可以在设置里关掉。")).performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("抓包开着时会多耗电，只在你自己开启时运行。")).performScrollTo().assertIsDisplayed()
        composeRule.onNode(says("唯一")).assertDoesNotExist()
        composeRule.onNode(says("明显")).assertDoesNotExist()
        composeRule.onNode(says("%")).assertDoesNotExist()
        composeRule.onNode(says("几乎")).assertDoesNotExist()
    }

    @Test
    fun `联网 - 有应用内更新的版本说两种时候`() {
        show(updates = true)
        composeRule.onNode(
            hasText(
                "It uses the network in only two cases: to check for and download its own updates, from GitHub only; " +
                    "and, while a capture is running, to pass the captured apps' connections on to where they were already going.",
            ),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNode(says("only one case")).assertDoesNotExist()
    }

    @Test
    fun `联网 - 没有应用内更新的版本只说抓包，整页不提更新`() {
        show(updates = false)
        composeRule.onNode(
            hasText("It uses the network in only one case: while a capture is running, to pass the captured apps' connections on to where they were already going."),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNode(says("two cases")).assertDoesNotExist()
        composeRule.onNode(hasText("update", substring = true, ignoreCase = true)).assertDoesNotExist()
        composeRule.onNode(says("GitHub")).assertDoesNotExist()
    }

    @Test
    fun `指到设置里的那两处 - 用的是设置页上的字`() {
        show()
        val context: Context = ApplicationProvider.getApplicationContext()
        val clear = context.getString(R.string.settings_clear)
        val network = context.getString(R.string.settings_section_network)
        composeRule.onNode(
            hasText("You choose how long history is kept in Settings. Uninstalling Watchful, or tapping “$clear” in Settings, deletes all of it."),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("Settings → $network has the details, including how to keep it off the network entirely.")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `查不到的 - 最后那句结论排在四条的下面`() {
        show()
        composeRule.onNode(says("It is not a guarantee.")).performScrollTo()
        val order = listOf(
            "Sensors that need no permission",
            "Access that gets around",
            "Lower-level communication",
            "Where some parts of the system itself",
            "So “no alerts” means",
        )
        val tops = order.map { top(says(it)) }
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.toSet().size)
    }

    @Test
    fun `名词解释 - 平时收着；点开列出每个词；再点收起；读屏时说得出开合`() {
        show()
        composeRule.onNode(termsRow).performScrollTo().assert(collapsed())
        val inside = hasAnyAncestor(hasTestTag(TestTags.HOW_TERMS))
        composeRule.onNode(says("Alert:") and inside).assertDoesNotExist()

        composeRule.onNode(termsRow).performClick()
        composeRule.onNode(termsRow).assert(expanded())
        val context: Context = ApplicationProvider.getApplicationContext()
        assertEquals(10, HowItWorksTerms.size)
        val tops = HowItWorksTerms.map { term ->
            val text = context.getString(term)
            composeRule.onNode(hasText(text) and inside).performScrollTo().assertIsDisplayed()
            text
        }.map { top(hasText(it) and inside) }
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.toSet().size)

        // 滚回去以后这一行可能正好在顶栏的后面，用手指点会点在顶栏上，所以直接触发它的点击。
        composeRule.onNode(termsRow).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(termsRow).assert(collapsed())
        composeRule.onNode(says("Alert:") and inside).assertDoesNotExist()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `名词解释 - 在用和没在用的分法写明了`() {
        show(termsOpen = true)
        composeRule.onNode(
            hasText(
                "While you were using it / While you weren't using it (background): the phone draws this line itself. " +
                    "“Using it” means the app was on screen, or running with an ongoing notification, as navigation, music and calls do. " +
                    "Anything else counts as background.",
            ),
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 六节的标题和名词解释都在`() {
        show(termsOpen = true)
        for (title in listOf("它读什么", "什么时候读，耗不耗电", "存在哪", "联不联网", "抓包时它做什么", "它查不到的")) {
            composeRule.onNode(hasText(title) and isHeading()).performScrollTo().assertIsDisplayed()
        }
        composeRule.onNode(hasText("名词解释") and hasClickAction()).performScrollTo().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"),
        )
        composeRule.onNode(says("你在用它时 / 你没在用它时（后台）：按手机自己的分法。")).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-xxhdpi")
    fun `横屏 - 每一节和名词解释都滚得到`() {
        show(termsOpen = true)
        for (title in sections) composeRule.onNode(hasText(title) and isHeading()).performScrollTo().assertIsDisplayed()
        composeRule.onNode(termsRow).performScrollTo().assertIsDisplayed()
        composeRule.onNode(says("Shared ID:")).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(fontScale = 2.0f)
    fun `字体放大到两倍 - 每一节和名词解释都滚得到`() {
        show(termsOpen = true)
        for (title in sections) composeRule.onNode(hasText(title) and isHeading()).performScrollTo().assertIsDisplayed()
        composeRule.onNode(termsRow).performScrollTo().assertIsDisplayed()
        composeRule.onNode(says("Shared ID:")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `返回箭头`() {
        show()
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("back"), events)
    }

    // ---------------------------------------------------------------- 词加粗

    private fun boldRange(text: String): IntRange? =
        termText(text).spanStyles.singleOrNull()?.let {
            assertEquals(FontWeight.SemiBold, it.item.fontWeight)
            it.start until it.end
        }

    @Test
    fun `词加粗 - 第一个冒号前面的是词，全角半角都认；文字本身不变`() {
        assertEquals(0 until 5, boldRange("Alert: something"))
        assertEquals(0 until 2, boldRange("提示：访问监控"))
        // 解释里还有冒号时，只认第一个。
        assertEquals(0 until 3, boldRange("VPN: a channel: more"))
        for (text in listOf("Alert: something", "提示：访问监控", "no colon here", ": starts with one", "")) {
            assertEquals(text, termText(text).text)
        }
    }

    @Test
    fun `词加粗 - 没有冒号，或者冒号在最前面，就不加粗`() {
        assertTrue(termText("no colon here").spanStyles.isEmpty())
        assertTrue(termText(": starts with one").spanStyles.isEmpty())
        assertTrue(termText("").spanStyles.isEmpty())
    }

    @Test
    fun `每个词的解释都是 词 加冒号 加解释 的写法`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        for (term in HowItWorksTerms) {
            val text = context.getString(term)
            val range = boldRange(text)
            assertTrue(text, range != null && !range.isEmpty())
            assertFalse(text, text.substring(range!!.last + 1).length < 10)
        }
    }
}
