package io.github.handsomevictor.accessmonitor.core.time

import java.time.Instant
import java.time.ZoneId

/** 一段时间 [[start], [end])，毫秒时间戳。 */
data class TimeBucket(val start: Long, val end: Long) {
    operator fun contains(time: Long): Boolean = time in start until end
}

/**
 * 时间分桶: 把一段时间切成连续的桶，再把带时间的数值加到各自的桶里。图表用。
 *
 * 所有函数只看传进来的参数，不读系统时间。
 */
object TimeBuckets {

    const val MINUTE: Long = 60_000L
    const val HOUR: Long = 60 * MINUTE
    const val DAY: Long = 24 * HOUR

    /** 一次最多切多少个桶。超过说明参数错了（比如时间范围是几百年）。 */
    const val MAX_BUCKETS: Int = 10_000

    /**
     * 把 [[start], [end]) 切成每个长 [size] 毫秒的桶，边界对齐到 [size] 的整数倍。
     *
     * 结果首尾相接，完整盖住 [[start], [end])。[end] 不大于 [start] 时返回空表。
     *
     * @throws IllegalArgumentException [size] 不是正数，或者桶数超过 [MAX_BUCKETS]。
     */
    fun fixed(start: Long, end: Long, size: Long): List<TimeBucket> {
        require(size > 0) { "桶的长度必须是正数: $size" }
        if (end <= start) return emptyList()
        val first = Math.floorDiv(start, size)
        val last = Math.floorDiv(end - 1, size)
        // last - first 溢出时会变成负数，一并拒绝。
        val span = last - first
        require(span in 0 until MAX_BUCKETS) { "桶太多" }
        // 第一个桶的左边界或最后一个桶的右边界可能超出 Long 的范围，这种输入直接拒绝。
        return inRange {
            val origin = Math.multiplyExact(first, size)
            Math.addExact(origin, Math.multiplyExact(span + 1, size))
            (0..span.toInt()).map { i -> TimeBucket(origin + i * size, origin + (i + 1) * size) }
        }
    }

    /**
     * 把 [[start], [end]) 按 [zone] 时区的自然日切开。换夏令时的那天可能是 23 或 25 小时。
     *
     * @throws IllegalArgumentException 天数超过 [MAX_BUCKETS]。
     */
    fun days(start: Long, end: Long, zone: ZoneId): List<TimeBucket> {
        if (end <= start) return emptyList()
        require((end - 1) / DAY - start / DAY < MAX_BUCKETS) { "天数太多" }
        return inRange {
            var day = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
            var dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val buckets = ArrayList<TimeBucket>()
            while (dayStart < end) {
                day = day.plusDays(1)
                val nextStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
                buckets += TimeBucket(dayStart, nextStart)
                require(buckets.size <= MAX_BUCKETS) { "天数太多" }
                dayStart = nextStart
            }
            buckets
        }
    }

    /** 时间超出能表示的范围时，统一报成参数错误。 */
    private inline fun <T> inRange(block: () -> T): T = try {
        block()
    } catch (e: ArithmeticException) {
        throw IllegalArgumentException("时间超出范围", e)
    } catch (e: java.time.DateTimeException) {
        throw IllegalArgumentException("时间超出范围", e)
    }

    /**
     * 把 [items] 的数值按时间加到 [buckets] 里，返回每个桶的总和（和 [buckets] 一一对应）。
     *
     * [buckets] 必须按时间排好并且首尾相接（[fixed] 和 [days] 的结果满足）。
     * 时间落在所有桶之外的项不计入。
     */
    fun <T> sum(buckets: List<TimeBucket>, items: Iterable<T>, time: (T) -> Long, value: (T) -> Long): LongArray {
        val sums = LongArray(buckets.size)
        if (buckets.isEmpty()) return sums
        for (item in items) {
            val index = indexOf(buckets, time(item))
            if (index >= 0) sums[index] += value(item)
        }
        return sums
    }

    /** [time] 落在第几个桶。不在任何桶里时返回 -1。 */
    fun indexOf(buckets: List<TimeBucket>, time: Long): Int {
        var low = 0
        var high = buckets.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val bucket = buckets[mid]
            when {
                time < bucket.start -> high = mid - 1
                time >= bucket.end -> low = mid + 1
                else -> return mid
            }
        }
        return -1
    }
}
