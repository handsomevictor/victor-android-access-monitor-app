package io.github.handsomevictor.accessmonitor.capture

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.IOException
import java.nio.channels.SocketChannel

/** 一个套接字现在的状况，不管选择器上给它登记的是等什么事件。 */
internal enum class SocketCondition {
    /** 没有出错，也不是两个方向都结束了。 */
    OPEN,

    /** 两个方向都结束了（对方说完了，这边也说完了），没有出错。 */
    FINISHED,

    /** 出错了: 对方复位，或者系统判定这条连接不通了。 */
    BROKEN,

    /** 问不到。 */
    UNKNOWN,
}

/** 问一个套接字现在的状况。只在代理的线程上调。 */
internal fun interface SocketConditions {
    fun of(channel: SocketChannel): SocketCondition
}

/**
 * 直接问系统: 对这个套接字做一次不等待的 `poll`，一种事件都不要。
 *
 * 出错和挂断这两种状况，`poll` 不管要没要都会报；别的（可读、可写）不要就不报。所以这一问只看得到
 * "出错了"和"两个方向都结束了"，不读走任何字节，也不受对方正在发多少数据的影响。
 *
 * 选择器不提供这一问: 一个键等的事件是空的时候，它把系统报上来的出错和挂断丢掉（见 [TcpProxy] 的"不在等事件的那一头"）。
 *
 * 问的是套接字的一个副本（同一条连接的另一个文件描述符）: 公开的接口里拿不到通道自己的文件描述符。问完就关掉副本。
 */
internal object PolledConditions : SocketConditions {

    override fun of(channel: SocketChannel): SocketCondition {
        val copy = try {
            ParcelFileDescriptor.fromSocket(channel.socket())
        } catch (_: RuntimeException) {
            // 通道已经关了，或者文件描述符用光了。
            null
        } ?: return SocketCondition.UNKNOWN
        try {
            val asked = StructPollfd().apply {
                fd = copy.fileDescriptor
                events = 0
            }
            Os.poll(arrayOf(asked), 0)
            return conditionOf(asked.revents.toInt())
        } catch (_: ErrnoException) {
            return SocketCondition.UNKNOWN
        } finally {
            try {
                copy.close()
            } catch (_: IOException) {
                // 关不掉也没有别的可做。
            }
        }
    }

    /** `poll` 报上来的事件说明什么。 */
    internal fun conditionOf(events: Int): SocketCondition = when {
        events and (OsConstants.POLLERR or OsConstants.POLLNVAL) != 0 -> SocketCondition.BROKEN
        events and OsConstants.POLLHUP != 0 -> SocketCondition.FINISHED
        else -> SocketCondition.OPEN
    }
}

/**
 * 数"选择器一个键都没有选中就回来了，查了一遍也没有找到是哪一头引起的"连着发生了几次。
 *
 * 正常情况下这种事不会连着发生: 每一次都该查得出一头出了错或者结束了，处理掉以后就不再来。
 * 连着 [limit] 次都查不出来，说明有这里没想到的状况在让选择器空转；这时 [fruitless] 返回 true，
 * 调用方把所有不在等事件的那几头都从选择器上拿下来（它们是唯一能让选择器白白醒来的东西）。
 */
internal class EmptySelectGuard(private val limit: Int = LIMIT) {
    private var streak = 0

    /** 选择器正常地选中了键。 */
    fun reset() {
        streak = 0
    }

    /** 又白醒了一次。[acted]: 这一次查出了原因并且处理了。返回 true 是连着白醒够多次了。 */
    fun fruitless(acted: Boolean): Boolean {
        if (acted) {
            streak = 0
            return false
        }
        streak++
        if (streak < limit) return false
        streak = 0
        return true
    }

    companion object {
        /** 偶尔一次查不出原因是可能的（事件在查之前已经过去了），连着几次就不是巧合。 */
        const val LIMIT = 4
    }
}
