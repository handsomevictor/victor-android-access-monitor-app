package io.github.handsomevictor.accessmonitor.probe

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.UnknownHostException
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.CRC32
import javax.net.ssl.HttpsURLConnection

/**
 * VPN 探针里由探针 App 自己当客户端的测试（T1 到 T7）。只在探针自己的流量会进 VPN 的模式下运行。
 *
 * 每个测试有自己的时间上限。结果分两半: `detail` 是客户端这一头看到的，
 * `tcpOnTun`、`dnsOnTun` 是同一段时间里虚拟网卡和本机代理那一头看到的。两头对照，才分得清是哪一步没走通。
 *
 * 假目标（[fakeV4]、[fakeV6]）在文档示例网段里，由探针自己应答，不出这台设备。
 * 真正往外连的只有 [testHost] 一个主机。
 */
internal class VpnProbeTests(
    private val forwarder: VpnForwarder,
    private val fakeV4: InetAddress,
    private val fakeV6: InetAddress,
    private val testHost: String,
    private val testUrl: String,
) {

    private val pool: ExecutorService = Executors.newCachedThreadPool()

    fun runAll(): List<JSONObject> {
        val results = ArrayList<JSONObject>()
        results += timed("T1", "IPv4 回环: 连假目标的 7 端口，发一小段标记，等它原样回来", SMALL_TEST_MS) { tcpEcho(fakeV4, MARKER) }
        results += timed("T2", "IPv6 回环: 同上", SMALL_TEST_MS) { tcpEcho(fakeV6, MARKER) }
        results += timed("T3", "大一些的数据过回环: 核对长度和校验值，看会不会卡住", LARGE_TEST_MS) { largeTransfers() }
        results += timed("T4", "DNS: 解析测试主机，看查询有没有进虚拟网卡、归到哪个 UID", DNS_TEST_MS) { resolve() }
        results += timed("T5", "真实的 HTTPS 过回环: 对测试主机发一个 HEAD", HTTPS_TEST_MS) { https() }
        results += timed("T6", "UDP: 给假目标发一个数据报，探针往虚拟网卡写一个回包", SMALL_TEST_MS) { udpEcho() }
        results += timed("T7", "端口复用: 同一个源端口先连假目标的一个端口，关掉后马上再连它的另一个端口", REUSE_TEST_MS) { portReuse() }
        return results
    }

    /** 测试都跑完以后调: 收掉还卡着的测试线程。 */
    fun close() {
        pool.shutdownNow()
    }

    /** 探针自己的、没有 protect() 过的连接进不进虚拟网卡。探针被排除在 VPN 之外时用。 */
    fun ownUnprotectedConnect(): JSONObject = timed("own-unprotected", "探针自己没有 protect() 的连接进不进虚拟网卡", SMALL_TEST_MS) {
        val detail = JSONObject()
        Socket().use { socket ->
            try {
                socket.connect(InetSocketAddress(fakeV4, ECHO_PORT), OWN_CONNECT_MS)
                detail.put("connected", true)
            } catch (e: IOException) {
                detail.put("connected", false).put("error", e.javaClass.name)
            }
        }
        // 这个测试"通过"的意思只是它跑完了；结论看 tcpOnTun 里有没有这条连接。
        detail.put("ok", true)
    }

    // ---------------------------------------------------------------- T1、T2、T3

    /**
     * 连 [target] 的 [remotePort]，发 [payload]，等它原样回来。
     * [bindPort] 不是 [NO_BIND] 时先把本机端口绑到它上面（0 是让系统挑一个空着的），并允许这个端口马上再用。
     * 出错时 `errorStage` 写明是绑定、连接还是收发时出的，`errorName` 带系统错误码的名字。
     */
    private fun tcpEcho(target: InetAddress, payload: ByteArray, remotePort: Int = ECHO_PORT, bindPort: Int = NO_BIND): JSONObject {
        val detail = JSONObject().put("bytesSent", payload.size).put("connected", false)
        val began = SystemClock.elapsedRealtime()
        var ok = false
        var stage = "bind"
        Socket().use { socket ->
            try {
                if (bindPort != NO_BIND) {
                    // 前后两条连接都要设: 前一条关掉以后内核还把它留一段时间，两条都设了才能再绑到同一个端口上。
                    socket.reuseAddress = true
                    socket.bind(InetSocketAddress(bindPort))
                }
                stage = "connect"
                socket.connect(InetSocketAddress(target, remotePort), CONNECT_MS)
                stage = "exchange"
                detail.put("connected", true).put("connectMillis", SystemClock.elapsedRealtime() - began).put("localPort", socket.localPort)
                socket.soTimeout = READ_MS
                // 写和读分在两个线程: 数据大的时候只写不读，两头的缓冲会一起堵住。
                val writer = pool.submit(
                    Callable {
                        try {
                            socket.getOutputStream().write(payload)
                            socket.shutdownOutput()
                            ""
                        } catch (e: IOException) {
                            e.javaClass.name
                        }
                    },
                )
                val sent = CRC32().apply { update(payload) }.value
                val received = CRC32()
                val buf = ByteArray(READ_BUFFER)
                var total = 0
                val input = socket.getInputStream()
                while (total < payload.size) {
                    val n = input.read(buf)
                    if (n < 0) break
                    received.update(buf, 0, n)
                    total += n
                }
                ok = total == payload.size && received.value == sent
                detail.put("bytesReceived", total).put("contentMatches", ok)
                val writeError = writer.get(READ_MS.toLong(), TimeUnit.MILLISECONDS)
                if (writeError.isNotEmpty()) detail.put("writeError", writeError)
            } catch (e: IOException) {
                detail.put("error", "${e.javaClass.name}: ${e.message}").put("errorStage", stage).put("errorName", VpnForwarder.errorName(e))
            } catch (e: TimeoutException) {
                detail.put("error", "写的一头没有按时结束").put("errorStage", stage)
            }
        }
        return detail.put("ok", ok).put("millis", SystemClock.elapsedRealtime() - began)
    }

    private fun largeTransfers(): JSONObject {
        // 内容是固定种子的伪随机数: 每次一样，又不会因为内容重复而看不出错位。
        val payload = ByteArray(LARGE_BYTES).also { Random(LARGE_SEED).nextBytes(it) }
        val runs = ArrayList<JSONObject>()
        repeat(LARGE_RUNS_V4) { runs += tcpEcho(fakeV4, payload).put("ipv6", false) }
        runs += tcpEcho(fakeV6, payload).put("ipv6", true)
        val detail = JSONObject().put("bytesEach", LARGE_BYTES)
        detail.put("runs", runs.fold(JSONArray()) { array, run -> array.put(run) })
        return detail.put("ok", runs.all { it.optBoolean("ok", false) })
    }

    // ---------------------------------------------------------------- T4

    private fun resolve(): JSONObject {
        val detail = JSONObject()
        try {
            val addresses = InetAddress.getAllByName(testHost)
            detail.put("resolved", true)
                .put("ipv4Addresses", addresses.count { it.address.size == IPV4_BYTES })
                .put("ipv6Addresses", addresses.count { it.address.size != IPV4_BYTES })
        } catch (e: UnknownHostException) {
            detail.put("resolved", false).put("error", "${e.javaClass.name}: ${e.message}")
        }
        return detail.put("ok", detail.optBoolean("resolved", false))
    }

    // ---------------------------------------------------------------- T5

    private fun https(): JSONObject {
        val detail = JSONObject()
        var status = -1
        try {
            val connection = URI(testUrl).toURL().openConnection() as HttpsURLConnection
            try {
                connection.requestMethod = "HEAD"
                connection.connectTimeout = CONNECT_MS
                connection.readTimeout = READ_MS
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                // 不留着连接复用: 这条连接的字节数要在这个测试里数完。
                connection.setRequestProperty("Connection", "close")
                status = connection.responseCode
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            detail.put("error", "${e.javaClass.name}: ${e.message}")
            detail.put("unknownHost", e is UnknownHostException)
        }
        detail.put("statusCode", status)
        return detail.put("ok", status > 0)
    }

    // ---------------------------------------------------------------- T6

    private fun udpEcho(): JSONObject {
        val detail = JSONObject()
        var ok = false
        try {
            DatagramSocket().use { socket ->
                socket.soTimeout = READ_MS
                socket.connect(InetSocketAddress(fakeV4, ECHO_PORT))
                socket.send(DatagramPacket(MARKER, MARKER.size))
                val buf = ByteArray(READ_BUFFER)
                val reply = DatagramPacket(buf, buf.size)
                socket.receive(reply)
                ok = reply.length == MARKER.size && buf.copyOf(reply.length).contentEquals(MARKER)
                detail.put("bytesReceived", reply.length).put("contentMatches", ok)
            }
        } catch (e: IOException) {
            detail.put("error", "${e.javaClass.name}: ${e.message}")
        }
        return detail.put("ok", ok)
    }

    // ---------------------------------------------------------------- T7

    private fun portReuse(): JSONObject {
        // 第二条连接的 SYN 和第一条的收尾谁先谁后是碰运气的，所以每种地址多做几遍，各种先后才都碰得到。
        val runs = ArrayList<JSONObject>()
        repeat(REUSE_RUNS) { runs += reuseOnce(fakeV4).put("ipv6", false) }
        repeat(REUSE_RUNS) { runs += reuseOnce(fakeV6).put("ipv6", true) }
        val detail = JSONObject()
            .put("runsTotal", runs.size)
            .put("secondConnectionWorked", runs.count { it.optBoolean("ok", false) })
            .put("couldNotReusePort", runs.count { it.optString("outcome") == OUTCOME_COULD_NOT_REUSE })
            .put("couldNotReusePortAtFirst", runs.count { it.optBoolean("couldNotReusePortAtFirst", false) })
            // 第二条连接的 SYN 在虚拟网卡上不止一个: 头一个没有换来连接，内核重传了。
            .put("secondNeededSynRetransmit", runs.count { (it.optJSONArray("tableReturnedForSecond")?.length() ?: 0) > 1 })
            .put("secondSawConflict", runs.count { it.optJSONArray("tableReturnedForSecond")?.toString().orEmpty().contains("CONFLICT") })
        detail.put("runs", runs.fold(JSONArray()) { array, run -> array.put(run) })
        return detail.put("ok", runs.all { it.optBoolean("ok", false) })
    }

    /**
     * 同一个源端口 sp 连同一个假地址 R 的两个端口，一前一后。两条连接在会话表里是同一个键（sp、R），远端端口不一样:
     * 第一条关掉以后它的会话是"关闭中"，第二条的 SYN 应该把它顶掉（会话表返回 NEW）。第一条还没关完时会话表返回 CONFLICT，
     * 那个 SYN 被丢掉，要等内核重传。会话表对每个 SYN 的回答按先后记在 `tableReturnedForSecond` 里。
     *
     * 内核不让马上再用这个端口（绑定失败，或者连接时报地址不可用）不是会话表的事: 记成 "could not reuse port"，等一小会儿再试一次。
     */
    private fun reuseOnce(target: InetAddress): JSONObject {
        val detail = JSONObject()
        val ipv6 = target.address.size != IPV4_BYTES
        val first = tcpEcho(target, MARKER, ECHO_PORT, bindPort = 0)
        detail.put("first", first)
        val port = first.optInt("localPort", -1)
        if (!first.optBoolean("ok", false) || port <= 0) return detail.put("outcome", "first connection failed").put("ok", false)
        detail.put("sourcePort", port).put("firstRemotePort", ECHO_PORT).put("secondRemotePort", REUSE_SECOND_PORT)
        detail.put("tableReturnedForFirst", forwarder.synResults(ipv6, port, ECHO_PORT))

        var second = tcpEcho(target, MARKER, REUSE_SECOND_PORT, bindPort = port)
        detail.put("second", second)
        if (refusedByKernel(second)) {
            detail.put("couldNotReusePortAtFirst", true).put("retryWaitMillis", REUSE_RETRY_WAIT_MS)
            Thread.sleep(REUSE_RETRY_WAIT_MS)
            second = tcpEcho(target, MARKER, REUSE_SECOND_PORT, bindPort = port)
            detail.put("secondRetry", second)
        }
        detail.put("tableReturnedForSecond", forwarder.synResults(ipv6, port, REUSE_SECOND_PORT))
        val worked = second.optBoolean("ok", false)
        detail.put(
            "outcome",
            when {
                worked -> "second connection worked"
                refusedByKernel(second) -> OUTCOME_COULD_NOT_REUSE
                else -> "second connection failed"
            },
        )
        return detail.put("ok", worked)
    }

    /** 这次连接是不是被内核挡在了"再用同一个端口"上: 绑定就失败了，或者连接时报地址已被占用、地址不可用。 */
    private fun refusedByKernel(run: JSONObject): Boolean {
        val name = run.optString("errorName")
        return when (run.optString("errorStage")) {
            "bind" -> true
            "connect" -> name.contains("EADDRINUSE") || name.contains("EADDRNOTAVAIL")
            else -> false
        }
    }

    // ---------------------------------------------------------------- 工具

    /**
     * 运行一个测试: 最多等 [timeoutMs]，记下客户端一头的结果、用时，和这段时间里虚拟网卡一头看到的。
     * 一个测试失败或超时不影响后面的测试。
     */
    private fun timed(id: String, title: String, timeoutMs: Long, block: () -> JSONObject): JSONObject {
        val result = JSONObject().put("id", id).put("title", title)
        forwarder.phase = id
        val began = SystemClock.elapsedRealtime()
        val future = pool.submit(Callable { block() })
        try {
            val detail = future.get(timeoutMs, TimeUnit.MILLISECONDS)
            result.put("ok", detail.optBoolean("ok", false)).put("detail", detail)
        } catch (e: TimeoutException) {
            future.cancel(true)
            result.put("ok", false).put("errorType", "timeout").put("errorMessage", "超过 $timeoutMs 毫秒没有结束")
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            result.put("ok", false).put("errorType", cause.javaClass.name).put("errorMessage", cause.message ?: "")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            result.put("ok", false).put("errorType", e.javaClass.name)
        }
        result.put("millis", SystemClock.elapsedRealtime() - began)
        // 客户端这一头做完时，代理那一头的线程可能还差最后几步（记字节数、关会话）。等它做完再取虚拟网卡一头的记录。
        // 有的连接本来就不会结束（比如系统的加密 DNS 连接），所以只等一小会儿。
        forwarder.awaitPhaseSettled(id, SETTLE_MS)
        result.put("tcpOnTun", forwarder.tcpFlowsJson(id))
        result.put("dnsOnTun", forwarder.dnsJson(id))
        if (id == "T4") {
            // 系统用加密 DNS 时，查询走的是到 853 端口的 TCP 连接，53 端口上看不到。
            result.put("tcp853FlowsSoFar", forwarder.tcpFlowCount(remotePort = DOT_PORT))
        }
        if (id == "T5") result.put("diagnosis", httpsDiagnosis(result))
        if (id == "T7") result.put("synOnTun", forwarder.synJson(id))
        forwarder.phase = "between-tests"
        return result
    }

    /** T5 没成功时，分清是回环没走通、域名没解析出来，还是这台设备本来就连不上外面。 */
    private fun httpsDiagnosis(result: JSONObject): String {
        if (result.optBoolean("ok", false)) return "ok"
        val flows = forwarder.tcpFlowCount("T5", HTTPS_PORT)
        return when {
            flows == 0 && result.optJSONObject("detail")?.optBoolean("unknownHost", false) == true -> "dns failed: no connection was attempted"
            flows == 0 -> "loop failed: no SYN to port 443 on the tun interface"
            forwarder.anyTcpFlow("T5", HTTPS_PORT) { accepted, upstream -> accepted && upstream == "connected" } ->
                "loop and upstream connection worked, but the HTTPS exchange failed"
            forwarder.anyTcpFlow("T5", HTTPS_PORT) { accepted, upstream -> accepted && upstream.startsWith("failed") } ->
                "no connectivity: the loop worked, the protected upstream connection failed"
            else -> "loop failed: the proxy did not accept the rewritten SYN"
        }
    }

    private companion object {
        const val ECHO_PORT = 7

        /** 端口复用测试里第二条连接连的端口。假目标的哪个端口探针都回显。 */
        const val REUSE_SECOND_PORT = 9
        const val NO_BIND = -1
        const val HTTPS_PORT = 443
        const val DOT_PORT = 853
        const val IPV4_BYTES = 4
        const val CONNECT_MS = 4_000
        const val READ_MS = 4_000
        const val OWN_CONNECT_MS = 3_000
        const val READ_BUFFER = 16 * 1024
        const val SMALL_TEST_MS = 8_000L
        const val LARGE_TEST_MS = 12_000L
        const val DNS_TEST_MS = 8_000L
        const val HTTPS_TEST_MS = 12_000L
        const val REUSE_TEST_MS = 20_000L
        const val REUSE_RETRY_WAIT_MS = 1_500L
        const val REUSE_RUNS = 5
        const val OUTCOME_COULD_NOT_REUSE = "could not reuse port"
        const val SETTLE_MS = 300L
        const val LARGE_BYTES = 256 * 1024
        const val LARGE_RUNS_V4 = 3
        const val LARGE_SEED = 20L

        /** 回显测试用的标记。固定的一小段文字，不含任何设备上的数据。 */
        val MARKER: ByteArray = "access-monitor-probe-echo\n".toByteArray(Charsets.US_ASCII)
    }
}
