package io.github.handsomevictor.accessmonitor.ui.settings

import android.content.Context
import android.text.format.Formatter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import io.github.handsomevictor.accessmonitor.export.ExportFailure
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingStep
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 设置页的界面: 每一项显示现在的值，点了以后把用户的选择交出去。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class SettingsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = mutableListOf<String>()
    private val actions = SettingsActions(
        onBack = { events += "back" },
        onGrant = { step: OnboardingStep -> events += "grant $step" },
        onSnapshot = { on -> events += "snapshot $on" },
        onRetention = { period -> events += "retention $period" },
        onTrustList = { events += "trust" },
        onThemeMode = { mode -> events += "theme $mode" },
        onLanguage = { language -> events += "language $language" },
        onDynamicColor = { on -> events += "dynamic $on" },
        onNotifications = { on -> events += "notify $on" },
        onNotificationSettings = { events += "notification settings" },
        onNoticeKind = { kind, on -> events += "kind $kind $on" },
        onExport = { events += "export" },
        onClear = { events += "clear" },
        onUpdate = { events += "update" },
        onHowItWorks = { events += "how" },
        onDiagnostics = { events += "diagnostics" },
        onAbout = { events += "about" },
    )

    private fun show(state: SettingsUiState) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
    }

    private fun with(change: (UserSettings) -> UserSettings) = SettingsSamples.loaded.copy(settings = change(UserSettings()))

    /** 写着 [title] 和 [summary] 的那一行。页面比一屏长，先滚到它。 */
    private fun row(title: String, summary: String): SemanticsNodeInteraction =
        composeRule.onNode(hasText(title) and hasText(summary) and !hasAnyAncestor(isDialog())).performScrollTo()

    private fun switch(title: String) = composeRule.onNode(hasText(title) and isToggleable()).performScrollTo()

    private fun option(label: String) = composeRule.onNode(hasText(label) and isSelectable() and hasAnyAncestor(isDialog()))

    private fun noDialog() = composeRule.onNode(isDialog()).assertDoesNotExist()

    // ---------------------------------------------------------------- 显示

    @Test
    fun `默认设置 - 每一项都写着现在的值`() {
        show(SettingsSamples.loaded)
        row("Usage access", "On").assertIsDisplayed()
        row("Access records", "Not granted yet").assertIsDisplayed()
        row("Notifications (optional)", "Not allowed yet").assertIsDisplayed()
        switch("Automatic checks").assertIsOn()
        row("Automatic checks", "About every 6 hours, only while the phone is idle and the battery isn't low").assertIsDisplayed()
        row("Keep history for", "90 days").assertIsDisplayed()
        row("Trusted alerts", "3 alerts").assertIsDisplayed()
        val context: Context = ApplicationProvider.getApplicationContext()
        row("Storage used", Formatter.formatShortFileSize(context, 1_572_864) + " used by Watchful's records").assertIsDisplayed()
        row("Language", "Follow system").assertIsDisplayed()
        row("Theme", "Follow system").assertIsDisplayed()
        switch("Use wallpaper colors").assertIsOn()
        row("How Watchful works", "What it reads, where it keeps it, network and battery use").assertIsDisplayed()
        row("Diagnostics", "See which kinds of data can be read right now").assertIsDisplayed()
        row("About", "Version, source code, license and privacy").assertIsDisplayed()
        noDialog()
    }

    @Test
    fun `其他 - 没有更新那一行时，从上到下是说明页、诊断、关于`() {
        show(SettingsSamples.loaded)
        row("About", "Version, source code, license and privacy").assertIsDisplayed()
        val tops = listOf("How Watchful works", "Diagnostics", "About").map { top(it) }
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.toSet().size)
    }

    @Test
    fun `其他 - 有更新那一行时，从上到下是更新、说明页、诊断、关于`() {
        show(SettingsSamples.withUpdates)
        row("About", "Version, source code, license and privacy").assertIsDisplayed()
        val tops = listOf("Updates", "How Watchful works", "Diagnostics", "About").map { top(it) }
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.toSet().size)
    }

    @Test
    fun `没有应用内更新的版本（调试版）- 没有更新那一行`() {
        show(SettingsSamples.loaded)
        composeRule.onAllNodes(hasText("Updates")).assertCountEquals(0)
    }

    @Test
    fun `有应用内更新 - 更新那一行写着现在的版本，点了去更新页`() {
        show(SettingsSamples.loaded.copy(update = UpdateRow(current = "0.1.0", available = null)))
        row("Updates", "Version 0.1.0").assertIsDisplayed().performClick()
        assertEquals(listOf("update"), events)
        // 别的行还在。
        row("Diagnostics", "See which kinds of data can be read right now").assertIsDisplayed()
    }

    @Test
    fun `已经知道有新版本 - 更新那一行写着新版本`() {
        show(SettingsSamples.loaded.copy(update = UpdateRow(current = "0.1.0", available = "0.1.1")))
        row("Updates", "Version 0.1.1 is available").assertIsDisplayed()
    }

    @Test
    fun `读不到版本号 - 更新那一行写未知`() {
        show(SettingsSamples.loaded.copy(update = UpdateRow(current = null, available = null)))
        row("Updates", "Unknown").assertIsDisplayed()
    }

    @Test
    fun `改过的设置 - 显示改过以后的值；定时快照关了要说清楚后果`() {
        show(
            with { it.copy(snapshotEnabled = false, retention = RetentionPeriod.DAYS_365, themeMode = ThemeMode.DARK, dynamicColor = false) }
                .copy(trustCount = 1),
        )
        switch("Automatic checks").assertIsOff()
        row("Automatic checks", "Off. Data is refreshed only when you open the app.").assertIsDisplayed()
        row("Keep history for", "365 days").assertIsDisplayed()
        row("Trusted alerts", "1 alert").assertIsDisplayed()
        row("Theme", "Dark").assertIsDisplayed()
        switch("Use wallpaper colors").assertIsOff()
    }

    @Test
    fun `已信任的提示是空的 - 写没有，不写 0 条`() {
        show(SettingsSamples.loaded.copy(trustCount = 0))
        row("Trusted alerts", "None").assertIsDisplayed()
    }

    @Test
    fun `还没读出来 - 写正在查看，不拿默认值冒充；开关不显示也点不了`() {
        show(SettingsSamples.loading)
        // 三项授权、定时快照、保留期、已信任的提示、占用空间、通知的开关、通知哪些变化、联网权限、语言、主题。
        assertEquals(12, composeRule.onAllNodes(hasText("Checking…")).fetchSemanticsNodes().size)
        assertEquals("开关", 0, composeRule.onAllNodes(isToggleable()).fetchSemanticsNodes().size)
        composeRule.onNodeWithText("90 days").assertDoesNotExist()
        composeRule.onNodeWithText("Follow system").assertDoesNotExist()
        composeRule.onNodeWithText("None").assertDoesNotExist()

        // 不知道现在选的是哪个，选择框先不弹。
        composeRule.onNode(hasText("Keep history for") and hasClickAction()).performScrollTo().performClick()
        composeRule.onNode(hasText("Theme") and hasClickAction()).performScrollTo().performClick()
        composeRule.onNode(hasText("Language") and hasClickAction()).performScrollTo().performClick()
        noDialog()
        assertEquals(emptyList<String>(), events)
    }

    // ---------------------------------------------------------------- 开关

    @Test
    fun `定时快照 - 点整行就是拨开关，交出去的是拨完以后的值`() {
        show(SettingsSamples.loaded)
        switch("Automatic checks").performClick()
        assertEquals(listOf("snapshot false"), events)
    }

    @Test
    fun `定时快照关着时点一下 - 交出去的是打开`() {
        show(with { it.copy(snapshotEnabled = false) })
        switch("Automatic checks").performClick()
        assertEquals(listOf("snapshot true"), events)
    }

    @Test
    fun `壁纸取色 - 开关两个方向都对`() {
        var state by mutableStateOf(SettingsSamples.loaded)
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
        switch("Use wallpaper colors").performClick()
        state = with { it.copy(dynamicColor = false) }
        switch("Use wallpaper colors").assertIsOff().performClick()
        assertEquals(listOf("dynamic false", "dynamic true"), events)
    }

    // ---------------------------------------------------------------- 选择框

    @Test
    fun `保留期 - 点一行弹出三个选项，现在的那个是选中的，下面说明什么时候生效`() {
        show(SettingsSamples.loaded)
        composeRule.onNode(hasText("Keep history for") and hasClickAction()).performScrollTo().performClick()
        option("30 days").assertIsNotSelected()
        option("90 days").assertIsSelected()
        option("365 days").assertIsNotSelected()
        composeRule.onNode(hasText("Older history is deleted about once a day", substring = true)).assertIsDisplayed()
        assertEquals("只是打开，还没选", emptyList<String>(), events)
    }

    @Test
    fun `保留期 - 选中的是设置里现在的值，不是默认值`() {
        show(with { it.copy(retention = RetentionPeriod.DAYS_30) })
        composeRule.onNode(hasText("Keep history for") and hasClickAction()).performScrollTo().performClick()
        option("30 days").assertIsSelected()
        option("90 days").assertIsNotSelected()
    }

    @Test
    fun `保留期 - 点一个选项就生效并关掉`() {
        show(SettingsSamples.loaded)
        composeRule.onNode(hasText("Keep history for") and hasClickAction()).performScrollTo().performClick()
        option("30 days").performClick()
        assertEquals(listOf("retention DAYS_30"), events)
        noDialog()
    }

    @Test
    fun `保留期 - 每个选项交出去的都是它自己`() {
        show(SettingsSamples.loaded)
        for ((label, period) in listOf("30 days" to "DAYS_30", "90 days" to "DAYS_90", "365 days" to "DAYS_365")) {
            composeRule.onNode(hasText("Keep history for") and hasClickAction()).performScrollTo().performClick()
            option(label).performClick()
            assertEquals("retention $period", events.last())
        }
        assertEquals(3, events.size)
    }

    @Test
    fun `选择框点取消 - 什么都不改`() {
        show(SettingsSamples.loaded)
        composeRule.onNode(hasText("Keep history for") and hasClickAction()).performScrollTo().performClick()
        composeRule.onNode(hasText("Cancel") and hasClickAction()).performClick()
        noDialog()
        composeRule.onNode(hasText("Theme") and hasClickAction()).performScrollTo().performClick()
        composeRule.onNode(hasText("Cancel") and hasClickAction()).performClick()
        noDialog()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `主题 - 三个选项，现在的那个是选中的，点一个就生效并关掉`() {
        show(with { it.copy(themeMode = ThemeMode.LIGHT) })
        composeRule.onNode(hasText("Theme") and hasClickAction()).performScrollTo().performClick()
        option("Follow system").assertIsNotSelected()
        option("Light").assertIsSelected()
        option("Dark").assertIsNotSelected()
        // 保留期的说明不该出现在主题的选择框里。
        composeRule.onNode(hasText("Older history", substring = true)).assertDoesNotExist()
        option("Dark").performClick()
        assertEquals(listOf("theme DARK"), events)
        noDialog()
    }

    @Test
    fun `主题 - 每个选项交出去的都是它自己`() {
        show(SettingsSamples.loaded)
        for ((label, mode) in listOf("Follow system" to "SYSTEM", "Light" to "LIGHT", "Dark" to "DARK")) {
            composeRule.onNode(hasText("Theme") and hasClickAction()).performScrollTo().performClick()
            option(label).performClick()
            assertEquals("theme $mode", events.last())
        }
        assertEquals(3, events.size)
    }

    @Test
    fun `语言 - 三个选项，名字用各自的语言写；现在的那个是选中的，点一个就生效并关掉`() {
        show(SettingsSamples.loaded.copy(language = AppLanguage.ENGLISH))
        row("Language", "English").assertIsDisplayed()
        composeRule.onNode(hasText("Language") and hasClickAction()).performScrollTo().performClick()
        option("Follow system").assertIsNotSelected()
        option("English").assertIsSelected()
        option("简体中文").assertIsNotSelected()
        option("简体中文").performClick()
        assertEquals(listOf("language CHINESE"), events)
        noDialog()
    }

    @Test
    fun `语言 - 每个选项交出去的都是它自己`() {
        show(SettingsSamples.loaded)
        for ((label, language) in listOf("Follow system" to "SYSTEM", "English" to "ENGLISH", "简体中文" to "CHINESE")) {
            composeRule.onNode(hasText("Language") and hasClickAction()).performScrollTo().performClick()
            option(label).performClick()
            assertEquals("language $language", events.last())
        }
        assertEquals(3, events.size)
    }

    @Test
    fun `选择框开着的时候界面被系统重建（比如转屏）- 选择框还在`() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(SettingsSamples.loaded, actions) }
        }
        composeRule.onNode(hasText("Theme") and hasClickAction()).performScrollTo().performClick()
        restoration.emulateSavedInstanceStateRestore()
        option("Follow system").assertIsSelected()
        option("Dark").performClick()
        assertEquals(listOf("theme DARK"), events)
    }

    // ---------------------------------------------------------------- 通知

    private fun allowed(state: SettingsUiState = SettingsSamples.loaded) =
        state.copy(grants = SettingsSamples.grants.copy(notifications = true))

    private fun checkbox(label: String) = composeRule.onNode(hasText(label) and isToggleable() and hasAnyAncestor(isDialog()))

    @Test
    fun `通知 - 开关开着，旁边写明不是实时的；默认六种都通知`() {
        show(allowed())
        switch("Notify me about changes").assertIsOn()
        composeRule.onNode(hasText("Not instant: Watchful checks about every 6 hours, while the phone is idle", substring = true))
            .performScrollTo().assertIsDisplayed()
        composeRule.onNode(hasText("can wait until the next check", substring = true)).assertIsDisplayed()
        row("What to notify about", "All 6 kinds of change").assertIsDisplayed()
        // 发得出去: 开关能拨，没有"不可用"。
        switch("Notify me about changes").assertIsEnabled().assert(!hasStateDescription("Unavailable"))
        composeRule.onNodeWithText("Allow notifications").assertDoesNotExist()
        composeRule.onNodeWithText("Open notification settings").assertDoesNotExist()
    }

    /** 发不出通知时的那个开关: 灰的、显示成关着、点不动，读屏读成"不可用"，带着 [reason]。 */
    private fun assertBlocked(reason: String) {
        val blocked = switch("Notify me about changes")
        blocked.assertIsOff().assertIsNotEnabled()
        blocked.assert(hasStateDescription("Unavailable"))
        blocked.assert(hasText(reason))
        // "通知哪些变化"也不可用: 点不开选择框。
        val kinds = composeRule.onNode(hasText("What to notify about") and !hasAnyAncestor(isDialog())).performScrollTo()
        kinds.assertIsNotEnabled().assert(hasStateDescription("Unavailable"))
        kinds.assert(!hasClickAction())
    }

    @Test
    fun `通知发不出 - 系统里还没允许 - 开关灰着显示成关，一句原因，一个去允许的入口；偏好没有被改`() {
        // 设置里是开着的，自动检查也开着: 只有权限这一个原因。
        show(SettingsSamples.loaded)
        assertBlocked("The system isn't letting Watchful send notifications yet.")
        composeRule.onNodeWithText("Allow notifications").performScrollTo().performClick()
        assertEquals(listOf("grant NOTIFICATIONS"), events)
        composeRule.onNodeWithText("Open notification settings").assertDoesNotExist()
    }

    @Test
    fun `通知发不出 - 系统里把这一类通知关了 - 开关灰着显示成关，一句原因，一个去通知设置的入口`() {
        show(allowed().copy(noticeChannelOn = false))
        assertBlocked("This kind of notification is turned off in the phone's settings.")
        composeRule.onNodeWithText("Open notification settings").performScrollTo().performClick()
        assertEquals(listOf("notification settings"), events)
        composeRule.onNodeWithText("Allow notifications").assertDoesNotExist()
    }

    @Test
    fun `通知发不出 - 自动检查关着 - 开关灰着显示成关，一句原因说去上面打开；没有别的按钮`() {
        show(allowed(with { it.copy(snapshotEnabled = false) }).copy(noticeChannelOn = true))
        assertBlocked("Automatic checks are off, so there is nothing to send. Turn on “Automatic checks” under Monitoring above first.")
        composeRule.onNodeWithText("Allow notifications").assertDoesNotExist()
        composeRule.onNodeWithText("Open notification settings").assertDoesNotExist()
    }

    @Test
    fun `通知发不出 - 几个原因同时有时只说最先要处理的那一个`() {
        // 权限没给、这一类也关了、自动检查也关着: 只说权限。
        var state by mutableStateOf(with { it.copy(snapshotEnabled = false) }.copy(noticeChannelOn = false))
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
        assertBlocked("The system isn't letting Watchful send notifications yet.")
        composeRule.onNodeWithText("This kind of notification is turned off", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Automatic checks are off, so there is nothing to send", substring = true).assertDoesNotExist()
        // 权限给了: 轮到这一类通知。
        state = state.copy(grants = SettingsSamples.grants.copy(notifications = true))
        assertBlocked("This kind of notification is turned off in the phone's settings.")
        composeRule.onNodeWithText("Automatic checks are off, so there is nothing to send", substring = true).assertDoesNotExist()
        // 这一类也打开了: 最后才是自动检查。
        state = state.copy(noticeChannelOn = true)
        assertBlocked("Automatic checks are off, so there is nothing to send. Turn on “Automatic checks” under Monitoring above first.")
    }

    @Test
    fun `通知发不出的原因消除以后 - 开关回到用户原来的选择 - 原来开着的还是开着，原来关着的还是关着`() {
        var state by mutableStateOf(SettingsSamples.loaded)
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
        for (chosen in listOf(true, false)) {
            events.clear()
            state = with { it.copy(notificationsEnabled = chosen) }
            // 发不出的时候不管原来选的是什么，都显示成关着；这只是显示，没有去改设置。
            assertBlocked("The system isn't letting Watchful send notifications yet.")
            assertEquals(emptyList<String>(), events)
            // 权限给了以后，开关是原来的选择，能拨。
            state = state.copy(grants = SettingsSamples.grants.copy(notifications = true))
            val restored = switch("Notify me about changes").assertIsEnabled()
            if (chosen) restored.assertIsOn() else restored.assertIsOff()
            composeRule.onNode(hasText("What to notify about") and hasClickAction()).assertExists()
            restored.performClick()
            assertEquals(listOf("notify ${!chosen}"), events)
        }
    }

    @Test
    fun `通知 - 还不知道系统里允许了没有、这一类开没开 - 不说发不出，开关照常`() {
        show(SettingsSamples.loaded.copy(grants = null, noticeChannelOn = null))
        switch("Notify me about changes").assertIsOn().assertIsEnabled()
        composeRule.onNodeWithText("Allow notifications").assertDoesNotExist()
    }

    @Test
    fun `通知 - 关了、一种都没选 - 都直接写出来不会收到`() {
        var state by mutableStateOf(allowed(with { it.copy(notificationsEnabled = false) }))
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
        switch("Notify me about changes").assertIsOff()
        row("Notify me about changes", "Off. Nothing is sent.").assertIsDisplayed().performClick()
        assertEquals(listOf("notify true"), events)

        state = allowed(with { it.copy(noticeKinds = emptySet()) })
        row("What to notify about", "Nothing chosen, so nothing is sent").assertIsDisplayed()

        state = allowed(with { it.copy(noticeKinds = setOf(NoticeKind.DENIED_ACCESS, NoticeKind.SMS_SENT)) })
        row("What to notify about", "2 of 6 kinds of change").assertIsDisplayed()
    }

    @Test
    fun `通知哪些变化 - 六种都列出来，勾着的是设置里开着的；点一行就改那一种，框不关`() {
        var state by mutableStateOf(allowed(with { it.copy(noticeKinds = NoticeKind.entries.toSet() - NoticeKind.SMS_SENT) }))
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
        composeRule.onNode(hasText("What to notify about") and hasClickAction()).performScrollTo().performClick()
        val labels = listOf(
            "A permission is off, yet access was recorded" to NoticeKind.DENIED_ACCESS,
            "An app that isn't the default SMS app sent an SMS" to NoticeKind.SMS_SENT,
            "An app's signature was replaced" to NoticeKind.SIGNATURE_REPLACED,
            "Accessibility, notification access, device admin or a keyboard was turned on" to NoticeKind.SPECIAL_ACCESS,
            "A sensitive permission was newly granted" to NoticeKind.PERMISSION_GRANTED,
            "Sensitive data was accessed in the background for the first time" to NoticeKind.BACKGROUND_ACCESS,
        )
        assertEquals(NoticeKind.entries, labels.map { it.second })
        for ((label, kind) in labels) {
            if (kind == NoticeKind.SMS_SENT) checkbox(label).assertIsOff() else checkbox(label).assertIsOn()
        }
        composeRule.onNode(hasText("Anything else is only shown in the app", substring = true)).assertExists()

        checkbox(labels[1].first).performClick()
        checkbox(labels[0].first).performClick()
        assertEquals(listOf("kind SMS_SENT true", "kind DENIED_ACCESS false"), events)
        // 设置变了以后勾跟着变。
        state = allowed(with { it.copy(noticeKinds = NoticeKind.entries.toSet() - NoticeKind.DENIED_ACCESS) })
        checkbox(labels[0].first).assertIsOff()
        checkbox(labels[1].first).assertIsOn()

        composeRule.onNode(hasText("Done") and hasClickAction()).performClick()
        noDialog()
    }

    // ---------------------------------------------------------------- 联网

    /** 页面上正好写着 [text] 的那一段。页面比一屏长，先滚到它。 */
    private fun line(text: String): SemanticsNodeInteraction = composeRule.onNodeWithText(text).performScrollTo()

    /** 写着 [text] 的那一段离页面内容的顶上有多远。不滚动（滚了以后各段的位置就不能互相比了），也不管它现在在不在屏幕里。 */
    private fun top(text: String): Float = composeRule.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    private val english = object {
        val two = "Watchful uses the network at only two times:"
        val one = "Watchful uses the network at only one time:"
        val updates = "To check for and download its own updates. It connects only to GitHub."
        val capture = "While a capture is running, to pass the captured apps' connections on to where they were already going. Watchful adds nothing to them."
        val records = "What it records stays on this phone and is never sent anywhere."
        val offWithUpdates = "To keep Watchful off the network: turn off “Check when the app is opened” under Updates, don't tap “Check for updates”, " +
            "and don't start a capture. Watchful then makes no connections at all."
        val offWithoutUpdates = "If you don't start a capture, Watchful makes no connections at all."
    }

    @Test
    fun `联网 - 有应用内更新的版本 - 写明只在两种时候联网、记录不外发、怎么让它完全不联网`() {
        show(SettingsSamples.withUpdates)
        composeRule.onNode(hasText("Network use") and isHeading()).performScrollTo().assertIsDisplayed()
        line(english.two).assertIsDisplayed()
        line(english.updates).assertIsDisplayed()
        line(english.capture).assertIsDisplayed()
        line(english.records).assertIsDisplayed()
        row("Network permission", "Allowed").assertIsDisplayed()
        line(english.offWithUpdates).assertIsDisplayed()
        // 另一种版本的说法不出现。
        composeRule.onNodeWithText(english.one).assertDoesNotExist()
        composeRule.onNodeWithText(english.offWithoutUpdates).assertDoesNotExist()
    }

    @Test
    fun `联网 - 说明里提到的开关和按钮，名字和更新页上的一字不差`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val page = context.getString(R.string.update_title)
        val switch = context.getString(R.string.update_auto)
        val button = context.getString(R.string.update_check)
        assertEquals("Check when the app is opened", switch)
        assertEquals(
            english.offWithUpdates,
            "To keep Watchful off the network: turn off “$switch” under $page, don't tap “$button”, and don't start a capture. " +
                "Watchful then makes no connections at all.",
        )
    }

    @Test
    fun `联网 - 没有应用内更新的版本（调试版）- 只写抓包这一种时候，不提更新`() {
        show(SettingsSamples.loaded)
        composeRule.onNode(hasText("Network use") and isHeading()).performScrollTo().assertIsDisplayed()
        line(english.one).assertIsDisplayed()
        line(english.capture).assertIsDisplayed()
        line(english.records).assertIsDisplayed()
        row("Network permission", "Allowed").assertIsDisplayed()
        line(english.offWithoutUpdates).assertIsDisplayed()
        composeRule.onNodeWithText(english.two).assertDoesNotExist()
        composeRule.onNodeWithText(english.updates).assertDoesNotExist()
        composeRule.onNodeWithText(english.offWithUpdates).assertDoesNotExist()
        composeRule.onNodeWithText("update", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun `联网 - 排在通知那一组后面、外观前面；里面的顺序是说明、联网权限、怎么让它不联网`() {
        show(SettingsSamples.withUpdates)
        val order = listOf(
            "What to notify about", "Network use", english.two, english.updates, english.capture, english.records,
            "Network permission", english.offWithUpdates, "Appearance",
        )
        val tops = order.map { top(it) }
        assertEquals("从上到下的顺序不对: $order", tops.sorted(), tops)
        assertEquals("有两段叠在同一个位置", tops.size, tops.toSet().size)
    }

    @Test
    fun `联网权限 - 没有 - 写明哪些用不了、别的照常；没有应用内更新的版本不提更新`() {
        var state by mutableStateOf(SettingsSamples.withUpdates.copy(networkAllowed = false))
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
        row("Network permission", "Not allowed. Update checks and captures won't work; everything else works as usual.").assertIsDisplayed()
        composeRule.onNode(hasText("Network permission") and hasText("Allowed")).assertDoesNotExist()

        state = SettingsSamples.loaded.copy(networkAllowed = false)
        row("Network permission", "Not allowed. Captures won't work; everything else works as usual.").assertIsDisplayed()
        composeRule.onNodeWithText("Update checks", substring = true).assertDoesNotExist()

        // 权限回来了（用户在系统设置里重新打开）: 跟着变。
        state = SettingsSamples.loaded
        row("Network permission", "Allowed").assertIsDisplayed()
        composeRule.onNodeWithText("Not allowed.", substring = true).assertDoesNotExist()
    }

    @Test
    fun `联网权限 - 还没读出来 - 写正在查看，不先说有也不先说没有`() {
        show(SettingsSamples.withUpdates.copy(networkAllowed = null))
        row("Network permission", "Checking…").assertIsDisplayed()
        composeRule.onNode(hasText("Network permission") and hasText("Allowed")).assertDoesNotExist()
        composeRule.onNodeWithText("Not allowed.", substring = true).assertDoesNotExist()
        // 说明文字不看权限读没读出来，照常写着。
        line(english.two).assertIsDisplayed()
    }

    @Test
    fun `联网这一组只是说明 - 哪一段都点不了`() {
        show(SettingsSamples.withUpdates.copy(networkAllowed = false))
        val texts = listOf(english.two, english.updates, english.capture, english.records, "Network permission", english.offWithUpdates)
        for (text in texts) {
            line(text).assertIsDisplayed()
            composeRule.onNode(hasText(text) and hasClickAction()).assertDoesNotExist()
        }
        assertEquals(emptyList<String>(), events)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `联网 - 中文 - 有应用内更新的版本`() {
        show(SettingsSamples.withUpdates)
        composeRule.onNode(hasText("联网") and isHeading()).performScrollTo().assertIsDisplayed()
        line("访问监控只在两种时候联网：").assertIsDisplayed()
        line("检查和下载自己的更新。只连 GitHub。").assertIsDisplayed()
        line("抓包开着的时候，替被抓的应用把它们的连接原样接到本来要去的地方。访问监控不往里加任何东西。").assertIsDisplayed()
        line("它记录的内容只存在这台手机上，不会发到任何地方。").assertIsDisplayed()
        row("联网权限", "已有").assertIsDisplayed()
        line("不想让它联网：在“更新”里关掉“打开应用时自动检查”、不点“检查更新”，并且不开抓包。这样访问监控不会发起任何连接。").assertIsDisplayed()
        composeRule.onNodeWithText("访问监控只在一种时候联网：").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `联网 - 中文 - 没有应用内更新的版本，和没有联网权限、还没读出来时的说法`() {
        var state by mutableStateOf(SettingsSamples.loaded)
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
        line("访问监控只在一种时候联网：").assertIsDisplayed()
        line("抓包开着的时候，替被抓的应用把它们的连接原样接到本来要去的地方。访问监控不往里加任何东西。").assertIsDisplayed()
        line("它记录的内容只存在这台手机上，不会发到任何地方。").assertIsDisplayed()
        line("不开抓包，访问监控就不会发起任何连接。").assertIsDisplayed()
        composeRule.onNodeWithText("更新", substring = true).assertDoesNotExist()

        state = SettingsSamples.loaded.copy(networkAllowed = false)
        row("联网权限", "没有。抓包用不了，其他功能照常。").assertIsDisplayed()
        state = SettingsSamples.withUpdates.copy(networkAllowed = false)
        row("联网权限", "没有。检查更新和抓包用不了，其他功能照常。").assertIsDisplayed()
        state = SettingsSamples.withUpdates.copy(networkAllowed = null)
        row("联网权限", "正在查看…").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 导出

    @Test
    fun `导出 - 先弹说明（文件里是隐私信息、只写到选的位置）；点取消什么都不做`() {
        show(SettingsSamples.loaded)
        row("Export data", "Save everything Watchful has recorded to a file (JSON format)").assertIsDisplayed().performClick()
        composeRule.onNode(hasText("That is private information.", substring = true) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        composeRule.onNode(hasText("their permissions, and when and how much each one is used", substring = true)).assertIsDisplayed()
        composeRule.onNode(hasText("only to the place you choose next. It isn't uploaded or shared anywhere.", substring = true)).assertIsDisplayed()
        assertEquals("只是打开说明，还没开始", emptyList<String>(), events)

        composeRule.onNode(hasText("Cancel") and hasClickAction()).performClick()
        noDialog()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `导出 - 点了选择保存位置才去选位置，说明关掉`() {
        show(SettingsSamples.loaded)
        composeRule.onNode(hasText("Export data") and hasClickAction()).performScrollTo().performClick()
        composeRule.onNode(hasText("Choose where to save") and hasClickAction()).performClick()
        assertEquals(listOf("export"), events)
        noDialog()
    }

    @Test
    fun `导出 - 进行中、成功、每一种失败都直接写在那一行上`() {
        var state by mutableStateOf(SettingsSamples.loaded.copy(export = ExportStatus.Running))
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
        row("Export data", "Exporting…").assertIsDisplayed()
        // 条数带千位分隔。
        state = SettingsSamples.loaded.copy(export = ExportStatus.Done(1_234))
        row("Export data", "Exported: 1,234 records").assertIsDisplayed()
        state = SettingsSamples.loaded.copy(export = ExportStatus.Done(1_234_567))
        row("Export data", "Exported: 1,234,567 records").assertIsDisplayed()
        state = SettingsSamples.loaded.copy(export = ExportStatus.Done(1))
        row("Export data", "Exported: 1 record").assertIsDisplayed()
        state = SettingsSamples.loaded.copy(export = ExportStatus.Done(0))
        row("Export data", "Exported: 0 records").assertIsDisplayed()
        val failures = mapOf(
            ExportFailure.OPEN to "Couldn't open the place you picked. Nothing was exported. Try again and pick another place.",
            ExportFailure.WRITE to "Couldn't finish writing the file; the storage may be full or unavailable. Nothing was exported. If an incomplete file was left there, delete it.",
            ExportFailure.READ to "Couldn't read the monitoring data. Nothing was exported.",
        )
        assertEquals(ExportFailure.entries.toSet(), failures.keys)
        for ((reason, text) in failures) {
            state = SettingsSamples.loaded.copy(export = ExportStatus.Failed(reason))
            row("Export data", text).assertIsDisplayed()
            composeRule.onNodeWithText("Exported", substring = true).assertDoesNotExist()
        }
        noDialog()
    }

    // ---------------------------------------------------------------- 清除

    private fun openClearDialog() {
        composeRule.onNode(hasText("Clear all data") and hasClickAction()).performScrollTo().performClick()
    }

    @Test
    fun `清除 - 先弹确认，写明删什么、不动什么、设置不变；只是打开不会删`() {
        show(SettingsSamples.loaded)
        row("Clear all data", "Delete everything Watchful has recorded on this phone").assertIsDisplayed()
        openClearDialog()
        composeRule.onNode(hasText("Clear all data?") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        composeRule.onNode(
            hasText("the apps and their permissions, access records, data usage and screen time, the change history, alerts, and your trusted alerts", substring = true),
        ).assertIsDisplayed()
        composeRule.onNode(hasText("It can't be undone. To keep a copy, export first.", substring = true)).assertIsDisplayed()
        composeRule.onNode(
            hasText("Your other apps aren't touched, and the permissions you gave Watchful aren't taken back. Your settings stay as they are."),
        ).assertIsDisplayed()
        composeRule.onNode(hasText("The next check starts again from scratch.") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `清除 - 点取消 - 什么都不删，框关掉`() {
        show(SettingsSamples.loaded)
        openClearDialog()
        composeRule.onNode(hasText("Cancel") and hasClickAction()).performClick()
        noDialog()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `清除 - 用键盘操作时焦点一开始在取消上，不在全部清除上`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        show(SettingsSamples.loaded)
        openClearDialog()
        composeRule.onNode(hasText("Cancel") and hasClickAction()).assertIsFocused()
        composeRule.onNode(hasText("Clear everything") and hasClickAction()).assertIsNotFocused()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `清除 - 点了全部清除才清，只清一次`() {
        show(SettingsSamples.loaded)
        openClearDialog()
        composeRule.onNode(hasText("Clear everything") and hasClickAction()).performClick()
        assertEquals(listOf("clear"), events)
        noDialog()
    }

    @Test
    fun `清除 - 进行中、成功、失败都直接写在那一行上`() {
        var state by mutableStateOf(SettingsSamples.loaded.copy(clear = ClearStatus.RUNNING))
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { SettingsScreen(state, actions) }
        }
        row("Clear all data", "Clearing…").assertIsDisplayed()
        state = SettingsSamples.loaded.copy(clear = ClearStatus.DONE)
        row("Clear all data", "Cleared. The next check starts again from scratch.").assertIsDisplayed()
        state = SettingsSamples.loaded.copy(clear = ClearStatus.FAILED)
        row("Clear all data", "Couldn't clear the data. Nothing was deleted. Try again.").assertIsDisplayed()
        composeRule.onNodeWithText("Cleared.", substring = true).assertDoesNotExist()
    }

    @Test
    fun `导出的说明和清除的确认 - 设置还没读出来也能弹`() {
        show(SettingsSamples.loading)
        composeRule.onNode(hasText("Export data") and hasClickAction()).performScrollTo().performClick()
        composeRule.onNode(hasText("Cancel") and hasClickAction()).performClick()
        openClearDialog()
        composeRule.onNode(hasText("Clear everything") and hasClickAction()).assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 去别的页面

    @Test
    fun `点各行 - 去对应的地方`() {
        show(SettingsSamples.loaded)
        val rows = listOf(
            "Usage access" to "grant USAGE",
            "Access records" to "grant ACCESS",
            "Notifications (optional)" to "grant NOTIFICATIONS",
            "Trusted alerts" to "trust",
            "How Watchful works" to "how",
            "Diagnostics" to "diagnostics",
            "About" to "about",
        )
        for ((title, _) in rows) composeRule.onNode(hasText(title) and hasClickAction()).performScrollTo().performClick()
        assertEquals(rows.map { it.second }, events)
    }

    @Test
    fun `占用空间只是显示 - 点不了`() {
        show(SettingsSamples.loaded)
        composeRule.onNode(hasText("Storage used") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun `返回箭头`() {
        show(SettingsSamples.loaded)
        composeRule.onNode(androidx.compose.ui.test.hasContentDescription("Back")).performClick()
        assertEquals(listOf("back"), events)
    }
}
