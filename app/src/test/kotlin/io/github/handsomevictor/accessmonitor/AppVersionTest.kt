package io.github.handsomevictor.accessmonitor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.update.AppVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 安装包里的版本号和 `versionCode` 是一对（docs/RELEASE.md 的"版本号"）。
 *
 * 构建脚本和 `:core` 的 [AppVersion] 各算了一遍 `versionCode`。应用内更新靠 [AppVersion] 比较新旧，
 * 两边算得不一样的话，更新会被判成"不是更新的版本"或者反过来。
 */
@RunWith(AndroidJUnit4::class)
class AppVersionTest {

    @Test
    fun `安装包的版本号能解析，versionCode 和按版本号算出来的一样`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = AppVersion.parse(info.versionName.orEmpty())
        assertNotNull("版本号要写成 主.次.修订: ${info.versionName}", version)
        assertEquals(version!!.versionCode, info.longVersionCode)
    }
}
