package io.github.handsomevictor.accessmonitor.core.update

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/** 假的 HTTP 层: 按地址给出事先写好的响应，并记下每一次请求。 */
class FakeHttp : HttpTransport {

    data class Request(val url: String, val headers: Map<String, String>)

    class Reply(
        val status: Int,
        val headers: Map<String, String> = emptyMap(),
        val bytes: ByteArray = ByteArray(0),
        /** 读响应体读到一半时断开。 */
        val breakAfter: Int? = null,
    )

    val requests = mutableListOf<Request>()
    private val replies = mutableMapOf<String, Reply>()
    private val failures = mutableMapOf<String, Exception>()
    var closed = 0
        private set

    fun reply(url: String, status: Int, body: String = "", headers: Map<String, String> = emptyMap()): FakeHttp =
        reply(url, Reply(status, headers, body.toByteArray()))

    fun reply(url: String, reply: Reply): FakeHttp {
        replies[url] = reply
        return this
    }

    fun redirect(from: String, to: String?, status: Int = 302): FakeHttp =
        reply(from, Reply(status, if (to == null) emptyMap() else mapOf("Location" to to)))

    fun fail(url: String, error: Exception): FakeHttp {
        failures[url] = error
        return this
    }

    override fun get(url: String, headers: Map<String, String>): HttpResponse {
        requests += Request(url, headers)
        failures[url]?.let { throw it }
        val reply = replies[url] ?: throw IOException("没有这个地址的假响应")
        return object : HttpResponse {
            override val status = reply.status
            override fun header(name: String): String? = reply.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
            override val body: InputStream = if (reply.breakAfter == null) {
                ByteArrayInputStream(reply.bytes)
            } else {
                BrokenStream(reply.bytes, reply.breakAfter)
            }

            override fun close() {
                closed++
            }
        }
    }

    private class BrokenStream(private val bytes: ByteArray, private val breakAfter: Int) : InputStream() {
        private var pos = 0
        override fun read(): Int {
            if (pos >= breakAfter) throw IOException("连接断了")
            return if (pos < bytes.size) bytes[pos++].toInt() and 0xff else -1
        }
    }
}
