package io.github.handsomevictor.accessmonitor.ui.shell

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.update.AppVersion
import io.github.handsomevictor.accessmonitor.core.update.Release
import io.github.handsomevictor.accessmonitor.core.update.ReleaseAsset
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import io.github.handsomevictor.accessmonitor.update.UpdateStatus
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 总览顶上"有新版本"的横幅: 只在确实有新版本时出现，能点进更新页，能关掉。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class UpdateNoticeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun release(patch: Int) = Release(
        AppVersion(0, 1, patch),
        "",
        ReleaseAsset("app.apk", "https://api.github.com/repos/example/example/releases/assets/1", 1_000),
        ReleaseAsset("app.apk.sha256", "https://api.github.com/repos/example/example/releases/assets/2", 80),
    )

    private val status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    private var opened = 0

    private fun show() {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                val current by status.collectAsState()
                UpdateNotice(status = current, onOpen = { opened++ })
            }
        }
    }

    private fun banners() = composeRule.onAllNodes(hasText("is available", substring = true))

    @Test
    fun `没有新版本的各种状态下都不出现`() {
        show()
        val quiet = listOf(
            UpdateStatus.Idle,
            UpdateStatus.Checking,
            UpdateStatus.UpToDate,
            UpdateStatus.Failed(UpdateFailure.NO_NETWORK, null),
            UpdateStatus.Downloading(release(1), 10),
            UpdateStatus.Installing(release(1)),
        )
        for (state in quiet) {
            status.value = state
            composeRule.waitForIdle()
            banners().assertCountEquals(0)
        }
    }

    @Test
    fun `有新版本 - 写着版本号，点查看去更新页`() {
        status.value = UpdateStatus.Available(release(1))
        show()
        composeRule.onNodeWithText("Version 0.1.1 of Access Monitor is available.").assertIsDisplayed()
        composeRule.onNode(hasText("View") and hasClickAction()).performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `关掉以后不再出现；出了更新的版本才再出现`() {
        status.value = UpdateStatus.Available(release(1))
        show()
        composeRule.onNodeWithContentDescription("Dismiss").performClick()
        composeRule.waitForIdle()
        banners().assertCountEquals(0)

        // 同一个版本再查到一次，不重新弹。
        status.value = UpdateStatus.Checking
        status.value = UpdateStatus.Available(release(1))
        composeRule.waitForIdle()
        banners().assertCountEquals(0)

        status.value = UpdateStatus.Available(release(2))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Version 0.1.2 of Access Monitor is available.").assertIsDisplayed()
        assertEquals(0, opened)
    }
}
