package io.github.handsomevictor.accessmonitor.data.gateway

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.app.Application
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Process
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowTelephony
import org.robolectric.shadows.ShadowUsageStatsManager.UsageStatsBuilder

/** 特殊权限、流量、使用情况、授权这几个真实网关，用 Robolectric 模拟的系统来测。 */
@RunWith(AndroidJUnit4::class)
class SystemGatewaysTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val appOps = shadowOf(context.getSystemService(AppOpsManager::class.java))

    private fun app(name: String, uid: Int, vararg permissions: Pair<String, Boolean>) = AppState(
        AppRecord(
            packageName = name,
            uid = uid,
            label = name,
            versionCode = 1,
            versionName = "1",
            isSystem = false,
            hasLauncher = true,
            installer = null,
            signingSha256 = emptySet(),
            targetSdk = 35,
            firstInstall = 1,
            lastUpdate = 1,
        ),
        permissions.associate { it.first to PermissionState(it.second, Protection.OTHER) },
    )

    /** 这个类没有公开的办法填服务信息（真实系统是从 App 的清单里读的），测试里直接写它的字段。 */
    private fun accessibilityService(resolveInfo: ResolveInfo): AccessibilityServiceInfo {
        val info = AccessibilityServiceInfo()
        AccessibilityServiceInfo::class.java.getDeclaredField("mResolveInfo").apply { isAccessible = true }.set(info, resolveInfo)
        return info
    }

    private fun setUsageAccess(mode: Int) =
        appOps.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, mode)

    // ---------------------------------------------------------------- 特殊权限

    @Test
    fun `特殊权限 - 每一种都有结果；什么都没开时都是空的`() {
        val read = SystemSpecialAccessGateway(context).read(emptyList())
        assertEquals(SpecialAccessType.entries.toSet(), read.keys)
        assertEquals(SpecialAccessType.entries.associateWith { Reading.Ok(emptySet<String>()) }, read)
    }

    @Test
    fun `特殊权限 - 无障碍、通知读取、设备管理员、输入法`() {
        fun service(pkg: String) = ResolveInfo().apply { serviceInfo = ServiceInfo().apply { packageName = pkg; name = "$pkg.Service" } }
        shadowOf(context.getSystemService(AccessibilityManager::class.java)).setEnabledAccessibilityServiceList(
            listOf(accessibilityService(service("com.example.reader"))),
        )
        check(Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "com.example.listener/.A:com.example.other/.B"))
        shadowOf(context.getSystemService(DevicePolicyManager::class.java)).setActiveAdmin(ComponentName("com.example.admin", "com.example.admin.Receiver"))
        shadowOf(context.getSystemService(InputMethodManager::class.java)).setEnabledInputMethodInfoList(
            listOf(InputMethodInfo("com.example.keyboard", "com.example.keyboard.Ime", "Keyboard", null)),
        )

        val read = SystemSpecialAccessGateway(context).read(emptyList())
        assertEquals(Reading.Ok(setOf("com.example.reader")), read[SpecialAccessType.ACCESSIBILITY])
        assertEquals(Reading.Ok(setOf("com.example.listener", "com.example.other")), read[SpecialAccessType.NOTIFICATION_LISTENER])
        assertEquals(Reading.Ok(setOf("com.example.admin")), read[SpecialAccessType.DEVICE_ADMIN])
        assertEquals(Reading.Ok(setOf("com.example.keyboard")), read[SpecialAccessType.INPUT_METHOD])
    }

    @Test
    fun `特殊权限 - 用 AppOps 模式表示的几种，只算申请了权限并且模式是允许的`() {
        val overlay = "android.permission.SYSTEM_ALERT_WINDOW"
        val apps = listOf(
            app("com.example.allowed", 10_001, overlay to false),
            app("com.example.ignored", 10_002, overlay to true),
            app("com.example.preinstalled", 10_003, overlay to true),
            app("com.example.defaultdenied", 10_004, overlay to false),
            app("com.example.notrequested", 10_005),
            app("com.example.files", 10_006, "android.permission.MANAGE_EXTERNAL_STORAGE" to false),
            app("com.example.usage", 10_007, "android.permission.PACKAGE_USAGE_STATS" to false),
            app("com.example.installer", 10_008, "android.permission.REQUEST_INSTALL_PACKAGES" to false),
            app("com.example.settings", 10_009, "android.permission.WRITE_SETTINGS" to false),
        )
        appOps.setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, 10_001, "com.example.allowed", AppOpsManager.MODE_ALLOWED)
        appOps.setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, 10_002, "com.example.ignored", AppOpsManager.MODE_IGNORED)
        appOps.setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, 10_003, "com.example.preinstalled", AppOpsManager.MODE_DEFAULT)
        appOps.setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, 10_004, "com.example.defaultdenied", AppOpsManager.MODE_DEFAULT)
        // 没申请权限的，就算模式是允许也不算。
        appOps.setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, 10_005, "com.example.notrequested", AppOpsManager.MODE_ALLOWED)
        appOps.setMode("android:manage_external_storage", 10_006, "com.example.files", AppOpsManager.MODE_ALLOWED)
        appOps.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, 10_007, "com.example.usage", AppOpsManager.MODE_ALLOWED)
        appOps.setMode("android:request_install_packages", 10_008, "com.example.installer", AppOpsManager.MODE_ALLOWED)
        appOps.setMode(AppOpsManager.OPSTR_WRITE_SETTINGS, 10_009, "com.example.settings", AppOpsManager.MODE_ERRORED)
        // 其余的组合明确设成"默认"，不依赖模拟系统的初始值。
        for (target in apps) {
            for ((op, permission) in MODE_OPS) {
                if (permission in target.permissions && permission != overlay && target.packageName !in setOf("com.example.files", "com.example.usage", "com.example.installer", "com.example.settings")) {
                    appOps.setMode(op, target.app.uid, target.packageName, AppOpsManager.MODE_DEFAULT)
                }
            }
        }

        val read = SystemSpecialAccessGateway(context).read(apps)
        assertEquals(Reading.Ok(setOf("com.example.allowed", "com.example.preinstalled")), read[SpecialAccessType.OVERLAY])
        assertEquals(Reading.Ok(setOf("com.example.files")), read[SpecialAccessType.ALL_FILES])
        assertEquals(Reading.Ok(setOf("com.example.usage")), read[SpecialAccessType.USAGE_ACCESS])
        assertEquals(Reading.Ok(setOf("com.example.installer")), read[SpecialAccessType.INSTALL_UNKNOWN_APPS])
        assertEquals(Reading.Ok(emptySet<String>()), read[SpecialAccessType.WRITE_SETTINGS])
    }

    @Test
    fun `特殊权限 - 默认短信、电话、浏览器、桌面`() {
        ShadowTelephony.ShadowSms.setDefaultSmsPackage("com.example.sms")
        shadowOf(context.getSystemService(TelecomManager::class.java)).setDefaultDialerPackage("com.example.dialer")
        val pm = shadowOf(context.packageManager)
        fun activity(pkg: String, filter: IntentFilter) {
            val component = ComponentName(pkg, "$pkg.Main")
            check(pm.addActivityIfNotPresent(component).packageName == pkg)
            pm.addIntentFilterForActivity(component, filter.apply { addCategory(Intent.CATEGORY_DEFAULT) })
        }
        activity("com.example.browser", IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_BROWSABLE); addDataScheme("http"); addDataScheme("https") })
        activity("com.example.home", IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME) })
        // 只能打开某一个网站的 App 不是浏览器；桌面的筛选条件也不会匹配普通的启动入口。
        activity("com.example.launchable", IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })

        val read = SystemSpecialAccessGateway(context).read(emptyList())
        assertEquals(Reading.Ok(setOf("com.example.sms")), read[SpecialAccessType.DEFAULT_SMS])
        assertEquals(Reading.Ok(setOf("com.example.dialer")), read[SpecialAccessType.DEFAULT_DIALER])
        assertEquals(Reading.Ok(setOf("com.example.browser")), read[SpecialAccessType.DEFAULT_BROWSER])
        assertEquals(Reading.Ok(setOf("com.example.home")), read[SpecialAccessType.DEFAULT_HOME])
    }

    @Test
    fun `默认应用 - 系统返回的是选择窗口时不算默认`() {
        val candidates = listOf("com.example.a" to "com.example.a.Main", "com.example.b" to "com.example.b.Main")
        assertEquals(setOf("com.example.b"), Normalize.defaultHandler("com.example.b" to "com.example.b.Main", candidates))
        assertEquals(emptySet<String>(), Normalize.defaultHandler("android" to "com.android.internal.app.ResolverActivity", candidates))
        assertEquals(emptySet<String>(), Normalize.defaultHandler("com.example.a" to "com.example.a.Other", candidates))
        assertEquals(emptySet<String>(), Normalize.defaultHandler(null, candidates))
        assertEquals(emptySet<String>(), Normalize.defaultHandler("com.example.a" to "com.example.a.Main", emptyList()))
    }

    // ---------------------------------------------------------------- 流量

    private class RecordingSource(private val rows: (NetworkType) -> List<RawNet>) : NetStatsSource {
        val asked = ArrayList<Triple<NetworkType, Long, Long>>()
        override fun summary(network: NetworkType, startTime: Long, endTime: Long): List<RawNet> {
            asked.add(Triple(network, startTime, endTime))
            return rows(network)
        }
    }

    @Test
    fun `流量 - 两种网络各问一次，结果按 UID 合计`() {
        val source = RecordingSource { network ->
            listOf(
                RawNet(10_001, network, foreground = false, rxBytes = 100, txBytes = 10),
                RawNet(10_001, network, foreground = true, rxBytes = 5, txBytes = 1),
                RawNet(1_010_001, network, foreground = false, rxBytes = 9, txBytes = 9),
            )
        }
        val result = SystemNetStatsGateway({ true }, userId = 0, source = source).query(1_000, 2_000)
        assertEquals(listOf(Triple(NetworkType.WIFI, 1_000L, 2_000L), Triple(NetworkType.MOBILE, 1_000L, 2_000L)), source.asked)
        assertEquals(
            Reading.Ok(
                listOf(
                    NetUsage(10_001, 1_000, 2_000, NetworkType.WIFI, rxForeground = 5, txForeground = 1, rxBackground = 100, txBackground = 10),
                    NetUsage(10_001, 1_000, 2_000, NetworkType.MOBILE, rxForeground = 5, txForeground = 1, rxBackground = 100, txBackground = 10),
                ),
            ),
            result,
        )
    }

    @Test
    fun `流量 - 没有授权时不问系统，返回读不到；系统报错时也返回读不到和原因`() {
        val source = RecordingSource { emptyList() }
        assertEquals(Reading.Unavailable(Reading.Reason.NOT_GRANTED), SystemNetStatsGateway({ false }, 0, source).query(1_000, 2_000))
        assertEquals(emptyList<Triple<NetworkType, Long, Long>>(), source.asked)

        assertEquals(
            Reading.Unavailable(Reading.Reason.NOT_GRANTED, "SecurityException"),
            SystemNetStatsGateway({ true }, 0) { _, _, _ -> throw SecurityException("com.example.secret") }.query(1_000, 2_000),
        )
        assertEquals(
            Reading.Unavailable(Reading.Reason.FAILED, "RemoteException"),
            SystemNetStatsGateway({ true }, 0) { _, _, _ -> throw android.os.RemoteException("com.example.secret") }.query(1_000, 2_000),
        )
        assertEquals(
            Reading.Unavailable(Reading.Reason.UNSUPPORTED, "UnsupportedOperationException"),
            SystemNetStatsGateway({ true }, 0) { _, _, _ -> throw UnsupportedOperationException() }.query(1_000, 2_000),
        )
        assertEquals("时间段是空的: 不问系统", Reading.Ok(emptyList<NetUsage>()), SystemNetStatsGateway({ true }, 0, source).query(2_000, 2_000))
        assertEquals(emptyList<Triple<NetworkType, Long, Long>>(), source.asked)
    }

    // ---------------------------------------------------------------- 使用情况

    @Test
    fun `使用情况 - 读每天的汇总；从没打开过的最后使用时间是没有`() {
        setUsageAccess(AppOpsManager.MODE_ALLOWED)
        val usage = shadowOf(context.getSystemService(UsageStatsManager::class.java))
        usage.addUsageStats(
            UsageStatsManager.INTERVAL_DAILY,
            UsageStatsBuilder.newBuilder().setPackageName("com.example.used").setFirstTimeStamp(1_000).setLastTimeStamp(2_000).setTotalTimeInForeground(300).setLastTimeUsed(1_500).build(),
        )
        usage.addUsageStats(
            UsageStatsManager.INTERVAL_DAILY,
            UsageStatsBuilder.newBuilder().setPackageName("com.example.never").setFirstTimeStamp(1_000).setLastTimeStamp(2_000).setTotalTimeInForeground(0).setLastTimeUsed(0).build(),
        )
        usage.addUsageStats(
            UsageStatsManager.INTERVAL_WEEKLY,
            UsageStatsBuilder.newBuilder().setPackageName("com.example.weekly").setFirstTimeStamp(1_000).setLastTimeStamp(2_000).setTotalTimeInForeground(9).setLastTimeUsed(9).build(),
        )
        val result = (SystemUsageGateway(context).daily(500, 5_000) as Reading.Ok).value.sortedBy { it.packageName }
        assertEquals(
            listOf(
                UsageDay("com.example.never", 1_000, 2_000, foregroundMs = 0, foregroundServiceMs = 0, lastUsed = null),
                UsageDay("com.example.used", 1_000, 2_000, foregroundMs = 300, foregroundServiceMs = 0, lastUsed = 1_500),
            ),
            result,
        )
    }

    @Test
    fun `使用情况 - 没打开使用情况访问时返回读不到，不返回空列表`() {
        shadowOf(context.getSystemService(UsageStatsManager::class.java)).addUsageStats(
            UsageStatsManager.INTERVAL_DAILY,
            UsageStatsBuilder.newBuilder().setPackageName("com.example.used").setFirstTimeStamp(1_000).setLastTimeStamp(2_000).setTotalTimeInForeground(300).setLastTimeUsed(1_500).build(),
        )
        setUsageAccess(AppOpsManager.MODE_IGNORED)
        assertEquals(Reading.Unavailable(Reading.Reason.NOT_GRANTED), SystemUsageGateway(context).daily(500, 5_000))
        setUsageAccess(AppOpsManager.MODE_DEFAULT)
        assertEquals(Reading.Unavailable(Reading.Reason.NOT_GRANTED), SystemUsageGateway(context).daily(500, 5_000))
        setUsageAccess(AppOpsManager.MODE_ALLOWED)
        assertEquals("时间段是空的", Reading.Ok(emptyList<UsageDay>()), SystemUsageGateway(context).daily(5_000, 5_000))
        assertEquals(1, (SystemUsageGateway(context).daily(500, 5_000) as Reading.Ok).value.size)
    }

    // ---------------------------------------------------------------- 授权

    @Test
    fun `授权 - 三项分别读；使用情况访问看 AppOps 模式，模式是默认时才看权限`() {
        val gateway = SystemGrantGateway(context)
        setUsageAccess(AppOpsManager.MODE_IGNORED)
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        assertEquals(Grants(appOpsStats = false, usageAccess = false, notifications = false), gateway.current())

        setUsageAccess(AppOpsManager.MODE_ALLOWED)
        assertEquals(Grants(appOpsStats = false, usageAccess = true, notifications = false), gateway.current())

        setUsageAccess(AppOpsManager.MODE_DEFAULT)
        assertEquals(false, gateway.current().usageAccess)
        shadowOf(context).grantPermissions("android.permission.PACKAGE_USAGE_STATS")
        assertEquals(true, gateway.current().usageAccess)
        setUsageAccess(AppOpsManager.MODE_IGNORED)
        assertEquals("模式是拒绝时，有权限也不算", false, gateway.current().usageAccess)

        shadowOf(context).grantPermissions("android.permission.GET_APP_OPS_STATS")
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        assertEquals(Grants(appOpsStats = true, usageAccess = false, notifications = true), gateway.current())
    }

    private companion object {
        val MODE_OPS = listOf(
            AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW to "android.permission.SYSTEM_ALERT_WINDOW",
            "android:manage_external_storage" to "android.permission.MANAGE_EXTERNAL_STORAGE",
            AppOpsManager.OPSTR_GET_USAGE_STATS to "android.permission.PACKAGE_USAGE_STATS",
            "android:request_install_packages" to "android.permission.REQUEST_INSTALL_PACKAGES",
            AppOpsManager.OPSTR_WRITE_SETTINGS to "android.permission.WRITE_SETTINGS",
        )
    }
}
