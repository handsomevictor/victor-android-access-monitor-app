package io.github.handsomevictor.accessmonitor.capture

import android.content.pm.PackageManager
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope

/**
 * 按抓包的范围告诉 VPN 哪些应用的流量进来、哪些不进来。
 *
 * 系统的两份名单只能用一份: 建 VPN 时"允许名单"和"排除名单"都填了会直接报错。所以一种范围只调其中一个:
 * - 全部应用: 两个都不调。
 * - 只抓选中的: 只调 [Sink.allow]。本应用自己也加进去。
 * - 全部应用、除了指定的: 只调 [Sink.disallow]。本应用自己不排除，就算它在名单里。
 *
 * 本应用自己必须留在 VPN 里: 通往 VPN 网卡的路由是按 UID 范围写的，代理的套接字属于本应用；
 * 本应用不在范围里的话，代理回给应用的包回不到 VPN 网卡。
 *
 * 名单里已经卸载的应用跳过。被排除的应用的流量不进 VPN 网卡，转发这一层根本看不到它们。
 */
internal object TunnelApps {

    /** VPN 的配置里收这两份名单的地方。包名对应的应用没装在手机上时两个都抛 [PackageManager.NameNotFoundException]。 */
    interface Sink {
        fun allow(packageName: String)
        fun disallow(packageName: String)
    }

    /**
     * 把 [scope] 写进 [sink]。[own] 是本应用自己的包名。
     *
     * 返回 [StartRefusal.NO_APP_TO_CAPTURE]: 只抓选中的应用，但选中的一个都没装在手机上，不该开始。别的情况返回 null。
     * 要排除的应用一个都没装在手机上不算问题: 那就是抓全部应用。
     */
    fun apply(scope: CaptureScope, own: String, sink: Sink): StartRefusal? {
        when (scope) {
            CaptureScope.All -> Unit
            is CaptureScope.Selected -> {
                var allowed = 0
                for (name in scope.packages) {
                    if (installed { sink.allow(name) }) allowed++
                }
                if (allowed == 0) return StartRefusal.NO_APP_TO_CAPTURE
                if (own !in scope.packages) sink.allow(own)
            }
            is CaptureScope.AllExcept -> for (name in scope.packages) {
                if (name != own) installed { sink.disallow(name) }
            }
        }
        return null
    }

    /** 做 [add]。应用没装在手机上（选的时候还在、现在已经卸载了）返回 false。 */
    private inline fun installed(add: () -> Unit): Boolean = try {
        add()
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
