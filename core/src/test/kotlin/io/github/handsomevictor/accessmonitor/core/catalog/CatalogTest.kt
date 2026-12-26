package io.github.handsomevictor.accessmonitor.core.catalog

import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CatalogTest {

    @Test
    fun `操作名都是系统的字符串名`() {
        for (op in OpCatalog.WATCHED_OPS) {
            assertTrue(Regex("android:[a-z_]+").matches(op), op)
        }
    }

    @Test
    fun `docs 里列出的操作都在名单里`() {
        // docs/DATA_SOURCES.md 的 S3 "关注的操作"，共 33 个。
        assertEquals(33, OpCatalog.WATCHED_OPS.size)
    }

    @Test
    fun `操作的类别`() {
        assertEquals(DataCategory.CAMERA, OpCatalog.categoryOf("android:camera"))
        assertEquals(DataCategory.MICROPHONE, OpCatalog.categoryOf("android:record_audio"))
        assertEquals(DataCategory.LOCATION, OpCatalog.categoryOf("android:fine_location"))
        assertEquals(DataCategory.CLIPBOARD, OpCatalog.categoryOf("android:read_clipboard"))
        assertNull(OpCatalog.categoryOf("android:some_future_op"))
        assertNull(OpCatalog.categoryOf(""))
        assertNull(OpCatalog.categoryOf("CAMERA"))
    }

    @Test
    fun `R19 的对应表只包含名单里的操作，并且每个都有权限`() {
        for ((op, permissions) in OpCatalog.GATING_PERMISSIONS) {
            assertTrue(op in OpCatalog.WATCHED_OPS, op)
            assertTrue(permissions.isNotEmpty(), op)
            for (permission in permissions) assertTrue(permission.startsWith("android.permission."), permission)
        }
        // 位置的两个操作，两项位置权限中任意一项都能放行。
        assertEquals(OpCatalog.GATING_PERMISSIONS[OpCatalog.FINE_LOCATION], OpCatalog.GATING_PERMISSIONS[OpCatalog.COARSE_LOCATION])
        assertEquals(2, OpCatalog.GATING_PERMISSIONS.getValue(OpCatalog.FINE_LOCATION).size)
        // 容易误报的操作不在表里。
        assertFalse("android:read_phone_state" in OpCatalog.GATING_PERMISSIONS)
        assertFalse("android:read_media_images" in OpCatalog.GATING_PERMISSIONS)
        assertFalse(OpCatalog.READ_CLIPBOARD in OpCatalog.GATING_PERMISSIONS)
    }

    @Test
    fun `已知数据收集组件清单现在是空的`() {
        // 清单只收有证据的包。加第一条时把这个测试换成"每一条都写了依据"。
        assertTrue(PackageCatalog.KNOWN_COLLECTORS.isEmpty())
        for ((name, entry) in PackageCatalog.KNOWN_COLLECTORS) {
            assertEquals(name, entry.packageName)
            assertTrue(entry.what.isNotBlank() && entry.evidence.isNotBlank(), name)
        }
    }

    @Test
    fun `核心组件只对系统 App 生效`() {
        assertTrue(PackageCatalog.isCoreComponent("com.android.systemui", isSystem = true))
        assertTrue(PackageCatalog.isCoreComponent("android", isSystem = true))
        assertFalse(PackageCatalog.isCoreComponent("com.android.systemui", isSystem = false))
        assertFalse(PackageCatalog.isCoreComponent("com.example.app", isSystem = true))
    }

    @Test
    fun `核心组件名单里没有厂商组件和 Google 服务`() {
        for (name in PackageCatalog.CORE_COMPONENTS) {
            assertTrue(name == "android" || name.startsWith("com.android."), name)
        }
    }
}
