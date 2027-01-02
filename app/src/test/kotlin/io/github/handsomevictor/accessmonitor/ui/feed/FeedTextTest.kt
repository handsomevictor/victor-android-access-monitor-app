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
            "Renamed from “Example Map” to “Example Maps”\nNo longer has a home-screen icon (the app is still installed)\nInstall source changed to com.example.store\nOther app details changed (current values are on the app's page)",
            text.change(change),
        )
        assertEquals(
            "Now has a home-screen icon\nThe system no longer records where it was installed from",
            text.change(FeedChange.Info(listOf(InfoDetail.Launcher(true), InfoDetail.Installer(null)))),
        )
    }

    @Test
    fun `基本信息 - 安装来源写那个应用的名称，不知道名称才写包名`() {
        val change = FeedChange.Info(listOf(InfoDetail.Installer("com.example.store")))
        assertEquals("Install source changed to Example Store", text.change(change, installerLabel = "Example Store"))
        assertEquals("Install source changed to com.example.store", text.change(change))
        // 安装来源没有了的那一种不用名称。
        assertEquals(
            "The system no longer records where it was installed from",
            text.change(FeedChange.Info(listOf(InfoDetail.Installer(null))), installerLabel = "Example Store"),
        )
    }

    @Test
    fun `签名 - 四种写法，只说发生了什么，不写签名摘要`() {
        val sentences = listOf(
            text.change(FeedChange.Signature(SignatureShift.REPLACED, old, new)),
            text.change(FeedChange.Signature(SignatureShift.PARTIAL, old, old + new)),
            text.change(FeedChange.Signature(SignatureShift.FIRST_READ, emptySet(), old)),
            text.change(FeedChange.Signature(SignatureShift.UNREAD, old, emptySet())),
        )
        assertEquals(
            listOf(
                "Signature replaced. The new version may not come from the same developer.",
                "Part of the signature changed; the old and new ones still have a part in common",
                "Signature recorded for the first time, to compare against later",
                "The signature couldn't be read this time (this doesn't mean it changed)",
            ),
            sentences,
        )
        // 摘要是一长串十六进制，开头几位也不出现在句子里。
        val digest = Regex("[0-9a-f]{8}")
        assertEquals(emptyList<String>(), sentences.filter { digest.containsMatchIn(it) })
    }

    @Test
    fun `权限 - 六种变法各有各的说法，名称用通俗的`() {
        assertEquals("New permission, already granted: Camera", text.change(permissions(PermissionShift.REQUESTED_GRANTED, "CAMERA")))
        assertEquals("New permission requested, not granted yet: Camera", text.change(permissions(PermissionShift.REQUESTED, "CAMERA")))
        assertEquals("Newly granted: Microphone", text.change(permissions(PermissionShift.GRANTED, "RECORD_AUDIO")))
        assertEquals("No longer granted: Microphone", text.change(permissions(PermissionShift.REVOKED, "RECORD_AUDIO")))
        assertEquals("No longer requested: Read contacts", text.change(permissions(PermissionShift.DROPPED, "READ_CONTACTS")))
        assertEquals("Android reclassified this permission (whether the app has it didn't change): Network access", text.change(permissions(PermissionShift.OTHER, "INTERNET")))
        val sentences = PermissionShift.entries.map { text.change(permissions(it, "CAMERA")) }
        assertEquals("每一种的说法都不一样", sentences.size, sentences.toSet().size)
    }

    @Test
    fun `权限 - 一批里最多写四个名称，写不下的合成其他权限`() {
        assertEquals(
            "Newly granted: Camera · Microphone · Read contacts · Network access",
            text.change(permissions(PermissionShift.GRANTED, "CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "INTERNET")),
        )
        assertEquals(
            "Newly granted: Camera · Microphone · Read contacts · Network access · Other permissions (2)",
            text.change(permissions(PermissionShift.GRANTED, "CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "INTERNET", "WAKE_LOCK", "VIBRATE")),
        )
    }

    @Test
    fun `权限 - 没有通俗名称的不把原始的名字摆出来，合成其他权限，放在最后`() {
        assertEquals(
            "Newly granted: Camera · Other permissions (2)",
            text.change(permissions(PermissionShift.GRANTED, "BIND_EXAMPLE_SERVICE", "CAMERA", "EXAMPLE_INTERNAL_FLAG")),
        )
        // 一个有名称的都没有时，只写有几项。
        assertEquals("New permission requested, not granted yet: Other permissions (1)", text.change(permissions(PermissionShift.REQUESTED, "BIND_EXAMPLE_SERVICE")))
        // 没有名称的排在前面，也不占那四个位置。
        assertEquals(
            "Newly granted: Camera · Microphone · Read contacts · Network access · Other permissions (3)",
            text.change(
                permissions(PermissionShift.GRANTED, "BIND_EXAMPLE_SERVICE", "CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "INTERNET", "WAKE_LOCK", "VIBRATE"),
            ),
        )
        // 两个权限叫同一个名称时只写一次，也不算进"其他"。
        assertEquals(
            "Newly granted: Alarms and reminders",
            text.change(permissions(PermissionShift.GRANTED, "SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM")),
        )
    }

    @Test
    fun `权限 - 多少个、什么顺序，写出来的和其他加起来正好是全部，原始的名字一个都不出现`() {
        val pool = listOf("CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "INTERNET", "WAKE_LOCK", "VIBRATE", "POST_NOTIFICATIONS", "BIND_EXAMPLE_SERVICE", "EXAMPLE_FLAG_A", "EXAMPLE_FLAG_B")
        val random = java.util.Random(7)
        repeat(200) {
            val names = pool.shuffled(random).take(1 + random.nextInt(pool.size))
            val sentence = text.change(permissions(PermissionShift.GRANTED, *names.toTypedArray())).removePrefix("Newly granted: ")
            val parts = sentence.split(" · ")
            val others = Regex("""Other permissions \((\d+)\)""").matchEntire(parts.last())?.groupValues?.get(1)?.toInt() ?: 0
            val listed = if (others > 0) parts.dropLast(1) else parts
            assertTrue(sentence, listed.size <= FeedText.LISTED_PERMISSIONS)
            assertEquals(sentence, names.size, listed.size + others)
            assertTrue(sentence, names.none { it in sentence })
        }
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
        // 包括原始的权限名（全大写带下划线）和签名摘要（一长串十六进制）。
        val technical = Regex("""\bUID\b|AppOps|\bR\d{2}\b|android:|android\.permission|\b[A-Z]+_[A-Z_]+\b|[0-9a-f]{8}""")
        assertEquals(emptyList<String>(), sentences.filter { technical.containsMatchIn(it) })
    }

    @Test
    fun `每一类都有筛选标签的名字，互不相同`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val labels = FeedKind.entries.map { resources.getString(it.label) }
        assertEquals(listOf("Installs & removals", "Updates", "Permissions", "Signature", "Background access", "App info"), labels)
    }

    @Test
    fun `日期 - 今天、昨天，再早的写带星期的日期；今年的不带年份`() {
        val today = FeedSamples.TODAY
        assertEquals("Today", text.day(today, today))
        assertEquals("Yesterday", text.day(today - 1, today))
        assertEquals("Wednesday, June 10", text.day(today - 5, today))
        assertEquals("Tuesday, May 26", text.day(today - 20, today))
        assertEquals("往年的带年份", "Sunday, June 15, 2025", text.day(today - 365, today))
        assertEquals("明天以后的（手机时钟改过）也写日期", "Tuesday, June 16", text.day(today + 1, today))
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
        assertEquals("名称从“甲”改成了“乙”\n桌面图标没有了（应用还装着）", text.change(FeedChange.Info(listOf(InfoDetail.Renamed("甲", "乙"), InfoDetail.Launcher(false)))))
        assertEquals(
            "签名换了。新版本可能不是同一个开发者发布的。",
            text.change(FeedChange.Signature(SignatureShift.REPLACED, old, new)),
        )
        assertEquals("签名变了一部分，新旧签名里还有相同的部分", text.change(FeedChange.Signature(SignatureShift.PARTIAL, old, old + new)))
        assertEquals("第一次记下它的签名，留着以后对比", text.change(FeedChange.Signature(SignatureShift.FIRST_READ, emptySet(), old)))
        assertEquals("这次没读到它的签名（不代表签名变了）", text.change(FeedChange.Signature(SignatureShift.UNREAD, old, emptySet())))
        assertEquals(
            "安装来源变成了“示例商店”",
            text.change(FeedChange.Info(listOf(InfoDetail.Installer("com.example.store"))), installerLabel = "示例商店"),
        )
        assertEquals(
            "新授予：相机 · 其他权限（2 项）",
            text.change(permissions(PermissionShift.GRANTED, "CAMERA", "BIND_EXAMPLE_SERVICE", "EXAMPLE_INTERNAL_FLAG")),
        )
        assertEquals("新申请并已授予：相机 · 麦克风", text.change(permissions(PermissionShift.REQUESTED_GRANTED, "CAMERA", "RECORD_AUDIO")))
        assertEquals("不再有权限：麦克风", text.change(permissions(PermissionShift.REVOKED, "RECORD_AUDIO")))
        assertEquals("新开启：无障碍服务", text.change(FeedChange.Special(SpecialAccessType.ACCESSIBILITY, enabled = true)))
        assertEquals("第一次记录到后台访问：位置", text.change(FeedChange.BackgroundAccess(DataCategory.LOCATION, "android:fine_location", 0)))
        assertEquals("今天" to "昨天", text.day(7, 7) to text.day(6, 7))
        assertEquals("6月10日星期三", text.day(FeedSamples.TODAY - 5, FeedSamples.TODAY))
        assertEquals("2025年6月15日星期日", text.day(FeedSamples.TODAY - 365, FeedSamples.TODAY))
    }
}
