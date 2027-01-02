package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import io.github.handsomevictor.accessmonitor.captureDialog
import io.github.handsomevictor.accessmonitor.captureScreen
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.export.ExportFailure
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 设置页、已信任的提示页、关于页的截图。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class SettingsScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** @param scrollTo 拍之前滚到写着这些字的地方（这几页都比一屏长）。 */
    private fun capture(name: String, dark: Boolean, scrollTo: String? = null, content: @Composable () -> Unit) {
        composeRule.setContent { AccessMonitorTheme(darkTheme = dark, dynamicColor = false, content = content) }
        if (scrollTo != null) composeRule.onNode(hasText(scrollTo, substring = true)).performScrollTo()
        composeRule.captureScreen(name)
    }

    private fun dialog(name: String, dark: Boolean, which: SettingsDialog, state: SettingsUiState = SettingsSamples.loaded) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = dark, dynamicColor = false) { SettingsScreen(state, SettingsActions(), initialDialog = which) }
        }
        composeRule.captureDialog(name)
    }

    private val changed = SettingsSamples.loaded.copy(
        settings = SettingsSamples.loaded.settings!!.copy(
            snapshotEnabled = false,
            retention = RetentionPeriod.DAYS_365,
            themeMode = ThemeMode.DARK,
            dynamicColor = false,
        ),
        trustCount = 0,
    )

    // ---------------------------------------------------------------- 设置页

    @Test
    fun settings_light_en() = capture("settings_light_en", dark = false) { SettingsScreen(SettingsSamples.loaded, SettingsActions()) }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun settings_bottom_dark_zh() =
        capture("settings_bottom_dark_zh", dark = true, scrollTo = "关于") { SettingsScreen(changed, SettingsActions()) }

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun settings_dark_zh_font200() =
        capture("settings_dark_zh_font200", dark = true) { SettingsScreen(SettingsSamples.loaded, SettingsActions()) }

    @Test
    @Config(fontScale = 2.0f)
    fun settings_monitoring_light_en_font200() =
        capture("settings_monitoring_light_en_font200", dark = false, scrollTo = "Storage used") { SettingsScreen(changed, SettingsActions()) }

    @Test
    fun settings_loading_dark_en() =
        capture("settings_loading_dark_en", dark = true) { SettingsScreen(SettingsSamples.loading, SettingsActions()) }

    @Test
    fun settings_retention_dialog_light_en() = dialog("settings_retention_dialog_light_en", dark = false, SettingsDialog.RETENTION)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun settings_retention_dialog_dark_zh_font200() =
        dialog("settings_retention_dialog_dark_zh_font200", dark = true, SettingsDialog.RETENTION, changed)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun settings_theme_dialog_dark_zh() = dialog("settings_theme_dialog_dark_zh", dark = true, SettingsDialog.THEME)

    @Test
    @Config(fontScale = 2.0f)
    fun settings_language_dialog_light_en_font200() =
        dialog("settings_language_dialog_light_en_font200", dark = false, SettingsDialog.LANGUAGE)

    // ---------------------------------------------------------------- 通知、导出、清除

    /** 系统里已经允许了通知。 */
    private val allowed = SettingsSamples.loaded.copy(grants = SettingsSamples.grants.copy(notifications = true))

    /** 系统里还没允许通知: 开关灰着、显示成关，下面一句原因和"允许通知"。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun settings_notifications_blocked_light_zh() =
        capture("settings_notifications_blocked_light_zh", dark = false, scrollTo = "通知哪些变化") { SettingsScreen(SettingsSamples.loaded, SettingsActions()) }

    /** 系统里把这一类通知关了: 入口是"打开通知设置"。 */
    @Test
    @Config(fontScale = 2.0f)
    fun settings_notifications_channel_off_dark_en_font200() =
        capture("settings_notifications_channel_off_dark_en_font200", dark = true, scrollTo = "What to notify about") {
            SettingsScreen(allowed.copy(noticeChannelOn = false), SettingsActions())
        }

    /** 自动检查关着: 只有一句原因，没有按钮。 */
    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun settings_notifications_checks_off_light_zh_font200() =
        capture("settings_notifications_checks_off_light_zh_font200", dark = false, scrollTo = "通知哪些变化") {
            SettingsScreen(allowed.copy(settings = SettingsSamples.loaded.settings!!.copy(snapshotEnabled = false)), SettingsActions())
        }

    @Test
    @Config(fontScale = 2.0f)
    fun settings_notifications_dark_en_font200() =
        capture("settings_notifications_dark_en_font200", dark = true, scrollTo = "What to notify about") { SettingsScreen(allowed, SettingsActions()) }

    // ---------------------------------------------------------------- 联网

    /** 有应用内更新的版本，有联网权限: 说两种时候。滚到这一组的最后一段，整组都在屏幕里。 */
    @Test
    fun settings_network_light_en() =
        capture("settings_network_light_en", dark = false, scrollTo = "To keep Watchful off the network") {
            SettingsScreen(SettingsSamples.withUpdates, SettingsActions())
        }

    /** 没有应用内更新的版本（调试版），联网权限被关掉了: 只说抓包这一种时候，不提更新。 */
    @Test
    @Config(qualifiers = "+zh-rCN")
    fun settings_network_denied_dark_zh() =
        capture("settings_network_denied_dark_zh", dark = true, scrollTo = "不开抓包") {
            SettingsScreen(SettingsSamples.loaded.copy(networkAllowed = false), SettingsActions())
        }

    /** 有应用内更新的版本，联网权限被关掉了，大字体: 最长的那几句都在。 */
    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun settings_network_denied_light_zh_font200() =
        capture("settings_network_denied_light_zh_font200", dark = false, scrollTo = "不想让它联网") {
            SettingsScreen(SettingsSamples.withUpdates.copy(networkAllowed = false), SettingsActions())
        }

    @Test
    @Config(fontScale = 2.0f)
    fun settings_network_denied_dark_en_font200() =
        capture("settings_network_denied_dark_en_font200", dark = true, scrollTo = "To keep Watchful off the network") {
            SettingsScreen(SettingsSamples.withUpdates.copy(networkAllowed = false), SettingsActions())
        }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun settings_data_light_zh() =
        capture("settings_data_light_zh", dark = false, scrollTo = "清除所有数据") { SettingsScreen(allowed, SettingsActions()) }

    /** 导出失败、清除成功: 结果直接写在各自那一行上。 */
    @Test
    @Config(fontScale = 2.0f)
    fun settings_data_result_dark_en_font200() =
        capture("settings_data_result_dark_en_font200", dark = true, scrollTo = "Clear all data") {
            SettingsScreen(allowed.copy(export = ExportStatus.Failed(ExportFailure.WRITE), clear = ClearStatus.DONE), SettingsActions())
        }

    @Test
    fun settings_data_exported_light_en() =
        capture("settings_data_exported_light_en", dark = false, scrollTo = "Clear all data") {
            SettingsScreen(allowed.copy(export = ExportStatus.Done(12_480)), SettingsActions())
        }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun settings_notice_kinds_dialog_light_zh() = dialog("settings_notice_kinds_dialog_light_zh", dark = false, SettingsDialog.NOTICE_KINDS)

    @Test
    @Config(fontScale = 2.0f)
    fun settings_notice_kinds_dialog_dark_en_font200() = dialog(
        "settings_notice_kinds_dialog_dark_en_font200",
        dark = true,
        SettingsDialog.NOTICE_KINDS,
        allowed.copy(settings = allowed.settings!!.copy(noticeKinds = setOf(NoticeKind.DENIED_ACCESS, NoticeKind.SPECIAL_ACCESS))),
    )

    @Test
    fun settings_export_dialog_light_en() = dialog("settings_export_dialog_light_en", dark = false, SettingsDialog.EXPORT)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun settings_export_dialog_dark_zh_font200() = dialog("settings_export_dialog_dark_zh_font200", dark = true, SettingsDialog.EXPORT)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun settings_clear_dialog_dark_zh() = dialog("settings_clear_dialog_dark_zh", dark = true, SettingsDialog.CLEAR)

    @Test
    @Config(fontScale = 2.0f)
    fun settings_clear_dialog_light_en_font200() = dialog("settings_clear_dialog_light_en_font200", dark = false, SettingsDialog.CLEAR)

    // ---------------------------------------------------------------- 已信任的提示

    private fun trust(name: String, dark: Boolean, empty: Boolean = false) = capture(name, dark) {
        TrustListScreen(items = if (empty) emptyList() else SettingsSamples.trusted, onBack = {}, onRemove = { _, _ -> }, onOpenApp = {})
    }

    @Test
    fun trust_light_en() = trust("trust_light_en", dark = false)

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun trust_dark_zh_font200() = trust("trust_dark_zh_font200", dark = true)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun trust_empty_light_zh() = trust("trust_empty_light_zh", dark = false, empty = true)

    @Test
    @Config(fontScale = 2.0f)
    fun trust_dark_en_font200() = trust("trust_dark_en_font200", dark = true)

    // ---------------------------------------------------------------- 关于

    private fun about(name: String, dark: Boolean, scrollTo: String? = null) =
        capture(name, dark, scrollTo) { AboutScreen(version = "1.2.3", updates = true, onBack = {}, onOpenSource = {}, onHowItWorks = {}) }

    @Test
    fun about_light_en() = about("about_light_en", dark = false)

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun about_libraries_dark_zh() = about("about_libraries_dark_zh", dark = true, scrollTo = "JSpecify")

    @Test
    @Config(qualifiers = "+zh-rCN", fontScale = 2.0f)
    fun about_dark_zh_font200() = about("about_dark_zh_font200", dark = true)

    @Test
    @Config(fontScale = 2.0f)
    fun about_dark_en_font200() = about("about_dark_en_font200", dark = true)
}
