package io.github.handsomevictor.accessmonitor

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 仪器测试: 装到模拟器或手机上之后，在设备里跑。
 * 用 `scripts/test.sh emulator`（模拟器）或 `scripts/test.sh device`（手机）运行。
 */
@RunWith(AndroidJUnit4::class)
class InstalledAppSmokeTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun 调试版的包名带debug后缀() {
        assertEquals("io.github.handsomevictor.accessmonitor.debug", context.packageName)
    }

    /**
     * 装到设备上以后，系统看到的权限正好是这几项，不多不少。
     *
     * 新增权限时这里要跟着改。新权限必须先写进 docs/ARCHITECTURE.md 的权限表（T-MANIFEST 会查）。
     */
    @Test
    fun 申请的权限正好是权限表里已经用到的那几项() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS,
        )
        // androidx 会自动加一个只属于本 App 的内部权限，不算。
        val requested = info.requestedPermissions.orEmpty()
            .filterNot { it.startsWith(context.packageName) }
            .toSet()
        assertEquals(
            setOf(
                "android.permission.QUERY_ALL_PACKAGES",
                "android.permission.PACKAGE_USAGE_STATS",
                "android.permission.GET_APP_OPS_STATS",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                "android.permission.POST_NOTIFICATIONS",
                // 抓包要用的四项，声明在 :capture 的清单里。
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED",
            ),
            requested,
        )
    }
}
