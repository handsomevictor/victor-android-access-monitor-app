package io.github.handsomevictor.accessmonitor.core.update

import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.string
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 更新器的三组规则: 状态码怎么归类、跳转怎么跟、安装包能不能装（docs/RELEASE.md）。 */
class UpdateRulesTest {

    // ---- 状态码 ----

    @Test
    fun `200 不是失败`() {
        assertNull(HttpStatus.failure(200, hasToken = false, rateLimitRemaining = null))
        assertNull(HttpStatus.failure(200, hasToken = true, rateLimitRemaining = 0))
    }

    @Test
    fun `没带 token 时 401 403 404 都提示要填 token`() {
        for (status in listOf(401, 403, 404)) {
            assertEquals(UpdateFailure.TOKEN_NEEDED, HttpStatus.failure(status, hasToken = false, rateLimitRemaining = 50))
        }
    }

    @Test
    fun `带了 token 时 401 403 404 都提示 token 不对`() {
        for (status in listOf(401, 403, 404)) {
            assertEquals(UpdateFailure.TOKEN_REJECTED, HttpStatus.failure(status, hasToken = true, rateLimitRemaining = 50))
        }
    }

    @Test
    fun `次数用完按限流提示，不说成 token 的问题`() {
        for (hasToken in listOf(true, false)) {
            assertEquals(UpdateFailure.RATE_LIMITED, HttpStatus.failure(403, hasToken, rateLimitRemaining = 0))
            assertEquals(UpdateFailure.RATE_LIMITED, HttpStatus.failure(429, hasToken, rateLimitRemaining = null))
        }
    }

    @Test
    fun `别的状态码都算服务器的错误`() {
        for (status in listOf(100, 201, 204, 304, 400, 410, 500, 502, 503, 999, 0, -1)) {
            assertEquals(UpdateFailure.SERVER_ERROR, HttpStatus.failure(status, hasToken = false, rateLimitRemaining = null), "$status")
        }
    }

    // ---- 跳转 ----

    private val api = "https://api.github.com/repos/example/example/releases/assets/1"

    @Test
    fun `跳到白名单里的主机可以`() {
        val next = Redirects.next(api, "https://release-assets.githubusercontent.com/file?sig=abc")
        assertEquals("https://release-assets.githubusercontent.com/file?sig=abc", next)
    }

    @Test
    fun `相对地址按当前地址补全`() {
        assertEquals("https://api.github.com/other", Redirects.next(api, "/other"))
    }

    @Test
    fun `跳到白名单之外、降成 http、没有地址，都中止`() {
        val targets = listOf(
            "https://evil.example/file",
            "http://release-assets.githubusercontent.com/file",
            "https://release-assets.githubusercontent.com.evil.example/file",
            "//evil.example/file",
            "https://release-assets.githubusercontent.com:8443/file",
            "ftp://github.com/file",
            "https://exa mple.com/",
            "",
            "   ",
            null,
        )
        for (target in targets) {
            assertThrows(HostNotAllowedException::class.java, { Redirects.next(api, target) }, "$target")
        }
    }

    @Test
    fun `只认这五种跳转状态码`() {
        assertEquals(listOf(301, 302, 303, 307, 308), (100..599).filter { Redirects.isRedirect(it) })
    }

    @Test
    fun `token 只发给 api github com`() {
        assertEquals("Bearer example", Redirects.authorization(api, "example"))
        for (url in listOf(
            "https://github.com/example/example",
            "https://objects.githubusercontent.com/file",
            "https://release-assets.githubusercontent.com/file",
            "https://evil.example/",
            "http://api.github.com/",
            "https://api.github.com.evil.example/",
        )) {
            assertNull(Redirects.authorization(url, "example"), url)
        }
    }

    @Test
    fun `没有 token 就不带`() {
        assertNull(Redirects.authorization(api, null))
        assertNull(Redirects.authorization(api, ""))
    }

    @Test
    fun `PT-39 任意的跳转地址，要么得到白名单里的地址，要么中止`() {
        val hosts = Arb.element(HostAllowlist.HOSTS.toList() + listOf("evil.example", "api.github.com.evil.example", "localhost"))
        val schemes = Arb.element("https", "http", "ftp", "HTTPS")
        PropTest.forAll(schemes, hosts, Arb.string(0..20)) { scheme, host, tail ->
            for (location in listOf("$scheme://$host/$tail", tail)) {
                val next = try {
                    Redirects.next(api, location)
                } catch (_: HostNotAllowedException) {
                    null
                }
                if (next != null) {
                    assertTrue(HostAllowlist.isAllowed(next), next)
                    // 跳转以后只有回到 api.github.com 才带 token。
                    assertEquals(HostAllowlist.mayCarryToken(next), Redirects.authorization(next, "example") != null)
                }
            }
        }
    }

    // ---- 安装包能不能装 ----

    private val pkg = "com.example.app"
    private val cert = setOf("ab".repeat(32))
    private val installed = ApkFacts(pkg, 301, cert)
    private val announced = AppVersion(0, 3, 2)
    private val good = ApkFacts(pkg, 302, cert)

    @Test
    fun `包名、版本、签名都对才能装`() {
        assertNull(UpdateVerifier.problem(good, installed, announced))
    }

    @Test
    fun `签名的大小写不影响`() {
        assertNull(UpdateVerifier.problem(good.copy(signers = setOf("AB".repeat(32))), installed, announced))
    }

    @Test
    fun `读不出来的安装包不能装`() {
        assertEquals(UpdateFailure.UNREADABLE_APK, UpdateVerifier.problem(null, installed, announced))
    }

    @Test
    fun `包名不对不能装`() {
        for (name in listOf("com.example.other", "$pkg.debug", pkg.uppercase(), "")) {
            assertEquals(UpdateFailure.WRONG_PACKAGE, UpdateVerifier.problem(good.copy(packageName = name), installed, announced))
        }
    }

    @Test
    fun `版本不比现在新不能装`() {
        for (code in listOf(301L, 300L, 0L, -5L)) {
            assertEquals(UpdateFailure.NOT_NEWER, UpdateVerifier.problem(good.copy(versionCode = code), installed, announced))
        }
    }

    @Test
    fun `版本和发布信息里写的不是同一个不能装`() {
        assertEquals(UpdateFailure.NOT_NEWER, UpdateVerifier.problem(good.copy(versionCode = 303), installed, announced))
        assertEquals(UpdateFailure.NOT_NEWER, UpdateVerifier.problem(good, installed, AppVersion(0, 3, 3)))
    }

    @Test
    fun `签名证书不一样不能装`() {
        val other = setOf("cd".repeat(32))
        val candidates = listOf(other, emptySet(), cert + other)
        for (signers in candidates) {
            assertEquals(UpdateFailure.SIGNER_MISMATCH, UpdateVerifier.problem(good.copy(signers = signers), installed, announced))
        }
        // 现在装的读不到证书时也不放行。
        assertEquals(UpdateFailure.SIGNER_MISMATCH, UpdateVerifier.problem(good.copy(signers = emptySet()), installed.copy(signers = emptySet()), announced))
        // 现在装的有两张证书、新的只有其中一张，也不放行。
        assertEquals(UpdateFailure.SIGNER_MISMATCH, UpdateVerifier.problem(good, installed.copy(signers = cert + other), announced))
    }

    @Test
    fun `PT-40 能装的安装包一定同包名、同签名、更新、并且就是说好的版本`() {
        val names = Arb.element(pkg, "$pkg.debug", "com.example.other")
        val certs = Arb.element(cert, setOf("cd".repeat(32)), emptySet(), cert + "cd".repeat(32))
        val codes = Arb.long(295L..310L)
        PropTest.forAll(names, certs, codes) { name, signers, code ->
            val candidate = ApkFacts(name, code, signers)
            val problem = UpdateVerifier.problem(candidate, installed, announced)
            val fine = name == installed.packageName && signers == installed.signers &&
                code > installed.versionCode && code == announced.versionCode
            assertEquals(fine, problem == null, "$candidate → $problem")
        }
    }

    @Test
    fun `PT-41 任意的状态码都归到一种结果里，只有 200 算成功`() {
        PropTest.forAll(Arb.int(-10..700), Arb.boolean(), Arb.long(0L..5L).orNull()) { status, hasToken, remaining ->
            val failure = HttpStatus.failure(status, hasToken, remaining)
            assertEquals(status == 200, failure == null)
            if (hasToken) assertFalse(failure == UpdateFailure.TOKEN_NEEDED)
            if (!hasToken) assertFalse(failure == UpdateFailure.TOKEN_REJECTED)
        }
    }
}
