package io.github.handsomevictor.accessmonitor.core.diff

import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Snapshot
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SnapshotDiffTest {

    // ---------------------------------------------------------------- 性质

    @Test
    fun `PT-01 快照和自己比对没有变化`() {
        PropTest.forAll(Generators.snapshot) { a ->
            assertEquals(emptyList<ChangeEvent>(), SnapshotDiff.diff(a, a))
        }
    }

    @Test
    fun `PT-02 把比对结果应用到旧快照上得到新快照 - 两个独立的快照`() {
        PropTest.forAll(Generators.snapshot, Generators.snapshot) { a, b ->
            assertEquals(sorted(b), SnapshotDiff.apply(a, SnapshotDiff.diff(a, b), b.time))
        }
    }

    @Test
    fun `PT-02 把比对结果应用到旧快照上得到新快照 - 前后相近的快照`() {
        PropTest.forAll(Generators.snapshotPair) { (a, b) ->
            assertEquals(sorted(b), SnapshotDiff.apply(a, SnapshotDiff.diff(a, b), b.time))
        }
    }

    @Test
    fun `PT-03 输入里 App 的顺序不影响结果`() {
        PropTest.forAll(Generators.snapshotPair) { (a, b) ->
            val random = randomSource().random
            val shuffledA = a.copy(apps = a.apps.shuffled(random))
            val shuffledB = b.copy(apps = b.apps.shuffled(random))
            assertEquals(SnapshotDiff.diff(a, b), SnapshotDiff.diff(shuffledA, shuffledB))
        }
    }

    @Test
    fun `没变的 App 不出事件，内容不同就一定有事件`() {
        PropTest.forAll(Generators.snapshotPair) { (a, b) ->
            val events = SnapshotDiff.diff(a, b)
            val before = a.byPackage()
            val after = b.byPackage()
            val changed = (before.keys + after.keys).filter { before[it] != after[it] }.toSet()
            assertEquals(changed, events.map { it.packageName }.toSet())
        }
    }

    @Test
    fun `快照的时间不同不算变化`() {
        PropTest.forAll(Generators.snapshot, Generators.time) { a, time ->
            assertEquals(emptyList<ChangeEvent>(), SnapshotDiff.diff(a, a.copy(time = time)))
        }
    }

    // ---------------------------------------------------------------- 例子

    private val camera = "android.permission.CAMERA"
    private val location = "android.permission.ACCESS_FINE_LOCATION"
    private val denied = PermissionState(granted = false, protection = Protection.DANGEROUS)
    private val granted = PermissionState(granted = true, protection = Protection.DANGEROUS)

    private fun record(name: String = "com.example.one", version: Long = 1, signature: String = "aa") = AppRecord(
        packageName = name,
        uid = 10_001,
        label = "One",
        versionCode = version,
        versionName = "1.0",
        isSystem = false,
        hasLauncher = true,
        installer = "com.example.store",
        signingSha256 = setOf(signature),
        targetSdk = 36,
        firstInstall = 1_000,
        lastUpdate = 1_000,
    )

    private fun snap(vararg apps: AppState) = Snapshot(time = 5_000, apps = apps.toList())

    private fun sorted(snapshot: Snapshot) = snapshot.copy(apps = snapshot.apps.sortedBy { it.packageName })

    @Test
    fun `新安装只出一条事件，带着它的全部权限`() {
        val app = AppState(record(), mapOf(camera to granted), setOf(SpecialAccessType.OVERLAY))
        assertEquals(listOf(ChangeEvent.Installed(app)), SnapshotDiff.diff(snap(), snap(app)))
    }

    @Test
    fun `卸载`() {
        val app = AppState(record(), mapOf(camera to granted))
        assertEquals(listOf(ChangeEvent.Removed(app.app)), SnapshotDiff.diff(snap(app), snap()))
    }

    @Test
    fun `版本号变了是更新`() {
        val old = record(version = 1)
        val new = record(version = 2)
        assertEquals(
            listOf(ChangeEvent.Updated(old, new)),
            SnapshotDiff.diff(snap(AppState(old)), snap(AppState(new))),
        )
    }

    @Test
    fun `只有最近更新时间变了也算更新`() {
        val old = record()
        val new = old.copy(lastUpdate = 2_000)
        assertEquals(
            listOf(ChangeEvent.Updated(old, new)),
            SnapshotDiff.diff(snap(AppState(old)), snap(AppState(new))),
        )
    }

    @Test
    fun `版本没变但桌面图标没了是信息变化`() {
        val old = record()
        val new = old.copy(hasLauncher = false)
        assertEquals(
            listOf(ChangeEvent.InfoChanged(old, new)),
            SnapshotDiff.diff(snap(AppState(old)), snap(AppState(new))),
        )
    }

    @Test
    fun `签名变了会额外出一条签名变化`() {
        val old = record(version = 1, signature = "aa")
        val new = record(version = 2, signature = "bb")
        assertEquals(
            listOf(
                ChangeEvent.Updated(old, new),
                ChangeEvent.SignatureChanged("com.example.one", setOf("aa"), setOf("bb")),
            ),
            SnapshotDiff.diff(snap(AppState(old)), snap(AppState(new))),
        )
    }

    @Test
    fun `任何签名差异都留在变化记录里 - 包括没读到和多了一个签名者`() {
        // 规则 R04 对这些情况不报，但变化记录里必须有: 用户要能看到全部事实。
        val cases = listOf(
            emptySet<String>() to setOf("aa"),
            setOf("aa") to emptySet(),
            setOf("aa") to setOf("aa", "bb"),
            setOf("aa", "bb") to setOf("bb"),
            setOf("aa") to setOf("bb"),
        )
        for ((before, after) in cases) {
            val old = record().copy(signingSha256 = before)
            val new = record().copy(signingSha256 = after)
            val events = SnapshotDiff.diff(snap(AppState(old)), snap(AppState(new)))
            assertEquals(
                listOf(ChangeEvent.InfoChanged(old, new), ChangeEvent.SignatureChanged("com.example.one", before, after)),
                events,
                "$before -> $after",
            )
            assertEquals(snap(AppState(new)), SnapshotDiff.apply(snap(AppState(old)), events, 5_000))
        }
        val same = record().copy(signingSha256 = setOf("aa", "bb"))
        assertEquals(emptyList<ChangeEvent>(), SnapshotDiff.diff(snap(AppState(same)), snap(AppState(same))))
    }

    @Test
    fun `版本没变签名却变了也会报签名变化`() {
        val old = record(signature = "aa")
        val new = record(signature = "bb")
        val events = SnapshotDiff.diff(snap(AppState(old)), snap(AppState(new)))
        assertEquals(
            listOf(
                ChangeEvent.InfoChanged(old, new),
                ChangeEvent.SignatureChanged("com.example.one", setOf("aa"), setOf("bb")),
            ),
            events,
        )
    }

    @Test
    fun `权限的四种变化`() {
        val name = "com.example.one"
        fun change(old: PermissionState?, new: PermissionState?): ChangeEvent.PermissionChanged {
            val before = AppState(record(), if (old == null) emptyMap() else mapOf(camera to old))
            val after = AppState(record(), if (new == null) emptyMap() else mapOf(camera to new))
            val events = SnapshotDiff.diff(snap(before), snap(after))
            assertEquals(listOf(ChangeEvent.PermissionChanged(name, camera, old, new)), events)
            return events.single() as ChangeEvent.PermissionChanged
        }

        val requested = change(null, denied)
        assertTrue(requested.newlyRequested)
        assertFalse(requested.newlyGranted)
        assertFalse(requested.revoked)

        val requestedAndGranted = change(null, granted)
        assertTrue(requestedAndGranted.newlyRequested)
        assertTrue(requestedAndGranted.newlyGranted)

        val nowGranted = change(denied, granted)
        assertFalse(nowGranted.newlyRequested)
        assertTrue(nowGranted.newlyGranted)
        assertFalse(nowGranted.revoked)

        val nowRevoked = change(granted, denied)
        assertTrue(nowRevoked.revoked)
        assertFalse(nowRevoked.newlyGranted)

        val dropped = change(granted, null)
        assertTrue(dropped.revoked)
        assertFalse(dropped.newlyRequested)

        val droppedWhileDenied = change(denied, null)
        assertFalse(droppedWhileDenied.revoked)
        assertFalse(droppedWhileDenied.newlyGranted)
    }

    @Test
    fun `只有保护级别变了也记成权限变化，但不算新授予`() {
        val signature = PermissionState(granted = true, protection = Protection.SIGNATURE)
        val before = AppState(record(), mapOf(camera to granted))
        val after = AppState(record(), mapOf(camera to signature))
        val event = SnapshotDiff.diff(snap(before), snap(after)).single() as ChangeEvent.PermissionChanged
        assertFalse(event.newlyGranted)
        assertFalse(event.revoked)
        assertFalse(event.newlyRequested)
    }

    @Test
    fun `特殊权限的启用和关闭`() {
        val before = AppState(record(), specialAccess = setOf(SpecialAccessType.OVERLAY))
        val after = AppState(record(), specialAccess = setOf(SpecialAccessType.ACCESSIBILITY))
        assertEquals(
            listOf(
                ChangeEvent.SpecialAccessChanged("com.example.one", SpecialAccessType.ACCESSIBILITY, true),
                ChangeEvent.SpecialAccessChanged("com.example.one", SpecialAccessType.OVERLAY, false),
            ),
            SnapshotDiff.diff(snap(before), snap(after)),
        )
    }

    @Test
    fun `事件按包名排序，同一个包里权限按名字排序`() {
        val one = record("com.example.one")
        val two = record("com.example.two")
        val before = snap(AppState(two), AppState(one))
        val after = snap(
            AppState(one, mapOf(location to granted, camera to granted)),
            AppState(two, mapOf(camera to denied)),
        )
        assertEquals(
            listOf(
                ChangeEvent.PermissionChanged("com.example.one", location, null, granted),
                ChangeEvent.PermissionChanged("com.example.one", camera, null, granted),
                ChangeEvent.PermissionChanged("com.example.two", camera, null, denied),
            ),
            SnapshotDiff.diff(before, after),
        )
    }

    @Test
    fun `应用事件时对不上就报错`() {
        val app = AppState(record())
        val other = record("com.example.other")
        val base = snap(app)
        val bad = listOf(
            ChangeEvent.Installed(app),
            ChangeEvent.Removed(other),
            ChangeEvent.Updated(other, other.copy(versionCode = 9)),
            ChangeEvent.InfoChanged(other, other.copy(label = "x")),
            ChangeEvent.PermissionChanged(other.packageName, camera, null, granted),
            ChangeEvent.SpecialAccessChanged(other.packageName, SpecialAccessType.OVERLAY, true),
        )
        for (event in bad) {
            assertThrows(IllegalArgumentException::class.java, { SnapshotDiff.apply(base, listOf(event), 6_000) }) {
                event.toString()
            }
        }
    }

    @Test
    fun `签名变化和后台访问不改变状态`() {
        val base = snap(AppState(record()))
        val events = listOf(
            ChangeEvent.SignatureChanged("com.example.one", setOf("aa"), setOf("bb")),
            ChangeEvent.FirstBackgroundAccess("com.example.one", DataCategory.CAMERA, "android:camera", 4_000),
        )
        assertEquals(base.copy(time = 6_000), SnapshotDiff.apply(base, events, 6_000))
    }

    @Test
    fun `快照里包名不能重复`() {
        assertThrows(IllegalArgumentException::class.java) { snap(AppState(record()), AppState(record())) }
    }

    @Test
    fun `权限变化事件必须是真的变化`() {
        assertThrows(IllegalArgumentException::class.java) {
            ChangeEvent.PermissionChanged("com.example.one", camera, null, null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChangeEvent.PermissionChanged("com.example.one", camera, granted, granted)
        }
    }
}
