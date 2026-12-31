package io.github.handsomevictor.accessmonitor.capture

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 读 VPN 网卡的线程，也是整个抓包里唯一看时间的地方。
 *
 * 每一圈: 先看该不该停、该不该把记录写库、该不该做清理（[LoopSchedule]），然后等网卡上来包，
 * 来了就读一个、交给 [PacketRouter]、需要的话写回去。
 *
 * **等。** 用 `poll` 同时等三件事: 网卡上有包、有人叫醒（[nudge]、[stop]）、等够了时间。
 * 关掉一个文件描述符叫不醒正卡在 `read` 里的线程，所以不直接 `read`，而是另开一条管道专门用来叫醒。
 * 等多久由 [LoopSchedule.pollTimeoutMs] 定: 只在"到时间自动停止"和"有一批记录等着写"这两件事上有期限，
 * 都没有时无限期地等。没有流量、不限时的抓包，这个线程一直睡着。
 *
 * **到时间自动停止，不用闹钟，也不用 wakelock。** 手机睡着的时候 `poll` 的计时不走，线程不会被叫醒，
 * 所以睡着期间到了时间不会马上停。手机一醒，下面三件事里先发生的那件会让这个线程转一圈，
 * 转的时候用包括睡眠时间的那个钟一比，发现过了时间就停:
 * 1. 任何一个包经过网卡（手机醒来时各个应用都会马上联网）。
 * 2. 屏幕亮了: 服务收到系统的广播以后调 [nudge]。
 * 3. `poll` 里剩下的时间走完。
 * 所以最坏的情况是: 睡着期间多"开"了一会儿（这段时间手机本来也不联网），醒来的那一刻停。
 *
 * **写网卡失败。** 一个包写不进去就丢掉这个包（两头的 TCP 会重传），只计数。
 * 网卡没了（文件描述符失效）或者连着失败很多次，说明这条 VPN 已经不能用了: 报告 [Events.onTunnelBroken]，退出。
 */
internal class TunLoop(
    private val tun: FileDescriptor,
    private val router: PacketRouter,
    private val schedule: LoopSchedule,
    private val clock: () -> Long,
    private val events: Events,
) : TunWriter {

    interface Events {
        /** 到了设定的时长。线程随后退出。 */
        fun onDeadline()

        /** 有一批记录该写库了。 */
        fun onFlushDue()

        /** 顺手做清理的时候到了。 */
        fun onHousekeeping(nowMs: Long)

        /** 网卡不能用了。线程随后退出。 */
        fun onTunnelBroken()
    }

    private val wake: Array<FileDescriptor> = Os.pipe()
    private val thread = Thread({ loop() }, THREAD_NAME)
    private val stopped = AtomicBoolean(false)
    private val nudged = AtomicBoolean(false)
    private val brokenReported = AtomicBoolean(false)
    private val writeFailures = AtomicInteger()

    /** 写不进网卡而丢掉的包数。 */
    @Volatile
    var writeDropped: Long = 0
        private set

    fun start() {
        thread.start()
    }

    /** 让线程马上转一圈，重新看一遍时间。任何线程都可以调；连着调很多次也只叫醒一次。 */
    fun nudge() {
        if (nudged.compareAndSet(false, true)) wakeUp()
    }

    /** 停下并等线程退出。可以重复调，也可以在线程自己身上调（那时不等）。之后调用方再关网卡。 */
    fun stop() {
        if (stopped.compareAndSet(false, true)) wakeUp()
        if (Thread.currentThread() !== thread && thread.isAlive) {
            try {
                thread.join(JOIN_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        // 线程还没退出时不关管道: 它还在用。那种情况下管道留给进程结束时回收。
        if (!thread.isAlive && Thread.currentThread() !== thread) closeWake()
    }

    private fun wakeUp() {
        try {
            Os.write(wake[1], WAKE_BYTE, 0, 1)
        } catch (_: ErrnoException) {
            // 管道已经关了: 线程已经退出，没有谁要叫醒。
        } catch (_: InterruptedIOException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun write(packet: ByteArray, length: Int): Boolean {
        try {
            Os.write(tun, packet, 0, length)
            writeFailures.set(0)
            return true
        } catch (e: ErrnoException) {
            writeDropped++
            val gone = e.errno == OsConstants.EBADF || e.errno == OsConstants.EIO || e.errno == OsConstants.ENODEV ||
                e.errno == OsConstants.ENXIO
            if (gone || writeFailures.incrementAndGet() >= MAX_WRITE_FAILURES) broken()
            return false
        } catch (_: InterruptedIOException) {
            writeDropped++
            return false
        }
    }

    private fun broken() {
        if (stopped.get() || !brokenReported.compareAndSet(false, true)) return
        events.onTunnelBroken()
        // 写失败可能发生在别的线程上（转发 UDP 的线程）: 叫读网卡的线程也退出。
        if (stopped.compareAndSet(false, true)) wakeUp()
    }

    private fun loop() {
        val buf = ByteArray(MAX_PACKET)
        val scratch = ByteArray(WAKE_DRAIN)
        val tunPoll = StructPollfd().apply {
            fd = tun
            events = OsConstants.POLLIN.toShort()
        }
        val wakePoll = StructPollfd().apply {
            fd = wake[0]
            events = OsConstants.POLLIN.toShort()
        }
        val fds = arrayOf(tunPoll, wakePoll)
        // NOROLL-OK: 事件循环。等的是网卡上的包；有期限的等待只在"到时间自动停止"和"有一批记录等着写"时才有（见类说明）。
        while (!stopped.get()) {
            val now = clock()
            if (schedule.deadlineDue(now)) {
                events.onDeadline()
                break
            }
            if (schedule.flushDue(now)) events.onFlushDue()
            if (schedule.housekeepingDue(now)) events.onHousekeeping(now)
            try {
                Os.poll(fds, schedule.pollTimeoutMs(now))
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EINTR) continue
                broken()
                break
            }
            if (stopped.get()) break
            if (wakePoll.revents.toInt() != 0) {
                // 被叫醒: 把管道里的字节读掉，回到开头重新看时间。先清标记再读，这之后的叫醒不会丢。
                nudged.set(false)
                if (!drainWake(scratch)) break
                continue
            }
            val ready = tunPoll.revents.toInt()
            if (ready == 0) continue
            if (ready and OsConstants.POLLIN == 0) {
                // 没有可读的包却有事件: 网卡出错或者被关了。
                broken()
                break
            }
            val length = try {
                Os.read(tun, buf, 0, buf.size)
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EINTR || e.errno == OsConstants.EAGAIN) continue
                broken()
                break
            } catch (_: InterruptedIOException) {
                break
            }
            if (length <= 0) continue
            val back = router.route(buf, length, now)
            if (back > 0) write(buf, back)
        }
    }

    private fun drainWake(scratch: ByteArray): Boolean = try {
        Os.read(wake[0], scratch, 0, scratch.size)
        true
    } catch (e: ErrnoException) {
        e.errno == OsConstants.EINTR || e.errno == OsConstants.EAGAIN
    } catch (_: InterruptedIOException) {
        false
    }

    private fun closeWake() {
        for (fd in wake) {
            try {
                Os.close(fd)
            } catch (_: ErrnoException) {
                // 已经关过了。
            }
        }
    }

    companion object {
        const val THREAD_NAME = "capture-tun"

        /** 一个 IP 包最长这么多字节。 */
        private const val MAX_PACKET = 65_535
        private const val WAKE_DRAIN = 16
        private const val JOIN_MS = 2_000L

        /** 连着这么多个包都写不进网卡，就当网卡不能用了。 */
        private const val MAX_WRITE_FAILURES = 64

        private val WAKE_BYTE = byteArrayOf(1)
    }
}
