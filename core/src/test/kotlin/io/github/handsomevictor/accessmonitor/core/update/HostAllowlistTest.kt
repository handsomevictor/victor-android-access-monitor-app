package io.github.handsomevictor.accessmonitor.core.update

import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.string
import io.kotest.property.arbitrary.pattern
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 检查 T-HOSTS 的单元测试部分: 网络层只允许白名单主机。 */
class HostAllowlistTest {

    @Test
    fun `白名单里的四个主机都允许`() {
        for (host in HostAllowlist.HOSTS) {
            assertTrue(HostAllowlist.isAllowed("https://$host/some/path?x=1"), host)
        }
        assertEquals(4, HostAllowlist.HOSTS.size)
    }

    @Test
    fun `允许的地址原样解析后返回`() {
        val uri = HostAllowlist.requireAllowed("https://api.github.com/repos/example/example/releases/latest?x=1")
        assertEquals("api.github.com", uri.host)
        assertEquals("/repos/example/example/releases/latest", uri.path)
        assertEquals("x=1", uri.query)
    }

    @Test
    fun `白名单外的主机抛异常`() {
        assertThrows(HostNotAllowedException::class.java) {
            HostAllowlist.requireAllowed("https://example.com/")
        }
    }

    @Test
    fun `看起来像白名单主机的地址都不允许`() {
        val tricks = listOf(
            "https://api.github.com.evil.example/", // 白名单主机只是前缀
            "https://evil.example/api.github.com", // 白名单主机在路径里
            "https://api.github.com@evil.example/", // 白名单主机在用户信息里
            "https://evilgithub.com/", // 后缀相同
            "https://sub.github.com/", // 子域名不自动允许
            "http://github.com/", // 不是 https
            "https://github.com:8443/", // 非默认端口
            "ftp://github.com/",
            "github.com",
            "",
            "https://",
        )
        for (url in tricks) {
            assertFalse(HostAllowlist.isAllowed(url), url)
        }
    }

    @Test
    fun `主机名大小写不影响结果`() {
        assertTrue(HostAllowlist.isAllowed("https://API.GitHub.com/repos"))
        assertTrue(HostAllowlist.isAllowed("HTTPS://github.com/"))
    }

    @Test
    fun `接口主机只有 api github com 一个`() {
        assertTrue(HostAllowlist.isApiHost("https://api.github.com/repos/a/b/releases/latest"))
        assertTrue(HostAllowlist.isApiHost("https://API.GitHub.com/repos"))
        for (url in listOf(
            "https://objects.githubusercontent.com/file",
            "https://release-assets.githubusercontent.com/file",
            "https://github.com/a/b",
            "https://example.com/",
            "http://api.github.com/",
            "https://api.github.com.evil.example/",
            "https://api.github.com:8443/",
            "",
        )) {
            assertFalse(HostAllowlist.isApiHost(url), url)
        }
    }

    @Test
    fun `PT-22 任意字符串都不会让检查抛出白名单异常以外的东西`() {
        PropTest.forAll(Arb.string(0..200)) { s ->
            // 不允许的地址返回 false，绝不能因为奇怪的输入而崩溃。
            HostAllowlist.isAllowed(s)
        }
    }

    @Test
    fun `PT-23 随机生成的主机名只有在白名单里才允许`() {
        val hosts = Arb.pattern("[a-z]{1,10}(\\.[a-z]{1,10}){1,3}")
        PropTest.forAll(hosts) { host ->
            val allowed = HostAllowlist.isAllowed("https://$host/")
            assertEquals(host in HostAllowlist.HOSTS, allowed, host)
        }
    }

    @Test
    fun `PT-24 算作接口主机的地址一定是允许连接的地址`() {
        val hosts = Arb.element(HostAllowlist.HOSTS.toList() + listOf("example.com", "evil.example"))
        PropTest.forAll(hosts, Arb.int(0..3)) { host, n ->
            val url = "https://$host/" + "p/".repeat(n)
            if (HostAllowlist.isApiHost(url)) {
                assertTrue(HostAllowlist.isAllowed(url))
                assertEquals(HostAllowlist.API_HOST, host)
            }
        }
    }
}
