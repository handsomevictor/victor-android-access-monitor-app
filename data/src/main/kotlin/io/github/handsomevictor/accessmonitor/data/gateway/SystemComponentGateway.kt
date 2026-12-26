package io.github.handsomevictor.accessmonitor.data.gateway

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.Reading

/**
 * 真实实现: 用 `PackageManager` 读一个 App 声明的服务和开机自启接收器。只读。
 *
 * 一次只读一个 App: 一次读全部 App 的组件会超过系统一次调用能传的数据量（见 docs/DATA_SOURCES.md 的 S1）。
 */
class SystemComponentGateway(context: Context) : ComponentGateway {

    private val pm: PackageManager = context.applicationContext.packageManager

    override fun components(packageName: String): Reading<AppComponents> = readSafely {
        // 被停用的组件也要列出来: 这里看的是"它声明了什么"。
        val flags = (PackageManager.GET_SERVICES or PackageManager.MATCH_DISABLED_COMPONENTS).toLong()
        val info = pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags))
        val services = info.services.orEmpty().map { it.name }.distinct().sorted()
        val resolve = PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DISABLED_COMPONENTS.toLong())
        val receivers = BOOT_ACTIONS.flatMap { action ->
            pm.queryBroadcastReceivers(Intent(action).setPackage(packageName), resolve).mapNotNull { it.activityInfo?.name }
        }
        AppComponents(services = services, bootReceivers = receivers.distinct().sorted())
    }

    private companion object {
        /** 开机完成，和"开机完成但还没解锁"（设了直接启动的 App 收后一个）。 */
        val BOOT_ACTIONS = listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED)
    }
}
