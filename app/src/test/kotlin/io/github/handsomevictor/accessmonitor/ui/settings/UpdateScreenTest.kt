package io.github.handsomevictor.accessmonitor.ui.settings

import android.content.Context
import android.text.format.Formatter
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import io.github.handsomevictor.accessmonitor.update.UpdateStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 更新页的界面: 每一种状态显示什么、能点什么。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class UpdateScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val events = mutableListOf<String>()
    private val actions = UpdateActions(
        onBack = { events += "back" },
        onCheck = { events += "check" },
        onDownload = { events += "download" },
        onCancel = { events += "cancel" },
        onOpenReleases = { events += "releases" },
        onAutoCheck = { on -> events += "auto $on" },
    )

    private fun show(state: UpdateUiState) {
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { UpdateScreen(state, actions) } }
    }

    private fun show(status: UpdateStatus) = show(UpdateSamples.state(status))

    // 自动检查那一行的说明里也有"Check for updates"这几个字，它是个开关，不算按钮。
    private fun isButton(label: String) = hasText(label, substring = true) and hasClickAction() and !isToggleable()

    private fun button(label: String) = composeRule.onNode(isButton(label)).performScrollTo()

    private fun noButton(label: String) = composeRule.onAllNodes(isButton(label)).assertCountEquals(0)

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

    // ---------------------------------------------------------------- 状态

    @Test
    fun `还没检查过 - 写着现在的版本，有检查的按钮`() {
        show(UpdateStatus.Idle)
        composeRule.onNode(hasText("Installed version") and hasText("0.1.0")).assertIsDisplayed()
        composeRule.onNodeWithText("Not checked yet.").assertIsDisplayed()
        button("Check for updates").performClick()
        assertEquals(listOf("check"), events)
        noButton("Open the release page")
    }

    @Test
    fun `读不到版本号 - 写未知`() {
        show(UpdateSamples.state(UpdateStatus.Idle).copy(currentVersion = null))
        composeRule.onNode(hasText("Installed version") and hasText("Unknown")).assertIsDisplayed()
    }

    @Test
    fun `正在检查 - 没有能点的检查和下载按钮`() {
        show(UpdateStatus.Checking)
        composeRule.onNodeWithText("Checking…").assertIsDisplayed()
        noButton("Check for updates")
        noButton("Download and install")
    }

    @Test
    fun `已经是最新 - 可以再查一次`() {
        show(UpdateStatus.UpToDate)
        composeRule.onNodeWithText("You have the latest version.").assertIsDisplayed()
        button("Check for updates").performClick()
        assertEquals(listOf("check"), events)
    }

    @Test
    fun `有新版本 - 显示版本号、发布说明和带大小的下载按钮`() {
        show(UpdateStatus.Available(UpdateSamples.release))
        composeRule.onNodeWithText("Version 0.1.1 is available").assertIsDisplayed()
        composeRule.onNodeWithText("What's new").assertIsDisplayed()
        composeRule.onNodeWithText("Fixed a crash when the app list is empty.", substring = true).assertIsDisplayed()
        button("Download and install (${size(3_145_728)})").performClick()
        assertEquals(listOf("download"), events)
    }

    @Test
    fun `有新版本但没写发布说明 - 照实说`() {
        show(UpdateStatus.Available(UpdateSamples.release(notes = "  \n")))
        composeRule.onNodeWithText("No release notes.").assertIsDisplayed()
    }

    @Test
    fun `发布说明只当成文字显示，里面的链接点不了`() {
        show(UpdateStatus.Available(UpdateSamples.release(notes = "[click](https://evil.example) <b>bold</b>")))
        composeRule.onNodeWithText("[click](https://evil.example) <b>bold</b>").assertIsDisplayed()
        composeRule.onAllNodes(hasText("click", substring = true) and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun `正在下载 - 显示下了多少，可以取消`() {
        show(UpdateStatus.Downloading(UpdateSamples.release, 1_048_576))
        composeRule.onNodeWithText("Downloading… ${size(1_048_576)} of ${size(3_145_728)}").assertIsDisplayed()
        button("Cancel").performClick()
        assertEquals(listOf("cancel"), events)
        noButton("Download and install")
    }

    @Test
    fun `等系统确认 - 告诉用户去系统的确认框里点，可以取消`() {
        show(UpdateStatus.Installing(UpdateSamples.release))
        composeRule.onNodeWithText("Confirm the update in the system dialog", substring = true).assertIsDisplayed()
        button("Cancel").performClick()
        assertEquals(listOf("cancel"), events)
    }

    @Test
    fun `每一种失败都有自己的一句原因，并且都能在浏览器里打开发布页`() {
        var current: UpdateFailure = UpdateFailure.NO_NETWORK
        val state = androidx.compose.runtime.mutableStateOf(UpdateSamples.state(UpdateStatus.Failed(current, null)))
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { UpdateScreen(state.value, actions) } }
        val seen = HashSet<String>()
        for (failure in UpdateFailure.entries) {
            current = failure
            state.value = UpdateSamples.state(UpdateStatus.Failed(current, null))
            composeRule.waitForIdle()
            val message = context.getString(failure.message)
            assertTrue("$failure 的说明和别的重复了", seen.add(message))
            composeRule.onNodeWithText(message).performScrollTo().assertIsDisplayed()
            button("Open the release page in a browser").assertIsDisplayed()
        }
        assertEquals(UpdateFailure.entries.size, seen.size)
    }

    @Test
    fun `GitHub 上没有发布、GitHub 拒绝请求 - 各有一句话，都让用户去浏览器里看发布页`() {
        val expected = mapOf(
            UpdateFailure.NO_RELEASE to "GitHub didn't find a release for this app.",
            UpdateFailure.REFUSED to "GitHub refused the request.",
        )
        val state = androidx.compose.runtime.mutableStateOf(UpdateSamples.state(UpdateStatus.Idle))
        composeRule.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { UpdateScreen(state.value, actions) } }
        for ((failure, text) in expected) {
            state.value = UpdateSamples.state(UpdateStatus.Failed(failure, null))
            composeRule.waitForIdle()
            composeRule.onNodeWithText(text, substring = true).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("open the releases page in the browser", substring = true).assertIsDisplayed()
            button("Open the release page in a browser").assertIsDisplayed()
        }
    }

    @Test
    fun `检查这一步失败 - 再试是重新检查`() {
        show(UpdateStatus.Failed(UpdateFailure.NO_NETWORK, null))
        button("Try again").performClick()
        button("Open the release page in a browser").performClick()
        assertEquals(listOf("check", "releases"), events)
    }

    @Test
    fun `下载或安装失败 - 再试是重新下载`() {
        show(UpdateStatus.Failed(UpdateFailure.CHECKSUM_MISMATCH, UpdateSamples.release))
        composeRule.onNodeWithText("The downloaded file doesn't match its SHA-256 checksum. It was deleted.").assertIsDisplayed()
        button("Try again").performClick()
        assertEquals(listOf("download"), events)
    }

    // ---------------------------------------------------------------- 自动检查

    @Test
    fun `自动检查的开关显示现在的值，点了把选择交出去`() {
        show(UpdateSamples.state(UpdateStatus.Idle, autoCheck = true))
        val switch = composeRule.onNode(hasText("Check when the app is opened") and isToggleable()).performScrollTo()
        switch.assertIsOn()
        switch.performClick()
        assertEquals(listOf("auto false"), events)
    }

    @Test
    fun `自动检查关着时开关是关的；还没读出来时没有开关`() {
        show(UpdateSamples.state(UpdateStatus.Idle, autoCheck = false))
        composeRule.onNode(hasText("Check when the app is opened") and isToggleable()).performScrollTo().assertIsOff()
    }

    @Test
    fun `设置还没读出来时没有开关`() {
        show(UpdateSamples.state(UpdateStatus.Idle, autoCheck = null))
        composeRule.onAllNodes(isToggleable()).assertCountEquals(0)
    }

    @Test
    fun `页面上写明了什么时候联网 - 更新和抓包两种；更新只连 GitHub；记录不外发`() {
        show(UpdateStatus.Idle)
        composeRule.onNodeWithText(
            "Watchful uses the network only to check for and download its own updates, and to pass other apps' connections on while a capture is running. " +
                "For updates it connects only to GitHub. Nothing it has recorded is sent anywhere.",
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `自动检查的说明 - 关掉以后只在点了检查更新时才检查；不说只在这时联网（抓包也联网）`() {
        show(UpdateStatus.Idle)
        composeRule.onNode(
            hasText("Check when the app is opened") and
                hasText("At most once every 24 hours. When this is off, Watchful checks only when you tap \"Check for updates\"."),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("only goes online", substring = true).assertDoesNotExist()
    }

    @Test
    fun `返回`() {
        show(UpdateStatus.Idle)
        composeRule.onNode(hasClickAction() and androidx.compose.ui.test.hasContentDescription("Back")).performClick()
        assertEquals(listOf("back"), events)
    }
}
