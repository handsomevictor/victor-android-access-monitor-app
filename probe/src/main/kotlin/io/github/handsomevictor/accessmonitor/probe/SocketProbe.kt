package io.github.handsomevictor.accessmonitor.probe

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/**
 * "套接字动作"的探针: 不建 VPN，像一个普通的应用那样，按启动参数用一种指定的方式使用连接。
 *
 * 用处: 正式 App 的抓包在模拟器上做端到端检查时，要有一个应用把连接用成各种不顺的样子
 * （发完就半关、不读、复位、连一个连不通的端口），再看转发的一方事后闲不闲得下来、坏掉的连接收不收得掉；
 * 另有下载一大段和发一批域名查询，用来量转发本身的开销。
 *
 * **两头都是探针自己。** 连接的另一头（"远端"）也在这个进程里: 一个只听本机回环地址的服务器（[Remote]），
 * 这样它什么时候说完、什么时候不关、什么时候复位，都由这里说了算，而且没有一个字节离开这台设备。
 * 应用这一头连的不是回环地址（那样连接不进 VPN），而是模拟器里代表"电脑本机"的地址（[HOST]）:
 * 连接进了 VPN，由抓包的代理往外转；`scripts/capture_check.py` 用模拟器的 root 加一条规则，
 * 把代理发往这个地址、这个端口的连接改送到本机回环地址上的这个服务器。没有那条规则时（真实的手机上、没有在抓包时），
 * 动作只会报连不上或者白等。
 *
 * 域名查询问的是 [VpnProbeService.TEST_HOST]，发给系统现在用的域名服务器。结果写成 `files/probe-<名字>.json`。
 */
internal object SocketProbe {

    /** 发一行 `hold`，马上半关（不再发了），等 [Plan.holdSeconds]，再按 [Plan.end] 收场。远端读到头以后不关、不说话。 */
    const val MODE_HALF_CLOSE = "half-close"

    /** 只连上，什么都不发，等 [Plan.holdSeconds]，再收场。不起远端: 给的端口应该是连不通的，转发往外的那一头一直停在"正在连"。 */
    const val MODE_CONNECT = "connect"

    /**
     * 让远端不停地发，自己一个字节都不读，等 [Plan.holdSeconds]，再收场。
     * [Plan.ask] 是 `flood-reset` 时，远端发了 [REMOTE_RESET_AFTER_MS] 以后把它那一头复位。
     */
    const val MODE_STALL = "stall"

    /**
     * 让远端发 [Plan.bytes] 个字节以后正常结束，读到头，数一共读到多少。
     * [Plan.holdSeconds] 大于 0 时: 发完请求就半关，等这么久才开始读（远端发的数据和它的"说完了"先堵在路上）。
     */
    const val MODE_DOWNLOAD = "download"

    /** 发 [Plan.count] 个明文的域名查询（UDP），每个用一个新的套接字，各等一个应答。 */
    const val MODE_DNS = "dns"

    /** 复位: 对方收到的是复位，不是正常结束。 */
    const val END_RESET = "reset"

    /** 正常关闭。 */
    const val END_CLOSE = "close"

    /** 一次动作的参数。读不懂的值换成默认的。 */
    class Plan(val mode: String, val port: Int, val end: String, val holdSeconds: Int, val ask: String, val bytes: Long, val count: Int) {
        companion object {
            fun of(mode: String, port: Int, end: String?, holdSeconds: Int, ask: String?, bytes: Long, count: Int): Plan = Plan(
                mode = mode,
                port = port,
                end = if (end == END_CLOSE) END_CLOSE else END_RESET,
                holdSeconds = holdSeconds.coerceIn(0, MAX_HOLD_SECONDS),
                ask = if (ask == ASK_FLOOD_RESET) ASK_FLOOD_RESET else ASK_FLOOD,
                bytes = bytes.coerceIn(1, MAX_BYTES),
                count = count.coerceIn(1, MAX_COUNT),
            )
        }
    }

    /** 跑一遍，把结果写成文件，返回结果的文字。在后台线程上调。 */
    fun run(context: Context, label: String, plan: Plan): String {
        val detail = JSONObject()
            .put("probe", "socket")
            .put("label", label)
            .put("package", context.packageName)
            .put("uid", context.applicationInfo.uid)
            .put("mode", plan.mode)
            .put("end", plan.end)
        val started = SystemClock.elapsedRealtime()
        try {
            when (plan.mode) {
                MODE_DNS -> detail.put("replies", dns(context, plan))
                MODE_DOWNLOAD -> {
                    val server = Remote(plan.port)
                    detail.put("bytesRead", download(plan))
                    detail.put("remoteAccepted", server.accepted)
                }
                MODE_HALF_CLOSE, MODE_CONNECT, MODE_STALL -> {
                    val server = if (plan.mode == MODE_CONNECT) null else Remote(plan.port)
                    val held = ArrayList<Socket>()
                    try {
                        repeat(plan.count) { held += open(plan) }
                        detail.put("connected", held.size)
                        if (plan.mode == MODE_STALL && plan.ask == ASK_FLOOD_RESET) {
                            Thread.sleep(REMOTE_RESET_AFTER_MS)
                            server?.reset()
                        }
                        Thread.sleep(plan.holdSeconds * MILLIS_PER_SECOND)
                    } finally {
                        for (socket in held) finish(socket, plan.end)
                    }
                    if (server != null) {
                        // 收场以后留一会儿再看: 远端那边这时应该已经接到过这些连接了。
                        Thread.sleep(SETTLE_MS)
                        detail.put("remoteAccepted", server.accepted)
                    }
                }
                else -> detail.put("error", "unknown mode")
            }
            detail.put("ok", !detail.has("error"))
        } catch (e: IOException) {
            detail.put("ok", false).put("error", "${e.javaClass.name}: ${e.message}")
        }
        detail.put("elapsedMs", SystemClock.elapsedRealtime() - started)
        // 远端不关，留到进程被结束: 半关的那种场景里，它要在结果写完以后继续拿着连接，调用方才量得到"之后"的情形。
        return ClientProbe.save(context, label, detail.toString(2))
    }

    private fun connect(plan: Plan): Socket {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(InetAddress.getByAddress(HOST), plan.port), CONNECT_MS)
        } catch (e: IOException) {
            closeQuietly(socket)
            throw e
        }
        return socket
    }

    private fun open(plan: Plan): Socket {
        val socket = connect(plan)
        try {
            when (plan.mode) {
                MODE_HALF_CLOSE -> {
                    say(socket, ASK_HOLD)
                    socket.shutdownOutput()
                }
                MODE_STALL -> say(socket, ASK_FLOOD)
                else -> Unit
            }
        } catch (e: IOException) {
            closeQuietly(socket)
            throw e
        }
        return socket
    }

    private fun download(plan: Plan): Long {
        val socket = connect(plan)
        try {
            socket.soTimeout = READ_MS
            say(socket, "$ASK_SEND ${plan.bytes}")
            if (plan.holdSeconds > 0) {
                socket.shutdownOutput()
                Thread.sleep(plan.holdSeconds * MILLIS_PER_SECOND)
            }
            return drain(socket.getInputStream())
        } finally {
            closeQuietly(socket)
        }
    }

    private fun dns(context: Context, plan: Plan): Int {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val server = manager?.getLinkProperties(manager.activeNetwork)?.dnsServers?.firstOrNull()
            ?: throw IOException("no DNS server")
        val query = dnsQuery(VpnProbeService.TEST_HOST)
        var replies = 0
        repeat(plan.count) { index ->
            DatagramSocket().use { socket ->
                socket.soTimeout = DNS_REPLY_MS
                // 每个查询换一个编号。
                query[1] = index.toByte()
                socket.send(DatagramPacket(query, query.size, server, DNS_PORT))
                try {
                    socket.receive(DatagramPacket(ByteArray(DNS_REPLY_BYTES), DNS_REPLY_BYTES))
                    replies++
                } catch (_: IOException) {
                    // 这一个没有等到应答: 不数。
                }
            }
        }
        return replies
    }

    /** 一个最简单的查询: 问 [host] 的 IPv4 地址，要求递归。 */
    private fun dnsQuery(host: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (label in host.split('.')) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(byteArrayOf(0, 0, 1, 0, 1))
        return out.toByteArray()
    }

    /**
     * 连接的另一头: 只听本机回环地址的服务器。每条接进来的连接，第一行说要它做什么:
     * `hold` 读到对方说完，然后不关、不说话，一直拿着；`flood` 不停地发，直到发不动；`send <字节数>` 发这么多以后正常结束。
     * 它没有"关掉"这一步: 一直留到进程被结束。
     */
    private class Remote(port: Int) {
        private val listener = ServerSocket(port, BACKLOG, InetAddress.getByAddress(LOOPBACK))
        private val sockets = CopyOnWriteArrayList<Socket>()

        // 没有人放行: 等在它上面的线程一直拿着自己的连接。
        private val never = CountDownLatch(1)

        /** 到现在接到过几条连接。 */
        val accepted: Int get() = sockets.size

        init {
            Thread({ accept() }, "probe-remote").start()
        }

        private fun accept() {
            try {
                while (!listener.isClosed) {
                    val socket = listener.accept()
                    sockets += socket
                    Thread({ serve(socket) }, "probe-remote-connection").start()
                }
            } catch (_: IOException) {
                // 关掉了。
            }
        }

        private fun serve(socket: Socket) {
            try {
                val input = socket.getInputStream()
                val words = firstLine(input).split(' ')
                when (words.first()) {
                    ASK_HOLD -> {
                        skip(input)
                        never.await()
                    }
                    ASK_FLOOD -> {
                        val out = socket.getOutputStream()
                        val chunk = ByteArray(BUFFER_BYTES)
                        while (!socket.isClosed) out.write(chunk)
                    }
                    ASK_SEND -> {
                        val out = socket.getOutputStream()
                        val chunk = ByteArray(BUFFER_BYTES)
                        var left = words.getOrNull(1)?.toLongOrNull() ?: 0L
                        while (left > 0) {
                            val size = minOf(left, chunk.size.toLong()).toInt()
                            out.write(chunk, 0, size)
                            left -= size
                        }
                        socket.shutdownOutput()
                        skip(input)
                    }
                }
            } catch (_: IOException) {
                // 对方断了，或者这一头被关了。
            } catch (_: InterruptedException) {
                // 进程要退出了。
            }
        }

        private fun firstLine(input: InputStream): String {
            val line = StringBuilder()
            var next = input.read()
            while (next >= 0 && next != '\n'.code && line.length < FIRST_LINE_LIMIT) {
                line.append(next.toChar())
                next = input.read()
            }
            return line.toString()
        }

        /** 把接到的连接都复位: 对方收到的是复位，不是正常结束。 */
        fun reset() {
            for (socket in sockets) finish(socket, END_RESET)
        }
    }

    /** 读到对方说完，读到的不留。返回一共读到多少字节。 */
    private fun drain(input: InputStream): Long {
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0L
        var count = input.read(buffer)
        while (count >= 0) {
            total += count
            count = input.read(buffer)
        }
        return total
    }

    /** 读到对方说完，读到的不留。 */
    private fun skip(input: InputStream) {
        val buffer = ByteArray(BUFFER_BYTES)
        var count = input.read(buffer)
        while (count >= 0) count = input.read(buffer)
    }

    private fun say(socket: Socket, line: String) {
        val out = socket.getOutputStream()
        out.write("$line\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun finish(socket: Socket, end: String) {
        if (end == END_RESET) {
            try {
                socket.setSoLinger(true, 0)
            } catch (_: IOException) {
                // 已经关了: 照常关。
            }
        }
        closeQuietly(socket)
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: IOException) {
            // 关不掉也没有别的可做。
        }
    }

    /** 模拟器里代表"电脑本机"的地址。用它是因为它不是本机地址: 连它的连接会进 VPN。 */
    private val HOST = byteArrayOf(10, 0, 2, 2)
    private val LOOPBACK = byteArrayOf(127, 0, 0, 1)

    private const val ASK_HOLD = "hold"
    private const val ASK_FLOOD = "flood"
    private const val ASK_FLOOD_RESET = "flood-reset"
    private const val ASK_SEND = "send"

    /** 远端发了这么久以后复位（[ASK_FLOOD_RESET]）。够两头的缓冲都塞满。 */
    private const val REMOTE_RESET_AFTER_MS = 2_000L
    private const val SETTLE_MS = 500L
    private const val CONNECT_MS = 5_000
    private const val READ_MS = 30_000
    private const val DNS_REPLY_MS = 2_000
    private const val DNS_REPLY_BYTES = 1_500
    private const val DNS_PORT = 53
    private const val BUFFER_BYTES = 64 * 1024
    private const val BACKLOG = 64
    private const val FIRST_LINE_LIMIT = 64
    private const val MILLIS_PER_SECOND = 1_000L
    private const val MAX_HOLD_SECONDS = 600
    private const val MAX_BYTES = 1L shl 31
    private const val MAX_COUNT = 256
}
