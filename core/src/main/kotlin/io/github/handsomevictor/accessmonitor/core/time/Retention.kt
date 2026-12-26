package io.github.handsomevictor.accessmonitor.core.time

/** 数据保留多久（设置页的选项）。 */
enum class RetentionPeriod(val days: Int) {
    DAYS_30(30),
    DAYS_90(90),
    DAYS_365(365),
    ;

    companion object {
        val DEFAULT: RetentionPeriod = DAYS_90
    }
}

/** 数据保留期的计算。 */
object Retention {

    /**
     * 保留期的起点: 时间早于它的记录应该清掉，等于或晚于它的保留。
     *
     * [now] 极小时结果不会溢出，最小是 [Long.MIN_VALUE]。
     */
    fun cutoff(now: Long, period: RetentionPeriod): Long {
        val span = period.days * TimeBuckets.DAY
        return if (now < Long.MIN_VALUE + span) Long.MIN_VALUE else now - span
    }

    /** 只留下保留期内的记录，顺序不变。 */
    fun <T> keep(records: List<T>, now: Long, period: RetentionPeriod, time: (T) -> Long): List<T> {
        val cutoff = cutoff(now, period)
        return records.filter { time(it) >= cutoff }
    }
}
