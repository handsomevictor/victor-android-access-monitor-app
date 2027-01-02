package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.data.repo.TrustedRule
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 已信任的提示页和关于页的界面。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class TrustAndAboutScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = mutableListOf<String>()

    private fun showTrust(items: List<TrustedRule>?) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                TrustListScreen(
                    items = items,
                    onBack = { events += "back" },
                    onRemove = { packageName, rule -> events += "remove $packageName $rule" },
                    onOpenApp = { packageName -> events += "open $packageName" },
                )
            }
        }
    }

    private fun showAbout(version: String?, updates: Boolean = true) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                AboutScreen(
                    version = version,
                    updates = updates,
                    onBack = { events += "back" },
                    onOpenSource = { events += "source" },
                    onHowItWorks = { events += "how" },
                )
            }
        }
    }

    private val empty = "Nothing here yet. You can mark an alert as trusted on an app's page."
    private val intro = "Alerts you marked as trusted aren't counted in the app list. They stay visible on each app's page."

    // ---------------------------------------------------------------- 已信任的提示

    @Test
    fun `列出每一项 - App 的名称和规则说的是什么；同一个 App 的两条各占一行`() {
        showTrust(SettingsSamples.trusted)
        composeRule.onNodeWithText(intro).assertIsDisplayed()
        composeRule.onNode(hasText("Chat") and hasText("On the list of known data collectors")).assertIsDisplayed()
        composeRule.onNode(hasText("Chat") and hasText("Not installed from an app store")).assertIsDisplayed()
        composeRule.onNode(hasText("Maps") and hasText("Can see the list of installed apps")).assertIsDisplayed()
        assertEquals(6, composeRule.onAllNodes(hasText("Remove") and hasClickAction()).fetchSemanticsNodes().size)
        // 还装着的不标"已卸载"。
        composeRule.onNode(hasText("Maps") and hasText("Uninstalled")).assertDoesNotExist()
        composeRule.onNodeWithText(empty).assertDoesNotExist()
    }

    @Test
    fun `已经卸载的 App - 写卸载前的名称，标已卸载；记录清掉了的点不进详情，还在的点得进`() {
        showTrust(SettingsSamples.trusted)
        // 记录清掉了，名称是从变化记录里找回来的: 写名称，不写包名；详情页已经打不开。
        val old = hasText("Old Notes") and hasText("On the list of known data collectors") and hasText("Uninstalled")
        composeRule.onNode(old).performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText(SettingsSamples.OLD)).assertDoesNotExist()
        composeRule.onNode(old and hasClickAction()).assertDoesNotExist()
        composeRule.onNode(hasContentDescription("Stop trusting Old Notes: On the list of known data collectors")).performScrollTo().performClick()
        // 刚卸载、记录还在: 一样标着已卸载，点了去详情页。
        val recent = hasText("Recent Game") and hasText("Can see the list of installed apps") and hasText("Uninstalled")
        composeRule.onNode(recent and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("remove ${SettingsSamples.OLD} R01", "open ${SettingsSamples.RECENT}"), events)
    }

    @Test
    fun `连卸载前的名称也找不到的 App - 只写包名，标已卸载，点不进详情，但还能移除`() {
        showTrust(SettingsSamples.trusted)
        composeRule.onNode(hasText(SettingsSamples.GONE) and hasText("Not installed from an app store") and hasText("Uninstalled")).assertIsDisplayed()
        composeRule.onNode(hasText(SettingsSamples.GONE) and hasClickAction()).assertDoesNotExist()
        composeRule.onNode(hasContentDescription("Stop trusting ${SettingsSamples.GONE}: Not installed from an app store")).performClick()
        assertEquals(listOf("remove ${SettingsSamples.GONE} R17"), events)
    }

    @Test
    fun `移除 - 每一行的按钮移除的是那一行；读屏软件知道是哪一项`() {
        showTrust(SettingsSamples.trusted)
        composeRule.onNode(hasContentDescription("Stop trusting Chat: Not installed from an app store")).performClick()
        composeRule.onNode(hasContentDescription("Stop trusting Maps: Can see the list of installed apps")).performClick()
        composeRule.onNode(hasContentDescription("Stop trusting Chat: On the list of known data collectors")).performClick()
        assertEquals(
            listOf("remove ${SettingsSamples.CHAT} R17", "remove ${SettingsSamples.MAPS} R15", "remove ${SettingsSamples.CHAT} R01"),
            events,
        )
    }

    @Test
    fun `点一行 - 去那个 App 的详情页，不是移除`() {
        showTrust(SettingsSamples.trusted)
        composeRule.onNode(hasText("Maps") and hasText("Can see the list of installed apps") and hasClickAction()).performClick()
        assertEquals(listOf("open ${SettingsSamples.MAPS}"), events)
    }

    @Test
    fun `一项都没有 - 说明在哪里可以标`() {
        showTrust(emptyList())
        composeRule.onNodeWithText(empty).assertIsDisplayed()
        composeRule.onNodeWithText(intro).assertDoesNotExist()
        composeRule.onNodeWithText("Remove").assertDoesNotExist()
    }

    @Test
    fun `还没读出来 - 不写成一项都没有`() {
        showTrust(null)
        composeRule.onNodeWithText("Trusted alerts").assertIsDisplayed()
        composeRule.onNodeWithText(empty).assertDoesNotExist()
        composeRule.onNodeWithText("Remove").assertDoesNotExist()
    }

    @Test
    fun `已信任的提示的返回箭头`() {
        showTrust(SettingsSamples.trusted)
        composeRule.onNode(hasContentDescription("Back")).performClick()
        assertEquals(listOf("back"), events)
    }

    // ---------------------------------------------------------------- 关于

    @Test
    fun `关于 - 版本、去哪里看源码、许可`() {
        showAbout("1.2.3")
        composeRule.onNode(hasText("Version") and hasText("1.2.3")).assertIsDisplayed()
        composeRule.onNodeWithText("View the source on GitHub").assertIsDisplayed()
        // 整个地址不摆在页面上: 字体一大就占好几行，也没人照着输入。
        composeRule.onNode(hasText("https://", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("License") and hasText("MIT License. You may use, change and share this app freely.")).assertIsDisplayed()
    }

    @Test
    fun `关于 - 版本读不到时写未知`() {
        showAbout(null)
        composeRule.onNode(hasText("Version") and hasText("Unknown")).assertIsDisplayed()
    }

    @Test
    fun `关于 - 点源码交给外面去打开；版本和许可点不了`() {
        showAbout("1.2.3")
        composeRule.onNode(hasText("View the source on GitHub") and hasClickAction()).performClick()
        assertEquals(listOf("source"), events)
        composeRule.onNode(hasText("Version") and hasClickAction()).assertDoesNotExist()
        composeRule.onNode(hasText("License") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun `关于 - 隐私声明四句话都在`() {
        showAbout("1.2.3")
        val lines = listOf(
            "Everything the app records stays on this phone, in a place only Watchful can read. Uninstalling the app deletes all of it.",
            "The app only reads. It never changes other apps or system settings.",
            "No analytics, no crash reporting, no ads.",
            // 最后一句说的是"自动检查更新"，并且写明去哪里关、关哪个开关（字和更新页上的一样）。
            "Watchful uses the network in only two cases: to check for and download its own updates from GitHub, and, while a capture is running, " +
                "to pass the captured apps' connections on to where they were already going. " +
                "Nothing it has recorded about your apps is sent anywhere. " +
                "To stop the automatic update check, turn off “Check when the app is opened” under Settings → Updates.",
        )
        for (line in lines) composeRule.onNodeWithText(line).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `关于 - 没有应用内更新的版本 - 只说抓包这一种时候联网，不提更新`() {
        showAbout("1.2.3", updates = false)
        composeRule.onNodeWithText(
            "Watchful uses the network in only one case: while a capture is running, to pass the captured apps' connections on to where they were already going. " +
                "Nothing it has recorded about your apps is sent anywhere.",
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("two cases", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("update", substring = true, ignoreCase = true)).assertDoesNotExist()
        // 另外三句不变。
        composeRule.onNodeWithText("No analytics, no crash reporting, no ads.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `关于 - 隐私声明下面有一行去说明页，点了通知出去`() {
        showAbout("1.2.3")
        val row = hasText("How Watchful works") and hasText("What it reads, where it keeps it, network and battery use") and hasClickAction()
        composeRule.onNode(row).performScrollTo().assertIsDisplayed()
        // 它排在四句隐私声明的后面、开源库的前面。
        val privacy = composeRule.onNodeWithText("No analytics, no crash reporting, no ads.").fetchSemanticsNode().positionInRoot.y
        val libraries = composeRule.onNodeWithText("Open-source libraries").fetchSemanticsNode().positionInRoot.y
        val entry = composeRule.onNode(row).fetchSemanticsNode().positionInRoot.y
        assertTrue(privacy < entry && entry < libraries)
        composeRule.onNode(row).performClick()
        assertEquals(listOf("how"), events)
    }

    @Test
    fun `关于 - 开源库清单里的每一组都列出来，带着许可`() {
        showAbout("1.2.3")
        val names = listOf(
            "AndroidX and Jetpack Compose (Google)",
            "Compose Multiplatform runtime libraries (JetBrains)",
            "Kotlin, kotlinx.coroutines, atomicfu, annotations (JetBrains)",
            "Coil (Coil Contributors)",
            "Okio (Square)",
            "Accompanist (Google)",
            "Guava ListenableFuture (Google)",
            "JSpecify (The JSpecify Authors)",
        )
        assertEquals("清单改了这里也要跟着改", names.size, AboutLibraries.size)
        for (name in names) composeRule.onNode(hasText(name) and hasText("Apache License 2.0")).performScrollTo().assertIsDisplayed()
    }
}
