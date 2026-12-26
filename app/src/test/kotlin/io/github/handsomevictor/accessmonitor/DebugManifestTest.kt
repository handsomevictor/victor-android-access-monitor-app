package io.github.handsomevictor.accessmonitor

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 调试版没有应用内更新，所以也不该有更新要用的两项权限。
 *
 * 这两项权限只写在 `app/src/release/AndroidManifest.xml` 里。这里的测试跑的是调试版合并后的清单。
 * 正式版那一边由 T-MANIFEST 核对: 两项都必须在。
 */
@RunWith(AndroidJUnit4::class)
class DebugManifestTest {

    private val requested: List<String> by lazy {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions.orEmpty().toList()
    }

    @Test
    fun `调试版没有联网权限`() {
        assertFalse("调试版申请了 $requested", "android.permission.INTERNET" in requested)
    }

    @Test
    fun `调试版没有安装更新的权限`() {
        assertFalse("调试版申请了 $requested", "android.permission.REQUEST_INSTALL_PACKAGES" in requested)
    }

    @Test
    fun `这条测试真的读到了清单里的权限`() {
        // 读不到清单时上面两条会白过，所以先确认一项一定在的权限读得到。
        assertTrue("调试版申请了 $requested", "android.permission.POST_NOTIFICATIONS" in requested)
    }
}
