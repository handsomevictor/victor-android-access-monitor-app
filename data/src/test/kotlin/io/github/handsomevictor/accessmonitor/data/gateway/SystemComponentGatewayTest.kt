package io.github.handsomevictor.accessmonitor.data.gateway

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.Reading
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 用 Robolectric 模拟的系统来测。真实系统上的行为在模拟器和真机上核对。 */
@RunWith(AndroidJUnit4::class)
class SystemComponentGatewayTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pm = shadowOf(context.packageManager)
    private val gateway = SystemComponentGateway(context)
    private val name = "com.example.app"

    private fun install(vararg services: String) {
        val owner = name
        val declared = services.map { service ->
            val info = ServiceInfo()
            info.packageName = owner
            info.name = service
            info
        }
        val info = PackageInfo()
        info.packageName = owner
        info.applicationInfo = ApplicationInfo().apply { packageName = owner }
        info.services = declared.toTypedArray()
        pm.installPackage(info)
    }

    private fun receiver(className: String, action: String) {
        val component = ComponentName(name, className)
        pm.addReceiverIfNotPresent(component)
        pm.addIntentFilterForReceiver(component, IntentFilter(action))
    }

    @Test
    fun `服务和开机自启接收器都列出来，排好序，不重复`() {
        install("com.example.app.SyncService", "com.example.app.AService")
        receiver("com.example.app.BootReceiver", Intent.ACTION_BOOT_COMPLETED)
        // 同一个接收器两个开机广播都收: 只算一个。
        receiver("com.example.app.BootReceiver", Intent.ACTION_LOCKED_BOOT_COMPLETED)
        receiver("com.example.app.AlarmReceiver", Intent.ACTION_LOCKED_BOOT_COMPLETED)
        // 收别的广播的接收器不算开机自启。
        receiver("com.example.app.OtherReceiver", Intent.ACTION_TIME_CHANGED)
        assertEquals(
            Reading.Ok(
                AppComponents(
                    services = listOf("com.example.app.AService", "com.example.app.SyncService"),
                    bootReceivers = listOf("com.example.app.AlarmReceiver", "com.example.app.BootReceiver"),
                ),
            ),
            gateway.components(name),
        )
    }

    @Test
    fun `什么都没声明 - 是两个空的清单，不是读不到`() {
        install()
        assertEquals(Reading.Ok(AppComponents(emptyList(), emptyList())), gateway.components(name))
    }

    @Test
    fun `App 不在了 - 读不到，原因里只有异常的类名`() {
        assertEquals(Reading.Unavailable(Reading.Reason.FAILED, "NameNotFoundException"), gateway.components("com.example.gone"))
    }
}
