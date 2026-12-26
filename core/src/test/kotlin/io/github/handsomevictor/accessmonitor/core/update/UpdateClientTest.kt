package io.github.handsomevictor.accessmonitor.core.update

import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 用假的 HTTP 层测更新器的每一条失败分支（docs/RELEASE.md 的"测试"）。 */
class UpdateClientTest {

    private val latest = UpdateSource.LATEST_RELEASE_URL
    private val apkUrl = "https://api.github.com/repos/example/example/releases/assets/1"
    private val sumUrl = "https://api.github.com/repos/example/example/releases/assets/2"
    private val storage = "https://release-assets.githubusercontent.com/file?sig=abc"
    private val apkBytes = ByteArray(200_000) { (it * 31).toByte() }
    private val apkSum = Checksum.sha256Hex(apkBytes)

    private val json = """
        {"tag_name":"v0.3.2","body":"- fixed","assets":[
          {"name":"app-0.3.2.apk","url":"$apkUrl","size":${apkBytes.size}},
          {"name":"app-0.3.2.apk.sha256","url":"$sumUrl","size":80}]}
    """.trimIndent()

    private val release = Release(
        AppVersion(0, 3, 2),
        "- fixed",
        ReleaseAsset("app-0.3.2.apk", apkUrl, apkBytes.size.toLong()),
        ReleaseAsset("app-0.3.2.apk.sha256", sumUrl, 80),
    )

    private fun client(http: FakeHttp) = UpdateClient(http)

    /** 请求头里和凭证有关的名字。更新器一个都不该发。 */
    private val credentialHeaders = setOf("authorization", "proxy-authorization", "cookie")

    private fun assertNoCredentials(http: FakeHttp) {
        for (request in http.requests) {
            val sent = request.headers.keys.filter { it.lowercase() in credentialHeaders }
            assertTrue(sent.isEmpty(), "${request.url} 带了 $sent")
        }
    }

    private fun <T> failure(outcome: Outcome<T>): UpdateFailure {
        assertTrue(outcome is Outcome.Failed, "应该失败: $outcome")
        return (outcome as Outcome.Failed).failure
    }

    /** 一套正常的假服务器: 发布信息、校验文件、安装包（接口先跳到存文件的主机）。 */
    private fun server(): FakeHttp = FakeHttp()
        .reply(latest, 200, json)
        .reply(sumUrl, 200, "$apkSum  app-0.3.2.apk\n")
        .redirect(apkUrl, storage)
        .reply(storage, FakeHttp.Reply(200, bytes = apkBytes))

    // ---- 检查更新 ----

    @Test
    fun `检查更新只请求最新发布这一个地址`() {
        val http = server()
        assertEquals(Outcome.Ok(release), client(http).latestRelease())
        assertEquals(listOf(latest), http.requests.map { it.url })
        assertEquals(1, http.closed)
    }

    @Test
    fun `请求里没有 Authorization 头，只有三个固定的请求头`() {
        val http = server()
        val _ = client(http).latestRelease()
        val headers = http.requests.single().headers
        assertFalse(headers.keys.any { it.equals("Authorization", ignoreCase = true) })
        assertEquals(setOf("Accept", "User-Agent", "X-GitHub-Api-Version"), headers.keys)
        assertEquals(UpdateClient.ACCEPT_JSON, headers["Accept"])
        assertEquals(UpdateClient.USER_AGENT, headers["User-Agent"])
    }

    @Test
    fun `连不上算没有网络`() {
        val errors = listOf(IOException("超时"), java.net.UnknownHostException("x"), SecurityException("没有联网权限"))
        for (error in errors) {
            assertEquals(UpdateFailure.NO_NETWORK, failure(client(FakeHttp().fail(latest, error)).latestRelease()))
        }
    }

    @Test
    fun `GitHub 说找不到时算没有发布`() {
        assertEquals(UpdateFailure.NO_RELEASE, failure(client(FakeHttp().reply(latest, 404)).latestRelease()))
    }

    @Test
    fun `GitHub 拒绝请求时照实说`() {
        for (status in listOf(401, 403)) {
            assertEquals(UpdateFailure.REFUSED, failure(client(FakeHttp().reply(latest, status)).latestRelease()), "$status")
        }
        // 403 带着还有剩余次数的限流头，也是拒绝，不是限流。
        val http = FakeHttp().reply(latest, 403, headers = mapOf("X-RateLimit-Remaining" to "12"))
        assertEquals(UpdateFailure.REFUSED, failure(client(http).latestRelease()))
    }

    @Test
    fun `被限流时照实说`() {
        val http = FakeHttp().reply(latest, 403, headers = mapOf("X-RateLimit-Remaining" to "0"))
        assertEquals(UpdateFailure.RATE_LIMITED, failure(client(http).latestRelease()))
        assertEquals(UpdateFailure.RATE_LIMITED, failure(client(FakeHttp().reply(latest, 429)).latestRelease()))
    }

    @Test
    fun `服务器出错、内容读不懂，各有各的原因`() {
        assertEquals(UpdateFailure.SERVER_ERROR, failure(client(FakeHttp().reply(latest, 503)).latestRelease()))
        assertEquals(UpdateFailure.BAD_RESPONSE, failure(client(FakeHttp().reply(latest, 200, "<html>")).latestRelease()))
        assertEquals(UpdateFailure.BAD_RESPONSE, failure(client(FakeHttp().reply(latest, 200, "{}")).latestRelease()))
    }

    @Test
    fun `发布信息太大就不读了`() {
        val huge = FakeHttp.Reply(200, bytes = ByteArray((UpdateClient.MAX_JSON_BYTES + 1).toInt()) { ' '.code.toByte() })
        assertEquals(UpdateFailure.BAD_RESPONSE, failure(client(FakeHttp().reply(latest, huge)).latestRelease()))
    }

    @Test
    fun `读到一半断了算没有网络`() {
        val broken = FakeHttp.Reply(200, bytes = json.toByteArray(), breakAfter = 10)
        val http = FakeHttp().reply(latest, broken)
        assertEquals(UpdateFailure.NO_NETWORK, failure(client(http).latestRelease()))
        assertEquals(1, http.closed)
    }

    @Test
    fun `检查更新被带到白名单之外就中止，那个地址一个请求都不发`() {
        val http = FakeHttp().redirect(latest, "https://evil.example/latest").reply("https://evil.example/latest", 200, json)
        assertEquals(UpdateFailure.HOST_NOT_ALLOWED, failure(client(http).latestRelease()))
        assertEquals(listOf(latest), http.requests.map { it.url })
    }

    @Test
    fun `跳转没给地址、降成 http、跳个没完，都中止`() {
        assertEquals(UpdateFailure.HOST_NOT_ALLOWED, failure(client(FakeHttp().redirect(latest, null)).latestRelease()))
        val http = FakeHttp().redirect(latest, "http://api.github.com/x")
        assertEquals(UpdateFailure.HOST_NOT_ALLOWED, failure(client(http).latestRelease()))
        assertEquals(1, http.requests.size)

        val loop = FakeHttp().redirect(latest, "https://api.github.com/loop").redirect("https://api.github.com/loop", latest)
        assertEquals(UpdateFailure.HOST_NOT_ALLOWED, failure(client(loop).latestRelease()))
        assertEquals(Redirects.MAX_HOPS + 1, loop.requests.size)
        assertEquals(loop.requests.size, loop.closed)
    }

    @Test
    fun `起点不在白名单里时一个请求都不发`() {
        val http = FakeHttp()
        val client = UpdateClient(http, latestUrl = "https://evil.example/latest")
        assertEquals(UpdateFailure.HOST_NOT_ALLOWED, failure(client.latestRelease()))
        assertTrue(http.requests.isEmpty())
    }

    // ---- 下载 ----

    @Test
    fun `下载安装包时跟着接口跳到存文件的主机，接口版本头只发给接口`() {
        val http = server()
        val sink = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        assertEquals(Outcome.Ok(Unit), client(http).download(release.apk, sink, { true }, { progress += it }))
        assertArrayEquals(apkBytes, sink.toByteArray())
        assertEquals(listOf(apkUrl, storage), http.requests.map { it.url })
        assertEquals(listOf(true, false), http.requests.map { "X-GitHub-Api-Version" in it.headers })
        assertEquals(listOf(UpdateClient.ACCEPT_BINARY, UpdateClient.ACCEPT_BINARY), http.requests.map { it.headers["Accept"] })
        assertNoCredentials(http)
        assertEquals(apkBytes.size.toLong(), progress.last())
        assertEquals(progress.sorted(), progress)
    }

    @Test
    fun `每一跳的请求头按那一跳的主机重新决定`() {
        val back = "https://api.github.com/back"
        val http = FakeHttp().redirect(apkUrl, storage).redirect(storage, back).reply(back, FakeHttp.Reply(200, bytes = apkBytes))
        assertEquals(Outcome.Ok(Unit), client(http).download(release.apk, ByteArrayOutputStream(), { true }, {}))
        assertEquals(listOf(true, false, true), http.requests.map { "X-GitHub-Api-Version" in it.headers })
        assertNoCredentials(http)
    }

    @Test
    fun `下载被带到白名单之外就中止`() {
        val http = FakeHttp().redirect(apkUrl, "https://evil.example/app.apk")
        val sink = ByteArrayOutputStream()
        assertEquals(UpdateFailure.HOST_NOT_ALLOWED, failure(client(http).download(release.apk, sink, { true }, {})))
        assertEquals(0, sink.size())
        assertEquals(listOf(apkUrl), http.requests.map { it.url })
    }

    @Test
    fun `文件比说好的大或者小都算失败`() {
        for (size in listOf(apkBytes.size - 1, apkBytes.size + 1, 0)) {
            val http = FakeHttp().reply(apkUrl, FakeHttp.Reply(200, bytes = ByteArray(size)))
            assertEquals(UpdateFailure.SIZE_MISMATCH, failure(client(http).download(release.apk, ByteArrayOutputStream(), { true }, {})), "$size")
        }
    }

    @Test
    fun `文件大得多时，写下来的不超过说好的大小`() {
        val http = FakeHttp().reply(apkUrl, FakeHttp.Reply(200, bytes = ByteArray(apkBytes.size * 4)))
        val sink = ByteArrayOutputStream()
        assertEquals(UpdateFailure.SIZE_MISMATCH, failure(client(http).download(release.apk, sink, { true }, {})))
        assertTrue(sink.size() <= apkBytes.size)
    }

    @Test
    fun `下载到一半断了算没有网络，写不进去算存储的问题`() {
        val broken = FakeHttp().reply(apkUrl, FakeHttp.Reply(200, bytes = apkBytes, breakAfter = 1000))
        assertEquals(UpdateFailure.NO_NETWORK, failure(client(broken).download(release.apk, ByteArrayOutputStream(), { true }, {})))

        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("满了")
        }
        assertEquals(UpdateFailure.STORAGE, failure(client(server()).download(release.apk, full, { true }, {})))
    }

    @Test
    fun `用户取消就停`() {
        val http = server()
        val sink = ByteArrayOutputStream()
        var asked = 0
        val outcome = client(http).download(release.apk, sink, { asked++ < 1 }, {})
        assertEquals(UpdateFailure.CANCELLED, failure(outcome))
        assertTrue(sink.size() < apkBytes.size)
        assertEquals(http.requests.size, http.closed)
    }

    @Test
    fun `存文件的主机出的错不说成没有发布或者被拒绝`() {
        for (status in listOf(401, 403, 404, 429, 500)) {
            val http = FakeHttp().redirect(apkUrl, storage).reply(storage, status)
            assertEquals(UpdateFailure.SERVER_ERROR, failure(client(http).download(release.apk, ByteArrayOutputStream(), { true }, {})), "$status")
        }
    }

    @Test
    fun `校验文件读不懂或者太大都不认`() {
        assertEquals(Outcome.Ok(apkSum), client(server()).checksum(release.checksum))
        assertEquals(UpdateFailure.BAD_RESPONSE, failure(client(FakeHttp().reply(sumUrl, 200, "not a checksum")).checksum(release.checksum)))
        val big = "$apkSum  " + "x".repeat(2000)
        assertEquals(UpdateFailure.BAD_RESPONSE, failure(client(FakeHttp().reply(sumUrl, 200, big)).checksum(release.checksum)))
        assertEquals(UpdateFailure.NO_RELEASE, failure(client(FakeHttp().reply(sumUrl, 404)).checksum(release.checksum)))
    }

    // ---- 下载并校验 ----

    private val installed = ApkFacts("com.example.app", 301, setOf("ab".repeat(32)))
    private val goodFacts = ApkFacts("com.example.app", 302, setOf("ab".repeat(32)))

    private fun tempDir(): File = Files.createTempDirectory("update-test").toFile().also { it.deleteOnExit() }

    private fun downloader(http: FakeHttp, dir: File, facts: ApkFacts? = goodFacts) = UpdateDownloader(client(http), File(dir, "update")) { facts }

    @Test
    fun `全部校验通过才拿到文件`() {
        val dir = tempDir()
        val outcome = downloader(server(), dir).fetch(release, installed, { true }, {})
        val file = (outcome as Outcome.Ok).value
        assertEquals(File(File(dir, "update"), UpdateDownloader.FILE_NAME), file)
        assertArrayEquals(apkBytes, file.readBytes())
    }

    @Test
    fun `每一种校验没过，下载的文件都删掉`() {
        val cases: List<Pair<UpdateFailure, (File) -> UpdateDownloader>> = listOf(
            UpdateFailure.CHECKSUM_MISMATCH to { dir -> downloader(server().reply(sumUrl, 200, "0".repeat(64)), dir) },
            UpdateFailure.BAD_RESPONSE to { dir -> downloader(server().reply(sumUrl, 200, "garbage"), dir) },
            UpdateFailure.UNREADABLE_APK to { dir -> downloader(server(), dir, facts = null) },
            UpdateFailure.WRONG_PACKAGE to { dir -> downloader(server(), dir, goodFacts.copy(packageName = "com.example.other")) },
            UpdateFailure.NOT_NEWER to { dir -> downloader(server(), dir, goodFacts.copy(versionCode = 301)) },
            UpdateFailure.SIGNER_MISMATCH to { dir -> downloader(server(), dir, goodFacts.copy(signers = setOf("cd".repeat(32)))) },
            UpdateFailure.SIZE_MISMATCH to { dir -> downloader(server().reply(storage, FakeHttp.Reply(200, bytes = ByteArray(5))), dir) },
            UpdateFailure.HOST_NOT_ALLOWED to { dir -> downloader(server().redirect(apkUrl, "https://evil.example/x"), dir) },
            UpdateFailure.NO_NETWORK to { dir -> downloader(server().fail(storage, IOException("断了")), dir) },
        )
        for ((expected, make) in cases) {
            val dir = tempDir()
            assertEquals(expected, failure(make(dir).fetch(release, installed, { true }, {})), "$expected")
            assertTrue(File(dir, "update").listFiles().orEmpty().isEmpty(), "$expected 以后还留着文件")
        }
    }

    @Test
    fun `拿不到校验值就不下载安装包`() {
        val http = server().reply(sumUrl, 404)
        assertEquals(UpdateFailure.NO_RELEASE, failure(downloader(http, tempDir()).fetch(release, installed, { true }, {})))
        assertEquals(listOf(sumUrl), http.requests.map { it.url })
    }

    @Test
    fun `取消以后不留文件`() {
        val dir = tempDir()
        var asked = 0
        assertEquals(UpdateFailure.CANCELLED, failure(downloader(server(), dir).fetch(release, installed, { asked++ < 2 }, {})))
        assertTrue(File(dir, "update").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `开始下载前先清掉上次留下的文件，clear 清空目录`() {
        val dir = tempDir()
        val update = File(dir, "update").also { it.mkdirs() }
        File(update, "old.apk").writeText("旧的")
        val downloader = downloader(server(), dir)
        val _ = downloader.fetch(release, installed, { true }, {})
        assertEquals(listOf(UpdateDownloader.FILE_NAME), update.list().orEmpty().toList())
        downloader.clear()
        assertTrue(update.list().orEmpty().isEmpty())
    }

    @Test
    fun `PT-18 安装包被改动任意一个字节，校验都失败`() {
        PropTest.forAll(Arb.int(0 until apkBytes.size), Arb.int(1..255)) { at, flip ->
            val tampered = apkBytes.copyOf().also { it[at] = (it[at].toInt() xor flip).toByte() }
            val http = server().reply(storage, FakeHttp.Reply(200, bytes = tampered))
            val dir = tempDir()
            assertEquals(UpdateFailure.CHECKSUM_MISMATCH, failure(downloader(http, dir).fetch(release, installed, { true }, {})))
            assertTrue(File(dir, "update").listFiles().orEmpty().isEmpty())
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun `PT-42 不管怎么跳转，白名单之外的地址一个请求都不发，任何请求都不带凭证`() {
        val stops = listOf(
            "https://api.github.com/a",
            "https://github.com/b",
            "https://objects.githubusercontent.com/c",
            "https://release-assets.githubusercontent.com/d",
            "https://evil.example/e",
            "http://api.github.com/f",
            "https://api.github.com.evil.example/g",
        )
        PropTest.forAll(Arb.list(Arb.element(stops), 0..7), Arb.element(200, 404, 500)) { chain, last ->
            // 每个地址只能有一个去向，所以重复出现的地址只留第一次。
            val path = listOf(apkUrl) + chain.distinct()
            val http = FakeHttp()
            path.zipWithNext().forEach { (from, to) -> val _ = http.redirect(from, to) }
            val _ = http.reply(path.last(), FakeHttp.Reply(last, bytes = apkBytes))
            val outcome = client(http).download(release.apk, ByteArrayOutputStream(), { true }, {})

            for (request in http.requests) {
                assertTrue(HostAllowlist.isAllowed(request.url), "请求了白名单之外的地址: ${request.url}")
                assertEquals(HostAllowlist.isApiHost(request.url), "X-GitHub-Api-Version" in request.headers, request.url)
            }
            assertNoCredentials(http)
            assertEquals(http.requests.size, http.closed)
            val allFine = path.all { HostAllowlist.isAllowed(it) } && path.size <= Redirects.MAX_HOPS + 1
            assertEquals(allFine && last == 200, outcome is Outcome.Ok, "$path → $outcome")
        }
    }
}
