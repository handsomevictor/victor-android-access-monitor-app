package io.github.handsomevictor.accessmonitor.data.gateway

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType

/**
 * S2 的真实实现: 谁开着特殊权限，谁是默认应用。只读，全部是公开接口，不需要额外授权。
 *
 * 每一种单独读。一种读不到不影响其他几种。
 */
class SystemSpecialAccessGateway(context: Context) : SpecialAccessGateway {

    private val context: Context = context.applicationContext
    private val pm: PackageManager = this.context.packageManager

    override fun read(apps: List<AppState>): Map<SpecialAccessType, Reading<Set<String>>> =
        SpecialAccessType.entries.associateWith { type -> readSafely { holders(type, apps) } }

    private fun holders(type: SpecialAccessType, apps: List<AppState>): Set<String> = when (type) {
        SpecialAccessType.ACCESSIBILITY ->
            context.service<AccessibilityManager>()
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .mapNotNullTo(LinkedHashSet()) { it.resolveInfo?.serviceInfo?.packageName }

        SpecialAccessType.NOTIFICATION_LISTENER ->
            Normalize.packagesOfComponents(Settings.Secure.getString(context.contentResolver, SETTING_NOTIFICATION_LISTENERS))

        SpecialAccessType.DEVICE_ADMIN ->
            context.service<DevicePolicyManager>().activeAdmins.orEmpty().mapTo(LinkedHashSet()) { it.packageName }

        SpecialAccessType.INPUT_METHOD ->
            context.service<InputMethodManager>().enabledInputMethodList.mapTo(LinkedHashSet()) { it.packageName }

        SpecialAccessType.OVERLAY -> byMode(apps, AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, "android.permission.SYSTEM_ALERT_WINDOW")
        SpecialAccessType.ALL_FILES -> byMode(apps, "android:manage_external_storage", "android.permission.MANAGE_EXTERNAL_STORAGE")
        SpecialAccessType.USAGE_ACCESS -> byMode(apps, AppOpsManager.OPSTR_GET_USAGE_STATS, PERMISSION_PACKAGE_USAGE_STATS)
        SpecialAccessType.INSTALL_UNKNOWN_APPS -> byMode(apps, "android:request_install_packages", "android.permission.REQUEST_INSTALL_PACKAGES")
        SpecialAccessType.WRITE_SETTINGS -> byMode(apps, AppOpsManager.OPSTR_WRITE_SETTINGS, "android.permission.WRITE_SETTINGS")

        SpecialAccessType.DEFAULT_SMS -> setOfNotNull(Telephony.Sms.getDefaultSmsPackage(context))
        SpecialAccessType.DEFAULT_DIALER -> setOfNotNull(context.service<TelecomManager>().defaultDialerPackage)

        // 和系统判断"谁能当默认浏览器"用的是同一个意图: 打开一个没有主机名的网址。
        SpecialAccessType.DEFAULT_BROWSER ->
            defaultHandler(Intent(Intent.ACTION_VIEW, Uri.fromParts("http", "", null)).addCategory(Intent.CATEGORY_BROWSABLE))

        SpecialAccessType.DEFAULT_HOME -> defaultHandler(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
    }

    /**
     * 悬浮窗这几种是用 AppOps 的模式表示的。只问申请了对应权限的 App: 没申请的不可能开着。
     *
     * 读别的 App 的模式不需要授权（探针 P5 在真实手机上验证过）。
     */
    private fun byMode(apps: List<AppState>, op: String, permission: String): Set<String> {
        val appOps = context.service<AppOpsManager>()
        val result = LinkedHashSet<String>()
        for (app in apps) {
            val requested = app.permissions[permission] ?: continue
            if (Normalize.modeEnabled(appOps.checkOpNoThrow(op, app.app.uid, app.packageName), requested.granted)) result.add(app.packageName)
        }
        return result
    }

    private fun defaultHandler(intent: Intent): Set<String> {
        val resolved = pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))?.activityInfo
        val candidates = pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            .mapNotNull { it.activityInfo }
            .map { it.packageName to it.name }
        return Normalize.defaultHandler(resolved?.let { it.packageName to it.name }, candidates)
    }

    private companion object {
        /** `Settings.Secure` 里的键名。SDK 里没有公开这个常量，但系统允许 App 读它。 */
        const val SETTING_NOTIFICATION_LISTENERS = "enabled_notification_listeners"
    }
}
