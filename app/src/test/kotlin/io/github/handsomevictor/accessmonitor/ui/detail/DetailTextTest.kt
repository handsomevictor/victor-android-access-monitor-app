package io.github.handsomevictor.accessmonitor.ui.detail

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.detail.PermissionLine
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.DAY
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.HOUR
import io.github.handsomevictor.accessmonitor.ui.detail.DetailSamples.NOW
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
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
    fun `归了类的权限每一个都有通俗的名字，不多不少`() {
        assertEquals(PermissionCatalog.NAMES.toSortedSet(), DetailText.PERMISSION_LABELS.keys.toSortedSet())
        val labels = PermissionCatalog.NAMES.map(text::permission)
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun `没有通俗名字的权限 - 用短名字，别家的权限原样`() {
        assertEquals("INTERNET", text.permission(p + "INTERNET"))
        assertEquals("com.example.permission.INTERNAL", text.permission("com.example.permission.INTERNAL"))
    }

    @Test
    fun `权限的状态 - 授予情况和访问记录各占一行`() {
        assertEquals("Granted\nNo use on record", text.permissionStatus(line(true), accessReadable = true))
        assertEquals("Not granted\nNo use on record", text.permissionStatus(line(false), accessReadable = true))
        assertEquals(
            "Granted · only while in use\nLast use in the foreground: Jun 15, 2026, 11:00 AM",
            text.permissionStatus(line(true, OpAccess(OpMode.FOREGROUND, lastAccessForeground = NOW - HOUR)), accessReadable = true).plain(),
        )
        assertEquals(
            "Not granted (seen off since Jun 14, 2026, 12:00 PM)\n" +
                "Last use in the background: Jun 15, 2026, 9:00 AM\n" +
                "Last blocked by the system: Jun 15, 2026, 10:00 AM",
            text.permissionStatus(
                line(false, OpAccess(OpMode.IGNORED, lastAccessBackground = NOW - 3 * HOUR, lastReject = NOW - 2 * HOUR), deniedSince = NOW - DAY),
                accessReadable = true,
            ).plain(),
        )
    }

    @Test
    fun `读不到访问记录时 - 不写没有访问记录`() {
        assertEquals("Granted", text.permissionStatus(line(true), accessReadable = false))
    }

    @Test
    fun `没有对应操作的权限 - 只写授予情况`() {
        assertEquals("Granted", text.permissionStatus(line(true, permission = p + "ACCESS_BACKGROUND_LOCATION"), accessReadable = true))
    }

    @Test
    fun `正在使用的写在最前面`() {
        assertEquals(
            listOf("In use right now", "Last use in the foreground: Jun 15, 2026, 12:00 PM"),
            text.accessLines(OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW, running = true)).map { it.plain() },
        )
        assertEquals(emptyList<String>(), text.accessLines(OpAccess(OpMode.DEFAULT)))
    }

    @Test
    fun `操作的名字 - 有对应权限的用权限的名字，没有的写类别和短名字`() {
        assertEquals("Camera", text.op(OpCatalog.CAMERA))
        assertEquals("Clipboard · read_clipboard", text.op(OpCatalog.READ_CLIPBOARD))
        assertEquals("some_future_op", text.op("android:some_future_op"))
    }

    @Test
    fun `安装来源 - 没有记录时写明，预装的另有说法`() {
        assertEquals("com.example.store", text.installer("com.example.store", isSystem = false))
        assertEquals("Not recorded by the system (usually installed from a computer or a file)", text.installer(null, isSystem = false))
        assertEquals("Not recorded by the system (normal for preinstalled apps)", text.installer(null, isSystem = true))
    }

    @Test
    fun `每种依据都写成一句话`() {
        val cases = listOf(
            Evidence.KnownCollector("Example analytics", "public list") to "Example analytics (source: public list)",
            Evidence.NoLauncherIcon to "It has no home-screen icon",
            Evidence.GrantedPermission(p + "CAMERA", null) to "Granted: Camera",
            Evidence.GrantedPermission(p + "CAMERA", NOW) to "Granted: Camera (noticed Jun 15, 2026, 12:00 PM)",
            Evidence.DeniedPermission(p + "CAMERA", NOW) to "Camera is not granted (seen off since Jun 15, 2026, 12:00 PM)",
            Evidence.Access(OpCatalog.CAMERA, NOW, background = true) to "Camera in the background, Jun 15, 2026, 12:00 PM",
            Evidence.Access(OpCatalog.RECORD_AUDIO, NOW, background = false) to "Microphone in the foreground, Jun 15, 2026, 12:00 PM",
            Evidence.Special(SpecialAccessType.ACCESSIBILITY) to "On: Accessibility service",
            Evidence.Traffic(5_000_000, 7, backgroundOnly = false) to "5.0 MB of data in the last 7 days",
            Evidence.Traffic(5_000_000, 7, backgroundOnly = true) to "5.0 MB of background data in the last 7 days",
            Evidence.RegularUpload(6, 7, 2_000_000) to "Uploaded in the background on 6 of the last 7 days, 2.0 MB in total",
            Evidence.NotUsed(30, null) to "Not opened in the last 30 days",
            Evidence.NotUsed(30, NOW) to "Not opened in the last 30 days (last opened Jun 15, 2026, 12:00 PM)",
            Evidence.SignatureChange(setOf("aabbccddeeff00112233"), setOf("ffeeddccbbaa99887766"), NOW) to
                "Signature changed from aabbccddeeff… to ffeeddccbbaa… (noticed Jun 15, 2026, 12:00 PM)",
            Evidence.Installer("com.example.store") to "Installed by com.example.store",
            Evidence.Installer(null) to "The system has no record of what installed it",
            Evidence.PersistentSystemUid("android.uid.system") to "Shares the system ID android.uid.system and always runs",
        )
        for ((evidence, expected) in cases) assertEquals(expected, text.evidence(evidence).plain())
        // 每一种依据都要在上面出现过: 以后加了新的种类，这里会提醒补上。
        val kinds = Evidence::class.java.declaredClasses.filter { Evidence::class.java.isAssignableFrom(it) }.toSet()
        assertEquals(kinds, cases.map { it.first.javaClass }.toSet())
        assertEquals(12, kinds.size)
    }

    @Test
    fun `天数是 1 的时候用单数`() {
        assertEquals("Not opened in the last day", text.evidence(Evidence.NotUsed(1, null)))
        assertEquals("5.0 MB of background data in the last day", text.evidence(Evidence.Traffic(5_000_000, 1, backgroundOnly = true)))
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `中文也写得出来`() {
        assertEquals("最近 7 天里有 6 天在后台上传，共 2.0 MB", text.evidence(Evidence.RegularUpload(6, 7, 2_000_000)))
        assertEquals("最近 30 天没有打开过", text.evidence(Evidence.NotUsed(30, null)))
        assertEquals("已授予 · 仅使用期间", text.permissionStatus(line(true, OpAccess(OpMode.FOREGROUND)), accessReadable = false))
        assertEquals("相机 未授予（从 2026年6月15日 12:00 起看到它是关着的）", text.evidence(Evidence.DeniedPermission(p + "CAMERA", NOW)).plain())
        assertEquals("权限关着，却有访问记录", text.rule(RuleId.R19))
        val rules = RuleId.entries.map(text::rule)
        assertEquals(rules.size, rules.toSet().size)
    }
}
