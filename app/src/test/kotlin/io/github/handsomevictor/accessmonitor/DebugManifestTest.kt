package io.github.handsomevictor.accessmonitor

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 调试版合并后的清单里有哪些权限。
 *
 * - 没有安装更新的权限: 调试版没有应用内更新。那一项只写在 `app/src/release/AndroidManifest.xml` 里。
 *   正式版那一边由 T-MANIFEST 核对: 联网和安装更新两项都必须在。
 * - 有联网权限: 抓包的转发要用，它声明在 `:capture` 的清单里，所有构建类型都有。
 *   调试版不会因此自己联网: 应用内更新按包名关着（见 `AppContainer.updates`）。
 * - 权限正好是下面这几项，不多不少。新增权限时这里要跟着改；新权限必须先写进 docs/ARCHITECTURE.md 的权限表。
 */
@RunWith(AndroidJUnit4::class)
class DebugManifestTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val requested: List<String> by lazy {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions.orEmpty().toList()
    }

    @Test
    fun `调试版没有安装更新的权限`() {
        assertFalse("调试版申请了 $requested", "android.permission.REQUEST_INSTALL_PACKAGES" in requested)
    }

    @Test
    fun `调试版有联网权限 - 抓包的转发要用`() {
        assertTrue("调试版申请了 $requested", "android.permission.INTERNET" in requested)
    }

    @Test
    fun `调试版的权限正好是这几项`() {
        // androidx 会自动加一个只属于本 App 的内部权限，不算。
        val own = requested.filterNot { it.startsWith(context.packageName) }.toSet()
        assertEquals(
            setOf(
                "android.permission.QUERY_ALL_PACKAGES",
                "android.permission.PACKAGE_USAGE_STATS",
                "android.permission.GET_APP_OPS_STATS",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED",
            ),
            own,
        )
    }

    @Test
    fun `调试版没有应用内更新 - 有联网权限也不会自己联网`() {
        val app = context as MonitorApp
        assertFalse(app.container.updates.supported)
    }
}
