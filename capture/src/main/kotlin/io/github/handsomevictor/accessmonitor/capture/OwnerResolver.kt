package io.github.handsomevictor.accessmonitor.capture

import java.io.Closeable
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 问系统"这条连接属于哪个 UID"。[protocol] 是 IP 的协议号（TCP 是 6，UDP 是 17）。查不到返回负数。 */
internal fun interface OwnerLookup {
    fun uidOf(protocol: Int, local: InetSocketAddress, remote: InetSocketAddress): Int
}

/** 把"查这条流的归属"排上队。马上返回；查到以后写回那条流（[LiveFlow.ownerFound]）。 */
internal fun interface OwnerQueue {
    fun resolve(flow: LiveFlow, protocol: Int, local: InetSocketAddress, remote: InetSocketAddress)
}

/**
 * 查每条连接属于哪个应用: UID，再从 UID 到包名。
 *
 * **单独一个线程。** 问系统一次要零点几到几毫秒，偶尔几十毫秒。读网卡的线程和代理的线程都不能等它，
 * 所以把要查的排成队，由一个专门的线程一条一条查，查到了写回那条流（[LiveFlow.ownerFound]）。
 * 这个线程没有活的时候睡在队列上，不定时醒来。
 *
 * **地址。** 要用改写之前的地址问: 本机一头是 VPN 网卡的地址和应用的源端口，远端是应用要连的地址和端口。
 * 只要应用那一头的套接字还在，晚一点问也问得到，所以不必在读到第一个包的那一刻就问。
 *
 * **包名。** 一个 UID 下面只有一个应用时，包名就是它。几个应用共用一个 UID 时分不出是哪一个，
 * 包名记成"不知道"（UID 照记）: 安到其中一个头上是没有依据的。
 * UID 到包名的结果这次抓包里记着，不重复问。
 *
 * **排不上队的。** 队列有上限。满了（一下子涌进来太多新连接）的那些不查，归属记成"不知道"，不让队列无限长。
 */
internal class OwnerResolver(
    private val lookup: OwnerLookup,
    private val packagesOf: (Int) -> List<String>,
    queueCapacity: Int = QUEUE_CAPACITY,
) : OwnerQueue, Closeable {

    private val executor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        LinkedBlockingQueue(queueCapacity),
        { task -> Thread(task, THREAD_NAME) },
    )

    // 只在查询的线程上用。值是 null 表示"这个 UID 下面不是正好一个应用"。
    private val packageNames = HashMap<Int, String?>()

    /** 排队查 [flow] 的归属。马上返回。 */
    override fun resolve(flow: LiveFlow, protocol: Int, local: InetSocketAddress, remote: InetSocketAddress) {
        try {
            executor.execute { flow.ownerFound(uidOf(protocol, local, remote)) }
        } catch (_: RejectedExecutionException) {
            // 队列满了，或者已经停了。
            flow.ownerFound(Owner.UNKNOWN)
        }
    }

    private fun uidOf(protocol: Int, local: InetSocketAddress, remote: InetSocketAddress): Owner {
        val uid = try {
            lookup.uidOf(protocol, local, remote)
        } catch (_: RuntimeException) {
            // 系统拒绝回答（比如 VPN 刚好被收回）: 当成查不到。
            FlowRecorder.UNKNOWN_UID
        }
        if (uid < 0) return Owner.UNKNOWN
        val name = if (packageNames.containsKey(uid)) {
            packageNames[uid]
        } else {
            val found = try {
                packagesOf(uid).singleOrNull()
            } catch (_: RuntimeException) {
                null
            }
            packageNames[uid] = found
            found
        }
        return Owner(uid, name)
    }

    /**
     * 停下。还排着队的不查了（那些流在收尾时按"不知道"算，见 [FlowRecorder.collect]）；
     * 正在查的那一条让它查完，最多等 [CLOSE_WAIT_MS]。
     */
    override fun close() {
        executor.shutdownNow()
        try {
            executor.awaitTermination(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        const val THREAD_NAME = "capture-owner"
        private const val QUEUE_CAPACITY = 2048
        private const val CLOSE_WAIT_MS = 500L
    }
}

/** 一条连接的归属。[packageName] 不知道是 null（查不到 UID，或者这个 UID 是几个应用共用的）。 */
internal data class Owner(val uid: Int, val packageName: String?) {
    companion object {
        val UNKNOWN = Owner(FlowRecorder.UNKNOWN_UID, null)
    }
}
