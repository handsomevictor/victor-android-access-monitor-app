package io.github.handsomevictor.accessmonitor.data.gateway

import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process

/** 本 App 自己的各项授权当前是否有效。只读。 */
class SystemGrantGateway(context: Context) : GrantGateway {

    private val context: Context = context.applicationContext

    override fun current(): Grants = Grants(
        appOpsStats = appOpsStatsGranted(context),
        usageAccess = usageAccessGranted(context),
        notifications = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
    )
}

internal const val PERMISSION_GET_APP_OPS_STATS = "android.permission.GET_APP_OPS_STATS"
internal const val PERMISSION_PACKAGE_USAGE_STATS = "android.permission.PACKAGE_USAGE_STATS"

/** 读访问记录的授权（用 ADB 授予一次）。 */
internal fun appOpsStatsGranted(context: Context): Boolean =
    context.checkSelfPermission(PERMISSION_GET_APP_OPS_STATS) == PackageManager.PERMISSION_GRANTED

/**
 * "使用情况访问"有没有打开。
 *
 * 用户在系统设置里打开它以后，`checkSelfPermission` 仍然返回"未授予"（在真实手机上看到的），
 * 所以要看 AppOps 的模式。模式是"默认"时才退回去看权限本身。
 */
internal fun usageAccessGranted(context: Context): Boolean {
    val appOps = context.getSystemService(AppOpsManager::class.java)
    return when (appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)) {
        AppOpsManager.MODE_ALLOWED -> true
        AppOpsManager.MODE_DEFAULT -> context.checkSelfPermission(PERMISSION_PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        else -> false
    }
}
