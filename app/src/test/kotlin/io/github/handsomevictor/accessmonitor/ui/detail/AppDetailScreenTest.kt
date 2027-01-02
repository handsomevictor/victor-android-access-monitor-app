package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.NOW
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 详情页: 显示什么，点了以后通知谁。状态是直接给的，不经过数据库。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class AppDetailScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val events = ArrayList<String>()
    private val actions = DetailActions(
        onBack = { events += "back" },
        onCopyPackage = { events += "copy:$it" },
        onSetTrusted = { rule, trusted -> events += "trust:$rule:$trusted" },
        onLoadComponents = { events += "components" },
        onOpenSettings = { events += "settings:$it" },
        onSetUpAccess = { events += "setup" },
    )
    private val zone = TimeZone.getDefault()

    @Before
    fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun show(state: AppDetailUiState) {
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) { AppDetailScreen(state = state, actions = actions) }
        }
    }

    /** 把列表滚到写着 [text] 的那一项，再返回它。 */
    private fun scrollTo(text: String, substring: Boolean = false) =
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = substring)).let {
            composeRule.onNodeWithText(text, substring = substring)
        }

    /** 现在屏幕上（和紧挨着屏幕的地方）没有。只适合查刚滚到的位置附近: 列表里离得远的项本来就还没生成。 */
    private fun gone(text: String, substring: Boolean = false) = composeRule.onNodeWithText(text, substring = substring).assertDoesNotExist()

    /** 整个列表里哪儿都没有: 把列表从头滚到尾去找。查完列表停在最下面。 */
    private fun nowhere(text: String, substring: Boolean = false) {
        val found = try {
            composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = substring))
            true
        } catch (_: AssertionError) {
            false
        }
        assertFalse("不应该有: $text", found)
    }

    @Test
    fun `头部 - 名称、包名、标签；版本、安装来源和时间在下面的应用信息里`() {
        show(DetailSamples.state())
        composeRule.onNodeWithText("Example Chat").assertIsDisplayed()
        composeRule.onNodeWithText("com.example.chat").assertIsDisplayed()
        composeRule.onNodeWithText("User app").assertIsDisplayed()
        gone("No home-screen icon")
        scrollTo("App info").assertIsDisplayed()
        scrollTo("4.12.0 (4120)").assertIsDisplayed()
        // 安装来源写的是那个商店的名称，不是它的包名。
        scrollTo("Example Store").assertIsDisplayed()
        nowhere("com.example.store", substring = true)
        scrollTo("May 11, 2025 at 12:00", substring = true).assertIsDisplayed()
    }

    @Test
    fun `顶栏 - 名称还在正文里看得见时不重复写；滑下去以后顶栏上写名称`() {
        show(DetailSamples.state())
        // 一进来: 名称只在正文的头部出现一次，顶栏上没有"应用详情"这样的大标题。
        assertEquals(1, composeRule.onAllNodes(hasText("Example Chat")).fetchSemanticsNodes().size)
        gone("App details")
        // 滑到最下面: 头部已经滑出去了，顶栏上写着是哪个应用。
        scrollTo("Open in system settings").assertIsDisplayed()
        composeRule.onNodeWithText("Example Chat").assertIsDisplayed()
        assertTrue(composeRule.onNodeWithText("Example Chat").fetchSemanticsNode().boundsInRoot.top < composeRule.onNodeWithText("Open in system settings").fetchSemanticsNode().boundsInRoot.top)
    }

    // ---------------------------------------------------------------- 摘要

    @Test
    fun `摘要 - 在头部下面、一打开就看得到 - 几条提示、最严重的一条、拿到了哪几类数据`() {
        show(DetailSamples.state())
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assertIsDisplayed()
        val open = DetailSamples.findings.count { !it.trusted }
        val top = DetailSamples.state().summary.top!!
        summary.assert(hasAnyDescendant(hasText(if (open == 1) "1 alert" else "$open alerts")))
        summary.assert(hasAnyDescendant(hasText("Most serious: ", substring = true)))
        summary.assert(hasAnyDescendant(hasText(top.severity.name, ignoreCase = true)))
        summary.assert(hasAnyDescendant(hasText("Can access: ", substring = true)))
        // 摘要在"提示"分区的上面。
        val summaryTop = summary.fetchSemanticsNode().boundsInRoot.top
        val alertsTop = composeRule.onNodeWithText("Alerts").fetchSemanticsNode().boundsInRoot.top
        assertTrue(summaryTop < alertsTop)
    }

    @Test
    fun `摘要 - 只有一条提示时直接写是哪一条，不说最严重的一条`() {
        val only = DetailSamples.findings.first { !it.trusted }
        show(DetailSamples.state(findings = listOf(only)))
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assert(hasAnyDescendant(hasText("1 alert")))
        summary.assert(hasAnyDescendant(hasText("Permission is off, yet access was recorded")))
        summary.assert(hasAnyDescendant(hasText(only.severity.name, ignoreCase = true)))
        gone("Most serious", substring = true)
    }

    @Test
    fun `摘要 - 没有提示、没有敏感权限时照实写，不写安全`() {
        show(DetailSamples.state(findings = emptyList(), permissions = emptyMap(), ops = emptyMap(), special = emptyList()))
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assert(hasAnyDescendant(hasText("No alerts")))
        summary.assert(hasAnyDescendant(hasText("No access to sensitive data granted")))
        gone("Most serious", substring = true)
        gone("safe", substring = true)
    }

    @Test
    fun `摘要 - 读不到访问记录时在摘要里就说，不让没有提示被当成查过了`() {
        show(DetailSamples.state(findings = emptyList(), ops = null, accessUnreadable = Reading.Reason.NOT_GRANTED))
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assert(hasAnyDescendant(hasText("No alerts")))
        summary.assert(hasAnyDescendant(hasText("Recent access can't be read, so alerts that rely on it can't appear.")))
    }

    @Test
    fun `摘要 - 读得到访问记录时没有这一句`() {
        show(DetailSamples.state())
        gone("Recent access can't be read", substring = true)
    }

    @Test
    fun `摘要 - 读不到流量或使用时长时也在摘要里说`() {
        show(DetailSamples.state(findings = emptyList(), usageUnreadable = true))
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assert(hasAnyDescendant(hasText("No alerts")))
        summary.assert(hasAnyDescendant(hasText("Data usage or time in use can't be read, so alerts that rely on them can't appear.")))
        // 访问记录读得到: 那一句不跟着出来。
        gone("Recent access can't be read", substring = true)
    }

    @Test
    fun `摘要 - 流量和使用时长都读得到时没有这一句`() {
        show(DetailSamples.state())
        gone("Data usage or time in use can't be read", substring = true)
    }

    @Test
    fun `摘要 - 信任的提示不算进条数，单独写一句`() {
        val trusted = DetailSamples.findings.map { it.copy(trusted = true) }
        show(DetailSamples.state(findings = trusted))
        val summary = composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY)
        summary.assert(hasAnyDescendant(hasText("No alerts")))
        summary.assert(hasAnyDescendant(hasText("${trusted.size} alerts you trust are not counted")))
        gone("Most serious", substring = true)
    }

    @Test
    fun `摘要 - 卸载了的 App 查不到权限，不写拿到了什么`() {
        show(DetailSamples.state(removedAt = NOW))
        composeRule.onNodeWithTag(TestTags.DETAIL_SUMMARY).assertIsDisplayed()
        gone("Can access", substring = true)
        gone("No access to sensitive data granted")
    }

    @Test
    fun `系统应用、没有桌面图标、没有版本名、没有安装来源 - 都写明`() {
        show(DetailSamples.state(app = DetailSamples.app.copy(isSystem = true, hasLauncher = false, versionName = null, installer = null, label = "")))
        composeRule.onNodeWithText("System app").assertIsDisplayed()
        composeRule.onNodeWithText("No home-screen icon").assertIsDisplayed()
        // 没有名称时用包名当标题，所以包名出现两次。
        assertEquals(2, composeRule.onAllNodes(hasText("com.example.chat")).fetchSemanticsNodes().size)
        scrollTo("4120").assertIsDisplayed()
        scrollTo("Not recorded by the system (normal for preinstalled apps)").assertIsDisplayed()
    }

    @Test
    fun `包名 - 长按复制，旁边的按钮也能复制`() {
        show(DetailSamples.state())
        composeRule.onNodeWithText("com.example.chat").performTouchInput { longClick() }
        composeRule.onNodeWithContentDescription("Copy package name").performClick()
        assertEquals(listOf("copy:com.example.chat", "copy:com.example.chat"), events)
    }

    @Test
    fun `返回按钮`() {
        show(DetailSamples.state())
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("back"), events)
    }

    @Test
    fun `提示 - 默认收着；点开看到依据和首次发现的时间`() {
        show(DetailSamples.state())
        val title = scrollTo("Permission is off, yet access was recorded")
        gone("Camera permission is off", substring = true)
        gone("What this means")
        title.performClick()
        scrollTo("• Camera permission is off (seen off at every check since May 26 at 12:00", substring = true).assertIsDisplayed()
        scrollTo("• Used camera in the background, today at 9:00", substring = true).assertIsDisplayed()
        scrollTo("First noticed today at 10:00", substring = true).assertIsDisplayed()
        nowhere("Lowered because", substring = true)
        scrollTo("Permission is off, yet access was recorded").performClick()
        gone("Camera permission is off", substring = true)
        gone("What this means")
    }

    /** 提示展开以后，写着这些字的那一处有多高（像素）。展开区是列表里的一项，里面的每一段都排过版。 */
    private fun heightOf(text: String): Float = composeRule.onNodeWithText(text, substring = true).fetchSemanticsNode().positionInRoot.y

    @Test
    fun `提示 - 点开先说这是什么意思、你可以怎么做，再是依据，然后是去系统设置的按钮和我信任`() {
        show(DetailSamples.state())
        scrollTo("Permission is off, yet access was recorded").performClick()
        scrollTo("What this means")
        val order = listOf(
            "High: worth a look now",
            "What this means",
            "This permission is off, yet the phone recorded a use after Watchful saw it off.",
            "What you can do",
            "First think back: around the time of the use listed below, did you turn this permission on in system settings? " +
                "If not, check in system settings that it is still off; if you're not comfortable, uninstall the app.",
            "Based on",
            "• Camera permission is off",
            "• Used camera in the background",
            "First noticed",
            "Manage this app in system settings",
            "Watchful only looks. Changing permissions or uninstalling is up to you, in system settings.",
            "I trust this",
        )
        val heights = order.map { heightOf(it) }
        assertEquals("从上到下的顺序不对: ${order.zip(heights)}", heights.sorted(), heights)
        assertEquals("有两段在同一个位置: ${order.zip(heights)}", heights.size, heights.toSet().size)
    }

    @Test
    fun `提示 - 每个级别展开后都有一句这个级别是什么意思`() {
        val notes = mapOf(
            Severity.HIGH to "High: worth a look now",
            Severity.MEDIUM to "Medium: a powerful ability, check you meant to allow it",
            Severity.LOW to "Low: good to know",
            Severity.INFO to "Info: just a fact",
        )
        assertEquals(Severity.entries.toSet(), notes.keys)
        var severity by mutableStateOf(Severity.HIGH)
        composeRule.setContent {
            AccessMonitorTheme(darkTheme = false, dynamicColor = false) {
                AppDetailScreen(
                    state = DetailSamples.state(findings = listOf(DetailSamples.findings[0].copy(severity = severity))),
                    actions = actions,
                    initial = DetailExpansion(findings = setOf(RuleId.R19)),
                )
            }
        }
        for ((level, note) in notes) {
            severity = level
            composeRule.waitForIdle()
            scrollTo(note).assertIsDisplayed()
            for (other in notes.values - note) gone(other)
        }
    }

    @Test
    fun `提示 - 去系统设置的按钮只是通知出去、带着包名；访问监控自己不改任何东西`() {
        show(DetailSamples.state())
        scrollTo("Permission is off, yet access was recorded").performClick()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Manage this app in system settings"))
        composeRule.onNode(hasText("Manage this app in system settings") and androidx.compose.ui.test.hasClickAction()).performClick()
        assertEquals(listOf("settings:com.example.chat"), events)
    }

    @Test
    fun `提示 - 应用已经卸载时，展开后没有去系统设置的按钮，也不写你可以怎么做；意思和依据还在`() {
        show(DetailSamples.state(removedAt = NOW - DetailSamples.DAY))
        scrollTo("Permission is off, yet access was recorded").performClick()
        scrollTo("What this means").assertIsDisplayed()
        scrollTo("This permission is off, yet the phone recorded a use after Watchful saw it off.", substring = true).assertIsDisplayed()
        scrollTo("• Camera permission is off", substring = true).assertIsDisplayed()
        nowhere("What you can do")
        nowhere("Manage this app in system settings")
        nowhere("Watchful only looks.", substring = true)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `提示 - 我信任的开关通知出去；已信任的标出来并且开关是开着的`() {
        show(DetailSamples.state())
        scrollTo("Permission is off, yet access was recorded").performClick()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(isToggleable())
        // 开关下面写着打开以后会怎样，和开关读成一项。
        composeRule.onNode(isToggleable()).assert(
            hasText(
                "When on, this alert is no longer counted, no longer shown on Overview, and no longer sends notifications. " +
                    "It stays visible here, and you can turn it off anytime.",
            ),
        )
        composeRule.onNode(isToggleable()).assertIsOff().performClick()
        assertEquals(listOf("trust:R19:true"), events)
        scrollTo("Permission is off, yet access was recorded").performClick()
        events.clear()
        scrollTo("Can see the list of installed apps (trusted)").performClick()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(isToggleable())
        composeRule.onNode(isToggleable()).assertIsOn().performClick()
        assertEquals(listOf("trust:R15:false"), events)
    }

    @Test
    fun `级别被调低的提示 - 展开后写明`() {
        show(DetailSamples.state(findings = listOf(DetailSamples.findings[1].copy(downgraded = true))))
        // 只有一条提示时摘要里也写着这一句: 要点的是下面"提示"分区里能展开的那一行。
        val row = hasText("Used location, camera or microphone in the background in the last 24 hours") and hasClickAction()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(row)
        composeRule.onNode(row).performClick()
        scrollTo("Lowered because this is a preinstalled system component").assertIsDisplayed()
    }

    @Test
    fun `没有提示 - 写明没有`() {
        show(DetailSamples.state(findings = emptyList()))
        scrollTo("No alerts for this app.").assertIsDisplayed()
        nowhere("I trust this", substring = true)
    }

    @Test
    fun `权限 - 按类别分组，写着授予情况和访问记录`() {
        show(DetailSamples.state())
        scrollTo("Precise location").assertIsDisplayed()
        scrollTo("Granted · only while in use\nLast use while you were using it: yesterday at 10:00", substring = true).assertIsDisplayed()
        scrollTo("Location in the background").assertIsDisplayed()
        // 相机: 没授予，却有后台访问，还有被系统拒绝的记录。三样都是事实，都列出来。
        scrollTo("Not granted (seen off since May 26 at 12:00", substring = true).assertIsDisplayed()
        scrollTo("Last blocked by the system: Saturday at 10:00", substring = true).assertIsDisplayed()
        // 麦克风: 授予了，访问记录里只有前台的。这一类只有这一项，名称和类别的标题一样，所以不再写一遍名称:
        // 授予情况当这一行的标题，访问记录在下面。
        val microphone = hasText("Granted") and hasText("Last use while you were using it: Saturday at 12:00", substring = true)
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(microphone)
        composeRule.onNode(microphone).assertIsDisplayed()
        assertEquals(1, composeRule.onAllNodes(hasText("Microphone")).fetchSemanticsNodes().size)
        // 大致位置和通讯录: 授予了，没有访问记录。
        // 一行的标题和状态读成一项，所以能按"这一行里两样都有"来找。
        for (title in listOf("Approximate location", "Read contacts")) {
            composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title))
            composeRule.onNode(hasText(title) and hasText("Granted\nNo use on record")).assertIsDisplayed()
        }
    }

    @Test
    fun `不需要权限的访问（剪贴板）也列出来`() {
        show(DetailSamples.state())
        // 写的是这件事叫什么，不带系统里的原始名字。
        scrollTo("Read clipboard").assertIsDisplayed()
        nowhere("read_clipboard", substring = true)
        nowhere("READ_CLIPBOARD", substring = true)
        // 第一行说明为什么它旁边没有权限的状态，并且写明这不代表越权。
        scrollTo("Android has no separate permission for this (doesn't mean the app broke a rule)\nLast use while you were using it: today at 6:00", substring = true).assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 权限关着却有访问时间

    private val cameraRow = hasText("Not granted (seen off since May 26 at 12:00", substring = true)

    @Test
    fun `权限关着却有访问时间 - 这次访问在提示里时，这一行指到那条提示`() {
        show(DetailSamples.state())
        val row = cameraRow and hasText("See the alert “Permission is off, yet access was recorded” above")
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(row)
        composeRule.onNode(row).assertIsDisplayed()
        nowhere("Off, yet a use is on record", substring = true)
    }

    @Test
    fun `权限关着却有访问时间 - 没有那条提示、访问在看到它关着之前 - 说可能是权限还开着时用的，有把握的才会列进提示`() {
        // 相机 1 小时前才第一次看到是关着的，那次访问在 3 小时前。
        show(DetailSamples.state(findings = emptyList(), deniedSince = DetailSamples.deniedSinceRecently))
        val row = hasText("Not granted (seen off since today at 11:00", substring = true) and hasText(
            "Off, yet a use is on record: it may have happened while the permission was still on, for example before it was turned off, " +
                "or when you allowed it just once. It is listed under Alerts only when Watchful is confident the permission was off at that moment.",
        )
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(row)
        composeRule.onNode(row).assertIsDisplayed()
        nowhere("See the alert", substring = true)
        nowhere("A use here is later than", substring = true)
    }

    @Test
    fun `权限关着却有访问时间 - 没有那条提示、访问在看到它关着之后 - 不说是关掉之前用的，说没有把握所以没列进提示`() {
        // 相机 5 月 26 日起就看到是关着的，那次访问在今天。
        show(DetailSamples.state(findings = emptyList()))
        val row = cameraRow and hasText(
            "A use here is later than when the permission was first seen off, but Watchful can't be sure the permission was off at that moment, " +
                "so it isn't listed under Alerts. For example, you opened the app after that (and may have allowed it just once), " +
                "or Watchful can't tell whether you used the app in that period.",
        )
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(row)
        composeRule.onNode(row).assertIsDisplayed()
        nowhere("See the alert", substring = true)
        nowhere("Off, yet a use is on record", substring = true)
    }

    @Test
    fun `权限关着、只被系统拒绝过 - 没有访问时间，不加这一句`() {
        val rejected = DetailSamples.ops + (OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastReject = NOW - 50 * DetailSamples.HOUR))
        show(DetailSamples.state(findings = emptyList(), ops = rejected))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(cameraRow)
        composeRule.onNode(cameraRow and hasText("Last blocked by the system: Saturday at 10:00", substring = true)).assertIsDisplayed()
        nowhere("Off, yet a use is on record", substring = true)
        nowhere("A use here is later than", substring = true)
        nowhere("See the alert", substring = true)
    }

    @Test
    fun `权限开着、有访问时间 - 是正常的，不加这一句`() {
        val granted = DetailSamples.permissionStates + ("android.permission.CAMERA" to PermissionState(true, Protection.DANGEROUS))
        show(DetailSamples.state(findings = emptyList(), permissions = granted))
        scrollTo("Last use in the background: today at 9:00", substring = true).assertIsDisplayed()
        nowhere("Off, yet a use is on record", substring = true)
        nowhere("A use here is later than", substring = true)
        nowhere("See the alert", substring = true)
    }

    // ---------------------------------------------------------------- 这些状态是什么意思

    private val statusNotes = listOf(
        "Last use: the most recent one the phone recorded, not every use.",
        "Blocked by the system: the app tried, Android said no, and it got nothing that time.",
        "No use on record: the phone has no record of a use.",
        "Only while in use: Android lets the app use it only while you are using the app.",
    )

    @Test
    fun `这些状态是什么意思 - 在权限标题下面，默认收着；点开是四句，再点收起；读屏时说得出开合`() {
        show(DetailSamples.state())
        val row = hasText("What these statuses mean") and hasClickAction()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(row)
        composeRule.onNode(row).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        for (note in statusNotes) gone(note, substring = true)
        composeRule.onNode(row).performClick()
        composeRule.onNode(row).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        val tops = statusNotes.map { composeRule.onNodeWithText(it, substring = true).assertIsDisplayed().fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.toSet().size)
        // 它在"权限"标题和第一类权限之间。
        val heading = composeRule.onNodeWithText("Permissions").fetchSemanticsNode().positionInRoot.y
        assertTrue(heading < composeRule.onNode(row).fetchSemanticsNode().positionInRoot.y)
        composeRule.onNode(row).performClick()
        for (note in statusNotes) gone(note, substring = true)
        // 点它不通知任何人。
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `这些状态是什么意思 - 读不到访问记录时那几种状态不出现，这一行也不出现`() {
        show(DetailSamples.state(ops = null, accessUnreadable = Reading.Reason.NOT_GRANTED))
        nowhere("What these statuses mean")
    }

    @Test
    fun `这些状态是什么意思 - 没有申请任何权限时不出现`() {
        show(DetailSamples.state(permissions = emptyMap(), ops = emptyMap()))
        nowhere("What these statuses mean")
    }

    @Test
    fun `归不了类但要用户同意的权限单独一组`() {
        show(DetailSamples.state())
        scrollTo("Other permissions that need your consent").assertIsDisplayed()
        // 标题是通俗的名称，原始的名字只是下面的一行小字。
        scrollTo("Send notifications").assertIsDisplayed()
        composeRule.onNode(hasText("Send notifications") and hasText("POST_NOTIFICATIONS")).assertIsDisplayed()
    }

    @Test
    fun `其余权限 - 默认折叠，点开才列出来`() {
        show(DetailSamples.state())
        val row = scrollTo("Other permissions (4)")
        gone("Network access")
        gone("INTERNET")
        gone("Mostly ordinary permissions", substring = true)
        row.performClick()
        // 展开后最上面一句: 这一长串为什么被收起来。
        scrollTo("Mostly ordinary permissions that Android grants at install without asking you").assertIsDisplayed()
        // 有通俗名称的: 名称当标题，原始的名字是下面的小字。
        scrollTo("Network access").assertIsDisplayed()
        composeRule.onNode(hasText("Network access") and hasText("INTERNET")).assertIsDisplayed()
        // 应用自己定义的权限没有通俗名称，只能照原样写。
        scrollTo("com.example.chat.permission.INTERNAL").assertIsDisplayed()
        scrollTo("Other permissions (4)").performClick()
        gone("Network access")
        gone("INTERNET")
        gone("Mostly ordinary permissions", substring = true)
    }

    @Test
    fun `特殊权限 - 开着的列出来；一个都没开时写明`() {
        show(DetailSamples.state())
        scrollTo("Notification access").assertIsDisplayed()
        scrollTo("Display over other apps").assertIsDisplayed()
        // 小标题下面有一句这是什么。
        scrollTo("Powerful abilities that aren't granted in a normal permission prompt; each is turned on separately, usually in system settings").assertIsDisplayed()
        val title = composeRule.onNodeWithText("Special access").fetchSemanticsNode().positionInRoot.y
        val note = composeRule.onNodeWithText("Powerful abilities", substring = true).fetchSemanticsNode().positionInRoot.y
        assertTrue(title < note)
    }

    @Test
    fun `特殊权限一个都没开 - 写明没有`() {
        show(DetailSamples.state(special = emptyList()))
        scrollTo("No special access is on.").assertIsDisplayed()
    }

    @Test
    fun `读不到的特殊权限 - 写明是哪一项、为什么，并且不说没有开着的`() {
        show(
            DetailSamples.state(
                special = emptyList(),
                specialUnreadable = listOf(SpecialUnreadableUi(SpecialAccessType.ACCESSIBILITY, Reading.Reason.UNSUPPORTED)),
            ),
        )
        scrollTo("Can't read \"Accessibility service\": not supported on this system").assertIsDisplayed()
        nowhere("No special access is on.")
    }

    @Test
    fun `读不到访问记录 - 写明原因，权限照常列，不写没有访问记录`() {
        show(DetailSamples.state(ops = null, accessUnreadable = Reading.Reason.NOT_GRANTED))
        scrollTo("Can't read recent access: not authorized", substring = true).assertIsDisplayed()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Not granted (seen off since", substring = true))
        // 分区标题和权限的名称都叫 Camera: 只写一遍。
        assertEquals(1, composeRule.onAllNodes(hasText("Camera")).fetchSemanticsNodes().size)
        nowhere("No use on record", substring = true)
        nowhere("Last use", substring = true)
        nowhere("Last blocked", substring = true)
    }

    @Test
    fun `没有申请任何权限 - 写明`() {
        show(DetailSamples.state(permissions = emptyMap(), ops = emptyMap()))
        scrollTo("This app requests no permissions.").assertIsDisplayed()
        nowhere("Other permissions", substring = true)
    }

    @Test
    fun `技术信息 - 默认折叠；点开时才去读组件，并列出各项`() {
        show(DetailSamples.state())
        val row = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details")).let { composeRule.onNode(expandRow("Technical details")) }
        gone("UID", substring = true)
        assertEquals(emptyList<String>(), events)
        row.performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("components"), events)
        // 展开后最上面一句: 这一块是给谁看的。
        scrollTo("For people who want to check the details themselves. It is fine to skip this section.").assertIsDisplayed()
        scrollTo("ID the system gave it (UID)").assertIsDisplayed()
        scrollTo("10234").assertIsDisplayed()
        scrollTo("Target SDK").assertIsDisplayed()
        scrollTo("ID shared with other apps (shared user ID)").assertIsDisplayed()
        scrollTo("0f1e2d3c4b5a69788796a5b4c3d2e1f00f1e2d3c4b5a69788796a5b4c3d2e1f0").assertIsDisplayed()
        scrollTo("Declared services (2)").assertIsDisplayed()
        scrollTo("com.example.chat.push.PushService\ncom.example.chat.sync.SyncService").assertIsDisplayed()
        scrollTo("Receivers that start at boot (1)").assertIsDisplayed()
    }

    @Test
    fun `技术信息 - 组件还在读、读不到、一个都没有，三种情况分得清`() {
        show(DetailSamples.state(components = ComponentsUi.Unreadable(Reading.Reason.FAILED)))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details"))
        composeRule.onNode(expandRow("Technical details")).performClick()
        scrollTo("Can't read declared components: reading failed", substring = true).assertIsDisplayed()
        nowhere("Declared services", substring = true)
        nowhere("Receivers that start at boot", substring = true)
    }

    @Test
    fun `技术信息 - 正在读`() {
        show(DetailSamples.state(components = ComponentsUi.Loading))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details"))
        composeRule.onNode(expandRow("Technical details")).performClick()
        scrollTo("Reading…").assertIsDisplayed()
    }

    @Test
    fun `技术信息 - 一个组件都没声明时写 0 个`() {
        show(DetailSamples.state(components = ComponentsUi.Loaded(AppComponents(emptyList(), emptyList()))))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details"))
        composeRule.onNode(expandRow("Technical details")).performClick()
        scrollTo("Declared services (0)").assertIsDisplayed()
        scrollTo("Receivers that start at boot (0)").assertIsDisplayed()
    }

    @Test
    fun `在系统设置中打开 - 通知出去，带着包名`() {
        show(DetailSamples.state())
        scrollTo("Open in system settings").performClick()
        assertEquals(listOf("settings:com.example.chat"), events)
    }

    @Test
    fun `卸载了的 App - 写明已卸载；不列权限，也没有打开系统设置的按钮；提示和技术信息还在`() {
        show(DetailSamples.state(removedAt = NOW - DetailSamples.DAY))
        composeRule.onNodeWithText("Uninstalled yesterday at 12:00", substring = true).assertIsDisplayed()
        scrollTo("This app has been uninstalled.", substring = true).assertIsDisplayed()
        scrollTo("Permission is off, yet access was recorded").assertIsDisplayed()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(expandRow("Technical details"))
        composeRule.onNode(expandRow("Technical details")).performClick()
        scrollTo("ID the system gave it (UID)").assertIsDisplayed()
        nowhere("Permissions")
        // 以前的访问还在时间线上（那里有"Camera"这一行），所以看权限列表里才有的那一项。
        nowhere("Read contacts")
        nowhere("Special access")
        nowhere("Open in system settings")
        nowhere("Declared services", substring = true)
        nowhere("Reading…")
        composeRule.waitForIdle()
        assertEquals("卸载了就不去读组件", emptyList<String>(), events)
    }

    @Test
    fun `数据库里没有这个 App - 写明没有记录`() {
        show(AppDetailUiState(packageName = "com.example.unknown", loading = false))
        composeRule.onNodeWithText("There is no record of this app.").assertIsDisplayed()
    }

    @Test
    fun `还在加载 - 不显示任何内容，也不说没有记录`() {
        show(AppDetailUiState(packageName = "com.example.chat"))
        gone("There is no record of this app.")
        gone("Alerts")
        // 还不知道是哪个应用: 顶栏先空着，不先写一个"应用详情"再换掉。
        gone("App details")
    }

    /** "技术信息"出现两次（分区标题和能点的那一行）: 这里要的是能点的那一行。 */
    private fun expandRow(text: String): SemanticsMatcher =
        hasText(text) and androidx.compose.ui.test.hasClickAction()

    @Test
    fun `读不到访问记录是因为没授权 - 给一个去设置的入口`() {
        show(DetailSamples.state(ops = null, accessUnreadable = Reading.Reason.NOT_GRANTED))
        scrollTo("Set up").performClick()
        assertEquals(listOf("setup"), events)
    }

    @Test
    fun `读不到访问记录是别的原因 - 没有去设置的入口，用户做不了什么`() {
        show(DetailSamples.state(ops = null, accessUnreadable = Reading.Reason.UNSUPPORTED))
        scrollTo("Can't read recent access: not supported on this system", substring = true).assertIsDisplayed()
        nowhere("Set up")
    }

    @Test
    fun `访问记录读得到 - 没有去设置的入口`() {
        show(DetailSamples.state())
        nowhere("Set up")
    }
}
