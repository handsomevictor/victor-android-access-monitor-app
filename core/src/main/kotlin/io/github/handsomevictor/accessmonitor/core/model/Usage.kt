package io.github.handsomevictor.accessmonitor.core.model

enum class NetworkType { WIFI, MOBILE }

/**
 * 一个 UID 在一段时间里的流量（数据源 S5）。
 *
 * 统计单位是 UID，不是包名: 共用 UID 的 App 会合在一起。
 * 时间段是 [[startTime], [endTime])，毫秒时间戳。系统的明细大约 2 小时一段；按天存档时是一天一段。
 */
data class NetUsage(
    val uid: Int,
    val startTime: Long,
    val endTime: Long,
    val network: NetworkType,
    val rxForeground: Long = 0,
    val txForeground: Long = 0,
    val rxBackground: Long = 0,
    val txBackground: Long = 0,
) {
    /** 后台的上行加下行。负数当成 0；加起来超出范围时取最大值，不会绕回成负数。 */
    val background: Long get() = sum(rxBackground, txBackground)

    /** 全部流量。算法同上。 */
    val total: Long get() = sum(rxForeground, txForeground, rxBackground, txBackground)

    private fun sum(vararg values: Long): Long {
        var sum = 0L
        for (value in values) {
            val next = sum + value.coerceAtLeast(0)
            sum = if (next < 0) Long.MAX_VALUE else next
        }
        return sum
    }
}

/**
 * 一个 App 在一天里的使用情况（数据源 S6）。
 *
 * 这一天是 [[startTime], [endTime])，毫秒时间戳，由系统按手机当时的时区划分。
 */
data class UsageDay(
    val packageName: String,
    val startTime: Long,
    val endTime: Long,

    /** 这一天里在前台（用户看得见）的总时长。 */
    val foregroundMs: Long,
    val foregroundServiceMs: Long = 0,

    /** 这一天里最后一次被用户打开的时间。没有打开过时是 null。 */
    val lastUsed: Long? = null,
)
