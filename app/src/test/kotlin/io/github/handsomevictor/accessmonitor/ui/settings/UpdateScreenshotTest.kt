package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import io.github.handsomevictor.accessmonitor.update.UpdateStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 更新页的截图。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class UpdateScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** @param scrollTo 拍之前滚到写着这些字的地方。 */
    private fun capture(name: String, dark: Boolean, state: UpdateUiState, scrollTo: String? = null) {
        composeRule.setContent { AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { UpdateScreen(state, UpdateActions()) } }
        if (scrollTo != null) composeRule.onNode(hasText(scrollTo, substring = true)).performScrollTo()
        composeRule.captureScreen(name)
    }

    @Test
    fun update_idle_light_en() = capture("update_idle_light_en", dark = false, UpdateSamples.state(UpdateStatus.Idle))

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun update_available_dark_zh() =
        capture("update_available_dark_zh", dark = true, UpdateSamples.state(UpdateStatus.Available(UpdateSamples.release), hasToken = true))

    @Test
    @Config(fontScale = 2.0f)
    fun update_downloading_light_en_font200() =
        capture("update_downloading_light_en_font200", dark = false, UpdateSamples.state(UpdateStatus.Downloading(UpdateSamples.release, 1_048_576)))

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun update_failed_dark_zh_font200() =
        capture("update_failed_dark_zh_font200", dark = true, UpdateSamples.state(UpdateStatus.Failed(UpdateFailure.TOKEN_NEEDED, null)))

    @Test
    fun update_installing_dark_en() =
        capture("update_installing_dark_en", dark = true, UpdateSamples.state(UpdateStatus.Installing(UpdateSamples.release), hasToken = true))

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun update_failed_light_zh() = capture(
        "update_failed_light_zh",
        dark = false,
        UpdateSamples.state(UpdateStatus.Failed(UpdateFailure.SIGNER_MISMATCH, UpdateSamples.release), autoCheck = false),
    )

    @Test
    fun update_token_rejected_light_en() = capture(
        "update_token_rejected_light_en",
        dark = false,
        UpdateSamples.state(UpdateStatus.UpToDate, tokenRejected = true),
        scrollTo = "Only needed while",
    )

    /** 输入框里敲了字以后: 只画圆点，不回显。有人把它改成明文显示，这张图会对不上。 */
    @Test
    fun update_token_typed_dark_en() {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = true, dynamicColor = false) { UpdateScreen(UpdateSamples.state(UpdateStatus.Idle), UpdateActions()) }
        }
        composeRule.onNodeWithTag(TestTags.UPDATE_TOKEN_FIELD).performScrollTo().performTextInput("example")
        composeRule.captureScreen("update_token_typed_dark_en")
    }

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun update_token_light_zh_font200() = capture(
        "update_token_light_zh_font200",
        dark = false,
        UpdateSamples.state(UpdateStatus.UpToDate),
        scrollTo = "只有源码仓库还没公开时才需要",
    )
}
