package io.github.handsomevictor.accessmonitor.ui.settings

import android.content.Context
import android.text.format.Formatter
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import io.github.handsomevictor.accessmonitor.update.UpdateStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 更新页的界面: 每一种状态显示什么、能点什么。测试里的 token 只写 `example` 这个词。 */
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
        onSaveToken = { text -> events += "save $text" },
        onClearToken = { events += "clear" },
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
    fun `页面上写明了只连 GitHub`() {
        show(UpdateStatus.Idle)
        composeRule.onNodeWithText("only connects to GitHub", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("only ever sent to api.github.com", substring = true).performScrollTo().assertIsDisplayed()
    }

    // ---------------------------------------------------------------- token

    private fun field() = composeRule.onNodeWithTag(TestTags.UPDATE_TOKEN_FIELD).performScrollTo()

    @Test
    fun `没存 token - 有输入框，没输入时不能保存`() {
        show(UpdateSamples.state(UpdateStatus.Idle, hasToken = false))
        field().assertIsDisplayed()
        button("Save").assertIsNotEnabled()
        noButton("Clear")
    }

    @Test
    fun `粘贴以后保存 - 内容交出去，输入框清空；输入框是密码框`() {
        show(UpdateSamples.state(UpdateStatus.Idle, hasToken = false))
        // 密码框: 屏幕上不回显，读屏软件也不读内容。（屏幕上实际画出来的样子要在模拟器上看。）
        field().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        field().performTextInput("example")
        button("Save").assertIsEnabled().performClick()
        assertEquals(listOf("save example"), events)
        button("Save").assertIsNotEnabled()
    }

    @Test
    fun `输入的内容不进界面状态 - 页面被系统回收再回来以后输入框是空的`() {
        val tester = StateRestorationTester(composeRule)
        tester.setContent { AccessMonitorTheme(darkTheme = false, dynamicColor = false) { UpdateScreen(UpdateSamples.state(UpdateStatus.Idle), actions) } }
        field().performTextInput("example")
        button("Save").assertIsEnabled()
        tester.emulateSavedInstanceStateRestore()
        button("Save").assertIsNotEnabled()
    }

    @Test
    fun `粘贴的内容不被接受 - 有一句说明`() {
        show(UpdateSamples.state(UpdateStatus.Idle, hasToken = false, tokenRejected = true))
        composeRule.onNodeWithText("That doesn't look like a token", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `存了 token - 只显示已设置和清除，没有输入框`() {
        show(UpdateSamples.state(UpdateStatus.Idle, hasToken = true))
        composeRule.onNode(hasText("Token") and hasText("Set")).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodes(hasTestTag(TestTags.UPDATE_TOKEN_FIELD)).assertCountEquals(0)
        button("Clear").performClick()
        assertEquals(listOf("clear"), events)
    }

    @Test
    fun `还不知道存没存 - 写正在查看，不显示输入框`() {
        show(UpdateSamples.state(UpdateStatus.Idle, hasToken = null))
        composeRule.onNode(hasText("Token") and hasText("Checking…")).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodes(hasTestTag(TestTags.UPDATE_TOKEN_FIELD)).assertCountEquals(0)
    }

    @Test
    fun `返回`() {
        show(UpdateStatus.Idle)
        composeRule.onNode(hasClickAction() and androidx.compose.ui.test.hasContentDescription("Back")).performClick()
        assertEquals(listOf("back"), events)
    }
}
