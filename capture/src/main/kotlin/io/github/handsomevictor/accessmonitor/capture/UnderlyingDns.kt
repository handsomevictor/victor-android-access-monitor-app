package io.github.handsomevictor.accessmonitor.capture

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import io.github.handsomevictor.accessmonitor.core.net.VirtualDns
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.concurrent.atomic.AtomicReference

/**
 * 跟着"底下那张网"的域名服务器: 抓包期间，发给虚拟域名服务器的查询往外接时用它（见 [VirtualDns]）。
 *
 * **底下那张网是哪张。** 能上网、不是 VPN 的网里，系统认为最合适的那一张（连着 Wi-Fi 时是 Wi-Fi，没有时是移动网络）。
 * 不能问系统"现在默认用的是哪张网": 本应用自己也在抓包的 VPN 里，问到的是 VPN 自己。
 *
 * **怎么跟。** 向系统登记一个回调，只有这张网换了、它的属性变了、没了的时候系统才来通知；
 * 这里把新的服务器放进一个原子引用，转发的线程每次要用时读一下。没有轮询，也没有定时器。
 * 抓包结束时注销。
 *
 * **登记之前。** 建 VPN 之前看到的那张网的服务器作为一开始的值（[seed]），这样 VPN 一建好就有服务器可用，
 * 不用等第一次通知。
 */
internal class UnderlyingDns(seed: DnsUpstream?) : DnsUpstreamSource {

    private val upstream = AtomicReference(seed)

    // 登记着的回调和登记用的系统服务。没登记是 null。两个一起在锁里改。
    private var registered: ConnectivityManager.NetworkCallback? = null
    private var registeredWith: ConnectivityManager? = null

    override fun current(): DnsUpstream? = upstream.get()

    /**
     * 开始跟。通知在 [handler] 的线程上来（只是换一下引用，不做别的）。已经在跟时什么都不做。
     * 返回登记上了没有: 系统不让登记时返回 false，这时一直用一开始的值（和不跟着变时一样），抓包照常进行。
     */
    fun watch(connectivity: ConnectivityManager, handler: Handler): Boolean {
        synchronized(this) {
            if (registered != null) return true
            val callback = Callback()
            registered = callback
            registeredWith = connectivity
            try {
                connectivity.registerBestMatchingNetworkCallback(REQUEST, callback, handler)
            } catch (_: RuntimeException) {
                // 读网络状态的权限没有了，或者本应用登记的回调太多了。
                registered = null
                registeredWith = null
                return false
            }
            return true
        }
    }

    /** 不再跟。可以重复调；没有在跟时什么都不做。之后晚到的通知不再理。 */
    fun unwatch() {
        val (callback, connectivity) = synchronized(this) {
            val callback = registered ?: return
            val connectivity = registeredWith ?: return
            registered = null
            registeredWith = null
            callback to connectivity
        }
        try {
            connectivity.unregisterNetworkCallback(callback)
        } catch (_: IllegalArgumentException) {
            // 系统那边已经没有这个回调了。
        }
    }

    private fun watching(callback: ConnectivityManager.NetworkCallback): Boolean = synchronized(this) { registered === callback }

    /**
     * 系统的通知。这张网刚成为最合适的那张时，系统紧接着就会把它的属性报过来，所以不用另外处理"有了一张新的网":
     * 那一刻去问它的属性，问到的可能还是旧的。
     */
    private inner class Callback : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (watching(this)) upstream.set(upstreamOf(network, linkProperties))
        }

        override fun onLost(network: Network) {
            if (!watching(this)) return
            // 只有现在用的这张网没了才清掉: 换网的时候，旧的那张可能晚一点才报"没了"，那时已经在用新的了。
            val handle = network.networkHandle
            upstream.updateAndGet { current -> if (current?.network == handle) null else current }
        }
    }

    companion object {
        /** 要跟的网: 能上网，不是 VPN。 */
        internal val REQUEST: NetworkRequest = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        /**
         * 从一张网的属性里选出往外接时用的域名服务器（规则见 [VirtualDns.pick]）。这张网没给服务器是 null。
         *
         * "这张网有没有某种地址族": 有那种地址族的默认路由，或者有那种地址族的地址（IPv6 的本地链路地址不算，
         * 每个网卡都有一个，不说明这张网通 IPv6）。
         */
        internal fun upstreamOf(network: Network, link: LinkProperties): DnsUpstream? {
            val picked = VirtualDns.pick(
                servers = link.dnsServers,
                ipv4Usable = hasFamily(link, ipv6 = false),
                ipv6Usable = hasFamily(link, ipv6 = true),
            ) { it is Inet6Address } ?: return null
            return DnsUpstream(picked, network.networkHandle)
        }

        private fun hasFamily(link: LinkProperties, ipv6: Boolean): Boolean {
            val routed = link.routes.any { route ->
                route.isDefaultRoute && (if (ipv6) route.destination.address is Inet6Address else route.destination.address is Inet4Address)
            }
            return routed || link.linkAddresses.any { each ->
                val address = each.address
                if (ipv6) address is Inet6Address && !address.isLinkLocalAddress else address is Inet4Address
            }
        }
    }
}
