package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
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

    private fun capture(name: String, dark: Boolean, state: UpdateUiState) {
        composeRule.setContent { AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { UpdateScreen(state, UpdateActions()) } }
        composeRule.captureScreen(name)
    }

    @Test
    fun update_idle_light_en() = capture("update_idle_light_en", dark = false, UpdateSamples.state(UpdateStatus.Idle))

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun update_available_dark_zh() =
        capture("update_available_dark_zh", dark = true, UpdateSamples.state(UpdateStatus.Available(UpdateSamples.release)))

    @Test
    @Config(fontScale = 2.0f)
    fun update_downloading_light_en_font200() =
        capture("update_downloading_light_en_font200", dark = false, UpdateSamples.state(UpdateStatus.Downloading(UpdateSamples.release, 1_048_576)))

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun update_failed_dark_zh_font200() =
        capture("update_failed_dark_zh_font200", dark = true, UpdateSamples.state(UpdateStatus.Failed(UpdateFailure.NO_RELEASE, null)))

    @Test
    fun update_installing_dark_en() =
        capture("update_installing_dark_en", dark = true, UpdateSamples.state(UpdateStatus.Installing(UpdateSamples.release)))

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun update_failed_light_zh() = capture(
        "update_failed_light_zh",
        dark = false,
        UpdateSamples.state(UpdateStatus.Failed(UpdateFailure.SIGNER_MISMATCH, UpdateSamples.release), autoCheck = false),
    )
}
