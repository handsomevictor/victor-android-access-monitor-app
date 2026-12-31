package io.github.handsomevictor.accessmonitor.capture

/**
 * 一次抓包什么时候该自动停。
 *
 * 用的是"开机以来过了多久"的那个钟（包括手机睡着的时间），不是墙上的时间: 用户改时间、换时区都不影响。
 *
 * 这里只回答"到了没有"和"还剩多久"，不负责叫醒谁。叫醒的办法见 [TunLoop]。
 */
internal class CaptureDeadline(
    /** 开始的时刻。 */
    val startedAtMs: Long,

    /** 抓多久。不限时是 null。 */
    val durationMs: Long?,
) {
    init {
        require(durationMs == null || durationMs > 0) { "时长必须大于 0" }
    }

    /** 该停的时刻。不限时是 null。加出来放不下时取最大的数。 */
    val endsAtMs: Long? = durationMs?.let { if (startedAtMs > Long.MAX_VALUE - it) Long.MAX_VALUE else startedAtMs + it }

    /** 到时间了没有。正好到时间就算到了。不限时永远是 false。 */
    fun isDue(nowMs: Long): Boolean = endsAtMs != null && nowMs >= endsAtMs

    /** 还剩多久。到了或者过了是 0；不限时是 null。 */
    fun remainingMs(nowMs: Long): Long? = endsAtMs?.let { maxOf(0L, it - nowMs) }
}

/**
 * 读网卡的线程每转一圈要问的几件事: 该停了没有、该把记录写库了没有、该做清理了没有、下一次最多睡多久。
 *
 * 纯逻辑，时间由调用方给。只给读网卡的那一个线程用。
 *
 * **不定时醒来。** 睡多久只看两件"已经有的事": 到时间自动停止，和一批等着写库的记录
 * （[flushDueAtMs]，没有要写的时候是 [NOTHING_DUE]）。两件都没有时无限期地睡，直到有包来。
 * 清理（回收过期的会话和不用的 UDP 流）不占睡眠的时间: 只在本来就醒着的时候顺手做，最多每 [housekeepingEveryMs] 一次。
 * 没有流量的时候，过期的东西多留一会儿不碍事。
 */
internal class LoopSchedule(
    private val deadline: CaptureDeadline,
    private val flushDueAtMs: () -> Long,
    private val housekeepingEveryMs: Long = HOUSEKEEPING_EVERY_MS,
) {
    private var lastHousekeepingMs: Long = deadline.startedAtMs

    fun deadlineDue(nowMs: Long): Boolean = deadline.isDue(nowMs)

    /** 有一批记录等着写库，并且到时间了。 */
    fun flushDue(nowMs: Long): Boolean {
        val dueAt = flushDueAtMs()
        return dueAt != NOTHING_DUE && nowMs >= dueAt
    }

    /** 离上一次清理够久了没有。返回 true 的同时记下"这一次做了"。 */
    fun housekeepingDue(nowMs: Long): Boolean {
        if (nowMs - lastHousekeepingMs < housekeepingEveryMs) return false
        lastHousekeepingMs = nowMs
        return true
    }

    /** 这一次最多睡多少毫秒。[WAIT_FOREVER] 是一直睡到有包来。 */
    fun pollTimeoutMs(nowMs: Long): Int {
        var wait = deadline.remainingMs(nowMs) ?: Long.MAX_VALUE
        val dueAt = flushDueAtMs()
        if (dueAt != NOTHING_DUE) wait = minOf(wait, maxOf(0L, dueAt - nowMs))
        if (wait == Long.MAX_VALUE) return WAIT_FOREVER
        return minOf(wait, Int.MAX_VALUE.toLong()).toInt()
    }

    companion object {
        /** [flushDueAtMs] 的"现在没有要写的"。 */
        const val NOTHING_DUE: Long = Long.MIN_VALUE

        /** poll 的"不限时"。 */
        const val WAIT_FOREVER: Int = -1

        /** 清理最多多久做一次。会话最短的期限是几十秒，10 秒查一次足够及时。 */
        const val HOUSEKEEPING_EVERY_MS: Long = 10_000
    }
}
