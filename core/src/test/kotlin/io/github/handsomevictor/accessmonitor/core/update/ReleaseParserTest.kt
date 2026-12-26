package io.github.handsomevictor.accessmonitor.core.update

import io.github.handsomevictor.accessmonitor.core.json.Json
import io.github.handsomevictor.accessmonitor.core.json.JsonValue
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.string
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** GitHub 发布信息的解析（docs/RELEASE.md 的"应用内更新"）。输入来自网络，一个字都不能信。 */
class ReleaseParserTest {

    private val base = "https://api.github.com/repos/example/example/releases/assets"

    private fun asset(name: String, url: String = "$base/1", size: Long = 3_000_000): JsonValue = JsonValue.Obj(
        mapOf(
            "name" to JsonValue.Str(name),
            "url" to JsonValue.Str(url),
            "size" to JsonValue.Num(size),
            // 浏览器用的下载地址。解析器不取它。
            "browser_download_url" to JsonValue.Str("https://evil.example/$name"),
        ),
    )

    private fun release(
        tag: String = "v0.3.1",
        body: JsonValue = JsonValue.Str("- 改了一处"),
        assets: List<JsonValue> = listOf(asset("app-0.3.1.apk", "$base/1"), asset("app-0.3.1.apk.sha256", "$base/2", 90)),
        extra: Map<String, JsonValue> = emptyMap(),
    ): String = Json.encode(
        JsonValue.Obj(
            mapOf(
                "tag_name" to JsonValue.Str(tag),
                "body" to body,
                "html_url" to JsonValue.Str("https://evil.example/release"),
                "assets" to JsonValue.Arr(assets),
            ) + extra,
        ),
    )

    private fun bad(json: String) {
        val parsed = ReleaseParser.parse(json)
        assertTrue(parsed is ParsedRelease.Bad, "应该不认: $parsed")
    }

    @Test
    fun `正常的发布能读出版本、说明和两个文件`() {
        val parsed = ReleaseParser.parse(release())
        val expected = Release(
            version = AppVersion(0, 3, 1),
            notes = "- 改了一处",
            apk = ReleaseAsset("app-0.3.1.apk", "$base/1", 3_000_000),
            checksum = ReleaseAsset("app-0.3.1.apk.sha256", "$base/2", 90),
        )
        assertEquals(ParsedRelease.Ok(expected), parsed)
    }

    @Test
    fun `没有发布说明也能读`() {
        for (body in listOf(JsonValue.Null, JsonValue.Str(""))) {
            val parsed = ReleaseParser.parse(release(body = body)) as ParsedRelease.Ok
            assertEquals("", parsed.release.notes)
        }
    }

    @Test
    fun `发布说明太长时截短`() {
        val parsed = ReleaseParser.parse(release(body = JsonValue.Str("x".repeat(ReleaseParser.MAX_NOTES_CHARS + 500)))) as ParsedRelease.Ok
        assertEquals(ReleaseParser.MAX_NOTES_CHARS, parsed.release.notes.length)
    }

    @Test
    fun `多出来的不相干文件不影响`() {
        val assets = listOf(
            asset("notes.txt", "$base/9", 10),
            asset("app-0.3.1.apk", "$base/1"),
            asset("app-0.3.1.apk.sha256", "$base/2", 90),
        )
        assertTrue(ReleaseParser.parse(release(assets = assets)) is ParsedRelease.Ok)
    }

    @Test
    fun `草稿和预发布不认`() {
        bad(release(extra = mapOf("draft" to JsonValue.Bool(true))))
        bad(release(extra = mapOf("prerelease" to JsonValue.Bool(true))))
    }

    @Test
    fun `tag 不是 v 加版本号的不认`() {
        for (tag in listOf("0.3.1", "m4", "v0.3", "v0.3.1-beta", "V0.3.1", "v0.3.1 ", "", "v0.100.0")) {
            bad(release(tag = tag))
        }
    }

    @Test
    fun `下载地址不在 api github com 上的不认`() {
        val urls = listOf(
            "https://evil.example/app.apk",
            "https://github.com/example/example/releases/download/v0.3.1/app.apk", // 白名单里的主机，但不是接口
            "https://objects.githubusercontent.com/x",
            "http://api.github.com/repos/example/example/releases/assets/1",
            "https://api.github.com.evil.example/repos/x",
            "https://api.github.com:8443/repos/x",
            // 地址里带用户信息。拆开写，免得提交前的隐私检查把它当成邮箱地址。
            "https://user" + "@" + "api.github.com/repos/x",
            "not a url",
            "",
        )
        for (url in urls) {
            bad(release(assets = listOf(asset("app.apk", url), asset("app.apk.sha256", "$base/2", 90))))
            bad(release(assets = listOf(asset("app.apk", "$base/1"), asset("app.apk.sha256", url, 90))))
        }
    }

    @Test
    fun `不相干的文件地址不对，整个发布也不认`() {
        val assets = listOf(
            asset("app.apk", "$base/1"),
            asset("app.apk.sha256", "$base/2", 90),
            asset("notes.txt", "https://evil.example/notes.txt", 10),
        )
        bad(release(assets = assets))
    }

    @Test
    fun `APK 不是正好一个的不认`() {
        bad(release(assets = emptyList()))
        bad(release(assets = listOf(asset("app.apk.sha256", "$base/2", 90))))
        val two = listOf(asset("a.apk", "$base/1"), asset("b.apk", "$base/3"), asset("a.apk.sha256", "$base/2", 90))
        bad(release(assets = two))
    }

    @Test
    fun `没有配对的校验文件的不认`() {
        bad(release(assets = listOf(asset("app.apk", "$base/1"))))
        bad(release(assets = listOf(asset("app.apk", "$base/1"), asset("other.apk.sha256", "$base/2", 90))))
        bad(release(assets = listOf(asset("app.apk", "$base/1"), asset("app.sha256", "$base/2", 90))))
    }

    @Test
    fun `文件太大或者大小不对的不认`() {
        val tooBig = ReleaseParser.MAX_APK_BYTES + 1
        bad(release(assets = listOf(asset("app.apk", "$base/1", tooBig), asset("app.apk.sha256", "$base/2", 90))))
        val bigSum = ReleaseParser.MAX_CHECKSUM_BYTES + 1
        bad(release(assets = listOf(asset("app.apk", "$base/1"), asset("app.apk.sha256", "$base/2", bigSum))))
        for (size in listOf(0L, -1L)) {
            bad(release(assets = listOf(asset("app.apk", "$base/1", size), asset("app.apk.sha256", "$base/2", 90))))
        }
    }

    @Test
    fun `文件名里有路径或者怪字符的不认`() {
        for (name in listOf("../app.apk", "a/b.apk", "a\\b.apk", ".hidden.apk", "app .apk", "应用.apk", "a".repeat(200) + ".apk")) {
            bad(release(assets = listOf(asset(name, "$base/1"), asset("$name.sha256", "$base/2", 90))))
        }
    }

    @Test
    fun `重名的文件不认`() {
        val assets = listOf(asset("app.apk", "$base/1"), asset("app.apk.sha256", "$base/2", 90), asset("app.apk.sha256", "$base/3", 90))
        bad(release(assets = assets))
    }

    @Test
    fun `形状不对的 JSON 不认`() {
        val cases = listOf(
            "",
            "[]",
            "null",
            "{}",
            """{"tag_name":"v0.3.1"}""",
            """{"tag_name":7,"assets":[]}""",
            """{"tag_name":"v0.3.1","assets":{}}""",
            """{"tag_name":"v0.3.1","assets":["x"]}""",
            """{"tag_name":"v0.3.1","body":5,"assets":[]}""",
            """{"tag_name":"v0.3.1","assets":[{"name":"a.apk","url":"$base/1","size":"big"}]}""",
            """{"tag_name":"v0.3.1","assets":[{"name":"a.apk","url":"$base/1","size":1.5}]}""",
            "{\"tag_name\":\"v0.3.1\",\"assets\":[",
        )
        for (case in cases) bad(case)
    }

    @Test
    fun `PT-36 任意文本都只返回结果，不抛异常`() {
        PropTest.forAll(Arb.string(0..300)) { text ->
            val parsed = ReleaseParser.parse(text)
            assertTrue(parsed is ParsedRelease.Ok || parsed is ParsedRelease.Bad)
        }
    }

    @Test
    fun `PT-36 把合法的发布信息随便改坏，也只返回结果`() {
        val good = release()
        PropTest.forAll(Arb.int(0 until good.length), Arb.string(0..3)) { at, junk ->
            val broken = good.substring(0, at) + junk + good.substring(minOf(good.length, at + 1))
            val parsed = ReleaseParser.parse(broken)
            if (parsed is ParsedRelease.Ok) {
                // 改坏以后还能读出来的，下载地址一定还在 api.github.com 上。
                assertTrue(HostAllowlist.mayCarryToken(parsed.release.apk.apiUrl))
                assertTrue(HostAllowlist.mayCarryToken(parsed.release.checksum.apiUrl))
            }
        }
    }

    @Test
    fun `PT-37 生成的发布信息写出去再读回来一样`() {
        PropTest.forAll(Arb.int(0..50), Arb.int(0..99), Arb.long(1..ReleaseParser.MAX_APK_BYTES)) { major, patch, size ->
            val version = AppVersion(major, patch, 99 - patch)
            val name = "access-monitor-$version.apk"
            val assets = listOf(asset(name, "$base/$size", size), asset("$name.sha256", "$base/2", 90))
            val parsed = ReleaseParser.parse(release(tag = "v$version", assets = assets)) as ParsedRelease.Ok
            assertEquals(version, parsed.release.version)
            assertEquals(ReleaseAsset(name, "$base/$size", size), parsed.release.apk)
            assertEquals("$name.sha256", parsed.release.checksum.name)
        }
    }

    @Test
    fun `PT-38 只有比现在装的新才算有更新`() {
        val part = Arb.int(0..99)
        PropTest.forAll(part, part, part) { a, b, c ->
            val installed = AppVersion(0, a, b)
            val latest = AppVersion(0, c, b)
            val release = (ReleaseParser.parse(release(tag = "v$latest")) as ParsedRelease.Ok).release
            val check = UpdateCheck.of(installed, release)
            if (latest.versionCode > installed.versionCode) {
                assertEquals(UpdateCheck.Available(release), check)
            } else {
                assertEquals(UpdateCheck.UpToDate(latest), check)
            }
        }
    }
}
