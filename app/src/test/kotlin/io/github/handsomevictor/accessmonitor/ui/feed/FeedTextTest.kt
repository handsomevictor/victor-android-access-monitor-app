package io.github.handsomevictor.accessmonitor.ui.feed

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.FeedKind
import io.github.handsomevictor.accessmonitor.core.feed.FeedVersion
import io.github.handsomevictor.accessmonitor.core.feed.InfoDetail
import io.github.handsomevictor.accessmonitor.core.feed.PermissionShift
import io.github.handsomevictor.accessmonitor.core.feed.SignatureShift
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 动态页上的句子: 每一种变化怎么写，日期和时间怎么写。 */
@RunWith(AndroidJUnit4::class)
class FeedTextTest {

    private val zone = TimeZone.getDefault()
    private val p = "android.permission."
    private val hour = 3_600_000L
    private val old = setOf("aa11" + "0".repeat(60))
    private val new = setOf("bb22" + "1".repeat(60))
    private lateinit var text: FeedText

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        text = FeedText(ApplicationProvider.getApplicationContext<Context>().resources)
    }

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    // 中英文里空格的写法不一样（窄空格），比较前统一掉。
    private fun String.plain() = replace('\u202f', ' ')

    private fun permissions(shift: PermissionShift, vararg names: String) = FeedChange.Permissions(shift, names.map { p + it })

    @Test
    fun `安装、卸载、更新`() {
        assertEquals("Newly installed (version 2.0.1)", text.change(FeedChange.Installed(FeedVersion("2.0.1", 201))))
        assertEquals("没写版本名时用版本号", "Newly installed (version 201)", text.change(FeedChange.Installed(FeedVersion(null, 201))))
        assertEquals("Uninstalled", text.change(FeedChange.Removed))
        assertEquals("Updated from 4.1 to 4.2", text.change(FeedChange.Updated(FeedVersion("4.1", 410), FeedVersion("4.2", 420))))
        assertEquals("Updated from 410 to 420", text.change(FeedChange.Updated(FeedVersion(null, 410), FeedVersion(null, 420))))
    }

    @Test
    fun `更新 - 版本名没变时带上版本号；完全一样时说版本没变`() {
        assertEquals("Updated from 4.1 (409) to 4.1 (410)", text.change(FeedChange.Updated(FeedVersion("4.1", 409), FeedVersion("4.1", 410))))
        assertEquals("Updated or reinstalled, still version 4.1", text.change(FeedChange.Updated(FeedVersion("4.1", 410), FeedVersion("4.1", 410))))
    }

    @Test
    fun `基本信息 - 一行一件事`() {
        val change = FeedChange.Info(
            listOf(InfoDetail.Renamed("Example Map", "Example Maps"), InfoDetail.Launcher(false), InfoDetail.Installer("com.example.store"), InfoDetail.Other),
        )
        assertEquals(
            "Renamed from “Example Map” to “Example Maps”\nNo longer has a home-screen icon\nInstall source changed to com.example.store\nOther app details changed",
            text.change(change),
        )
        assertEquals(
            "Now has a home-screen icon\nThe system no longer records where it was installed from",
            text.change(FeedChange.Info(listOf(InfoDetail.Launcher(true), InfoDetail.Installer(null)))),
        )
    }

    @Test
    fun `签名 - 四种写法，都写明新旧签名（只写开头几位）`() {
        assertEquals(
            "Signature replaced (was aa1100000000…, now bb2211111111…). The new version may not come from the same developer.",
            text.change(FeedChange.Signature(SignatureShift.REPLACED, old, new)),
        )
        assertEquals(
            "Signers added or removed (was aa1100000000…, now aa1100000000…, bb2211111111…). At least one signer is unchanged.",
            text.change(FeedChange.Signature(SignatureShift.PARTIAL, old, old + new)),
        )
        assertEquals("Signature read for the first time: aa1100000000…", text.change(FeedChange.Signature(SignatureShift.FIRST_READ, emptySet(), old)))
        assertEquals("The signature couldn't be read this time (it was aa1100000000…)", text.change(FeedChange.Signature(SignatureShift.UNREAD, old, emptySet())))
    }

    @Test
    fun `权限 - 六种变法各有各的说法，名称用通俗的`() {
        assertEquals("New permission, already granted: Camera", text.change(permissions(PermissionShift.REQUESTED_GRANTED, "CAMERA")))
        assertEquals("New permission requested: Camera", text.change(permissions(PermissionShift.REQUESTED, "CAMERA")))
        assertEquals("Newly granted: Microphone", text.change(permissions(PermissionShift.GRANTED, "RECORD_AUDIO")))
        assertEquals("No longer granted: Microphone", text.change(permissions(PermissionShift.REVOKED, "RECORD_AUDIO")))
        assertEquals("No longer requested: Read contacts", text.change(permissions(PermissionShift.DROPPED, "READ_CONTACTS")))
        assertEquals("Permission type changed: INTERNET", text.change(permissions(PermissionShift.OTHER, "INTERNET")))
        val sentences = PermissionShift.entries.map { text.change(permissions(it, "CAMERA")) }
        assertEquals("每一种的说法都不一样", sentences.size, sentences.toSet().size)
    }

    @Test
    fun `权限 - 一批里最多写四个名称，再多的写还有几个`() {
        assertEquals(
            "Newly granted: Camera · Microphone · Read contacts · INTERNET",
            text.change(permissions(PermissionShift.GRANTED, "CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "INTERNET")),
        )
        assertEquals(
            "Newly granted: Camera · Microphone · Read contacts · INTERNET · +2",
            text.change(permissions(PermissionShift.GRANTED, "CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "INTERNET", "WAKE_LOCK", "VIBRATE")),
        )
    }

    @Test
    fun `特殊权限和首次后台访问`() {
        assertEquals("Turned on: Accessibility service", text.change(FeedChange.Special(SpecialAccessType.ACCESSIBILITY, enabled = true)))
        assertEquals("Turned off: Device admin", text.change(FeedChange.Special(SpecialAccessType.DEVICE_ADMIN, enabled = false)))
        assertEquals(
            "First background access on record: Location",
            text.change(FeedChange.BackgroundAccess(DataCategory.LOCATION, "android:fine_location", 0)),
        )
        // 每种特殊权限、每类数据都写得出来。
        assertTrue(SpecialAccessType.entries.none { text.change(FeedChange.Special(it, true)).isBlank() })
        assertTrue(DataCategory.entries.none { text.change(FeedChange.BackgroundAccess(it, "op", 0)).isBlank() })
    }

    @Test
    fun `句子里没有给开发者看的词`() {
        val sentences = FeedSamples.days.flatMap { it.rows }.map { text.change(it.change) }
        assertEquals(FeedSamples.days.sumOf { it.rows.size }, sentences.size)
        val technical = Regex("""\bUID\b|AppOps|\bR\d{2}\b|android:|android\.permission""")
        assertEquals(emptyList<String>(), sentences.filter { technical.containsMatchIn(it) })
    }

    @Test
    fun `每一类都有筛选标签的名字，互不相同`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val labels = FeedKind.entries.map { resources.getString(it.label) }
        assertEquals(listOf("Installs & removals", "Updates", "Permissions", "Signature", "Background access", "App info"), labels)
    }

    @Test
    fun `日期 - 今天、昨天，再早的写带星期的日期`() {
        val today = FeedSamples.TODAY
        assertEquals("Today", text.day(today, today))
        assertEquals("Yesterday", text.day(today - 1, today))
        assertEquals("Wednesday, June 10, 2026", text.day(today - 5, today))
        assertEquals("明天以后的（手机时钟改过）也写日期", "Tuesday, June 16, 2026", text.day(today + 1, today))
    }

    @Test
    fun `时间 - 只写几点几分，按时区`() {
        assertEquals("11:00 AM", text.clock(FeedSamples.NOW - hour).plain())
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"))
        assertEquals("1:00 PM", FeedText(ApplicationProvider.getApplicationContext<Context>().resources).clock(FeedSamples.NOW - hour).plain())
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `中文 - 每种变化各一句`() {
        assertEquals("新安装（版本 2.0.1）", text.change(FeedChange.Installed(FeedVersion("2.0.1", 201))))
        assertEquals("已卸载", text.change(FeedChange.Removed))
        assertEquals("已更新：4.1 → 4.2", text.change(FeedChange.Updated(FeedVersion("4.1", 410), FeedVersion("4.2", 420))))
        assertEquals("已更新：4.1（409） → 4.1（410）", text.change(FeedChange.Updated(FeedVersion("4.1", 409), FeedVersion("4.1", 410))))
        assertEquals("已更新或重装，版本没变（4.1）", text.change(FeedChange.Updated(FeedVersion("4.1", 410), FeedVersion("4.1", 410))))
        assertEquals("名称从“甲”改成了“乙”\n桌面图标没有了", text.change(FeedChange.Info(listOf(InfoDetail.Renamed("甲", "乙"), InfoDetail.Launcher(false)))))
        assertEquals(
            "签名换了（原来是 aa1100000000…，现在是 bb2211111111…）。新版本可能不是同一个开发者发布的。",
            text.change(FeedChange.Signature(SignatureShift.REPLACED, old, new)),
        )
        assertEquals("新申请并已授予：相机 · 麦克风", text.change(permissions(PermissionShift.REQUESTED_GRANTED, "CAMERA", "RECORD_AUDIO")))
        assertEquals("被撤销：麦克风", text.change(permissions(PermissionShift.REVOKED, "RECORD_AUDIO")))
        assertEquals("新开启：无障碍服务", text.change(FeedChange.Special(SpecialAccessType.ACCESSIBILITY, enabled = true)))
        assertEquals("第一次记录到后台访问：位置", text.change(FeedChange.BackgroundAccess(DataCategory.LOCATION, "android:fine_location", 0)))
        assertEquals("今天" to "昨天", text.day(7, 7) to text.day(6, 7))
        assertEquals("2026年6月10日星期三", text.day(FeedSamples.TODAY - 5, FeedSamples.TODAY))
    }
}
