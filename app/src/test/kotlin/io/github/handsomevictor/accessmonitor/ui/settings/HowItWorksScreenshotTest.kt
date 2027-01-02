package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 说明页的截图。
 *
 * 这一页比一屏长，所以分几段拍: 最上面、中间（联不联网）、下面（查不到的）、名词解释展开以后。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class HowItWorksScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** @param scrollTo 拍之前滚到写着这些字的地方。 */
    private fun capture(name: String, dark: Boolean, scrollTo: String? = null, updates: Boolean = true, termsOpen: Boolean = false) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                HowItWorksScreen(updates = updates, onBack = {}, initialTermsOpen = termsOpen)
            }
        }
        if (scrollTo != null) composeRule.onNode(hasText(scrollTo, substring = true)).performScrollTo()
        composeRule.captureScreen(name)
    }

    // ---------------------------------------------------------------- 最上面

    @Test
    fun how_light_en() = capture("how_light_en", dark = false)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun how_dark_zh() = capture("how_dark_zh", dark = true)

    @Test
    @Config(fontScale = 2.0f)
    fun how_dark_en_font200() = capture("how_dark_en_font200", dark = true)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun how_light_zh_font200() = capture("how_light_zh_font200", dark = false)

    // ---------------------------------------------------------------- 中间: 联不联网

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun how_network_light_zh() = capture("how_network_light_zh", dark = false, scrollTo = "不解密，不保存内容")

    /** 没有应用内更新的版本: 只说抓包这一种时候联网。 */
    @Test
    fun how_network_no_update_dark_en() =
        capture("how_network_no_update_dark_en", dark = true, scrollTo = "Nothing is decrypted", updates = false)

    // ---------------------------------------------------------------- 下面: 查不到的，和收着的名词解释

    @Test
    fun how_bottom_light_en() = capture("how_bottom_light_en", dark = false, scrollTo = "What the terms mean")

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun how_bottom_dark_zh() = capture("how_bottom_dark_zh", dark = true, scrollTo = "名词解释")

    @Test
    @Config(fontScale = 2.0f)
    fun how_bottom_light_en_font200() = capture("how_bottom_light_en_font200", dark = false, scrollTo = "What the terms mean")

    // ---------------------------------------------------------------- 名词解释展开以后

    @Test
    fun how_terms_dark_en() = capture("how_terms_dark_en", dark = true, scrollTo = "Shared ID:", termsOpen = true)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun how_terms_light_zh() = capture("how_terms_light_zh", dark = false, scrollTo = "共用编号：", termsOpen = true)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun how_terms_dark_zh_font200() = capture("how_terms_dark_zh_font200", dark = true, scrollTo = "签名：", termsOpen = true)
}
