package io.github.handsomevictor.accessmonitor.data.update

import io.github.handsomevictor.accessmonitor.core.update.HostAllowlist
import io.github.handsomevictor.accessmonitor.core.update.HttpResponse
import io.github.handsomevictor.accessmonitor.core.update.HttpTransport
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import javax.net.ssl.HttpsURLConnection

/**
 * 本 App 自己发起连接的唯一出口: 用系统自带的 HTTPS 连接发一个 GET。只给应用内更新用（docs/RELEASE.md）。
 * 抓包时替别的 App 转发的连接不走这里: 那些连接是别的 App 自己要发的，由抓包模块的本机代理接出去。
 *
 * - 发出去之前先过白名单（`UpdateClient` 已经查过一遍，这里再查一遍: 以后有别的代码直接用这个类，也绕不过去）。
 * - 不自动跟跳转: 每一跳都交回 `UpdateClient`，由它重新查白名单。
 * - 有超时，不会一直挂着。不用缓存。
 * - 不写任何日志。
 */
class UrlConnectionTransport : HttpTransport {

    override fun get(url: String, headers: Map<String, String>): HttpResponse {
        val target = HostAllowlist.requireAllowed(url).toURL()
        // 白名单只放行 https，所以这里一定是 HTTPS 连接。不是的话当成连不上。
        val connection = target.openConnection() as? HttpsURLConnection ?: throw IOException("不是 HTTPS 连接")
        connection.instanceFollowRedirects = false
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.useCaches = false
        connection.requestMethod = "GET"
        for ((name, value) in headers) connection.setRequestProperty(name, value)
        val status = try {
            connection.responseCode
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
        return Response(connection, status)
    }

    private class Response(private val connection: HttpsURLConnection, override val status: Int) : HttpResponse {

        override fun header(name: String): String? = connection.getHeaderField(name)

        // 出错的响应（4xx、5xx）内容在另一个流里。调用方只在 200 时读内容，这里给一个空的就够了。
        override val body: InputStream by lazy {
            if (status >= HTTP_ERROR) ByteArrayInputStream(ByteArray(0)) else connection.inputStream
        }

        override fun close() {
            connection.disconnect()
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val HTTP_ERROR = 400
    }
}
