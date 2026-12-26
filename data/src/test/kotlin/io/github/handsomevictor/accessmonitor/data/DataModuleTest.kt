package io.github.handsomevictor.accessmonitor.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 示例 Robolectric 测试: 在电脑上的 JVM 里跑，不需要手机。 */
@RunWith(AndroidJUnit4::class)
class DataModuleTest {

    @Test
    fun `能拿到包名`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = DataModule.ownPackageName(context)
        assertTrue(name, name.startsWith("io.github.handsomevictor.accessmonitor"))
    }
}
