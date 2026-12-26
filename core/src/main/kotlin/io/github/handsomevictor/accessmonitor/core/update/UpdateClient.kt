package io.github.handsomevictor.accessmonitor.core.update

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** 更新用到的两个固定地址。 */
object UpdateSource {
    /** "最新发布"的接口。检查更新只请求这一个地址。 */
    const val LATEST_RELEASE_URL: String =
        "https://api.github.com/repos/handsomevictor/victor-android-access-monitor-app/releases/latest"

    /**
     * 正式版的包名。只有它有应用内更新: 调试版和性能基准用的版本包名带后缀、签名也不同，装不上正式版的安装包。
     */
    const val RELEASE_PACKAGE: String = "io.github.handsomevictor.accessmonitor"

    /** 发布页。App 自己不打开它: "在浏览器中打开发布页"把它交给浏览器。 */
    const val RELEASES_PAGE_URL: String = "https://github.com/handsomevictor/victor-android-access-monitor-app/releases/latest"
}

/** 一次 HTTP 响应。用完要关。 */
interface HttpResponse : Closeable {
    val status: Int

    /** 响应头，名字不分大小写。没有就是 null。 */
    fun header(name: String): String?
    val body: InputStream
}

/**
 * 最底下那一层: 发一个 GET 请求。真的实现在 `:data`（`UrlConnectionTransport`），测试用假的。
 *
 * 约定: **不自己跟跳转**（跳转由 [UpdateClient] 一跳一跳地查）；连不上抛 [IOException]。
 */
fun interface HttpTransport {
    fun get(url: String, headers: Map<String, String>): HttpResponse
}

/** 一步的结果: 成了，或者没成并带原因。 */
sealed interface Outcome<out T> {
    data class Ok<T>(val value: T) : Outcome<T>
    data class Failed(val failure: UpdateFailure) : Outcome<Nothing>
}

/**
 * 和 GitHub 说话的那一层（docs/RELEASE.md 的"应用内更新"）。所有函数都会阻塞，调用方放到后台线程上。
 *
 * 它保证的事:
 * - 每一个请求、每一跳跳转，发出去之前都过 [HostAllowlist]。白名单之外的地址一个字节都不发。
 * - token 只放在发给 `api.github.com` 的请求头里。每一跳重新决定带不带，跳到别的主机时不带。
 * - 读多少有上限: 发布信息、校验文件、安装包都不会无限读下去。
 * - 任何失败都变成一个 [UpdateFailure]，不往外抛异常。token 不出现在任何返回值和异常信息里。
 *
 * @param token 现在保存着的 token，没有就返回 null。每次操作只读一次。
 */
class UpdateClient(
    private val transport: HttpTransport,
    private val token: () -> String?,
    private val latestUrl: String = UpdateSource.LATEST_RELEASE_URL,
) {

    /** 问 GitHub 最新的发布是哪个。 */
    fun latestRelease(): Outcome<Release> = request(latestUrl, ACCEPT_JSON) { response ->
        val bytes = readCapped(response.body, MAX_JSON_BYTES) ?: return@request Outcome.Failed(UpdateFailure.BAD_RESPONSE)
        when (val parsed = ReleaseParser.parse(String(bytes, Charsets.UTF_8))) {
            is ParsedRelease.Ok -> Outcome.Ok(parsed.release)
            is ParsedRelease.Bad -> Outcome.Failed(UpdateFailure.BAD_RESPONSE)
        }
    }

    /** 下载 `.sha256` 文件，返回里面的校验值（十六进制小写）。 */
    fun checksum(asset: ReleaseAsset): Outcome<String> = request(asset.apiUrl, ACCEPT_BINARY) { response ->
        val bytes = readCapped(response.body, ReleaseParser.MAX_CHECKSUM_BYTES) ?: return@request Outcome.Failed(UpdateFailure.BAD_RESPONSE)
        val value = Checksum.parseSha256File(String(bytes, Charsets.US_ASCII))
        if (value == null) Outcome.Failed(UpdateFailure.BAD_RESPONSE) else Outcome.Ok(value)
    }

    /**
     * 把 [asset] 下载到 [sink]。大小必须正好是发布信息里写的 [ReleaseAsset.size]: 多一个字节、少一个字节都算失败。
     *
     * @param keepGoing 每读一块问一次，返回 false 就停（用户取消）。
     * @param onProgress 已经下载了多少字节。
     */
    fun download(asset: ReleaseAsset, sink: OutputStream, keepGoing: () -> Boolean, onProgress: (Long) -> Unit): Outcome<Unit> =
        request(asset.apiUrl, ACCEPT_BINARY) { response ->
            val buffer = ByteArray(BUFFER_SIZE)
            var total = 0L
            var read = response.body.read(buffer)
            while (read >= 0) {
                if (!keepGoing()) return@request Outcome.Failed(UpdateFailure.CANCELLED)
                total += read
                if (total > asset.size) return@request Outcome.Failed(UpdateFailure.SIZE_MISMATCH)
                try {
                    sink.write(buffer, 0, read)
                } catch (_: IOException) {
                    return@request Outcome.Failed(UpdateFailure.STORAGE)
                }
                onProgress(total)
                read = response.body.read(buffer)
            }
            if (total == asset.size) Outcome.Ok(Unit) else Outcome.Failed(UpdateFailure.SIZE_MISMATCH)
        }

    /**
     * 发请求，一跳一跳地跟跳转，拿到 200 以后交给 [onOk]。
     * 读响应体时断了（[IOException]）算连不上。
     */
    private fun <T> request(url: String, accept: String, onOk: (HttpResponse) -> Outcome<T>): Outcome<T> {
        val secret = token()?.takeIf { it.isNotEmpty() }
        var current = try {
            HostAllowlist.requireAllowed(url).toString()
        } catch (_: HostNotAllowedException) {
            return Outcome.Failed(UpdateFailure.HOST_NOT_ALLOWED)
        }
        // 第一次请求加上最多 MAX_HOPS 次跳转。
        repeat(Redirects.MAX_HOPS + 1) {
            val authorization = Redirects.authorization(current, secret)
            val response = try {
                transport.get(current, headers(current, accept, authorization))
            } catch (_: IOException) {
                return Outcome.Failed(UpdateFailure.NO_NETWORK)
            } catch (_: HostNotAllowedException) {
                return Outcome.Failed(UpdateFailure.HOST_NOT_ALLOWED)
            } catch (_: SecurityException) {
                // 没有联网权限时系统抛的是这个。
                return Outcome.Failed(UpdateFailure.NO_NETWORK)
            }
            response.use {
                val status = response.status
                if (Redirects.isRedirect(status)) {
                    current = try {
                        Redirects.next(current, response.header("Location"))
                    } catch (_: HostNotAllowedException) {
                        return Outcome.Failed(UpdateFailure.HOST_NOT_ALLOWED)
                    }
                    return@use
                }
                val failure = when {
                    // 存文件的主机不认 token，它出的错和 token 无关。
                    !HostAllowlist.mayCarryToken(current) -> if (status == HTTP_OK) null else UpdateFailure.SERVER_ERROR
                    else -> HttpStatus.failure(status, authorization != null, response.header("x-ratelimit-remaining")?.trim()?.toLongOrNull())
                }
                if (failure != null) return Outcome.Failed(failure)
                return try {
                    onOk(response)
                } catch (_: IOException) {
                    Outcome.Failed(UpdateFailure.NO_NETWORK)
                }
            }
        }
        // 跳了太多次。
        return Outcome.Failed(UpdateFailure.HOST_NOT_ALLOWED)
    }

    private fun headers(url: String, accept: String, authorization: String?): Map<String, String> = buildMap {
        put("Accept", accept)
        put("User-Agent", USER_AGENT)
        if (HostAllowlist.mayCarryToken(url)) put("X-GitHub-Api-Version", API_VERSION)
        if (authorization != null) put("Authorization", authorization)
    }

    /** 最多读 [max] 个字节。内容比这多就返回 null。 */
    private fun readCapped(input: InputStream, max: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        var read = input.read(buffer)
        while (read >= 0) {
            total += read
            if (total > max) return null
            out.write(buffer, 0, read)
            read = input.read(buffer)
        }
        return out.toByteArray()
    }

    companion object {
        /** 发布信息最多读这么多。正常只有几千字节。 */
        const val MAX_JSON_BYTES: Long = 2L * 1024 * 1024

        const val ACCEPT_JSON: String = "application/vnd.github+json"

        /** 告诉 GitHub 的接口"我要文件本身"。它会回一个跳转，指向存文件的主机。 */
        const val ACCEPT_BINARY: String = "application/octet-stream"
        const val USER_AGENT: String = "AccessMonitor"
        private const val API_VERSION = "2022-11-28"
        private const val HTTP_OK = 200
        private const val BUFFER_SIZE = 64 * 1024
    }
}
