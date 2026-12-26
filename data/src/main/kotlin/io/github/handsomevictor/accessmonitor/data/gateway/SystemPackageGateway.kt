package io.github.handsomevictor.accessmonitor.data.gateway

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.update.Checksum

/**
 * S1 的真实实现: 用 `PackageManager` 读已装的 App。只读。
 *
 * 需要清单里声明 `QUERY_ALL_PACKAGES`（普通权限）。没有它时系统不报错，只返回一小部分 App。
 */
class SystemPackageGateway(context: Context) : PackageGateway {

    private val pm: PackageManager = context.applicationContext.packageManager

    /** 权限名 → 保护级别。查一次要一次系统调用，所以记下来；发现有 App 新装或更新时清掉重查。 */
    private val protections = HashMap<String, Protection>()

    @Synchronized
    override fun installedApps(known: Map<String, AppRecord>): Reading<List<AppState>> = readSafely {
        val flags = PackageManager.PackageInfoFlags.of((PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES).toLong())
        val packages = pm.getInstalledPackages(flags)
        if (packages.any { !unchanged(it, known[it.packageName]) }) protections.clear()
        val launchable = launchablePackages()
        packages.mapNotNull { info -> toState(info, known[info.packageName], launchable) }
    }

    private fun unchanged(info: PackageInfo, known: AppRecord?): Boolean =
        known != null && known.lastUpdate == info.lastUpdateTime && known.versionCode == info.longVersionCode

    /** 有桌面图标的包名。一次系统调用拿到全部。 */
    private fun launchablePackages(): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            .mapNotNullTo(HashSet()) { it.activityInfo?.packageName }
    }

    private fun toState(info: PackageInfo, known: AppRecord?, launchable: Set<String>): AppState? {
        val app = info.applicationInfo ?: return null
        val reuse = unchanged(info, known)
        val record = AppRecord(
            packageName = info.packageName,
            uid = app.uid,
            label = if (reuse) known!!.label else app.loadLabel(pm).toString(),
            versionCode = info.longVersionCode,
            versionName = info.versionName,
            isSystem = app.flags and ApplicationInfo.FLAG_SYSTEM != 0,
            hasLauncher = info.packageName in launchable,
            installer = if (reuse) known!!.installer else installerOf(info.packageName),
            signingSha256 = signers(info),
            targetSdk = app.targetSdkVersion,
            firstInstall = info.firstInstallTime,
            lastUpdate = info.lastUpdateTime,
            sharedUserId = sharedUserIdOf(info),
            persistent = app.flags and ApplicationInfo.FLAG_PERSISTENT != 0,
        )
        return AppState(record, permissions(info))
    }

    private fun installerOf(packageName: String): String? = try {
        pm.getInstallSourceInfo(packageName).installingPackageName
    } catch (_: PackageManager.NameNotFoundException) {
        // 列出来之后、问到它之前被卸载了。
        null
    }

    @Suppress("DEPRECATION") // 共用 UID 已经不推荐新 App 使用，但旧的系统组件还在用，规则 R18 要看它。
    private fun sharedUserIdOf(info: PackageInfo): String? = info.sharedUserId

    /**
     * 签名者的摘要。
     *
     * 只有一个签名者时，带上密钥轮换的历史（以前用过的签名者）。
     * 这样正常的密钥轮换前后有共同的签名者，规则 R04 不会把它当成"换了签名"。
     * 没读到时返回空集合。
     */
    private fun signers(info: PackageInfo): Set<String> {
        val signing = info.signingInfo ?: return emptySet()
        val certificates = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        return certificates.orEmpty().mapTo(LinkedHashSet()) { Checksum.sha256Hex(it.toByteArray()) }
    }

    private fun permissions(info: PackageInfo): Map<String, PermissionState> {
        val names = info.requestedPermissions ?: return emptyMap()
        val flags = info.requestedPermissionsFlags
        val result = LinkedHashMap<String, PermissionState>(names.size * 2)
        for (i in names.indices) {
            val granted = flags != null && i < flags.size && flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
            result[names[i]] = PermissionState(granted, protectionOf(names[i]))
        }
        return result
    }

    private fun protectionOf(permission: String): Protection = protections.getOrPut(permission) {
        try {
            when (pm.getPermissionInfo(permission, 0).protection) {
                PermissionInfo.PROTECTION_NORMAL -> Protection.NORMAL
                PermissionInfo.PROTECTION_DANGEROUS -> Protection.DANGEROUS
                PermissionInfo.PROTECTION_SIGNATURE -> Protection.SIGNATURE
                else -> Protection.OTHER
            }
        } catch (_: PackageManager.NameNotFoundException) {
            // App 申请了一个系统里没人定义的权限。
            Protection.OTHER
        }
    }
}

/**
 * 调一次系统接口。出错时返回"读不到"和原因，不把异常抛给调用方。
 *
 * 原因里只放异常的类名: 报错的文字里可能带包名等信息，不往外传。
 */
internal inline fun <T> readSafely(block: () -> T): Reading<T> = try {
    Reading.Ok(block())
} catch (e: SecurityException) {
    Reading.Unavailable(Reading.Reason.NOT_GRANTED, e.javaClass.simpleName)
} catch (e: UnsupportedOperationException) {
    Reading.Unavailable(Reading.Reason.UNSUPPORTED, e.javaClass.simpleName)
} catch (e: Exception) {
    // 系统接口还会抛不属于 RuntimeException 的异常（比如 RemoteException），一样当成"读不到"。
    Reading.Unavailable(Reading.Reason.FAILED, e.javaClass.simpleName)
}

/** 取一个系统服务。这台设备没有这个服务时（比如没有电话功能），按"不支持"处理。 */
internal inline fun <reified T : Any> Context.service(): T =
    getSystemService(T::class.java) ?: throw UnsupportedOperationException(T::class.java.simpleName)
