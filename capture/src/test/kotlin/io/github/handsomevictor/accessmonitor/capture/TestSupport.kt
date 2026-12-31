package io.github.handsomevictor.accessmonitor.capture

import org.junit.Assert.fail
import java.net.DatagramSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/** 测试用: 等别的线程把一件事做完。条件成立马上返回；[seconds] 秒还不成立就算失败。 */
internal fun await(what: String = "条件", seconds: Long = 10, condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
    while (!condition()) {
        if (System.nanoTime() > deadline) fail("等了 $seconds 秒，$what 还没成立")
        Thread.sleep(2)
    }
}

/** 测试用: 什么都放行的 protect，记下放行了几次；[allow] 为 false 时全部拒绝。 */
internal class FakeProtector(@Volatile var allow: Boolean = true) : SocketProtector {
    @Volatile
    var tcp = 0

    @Volatile
    var udp = 0

    /** 最近一次交过来的 TCP 套接字（代理往外连的那一个）。 */
    @Volatile
    var lastTcp: Socket? = null

    override fun protect(socket: Socket): Boolean {
        tcp++
        lastTcp = socket
        return allow
    }

    override fun protect(socket: DatagramSocket): Boolean {
        udp++
        return allow
    }
}
