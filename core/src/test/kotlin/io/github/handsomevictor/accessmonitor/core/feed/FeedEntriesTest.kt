package io.github.handsomevictor.accessmonitor.core.feed

import io.github.handsomevictor.accessmonitor.core.diff.SnapshotDiff
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FeedEntriesTest {

    private val p = "android.permission."
    private val maps = "com.example.maps"
    private val chat = "com.example.chat"
    private val hour = 3_600_000L

    private fun record(
        name: String = maps,
        label: String = "Maps",
        code: Long = 1,
        version: String? = "1.0",
        launcher: Boolean = true,
        installer: String? = "com.example.store",
        signers: Set<String> = setOf("aa11"),
        targetSdk: Int = 35,
    ) = AppRecord(name, 10_001, label, code, version, isSystem = false, hasLauncher = launcher, installer = installer, signingSha256 = signers, targetSdk = targetSdk, firstInstall = 1, lastUpdate = 1)

    private val granted = PermissionState(true, Protection.DANGEROUS)
    private val denied = PermissionState(false, Protection.DANGEROUS)

    private fun permission(name: String, old: PermissionState?, new: PermissionState?, app: String = maps) =
        ChangeEvent.PermissionChanged(app, p + name, old, new)

    /** 编号从 1 起，按给的顺序；时间都是 [time]。 */
    private fun at(time: Long, vararg events: ChangeEvent, firstId: Long = 1) =
        events.mapIndexed { index, event -> RecordedChange(firstId + index, time, event) }

    private fun changes(vararg events: ChangeEvent) = FeedEntries.of(at(hour, *events)).map { it.change }

    @Test
    fun `没有变化 - 没有行`() {
        assertEquals(emptyList<FeedEntry>(), FeedEntries.of(emptyList()))
    }

    @Test
    fun `安装、卸载、更新 - 各一行，带着版本`() {
        val old = record()
        val new = record(code = 2, version = "1.1")
        assertEquals(
            // 时间相同时编号大的在前。
            listOf(
                FeedChange.Updated(FeedVersion("1.0", 1), FeedVersion("1.1", 2)),
                FeedChange.Removed,
                FeedChange.Installed(FeedVersion("1.0", 1)),
            ),
            changes(ChangeEvent.Installed(AppState(old)), ChangeEvent.Removed(old), ChangeEvent.Updated(old, new)),
        )
    }

    @Test
    fun `没写版本名或者是空的 - 版本名是 null，只有版本号`() {
        assertEquals(
            listOf(FeedChange.Installed(FeedVersion(null, 7)), FeedChange.Installed(FeedVersion(null, 7))),
            changes(ChangeEvent.Installed(AppState(record(code = 7, version = null))), ChangeEvent.Installed(AppState(record(code = 7, version = " ")))),
        )
    }

    @Test
    fun `每种变化属于哪一类`() {
        val old = record()
        val events = listOf(
            ChangeEvent.Installed(AppState(old)) to FeedKind.INSTALL,
            ChangeEvent.Removed(old) to FeedKind.INSTALL,
            ChangeEvent.Updated(old, record(code = 2)) to FeedKind.UPDATE,
            ChangeEvent.InfoChanged(old, record(label = "Maps Go")) to FeedKind.INFO,
            ChangeEvent.SignatureChanged(maps, setOf("aa"), setOf("bb")) to FeedKind.SIGNATURE,
            permission("CAMERA", denied, granted) to FeedKind.PERMISSION,
            ChangeEvent.SpecialAccessChanged(maps, SpecialAccessType.ACCESSIBILITY, true) to FeedKind.PERMISSION,
            ChangeEvent.FirstBackgroundAccess(maps, DataCategory.LOCATION, "android:fine_location", hour) to FeedKind.BACKGROUND_ACCESS,
        )
        for ((event, kind) in events) assertEquals(kind, changes(event).single().kind, event.toString())
        assertEquals(FeedKind.entries.toSet(), events.map { it.second }.toSet(), "每一类都有例子")
    }

    @Test
    fun `基本信息 - 改名、桌面图标、安装来源各说一项，别的归成其他`() {
        val old = record()
        assertEquals(
            listOf(FeedChange.Info(listOf(InfoDetail.Renamed("Maps", "Maps Go"), InfoDetail.Launcher(false), InfoDetail.Installer(null), InfoDetail.Other))),
            changes(ChangeEvent.InfoChanged(old, record(label = "Maps Go", launcher = false, installer = null, targetSdk = 36))),
        )
        assertEquals(
            listOf(FeedChange.Info(listOf(InfoDetail.Launcher(true)))),
            changes(ChangeEvent.InfoChanged(record(launcher = false), old)),
        )
        assertEquals(
            listOf(FeedChange.Info(listOf(InfoDetail.Installer("com.example.files")))),
            changes(ChangeEvent.InfoChanged(old, record(installer = "com.example.files"))),
        )
        assertEquals(listOf(FeedChange.Info(listOf(InfoDetail.Other))), changes(ChangeEvent.InfoChanged(old, record(targetSdk = 36))))
    }

    @Test
    fun `基本信息 - 没有名称的用包名；显示出来一样就不算改名`() {
        assertEquals(
            listOf(FeedChange.Info(listOf(InfoDetail.Renamed(maps, "Maps")))),
            changes(ChangeEvent.InfoChanged(record(label = ""), record())),
        )
        assertEquals(emptyList<FeedChange>(), changes(ChangeEvent.InfoChanged(record(label = ""), record(label = maps))))
    }

    @Test
    fun `基本信息里只有签名变了 - 不出信息这一行，签名那一行照出`() {
        val old = record()
        val new = record(signers = setOf("bb22"))
        assertEquals(
            listOf(FeedChange.Signature(SignatureShift.REPLACED, setOf("aa11"), setOf("bb22"))),
            changes(ChangeEvent.InfoChanged(old, new), ChangeEvent.SignatureChanged(maps, old.signingSha256, new.signingSha256)),
        )
    }

    @Test
    fun `签名 - 四种变法；只有没有共同签名者才是换了签名`() {
        assertEquals(SignatureShift.REPLACED, FeedEntries.shiftOf(setOf("aa"), setOf("bb")))
        assertEquals(SignatureShift.REPLACED, FeedEntries.shiftOf(setOf("aa", "cc"), setOf("bb")))
        assertEquals(SignatureShift.PARTIAL, FeedEntries.shiftOf(setOf("aa"), setOf("aa", "bb")))
        assertEquals(SignatureShift.PARTIAL, FeedEntries.shiftOf(setOf("aa", "bb"), setOf("bb")))
        assertEquals(SignatureShift.PARTIAL, FeedEntries.shiftOf(setOf("AA"), setOf("aa", "bb")), "摘要不分大小写")
        assertEquals(SignatureShift.FIRST_READ, FeedEntries.shiftOf(emptySet(), setOf("aa")))
        assertEquals(SignatureShift.UNREAD, FeedEntries.shiftOf(setOf("aa"), emptySet()))
    }

    @Test
    fun `权限 - 六种变法`() {
        val normal = PermissionState(true, Protection.NORMAL)
        val cases = listOf(
            permission("A", null, granted) to PermissionShift.REQUESTED_GRANTED,
            permission("B", null, denied) to PermissionShift.REQUESTED,
            permission("C", denied, granted) to PermissionShift.GRANTED,
            permission("D", granted, denied) to PermissionShift.REVOKED,
            permission("E", granted, null) to PermissionShift.DROPPED,
            permission("F", denied, null) to PermissionShift.DROPPED,
            permission("G", granted, normal) to PermissionShift.OTHER,
        )
        for ((event, shift) in cases) assertEquals(shift, FeedEntries.shiftOf(event), event.toString())
        assertEquals(PermissionShift.entries.toSet(), cases.map { it.second }.toSet(), "每一种都有例子")
    }

    @Test
    fun `同一次检查里同一个应用同一种变法的权限合成一行，名字按字母排，编号是最大的那个`() {
        val entries = FeedEntries.of(
            at(
                hour,
                permission("RECORD_AUDIO", null, granted),
                permission("READ_CONTACTS", denied, granted),
                permission("CAMERA", null, granted),
                permission("INTERNET", null, granted, app = chat),
            ),
        )
        assertEquals(
            listOf(
                FeedEntry(4, hour, chat, FeedChange.Permissions(PermissionShift.REQUESTED_GRANTED, listOf(p + "INTERNET"))),
                FeedEntry(3, hour, maps, FeedChange.Permissions(PermissionShift.REQUESTED_GRANTED, listOf(p + "CAMERA", p + "RECORD_AUDIO"))),
                FeedEntry(2, hour, maps, FeedChange.Permissions(PermissionShift.GRANTED, listOf(p + "READ_CONTACTS"))),
            ),
            entries,
        )
    }

    @Test
    fun `不同时间的权限不合并；新的在前`() {
        val entries = FeedEntries.of(
            at(hour, permission("CAMERA", denied, granted)) + at(2 * hour, permission("RECORD_AUDIO", denied, granted), firstId = 2),
        )
        assertEquals(listOf(2L to 2 * hour, 1L to hour), entries.map { it.id to it.time })
        assertEquals(listOf(listOf(p + "RECORD_AUDIO"), listOf(p + "CAMERA")), entries.map { (it.change as FeedChange.Permissions).permissions })
    }

    @Test
    fun `特殊权限和首次后台访问 - 各一行`() {
        assertEquals(
            listOf(
                FeedChange.BackgroundAccess(DataCategory.CLIPBOARD, "android:read_clipboard", 5),
                FeedChange.Special(SpecialAccessType.DEVICE_ADMIN, false),
                FeedChange.Special(SpecialAccessType.ACCESSIBILITY, true),
            ),
            changes(
                ChangeEvent.SpecialAccessChanged(maps, SpecialAccessType.ACCESSIBILITY, true),
                ChangeEvent.SpecialAccessChanged(maps, SpecialAccessType.DEVICE_ADMIN, false),
                ChangeEvent.FirstBackgroundAccess(maps, DataCategory.CLIPBOARD, "android:read_clipboard", 5),
            ),
        )
    }

    @Test
    fun `每个包名最近一次记下的基本信息 - 卸载了的也查得到；只有权限变化的查不到`() {
        val old = record(label = "Old name")
        val new = record(label = "New name", code = 2)
        val gone = record(name = chat, label = "Chat")
        val changes = at(hour, ChangeEvent.Installed(AppState(old))) +
            at(3 * hour, ChangeEvent.Updated(old, new), firstId = 10) +
            at(2 * hour, ChangeEvent.InfoChanged(old, old.copy(targetSdk = 36)), ChangeEvent.Removed(gone), firstId = 20) +
            at(4 * hour, permission("CAMERA", denied, granted, app = "com.example.other"), firstId = 30)
        assertEquals(mapOf(maps to new, chat to gone), FeedEntries.records(changes))
        assertEquals(mapOf(maps to new, chat to gone), FeedEntries.records(changes.reversed()), "和输入的顺序无关")
    }

    @Test
    fun `哪一天 - 按时区的自然日算`() {
        val utc = ZoneId.of("UTC")
        val paris = ZoneId.of("Europe/Paris")
        val day = 24 * hour
        assertEquals(0L, FeedEntries.dayOf(0, utc))
        assertEquals(20_000L, FeedEntries.dayOf(20_000 * day + 23 * hour, utc))
        // 巴黎比 UTC 早: UTC 的 23 点在巴黎已经是第二天。
        assertEquals(20_001L, FeedEntries.dayOf(20_000 * day + 23 * hour, paris))
        assertEquals(-1L, FeedEntries.dayOf(-1, utc))
    }

    @Test
    fun `性质 - 快照比对出来的变化 - 不丢权限、不重复、新的在前、和输入顺序无关`() {
        PropTest.forAll(Generators.snapshotPair, Generators.snapshotPair, Arb.int(0..1000)) { first, second, seed ->
            // 两次检查，各有各的时间；编号连着排。
            val early = SnapshotDiff.diff(first.first, first.second).mapIndexed { index, event -> RecordedChange(index + 1L, hour, event) }
            val late = SnapshotDiff.diff(second.first, second.second).mapIndexed { index, event -> RecordedChange(early.size + index + 1L, 2 * hour, event) }
            val all = early + late
            val entries = FeedEntries.of(all)

            assertEquals(entries, FeedEntries.of(all.shuffled(java.util.Random(seed.toLong()))))
            assertEquals(entries.sortedWith(compareByDescending<FeedEntry> { it.time }.thenByDescending { it.id }), entries)
            assertEquals(entries.size, entries.map { it.id }.toSet().size, "编号不重复")
            assertTrue(entries.all { entry -> all.any { it.id == entry.id && it.time == entry.time && it.event.packageName == entry.packageName } })

            // 每条权限变化正好出现在一行里。
            val expected = all.mapNotNull { recorded ->
                (recorded.event as? ChangeEvent.PermissionChanged)?.let { Triple(recorded.time, it.packageName, it.permission) }
            }.sorted()
            val actual = entries.flatMap { entry ->
                (entry.change as? FeedChange.Permissions)?.permissions.orEmpty().map { Triple(entry.time, entry.packageName, it) }
            }.sorted()
            assertEquals(expected, actual)
            assertTrue(entries.none { (it.change as? FeedChange.Permissions)?.permissions?.isEmpty() == true })

            // 别的变化一条一行（基本信息里没什么可说的那些除外）。
            val others = all.count { it.event !is ChangeEvent.PermissionChanged && it.event !is ChangeEvent.InfoChanged }
            assertEquals(others, entries.count { it.change !is FeedChange.Permissions && it.change !is FeedChange.Info })
        }
    }

    private fun List<Triple<Long, String, String>>.sorted() = sortedWith(compareBy({ it.first }, { it.second }, { it.third }))
}
