package io.github.handsomevictor.accessmonitor.core.detail

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.Generators.HOUR
import io.github.handsomevictor.accessmonitor.core.testing.Generators.NOW
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.orNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PermissionSectionsTest {

    private val p = "android.permission."
    private fun dangerous(granted: Boolean) = PermissionState(granted, Protection.DANGEROUS)

    @Test
    fun `按类别分组，类别按固定的顺序，组里按权限名排`() {
        val sections = PermissionSections.build(
            permissions = mapOf(
                p + "RECORD_AUDIO" to dangerous(true),
                p + "ACCESS_FINE_LOCATION" to dangerous(true),
                p + "ACCESS_COARSE_LOCATION" to dangerous(true),
                p + "ACCESS_BACKGROUND_LOCATION" to dangerous(false),
            ),
            ops = emptyMap(),
            deniedSince = emptyMap(),
        )
        assertEquals(listOf(DataCategory.LOCATION, DataCategory.MICROPHONE), sections.categories.map { it.category })
        assertEquals(
            listOf(p + "ACCESS_BACKGROUND_LOCATION", p + "ACCESS_COARSE_LOCATION", p + "ACCESS_FINE_LOCATION"),
            sections.categories[0].permissions.map { it.permission },
        )
        assertEquals(emptyList<PermissionLine>(), sections.otherDangerous)
        assertEquals(emptyList<PermissionLine>(), sections.rest)
    }

    @Test
    fun `访问记录写在对应的权限旁边；没有对应权限的访问单独列出来`() {
        val camera = OpAccess(OpMode.FOREGROUND, lastAccessForeground = NOW - HOUR)
        val clipboard = OpAccess(OpMode.ALLOWED, lastAccessBackground = NOW - 2 * HOUR)
        val contacts = OpAccess(OpMode.IGNORED, lastReject = NOW - 3 * HOUR)
        val sections = PermissionSections.build(
            permissions = mapOf(p + "CAMERA" to dangerous(true)),
            ops = mapOf(
                OpCatalog.CAMERA to camera,
                OpCatalog.READ_CLIPBOARD to clipboard,
                // 没申请通讯录权限，系统却记了一次被拒绝的尝试: 是事实，要列出来。
                OpCatalog.READ_CONTACTS to contacts,
                // 只有模式、没有任何时间的记录没有信息量，不列。
                OpCatalog.RECORD_AUDIO to OpAccess(OpMode.DEFAULT),
                // 不认识的操作不归类，不列。
                "android:some_future_op" to OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW),
            ),
            deniedSince = emptyMap(),
        )
        assertEquals(listOf(DataCategory.CAMERA, DataCategory.CONTACTS, DataCategory.CLIPBOARD), sections.categories.map { it.category })
        val cameraLine = sections.categories[0].permissions.single()
        assertEquals(OpCatalog.CAMERA to camera, cameraLine.op to cameraLine.access)
        assertTrue(cameraLine.foregroundOnly)
        assertEquals(emptyList<AccessLine>(), sections.categories[0].accesses)
        assertEquals(listOf(AccessLine(OpCatalog.READ_CONTACTS, contacts)), sections.categories[1].accesses)
        assertEquals(listOf(AccessLine(OpCatalog.READ_CLIPBOARD, clipboard)), sections.categories[2].accesses)
    }

    @Test
    fun `仅使用期间 - 只有授予了、并且系统只在前台放行时才算`() {
        fun line(granted: Boolean, mode: OpMode?) = PermissionSections.build(
            permissions = mapOf(p + "CAMERA" to dangerous(granted)),
            ops = if (mode == null) emptyMap() else mapOf(OpCatalog.CAMERA to OpAccess(mode)),
            deniedSince = emptyMap(),
        ).categories.single().permissions.single()
        assertTrue(line(granted = true, mode = OpMode.FOREGROUND).foregroundOnly)
        assertEquals(false, line(granted = true, mode = OpMode.ALLOWED).foregroundOnly)
        assertEquals(false, line(granted = true, mode = null).foregroundOnly)
        // 权限已经关了，系统那边的模式可能还留着"仅前台": 不能写成"仅使用期间"。
        assertEquals(false, line(granted = false, mode = OpMode.FOREGROUND).foregroundOnly)
    }

    @Test
    fun `读不到访问记录时 - 权限照常列，访问一律是不知道，不是没有`() {
        val sections = PermissionSections.build(
            permissions = mapOf(p + "CAMERA" to dangerous(true)),
            ops = null,
            deniedSince = emptyMap(),
        )
        val line = sections.categories.single().permissions.single()
        assertEquals(OpCatalog.CAMERA, line.op)
        assertNull(line.access)
        assertEquals(false, line.foregroundOnly)
        assertEquals(emptyList<AccessLine>(), sections.categories.single().accesses)
    }

    @Test
    fun `没授予的权限带着最早看到它关着的时间`() {
        val sections = PermissionSections.build(
            permissions = mapOf(p + "CAMERA" to dangerous(false), p + "RECORD_AUDIO" to dangerous(true)),
            ops = emptyMap(),
            deniedSince = mapOf(p + "CAMERA" to NOW - 5 * HOUR, p + "RECORD_AUDIO" to NOW - 9 * HOUR),
        )
        assertEquals(NOW - 5 * HOUR, sections.categories[0].permissions.single().deniedSince)
        assertNull(sections.categories[1].permissions.single().deniedSince, "已经授予的不带这个时间")
    }

    @Test
    fun `不归类的权限 - 要用户同意的单独一组，其余的放最后`() {
        val sections = PermissionSections.build(
            permissions = mapOf(
                p + "POST_NOTIFICATIONS" to dangerous(true),
                p + "INTERNET" to PermissionState(true, Protection.NORMAL),
                "com.example.permission.INTERNAL" to PermissionState(false, Protection.SIGNATURE),
                p + "WRITE_SECURE_SETTINGS" to PermissionState(false, Protection.OTHER),
            ),
            ops = emptyMap(),
            deniedSince = emptyMap(),
        )
        assertEquals(emptyList<CategorySection>(), sections.categories)
        assertEquals(listOf(p + "POST_NOTIFICATIONS"), sections.otherDangerous.map { it.permission })
        assertEquals(
            listOf(p + "INTERNET", p + "WRITE_SECURE_SETTINGS", "com.example.permission.INTERNAL"),
            sections.rest.map { it.permission },
        )
        assertEquals(4, sections.permissionCount)
    }

    @Test
    fun `权限的短名字`() {
        assertEquals("CAMERA", PermissionSections.shortName(p + "CAMERA"))
        assertEquals("health.READ_HEART_RATE", PermissionSections.shortName(p + "health.READ_HEART_RATE"))
        assertEquals("com.example.permission.INTERNAL", PermissionSections.shortName("com.example.permission.INTERNAL"))
    }

    @Test
    fun `权限和操作的对应表 - 两边都在各自的名单里，类别一致，不重复`() {
        for ((permission, op) in PermissionCatalog.OP_BY_PERMISSION) {
            assertTrue(permission in PermissionCatalog.NAMES, permission)
            assertTrue(op in OpCatalog.WATCHED_OPS, op)
            assertEquals(PermissionCatalog.categoryOf(permission), OpCatalog.categoryOf(op), permission)
        }
        assertEquals(PermissionCatalog.OP_BY_PERMISSION.size, PermissionCatalog.OP_BY_PERMISSION.values.toSet().size, "一个操作只对应一个权限")
        // R19 用的那张表（操作 → 能放行它的权限）和这张表不能打架。
        for ((op, permissions) in OpCatalog.GATING_PERMISSIONS) {
            assertTrue(permissions.any { PermissionCatalog.opOf(it) == op }, op)
        }
        assertNull(PermissionCatalog.opOf(p + "ACCESS_BACKGROUND_LOCATION"))
    }

    // ---- 性质 ----

    private val deniedSince: Arb<Map<String, Long>> = Arb.map(Arb.element(Generators.PERMISSIONS), Generators.time, minSize = 0, maxSize = 4)

    @Test
    fun `PT-33 每项权限正好出现一次；每条有时间的访问记录正好出现一次`() {
        PropTest.forAll(Generators.permissions, Generators.ops().orNull(0.2), deniedSince) { permissions, ops, denied ->
            val sections = PermissionSections.build(permissions, ops, denied)
            val lines = sections.categories.flatMap { it.permissions } + sections.otherDangerous + sections.rest
            assertEquals(permissions.keys.sorted(), lines.map { it.permission }.sorted())
            assertEquals(permissions.size, sections.permissionCount)
            for (line in lines) {
                val state = permissions.getValue(line.permission)
                assertEquals(state.granted to state.protection, line.granted to line.protection)
                assertEquals(if (state.granted) null else denied[line.permission], line.deniedSince)
                assertEquals(PermissionCatalog.opOf(line.permission), line.op)
                assertEquals(line.op?.let { ops?.get(it) }, line.access)
            }
            // 访问记录: 挂在权限上的，加上单独列的，正好是全部"认识的、有时间的"记录，一条不重复。
            val attached = lines.mapNotNull { line -> line.op?.takeIf { line.access != null } }
            val listed = sections.categories.flatMap { it.accesses }.map { it.op }
            assertEquals(listed.size, listed.toSet().size)
            assertTrue(attached.none { it in listed })
            val informative = ops.orEmpty().filter { (op, access) ->
                OpCatalog.categoryOf(op) != null && (access.lastAccess != null || access.lastReject != null || access.running)
            }.keys
            assertEquals(informative - attached.toSet(), listed.toSet())
            // 每个分组里的东西都属于这个类别，分组不空，类别不重复并且按固定顺序。
            for (section in sections.categories) {
                assertTrue(section.permissions.isNotEmpty() || section.accesses.isNotEmpty())
                for (line in section.permissions) assertEquals(section.category, PermissionCatalog.categoryOf(line.permission))
                for (access in section.accesses) assertEquals(section.category, OpCatalog.categoryOf(access.op))
            }
            assertEquals(sections.categories.map { it.category }.sorted().distinct(), sections.categories.map { it.category })
        }
    }

    @Test
    fun `PT-34 结果和输入的顺序无关`() {
        PropTest.forAll(Generators.permissions, Generators.ops()) { permissions, ops ->
            val expected = PermissionSections.build(permissions, ops, emptyMap())
            val reversedPermissions = permissions.entries.reversed().associate { it.key to it.value }
            val reversedOps = ops.entries.reversed().associate { it.key to it.value }
            assertEquals(expected, PermissionSections.build(reversedPermissions, reversedOps, emptyMap()))
        }
    }
}
