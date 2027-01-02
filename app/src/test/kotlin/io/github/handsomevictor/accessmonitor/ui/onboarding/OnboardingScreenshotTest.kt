package io.github.handsomevictor.accessmonitor.ui.onboarding

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 引导页的截图。命令里的包名是编的。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class OnboardingScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val none = Grants(appOpsStats = false, usageAccess = false, notifications = false)
    private val all = Grants(appOpsStats = true, usageAccess = true, notifications = true)
    private val command = "adb shell pm grant com.example.monitor android.permission.GET_APP_OPS_STATS"

    /** @param scrollTo 拍之前滚到写着这些字的地方（大字号时一屏放不下）。 */
    private fun capture(
        name: String,
        dark: Boolean,
        step: OnboardingStep,
        grants: Grants? = none,
        checkedWithoutGrant: Boolean = false,
        restrictedSettingsHint: Boolean = false,
        notificationsDenied: Boolean = false,
        scrollTo: String? = null,
        updates: Boolean = true,
    ) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) {
                OnboardingScreen(
                    OnboardingUiState(step, grants, command, checkedWithoutGrant, restrictedSettingsHint, notificationsDenied, updates),
                    OnboardingActions(),
                )
            }
        }
        if (scrollTo != null) composeRule.onNode(hasText(scrollTo, substring = true)).performScrollTo()
        composeRule.captureScreen(name)
    }

    @Test
    fun intro_light_en() = capture("onboarding_intro_light_en", dark = false, OnboardingStep.INTRO)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun intro_dark_zh() = capture("onboarding_intro_dark_zh", dark = true, OnboardingStep.INTRO)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun intro_light_zh_font200() = capture("onboarding_intro_light_zh_font200", dark = false, OnboardingStep.INTRO)

    /** 没有应用内更新的版本: "什么时候联网"那一条只说抓包这一种。 */
    @Test
    fun intro_no_update_dark_en() = capture("onboarding_intro_no_update_dark_en", dark = true, OnboardingStep.INTRO, updates = false)

    @Test
    fun usage_dark_en() = capture("onboarding_usage_dark_en", dark = true, OnboardingStep.USAGE)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun usage_restricted_light_zh() =
        capture("onboarding_usage_restricted_light_zh", dark = false, OnboardingStep.USAGE, restrictedSettingsHint = true)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun usage_granted_light_zh() = capture("onboarding_usage_granted_light_zh", dark = false, OnboardingStep.USAGE, grants = all)

    @Test
    fun access_light_en() = capture("onboarding_access_light_en", dark = false, OnboardingStep.ACCESS)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun access_checked_dark_zh() =
        capture("onboarding_access_checked_dark_zh", dark = true, OnboardingStep.ACCESS, checkedWithoutGrant = true)

    @Test
    @Config(fontScale = 2.0f)
    fun access_light_en_font200() = capture("onboarding_access_light_en_font200", dark = false, OnboardingStep.ACCESS, scrollTo = "Copy command")

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun access_light_zh() = capture("onboarding_access_light_zh", dark = false, OnboardingStep.ACCESS)

    // 字体放大以后四步比一屏长: 再拍一张最后一步和"检查"按钮。
    @Test
    @Config(fontScale = 2.0f)
    fun access_check_light_en_font200() =
        capture("onboarding_access_check_light_en_font200", dark = false, OnboardingStep.ACCESS, scrollTo = "With it")

    @Test
    fun access_granted_dark_en() = capture("onboarding_access_granted_dark_en", dark = true, OnboardingStep.ACCESS, grants = all)

    @Test
    fun notifications_light_en() = capture("onboarding_notifications_light_en", dark = false, OnboardingStep.NOTIFICATIONS)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun notifications_dark_zh() = capture("onboarding_notifications_dark_zh", dark = true, OnboardingStep.NOTIFICATIONS)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun notifications_dark_zh_font200() =
        capture("onboarding_notifications_dark_zh_font200", dark = true, OnboardingStep.NOTIFICATIONS, scrollTo = "不允许也可以")

    // 刚才没有允许: 按钮换成"打开通知设置"。
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun notifications_denied_light_zh() =
        capture("onboarding_notifications_denied_light_zh", dark = false, OnboardingStep.NOTIFICATIONS, notificationsDenied = true)
}
