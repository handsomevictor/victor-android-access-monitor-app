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

    private fun showAbout(version: String?) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                AboutScreen(version = version, onBack = { events += "back" }, onOpenSource = { events += "source" })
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
        assertEquals(4, composeRule.onAllNodes(hasText("Remove") and hasClickAction()).fetchSemanticsNodes().size)
        composeRule.onNodeWithText(empty).assertDoesNotExist()
    }

    @Test
    fun `本 App 已经没有记录的 App - 只写包名，点不进详情，但还能移除`() {
        showTrust(SettingsSamples.trusted)
        composeRule.onNode(hasText(SettingsSamples.GONE) and hasText("Not installed from an app store")).assertIsDisplayed()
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
    fun `关于 - 版本、源码地址、许可`() {
        showAbout("1.2.3")
        composeRule.onNode(hasText("Version") and hasText("1.2.3")).assertIsDisplayed()
        composeRule.onNode(hasText("Source code") and hasText("https://github.com/handsomevictor/victor-android-access-monitor-app")).assertIsDisplayed()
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
        composeRule.onNode(hasText("Source code") and hasClickAction()).performClick()
        assertEquals(listOf("source"), events)
        composeRule.onNode(hasText("Version") and hasClickAction()).assertDoesNotExist()
        composeRule.onNode(hasText("License") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun `关于 - 隐私声明四句话都在`() {
        showAbout("1.2.3")
        val lines = listOf(
            "Everything the app records stays on this phone, in the app's own private storage. Uninstalling the app deletes all of it.",
            "The app only reads. It never changes other apps or system settings.",
            "No analytics, no crash reporting, no ads.",
            "The app goes online for one thing only: checking for and downloading its own updates from GitHub. Nothing it has recorded about your apps is sent anywhere. You can turn the automatic check off in Settings.",
        )
        for (line in lines) composeRule.onNodeWithText(line).performScrollTo().assertIsDisplayed()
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
