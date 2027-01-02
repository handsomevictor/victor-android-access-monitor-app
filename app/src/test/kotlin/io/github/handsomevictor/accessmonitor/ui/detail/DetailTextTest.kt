package io.github.handsomevictor.accessmonitor.ui.detail

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.detail.DeniedAccessNote
import io.github.handsomevictor.accessmonitor.core.detail.PermissionLine
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.DAY
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.HOUR
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.NOW
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 详情页上的句子: 权限的状态、访问记录、每种依据。 */
@RunWith(AndroidJUnit4::class)
class DetailTextTest {

    private val zone = TimeZone.getDefault()
    private val p = "android.permission."
    private val today = NOW / DAY
    private lateinit var text: DetailText

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        text = DetailText(ApplicationProvider.getApplicationContext<Context>().resources)
    }

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun line(granted: Boolean, access: OpAccess? = null, deniedSince: Long? = null, permission: String = p + "CAMERA") =
        PermissionLine(permission, granted, Protection.DANGEROUS, deniedSince, PermissionCatalog.opOf(permission), access)

    // 中英文里空格的写法不一样（窄空格），比较前统一掉。
    private fun String.plain() = replace('\u202f', ' ')

    @Test
    fun `每条规则、每种特殊权限都有名字，互不相同`() {
        val rules = RuleId.entries.map(text::rule)
        assertEquals(rules.size, rules.toSet().size)
        assertTrue(rules.none { it.isBlank() })
        val special = SpecialAccessType.entries.map(text::special)
        assertEquals(special.size, special.toSet().size)
    }

    @Test
    fun `每条规则都有两段说明 - 这是什么意思、你可以怎么做`() = checkRuleTexts()

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `每条规则的两段说明中文也都有，不是拿英文顶上的`() {
        checkRuleTexts()
        val han = Regex("[\\u4e00-\\u9fff]")
        for (rule in RuleId.entries) {
            assertTrue("$rule 的“这是什么意思”不是中文", han.containsMatchIn(text.meaning(rule)))
            assertTrue("$rule 的“你可以怎么做”不是中文", han.containsMatchIn(text.action(rule)))
        }
    }

    /**
     * 每条规则都要有两段说明，写了实在的内容，而且和标题、和彼此都不一样。
     * 新加一条规则时: 不给它配资源编译不过；配了空的、或者拿标题顶上的，过不了这里。
     */
    private fun checkRuleTexts() {
        for (rule in RuleId.entries) {
            val title = text.rule(rule)
            val meaning = text.meaning(rule)
            val action = text.action(rule)
            assertTrue("$rule 没有“这是什么意思”", meaning.trim().length >= MIN_EXPLANATION)
            assertTrue("$rule 没有“你可以怎么做”", action.trim().length >= MIN_EXPLANATION)
            assertTrue("$rule 的两段说明是同一句", meaning != action)
            assertTrue("$rule 的说明只是把标题又写了一遍", meaning != title && action != title)
        }
        // 每条规则说的是不同的事: 两条规则的"这是什么意思"一样，多半是复制了忘记改。
        val meanings = RuleId.entries.map(text::meaning)
        assertEquals(meanings.size, meanings.toSet().size)
    }

    @Test
    fun `四个级别各有一句解释，互不相同`() {
        val notes = Severity.entries.map(text::severityNote)
        assertEquals(
            listOf("Info: just a fact", "Low: good to know", "Medium: a powerful ability, check you meant to allow it", "High: worth a look now"),
            notes,
        )
    }

    @Test
    fun `归了类的权限每一个都有通俗的名字`() {
        assertEquals(emptySet<String>(), PermissionCatalog.NAMES - DetailText.PERMISSION_LABELS.keys)
        val labels = PermissionCatalog.NAMES.map(text::permission)
        assertEquals(labels.size, labels.toSet().size)
        assertTrue(labels.none { it.isBlank() })
    }

    @Test
    fun `常见的权限也有通俗的名字，原始的名字只在要的时候给`() {
        assertEquals("Network access", text.permission(p + "INTERNET"))
        assertEquals("Send notifications", text.permission(p + "POST_NOTIFICATIONS"))
        assertEquals("Keep running with an ongoing notification", text.permission(p + "FOREGROUND_SERVICE"))
        assertEquals("Receive push messages", text.permission("com.google.android.c2dm.permission.RECEIVE"))
        // 两种"精确闹钟"在系统设置里是同一个开关，叫同一个名称。
        assertEquals(text.permission(p + "SCHEDULE_EXACT_ALARM"), text.permission(p + "USE_EXACT_ALARM"))
        assertEquals("INTERNET", text.permissionRawName(p + "INTERNET"))
        assertEquals("com.google.android.c2dm.permission.RECEIVE", text.permissionRawName("com.google.android.c2dm.permission.RECEIVE"))
        // 表里的每一个名称都有字。
        assertTrue(DetailText.PERMISSION_LABELS.keys.none { text.permission(it).isBlank() })
    }

    @Test
    fun `没有通俗名字的权限 - 用短名字，别家的权限原样，并且说得出它没有名字`() {
        assertEquals("BIND_EXAMPLE_SERVICE", text.permission(p + "BIND_EXAMPLE_SERVICE"))
        assertEquals("com.example.permission.INTERNAL", text.permission("com.example.permission.INTERNAL"))
        assertNull(text.permissionLabel(p + "BIND_EXAMPLE_SERVICE"))
        assertNull(text.permissionLabel("com.example.permission.INTERNAL"))
        // 标题已经是原始的名字了，下面不再重复写一遍。
        assertNull(text.permissionRawName(p + "BIND_EXAMPLE_SERVICE"))
    }

    @Test
    fun `权限的状态 - 授予情况和访问记录各占一行`() {
        assertEquals("Granted\nNo use on record", text.permissionStatus(line(true), accessReadable = true, today = today))
        assertEquals("Not granted\nNo use on record", text.permissionStatus(line(false), accessReadable = true, today = today))
        assertEquals(
            "Granted · only while in use\nLast use while you were using it: today at 11:00 AM",
            text.permissionStatus(line(true, OpAccess(OpMode.FOREGROUND, lastAccessForeground = NOW - HOUR)), accessReadable = true, today = today).plain(),
        )
        assertEquals(
            "Not granted (seen off since yesterday at 12:00 PM)\n" +
                "Last use in the background: today at 9:00 AM\n" +
                "Last blocked by the system: today at 10:00 AM",
            text.permissionStatus(
                line(false, OpAccess(OpMode.IGNORED, lastAccessBackground = NOW - 3 * HOUR, lastReject = NOW - 2 * HOUR), deniedSince = NOW - DAY),
                accessReadable = true,
                today = today,
            ).plain(),
        )
    }

    @Test
    fun `没有对应权限的访问 - 它没申请那项权限，和这一项本来就不归普通权限管，是两句话`() {
        // 通讯录有对应的权限: 列在这里是因为这个应用没有申请它。
        assertEquals("The app hasn't requested the matching permission (doesn't mean the app broke a rule)", text.accessOnly(OpCatalog.READ_CONTACTS))
        // 剪贴板没有对应的权限。
        assertEquals("Android has no separate permission for this (doesn't mean the app broke a rule)", text.accessOnly(OpCatalog.READ_CLIPBOARD))
        // 名单里的每个操作都落在这两句之一: 有通俗名称的那些（没有对应权限）是第二句，别的是第一句。
        for (op in OpCatalog.WATCHED_OPS) {
            val expected = if (op in DetailText.OP_LABELS) text.accessOnly(OpCatalog.READ_CLIPBOARD) else text.accessOnly(OpCatalog.READ_CONTACTS)
            assertEquals(op, expected, text.accessOnly(op))
        }
    }

    @Test
    fun `权限关着却有访问时间 - 四种情况各有一句；指到提示的那句带着那条提示的标题`() {
        assertEquals("See the alert “${text.rule(RuleId.R19)}” above", text.deniedAccess(DeniedAccessNote.SEE_ALERT))
        assertEquals("See the alert “Permission is off, yet access was recorded” above", text.deniedAccess(DeniedAccessNote.SEE_ALERT))
        val earlier = text.deniedAccess(DeniedAccessNote.MAYBE_EARLIER)
        assertTrue(earlier.startsWith("Off, yet a use is on record: it may have happened while the permission was still on"))
        assertTrue(earlier.endsWith("It is listed under Alerts only when Watchful is confident the permission was off at that moment."))
        // 访问在看到它关着之后的那一句: 不能再说是关掉之前用的，也不下"它在关着时用了"的结论。
        val later = text.deniedAccess(DeniedAccessNote.LATER_UNSURE)
        assertTrue(later.startsWith("A use here is later than when the permission was first seen off, but Watchful can't be sure"))
        assertTrue(later.contains("so it isn't listed under Alerts"))
        assertFalse(later.contains("before"))
        assertTrue(text.deniedAccess(DeniedAccessNote.NOT_REQUIRED).endsWith("Watchful doesn't raise an alert for this."))
        val all = DeniedAccessNote.entries.map(text::deniedAccess)
        assertEquals(all.size, all.toSet().size)
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `权限关着却有访问时间、没有对应权限的访问 - 中文`() {
        assertEquals("见上面的提示“权限关着，却有访问记录”", text.deniedAccess(DeniedAccessNote.SEE_ALERT))
        assertTrue(text.deniedAccess(DeniedAccessNote.MAYBE_EARLIER).startsWith("关着却有访问时间：可能是权限还开着时用的"))
        val later = text.deniedAccess(DeniedAccessNote.LATER_UNSURE)
        assertTrue(later.startsWith("有访问晚于看到它关着的时间，但没有把握是在权限关着时用的，所以没列进上面的“提示”。"))
        assertFalse(later.contains("之前"))
        assertTrue(text.deniedAccess(DeniedAccessNote.NOT_REQUIRED).endsWith("这种情况不会列进“提示”。"))
        assertEquals("它没有申请对应的权限（不代表越权）", text.accessOnly(OpCatalog.READ_CONTACTS))
        assertEquals("没有单独管这一项的普通权限（不代表越权）", text.accessOnly(OpCatalog.READ_CLIPBOARD))
    }

    @Test
    fun `读不到访问记录时 - 不写没有访问记录`() {
        assertEquals("Granted", text.permissionStatus(line(true), accessReadable = false, today = today))
    }

    @Test
    fun `没有对应操作的权限 - 只写授予情况`() {
        assertEquals("Granted", text.permissionStatus(line(true, permission = p + "ACCESS_BACKGROUND_LOCATION"), accessReadable = true, today = today))
    }

    @Test
    fun `正在使用的写在最前面`() {
        assertEquals(
            listOf("In use right now", "Last use while you were using it: today at 12:00 PM"),
            text.accessLines(OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW, running = true), today).map { it.plain() },
        )
        assertEquals(emptyList<String>(), text.accessLines(OpAccess(OpMode.DEFAULT), today))
    }

    @Test
    fun `操作的名字 - 有对应权限的用权限的名字，没有的用它自己的通俗名字`() {
        assertEquals("Camera", text.op(OpCatalog.CAMERA))
        assertEquals("Read clipboard", text.op(OpCatalog.READ_CLIPBOARD))
        assertEquals("some_future_op", text.op("android:some_future_op"))
    }

    @Test
    fun `名单里的每个操作都有通俗的名字，不把原始的操作名摆出来`() {
        for (op in OpCatalog.WATCHED_OPS) {
            val label = text.op(op)
            assertTrue("$op 没有名字", label.isNotBlank())
            assertTrue("$op 显示成了原始的操作名: $label", '_' !in label && "android:" !in label)
        }
        // 有对应权限的走权限的名称，没有的在自己的表里: 两边加起来正好是整个名单。
        val byPermission = PermissionCatalog.OP_BY_PERMISSION.values.toSet()
        assertEquals(OpCatalog.WATCHED_OPS - byPermission, DetailText.OP_LABELS.keys)
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `操作的名字 - 中文`() {
        assertEquals("读剪贴板", text.op(OpCatalog.READ_CLIPBOARD))
    }

    @Test
    fun `安装来源 - 写商店的名称，查不到名称写包名；没有记录时写明，预装的另有说法`() {
        assertEquals("Example Store", text.installer("com.example.store", "Example Store", isSystem = false))
        assertEquals("com.example.store", text.installer("com.example.store", null, isSystem = false))
        assertEquals("Not recorded by the system (usually installed from a computer or a file)", text.installer(null, null, isSystem = false))
        assertEquals("Not recorded by the system (normal for preinstalled apps)", text.installer(null, null, isSystem = true))
    }

    @Test
    fun `每种依据都写成一句话`() {
        val cases = listOf(
            Evidence.KnownCollector("Example analytics", "public list") to "Example analytics (source: public list)",
            Evidence.NoLauncherIcon to "It has no home-screen icon",
            Evidence.GrantedPermission(p + "CAMERA", null) to "Camera permission is on",
            Evidence.GrantedPermission(p + "INTERNET", null) to "Network access permission is on",
            Evidence.GrantedPermission(p + "CAMERA", NOW) to "Camera permission is on (first seen today at 12:00 PM)",
            Evidence.DeniedPermission(p + "CAMERA", NOW) to "Camera permission is off (seen off at every check since today at 12:00 PM)",
            Evidence.Access(OpCatalog.CAMERA, NOW, background = true) to "Used camera in the background, today at 12:00 PM",
            Evidence.Access(OpCatalog.RECORD_AUDIO, NOW, background = false) to
                "Used microphone while you were using the app, today at 12:00 PM",
            // 句子里说到哪一类数据就够了，不分精确还是大致。
            Evidence.Access(OpCatalog.FINE_LOCATION, NOW, background = true) to "Used location in the background, today at 12:00 PM",
            // 缩写不改成小写。
            Evidence.Access(OpCatalog.READ_SMS, NOW, background = true) to "Used SMS in the background, today at 12:00 PM",
            // 发短信和读剪贴板各有自己的说法。
            Evidence.Access(OpCatalog.SEND_SMS, NOW, background = true) to "Sent an SMS in the background, today at 12:00 PM",
            Evidence.Access(OpCatalog.SEND_SMS, NOW, background = false) to
                "Sent an SMS while you were using the app, today at 12:00 PM",
            Evidence.Access(OpCatalog.READ_CLIPBOARD, NOW, background = true) to "Read the clipboard in the background, today at 12:00 PM",
            Evidence.Access(OpCatalog.READ_CLIPBOARD, NOW, background = false) to
                "Read the clipboard while you were using the app, today at 12:00 PM",
            Evidence.Special(SpecialAccessType.ACCESSIBILITY) to "Accessibility service is on",
            Evidence.Traffic(5_000_000, 7, backgroundOnly = false) to "Used 5.0\u00a0MB of data in the last 7 days",
            Evidence.Traffic(5_000_000, 7, backgroundOnly = true) to "Used 5.0\u00a0MB in the background in the last 7 days",
            Evidence.RegularUpload(6, 7, 2_000_000) to "Sent data out in the background on 6 of the last 7 days, 2.0\u00a0MB in total",
            Evidence.NotUsed(30, null) to "You haven't opened it in the last 30 days",
            Evidence.NotUsed(30, NOW) to "You haven't opened it in the last 30 days (last opened today at 12:00 PM)",
            // 签名摘要不写进句子里。
            Evidence.SignatureChange(setOf("aabbccddeeff00112233"), setOf("ffeeddccbbaa99887766"), NOW) to
                "The signature was replaced: the old and the new one have no signer in common (noticed today at 12:00 PM). " +
                "Both are listed under Technical details.",
            Evidence.Installer("com.example.store") to "Installed from com.example.store",
            Evidence.Installer(null) to "The system has no record of where it was installed from",
            Evidence.PersistentSystemUid("android.uid.system") to "It shares the core system's identity (android.uid.system) and is always running",
        )
        for ((evidence, expected) in cases) assertEquals(expected, text.evidence(evidence, today).plain())
        // 知道安装来源那个应用叫什么时，写它的名称，不写包名。
        assertEquals("Installed from Example Store", text.evidence(Evidence.Installer("com.example.store"), today, installerLabel = "Example Store"))
        // 每一种依据都要在上面出现过: 以后加了新的种类，这里会提醒补上。
        val kinds = Evidence::class.java.declaredClasses.filter { Evidence::class.java.isAssignableFrom(it) }.toSet()
        assertEquals(kinds, cases.map { it.first.javaClass }.toSet())
        assertEquals(12, kinds.size)
    }

    @Test
    fun `依据里的时间 - 昨天、这一周、今年、往年各有各的写法`() {
        fun used(ago: Long) = text.evidence(Evidence.Access(OpCatalog.CAMERA, NOW - ago, background = true), today).plain()
        assertEquals("Used camera in the background, yesterday at 12:00 PM", used(DAY))
        assertEquals("Used camera in the background, Friday at 12:00 PM", used(3 * DAY))
        assertEquals("Used camera in the background, Jun 8 at 12:00 PM", used(7 * DAY))
        assertEquals("Used camera in the background, Jun 15, 2025 at 12:00 PM", used(365 * DAY))
    }

    @Test
    fun `天数是 1 的时候用单数`() {
        assertEquals("You haven't opened it in the last day", text.evidence(Evidence.NotUsed(1, null), today))
        assertEquals("Used 5.0\u00a0MB in the background in the last day", text.evidence(Evidence.Traffic(5_000_000, 1, backgroundOnly = true), today))
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `中文也写得出来`() {
        assertEquals("最近 7 天里有 6 天在后台往外发数据，共 2.0\u00a0MB", text.evidence(Evidence.RegularUpload(6, 7, 2_000_000), today))
        assertEquals("你最近 30 天没有打开过它", text.evidence(Evidence.NotUsed(30, null), today))
        assertEquals("已授予 · 仅使用期间", text.permissionStatus(line(true, OpAccess(OpMode.FOREGROUND)), accessReadable = false, today = today))
        assertEquals("相机权限是关着的（今天 12:00 起，每次检查看到它都是关着的）", text.evidence(Evidence.DeniedPermission(p + "CAMERA", NOW), today).plain())
        assertEquals("今天 12:00，它在后台用了位置", text.evidence(Evidence.Access(OpCatalog.FINE_LOCATION, NOW, background = true), today).plain())
        assertEquals("今天 12:00，它在后台读了剪贴板", text.evidence(Evidence.Access(OpCatalog.READ_CLIPBOARD, NOW, background = true), today).plain())
        assertEquals("从“示例商店”安装", text.evidence(Evidence.Installer("com.example.store"), today, installerLabel = "示例商店"))
        assertEquals("权限关着，却有访问记录", text.rule(RuleId.R19))
        val rules = RuleId.entries.map(text::rule)
        assertEquals(rules.size, rules.toSet().size)
    }

    private companion object {
        /** 一段说明至少这么多个字: 比它短的不会是一句完整的话（中文最短的一段也有十几个字）。 */
        const val MIN_EXPLANATION = 10
    }
}
