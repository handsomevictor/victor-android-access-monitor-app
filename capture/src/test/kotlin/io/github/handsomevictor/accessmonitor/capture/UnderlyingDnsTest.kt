package io.github.handsomevictor.accessmonitor.capture

import android.app.Application
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.util.ReflectionHelpers
import java.net.InetAddress

/** 跟着底下那张网的域名服务器: 从一张网的属性里选哪个、网换了和没了的时候怎么变、登记和注销。 */
@RunWith(AndroidJUnit4::class)
class UnderlyingDnsTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val wifi: Network = ShadowNetwork.newInstance(101)
    private val mobile: Network = ShadowNetwork.newInstance(102)

    private fun address(text: String): InetAddress = InetAddress.getByAddress(IpAddress.parse(text)!!.toByteArray())

    /** 一张网的属性: 它给的域名服务器（按顺序），有没有 IPv4、IPv6 的默认路由。 */
    private fun link(servers: List<String>, ipv4: Boolean, ipv6: Boolean): LinkProperties {
        val link = LinkProperties()
        link.interfaceName = "net0"
        link.setDnsServers(servers.map(::address))
        if (ipv4) link.addRoute(defaultRoute("0.0.0.0"))
        if (ipv6) link.addRoute(defaultRoute("::"))
        return link
    }

    /** 一条默认路由。系统没有公开建路由的办法，测试里直接调它的构造函数。 */
    private fun defaultRoute(any: String): RouteInfo = ReflectionHelpers.callConstructor(
        RouteInfo::class.java,
        ReflectionHelpers.ClassParameter.from(IpPrefix::class.java, IpPrefix(address(any), 0)),
        ReflectionHelpers.ClassParameter.from(InetAddress::class.java, null),
        ReflectionHelpers.ClassParameter.from(String::class.java, "net0"),
    )

    private fun callback(): ConnectivityManager.NetworkCallback = shadowOf(connectivity).networkCallbacks.single()

    // ---------------------------------------------------------------- 从一张网的属性里选

    @Test
    fun `有 IPv4 的网 - 用它给的第一个 IPv4 的服务器，带着这张网的编号`() {
        val picked = UnderlyingDns.upstreamOf(wifi, link(listOf("2001:db8::53", "192.0.2.1", "198.51.100.1"), ipv4 = true, ipv6 = true))
        assertEquals(DnsUpstream(address("192.0.2.1"), wifi.networkHandle), picked)
        assertFalse(wifi.networkHandle == mobile.networkHandle)
    }

    @Test
    fun `只有 IPv6 的网 - 用 IPv6 的服务器`() {
        val picked = UnderlyingDns.upstreamOf(mobile, link(listOf("2001:db8::53", "2001:db8::54"), ipv4 = false, ipv6 = true))
        assertEquals(DnsUpstream(address("2001:db8::53"), mobile.networkHandle), picked)
        // 服务器里混着一个 IPv4 的，但是这张网没有 IPv4: 还是用 IPv6 的。
        val mixed = UnderlyingDns.upstreamOf(mobile, link(listOf("192.0.2.1", "2001:db8::54"), ipv4 = false, ipv6 = true))
        assertEquals(address("2001:db8::54"), mixed?.address)
    }

    @Test
    fun `这张网一个域名服务器都没给 - 没有`() {
        assertNull(UnderlyingDns.upstreamOf(wifi, link(emptyList(), ipv4 = true, ipv6 = true)))
        assertNull(UnderlyingDns.upstreamOf(wifi, LinkProperties()))
    }

    @Test
    fun `看不出这张网有哪种地址族 - 也拿第一个服务器试`() {
        val picked = UnderlyingDns.upstreamOf(wifi, link(listOf("198.51.100.1", "2001:db8::53"), ipv4 = false, ipv6 = false))
        assertEquals(address("198.51.100.1"), picked?.address)
    }

    // ---------------------------------------------------------------- 跟着网变

    @Test
    fun `一开始用建 VPN 时看到的那张网 - 登记以后跟着系统报的变`() {
        val seed = DnsUpstream(address("192.0.2.1"), wifi.networkHandle)
        val dns = UnderlyingDns(seed)
        assertEquals(seed, dns.current())
        assertTrue(dns.watch(connectivity, handler))

        // Wi-Fi 换成移动网络: 系统报新的那张网和它的属性。
        callback().onAvailable(mobile)
        callback().onLinkPropertiesChanged(mobile, link(listOf("2001:db8::53", "198.51.100.1"), ipv4 = true, ipv6 = true))
        assertEquals(DnsUpstream(address("198.51.100.1"), mobile.networkHandle), dns.current())

        // 同一张网的域名服务器变了。
        callback().onLinkPropertiesChanged(mobile, link(listOf("203.0.113.1"), ipv4 = true, ipv6 = true))
        assertEquals(DnsUpstream(address("203.0.113.1"), mobile.networkHandle), dns.current())

        // 这张网给的服务器没了（还没配好）: 没有可以用的。
        callback().onLinkPropertiesChanged(mobile, link(emptyList(), ipv4 = true, ipv6 = true))
        assertNull(dns.current())
    }

    @Test
    fun `底下的网没了 - 没有服务器；又有了就接着用；别的网没了不算`() {
        val dns = UnderlyingDns(null)
        assertNull(dns.current())
        dns.watch(connectivity, handler)
        callback().onLinkPropertiesChanged(wifi, link(listOf("192.0.2.1"), ipv4 = true, ipv6 = false))
        assertEquals(DnsUpstream(address("192.0.2.1"), wifi.networkHandle), dns.current())

        // 已经换到移动网络以后，才报 Wi-Fi 没了: 现在用的不是它，不受影响。
        callback().onLinkPropertiesChanged(mobile, link(listOf("198.51.100.1"), ipv4 = true, ipv6 = true))
        callback().onLost(wifi)
        assertEquals(DnsUpstream(address("198.51.100.1"), mobile.networkHandle), dns.current())

        // 飞行模式: 现在用的这张也没了。
        callback().onLost(mobile)
        assertNull(dns.current())

        // 关掉飞行模式，Wi-Fi 回来了。
        callback().onLinkPropertiesChanged(wifi, link(listOf("192.0.2.1"), ipv4 = true, ipv6 = false))
        assertEquals(DnsUpstream(address("192.0.2.1"), wifi.networkHandle), dns.current())
    }

    // ---------------------------------------------------------------- 登记和注销

    @Test
    fun `登记的是 - 能上网、不是 VPN 的那张最合适的网`() {
        assertTrue(UnderlyingDns.REQUEST.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertTrue(UnderlyingDns.REQUEST.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        // 本应用自己在 VPN 里: 不排除 VPN 的话，跟到的会是抓包的 VPN 自己。
        assertFalse(UnderlyingDns.REQUEST.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
    }

    @Test
    fun `登记和注销 - 只登记一个，注销以后系统那边没有留下，之后报来的变化不再理；可以重复注销`() {
        val dns = UnderlyingDns(null)
        assertTrue(shadowOf(connectivity).networkCallbacks.isEmpty())
        assertTrue(dns.watch(connectivity, handler))
        // 已经登记着: 再来一次不会登记第二个。
        assertTrue(dns.watch(connectivity, handler))
        val registered = callback()

        registered.onLinkPropertiesChanged(wifi, link(listOf("192.0.2.1"), ipv4 = true, ipv6 = false))
        dns.unwatch()
        assertTrue(shadowOf(connectivity).networkCallbacks.isEmpty())
        // 注销以后，已经在路上的通知晚到了: 不再改。
        registered.onLinkPropertiesChanged(mobile, link(listOf("198.51.100.1"), ipv4 = true, ipv6 = true))
        registered.onLost(wifi)
        assertEquals(DnsUpstream(address("192.0.2.1"), wifi.networkHandle), dns.current())
        dns.unwatch()

        // 没登记过就注销也不出错。
        UnderlyingDns(null).unwatch()
    }
}
