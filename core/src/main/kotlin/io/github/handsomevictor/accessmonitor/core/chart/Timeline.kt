package io.github.handsomevictor.accessmonitor.core.chart

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpEventSource
import java.util.EnumMap
import java.util.TreeMap

/**
 * 时间线上的一个标记: 一次访问。
 *
 * 同一类数据、同一时刻、同是前台（或同是后台）的几个操作（比如精确位置和大致位置一起读）合成一个标记。
 */
data class TimelineMark(
    val time: Long,

    /** 这次访问到什么时候为止。没有时长的和 [time] 一样，图上是一个点；有时长的是一段。 */
    val end: Long,
    val background: Boolean,

    /** 是哪些操作（系统的操作名），排好序。 */
    val ops: List<String>,

    /**
     * 这个时间是比较前后两次检查推断出来的，不是系统的历史记录。
     * 推断出来的只知道"那次检查之前的最后一次"，更早的几次看不到。
     */
    val inferred: Boolean,
) {
    /** 属于哪个系列: [Timeline.FOREGROUND] 或 [Timeline.BACKGROUND]。 */
    val series: Int get() = if (background) Timeline.BACKGROUND else Timeline.FOREGROUND

    val durationMs: Long get() = end - time
}

/** 时间线上的一行: 一类数据，和这段时间里它的每一次访问（按时间排）。 */
data class TimelineRow(val category: DataCategory, val marks: List<TimelineMark>) {
    val foreground: Int = marks.count { !it.background }
    val background: Int = marks.size - foreground
}

/** 访问时间线: 一段时间，每类数据一行。这段时间里没有访问的类别不占一行。 */
data class TimelineData(val window: TimeWindow, val rows: List<TimelineRow>) {
    val isEmpty: Boolean get() = rows.isEmpty()

    /** 里面有推断出来的访问。有的话界面要说明"可能不全"。 */
    val inferred: Boolean = rows.any { row -> row.marks.any { it.inferred } }
}

/** 把访问记录整理成时间线，以及"点在哪里算点中了哪个标记"。纯计算。 */
object Timeline {

    /** 系列的编号: 前台的访问。图例和"隐藏哪些系列"都用它。 */
    const val FOREGROUND: Int = 0

    /** 系列的编号: 后台的访问。 */
    const val BACKGROUND: Int = 1

    /**
     * [events] 里落在 [window] 之内的访问，按数据的类别分行（类别的固定顺序），每行按时间排。
     *
     * - 不认识的操作（不属于任何一类数据）不画: 说不出它是什么。
     * - 时长是负数的当成没有时长；一段访问最晚画到 [window] 的结尾。
     * - 结果和 [events] 的顺序无关。
     */
    fun build(events: List<OpEvent>, window: TimeWindow): TimelineData {
        val rows = EnumMap<DataCategory, TreeMap<Long, Array<Pending?>>>(DataCategory::class.java)
        for (event in events) {
            if (event.time !in window) continue
            val category = OpCatalog.categoryOf(event.op) ?: continue
            val slot = rows.getOrPut(category) { TreeMap() }.getOrPut(event.time) { arrayOfNulls(2) }
            val index = if (event.background) BACKGROUND else FOREGROUND
            val pending = slot[index] ?: Pending().also { slot[index] = it }
            pending.ops += event.op
            pending.durationMs = maxOf(pending.durationMs, event.durationMs ?: 0)
            pending.inferred = pending.inferred || event.source == OpEventSource.SNAPSHOT
        }
        return TimelineData(
            window,
            rows.map { (category, times) ->
                TimelineRow(
                    category,
                    times.flatMap { (time, slot) ->
                        slot.mapIndexedNotNull { index, pending ->
                            if (pending == null) return@mapIndexedNotNull null
                            // 时长再长也只画到这段时间的结尾，相加时不会超出范围。
                            val end = time + pending.durationMs.coerceIn(0, window.end - time)
                            TimelineMark(time, end, index == BACKGROUND, pending.ops.sorted(), pending.inferred)
                        }
                    },
                )
            },
        )
    }

    /**
     * 点在 [x] 这个位置（0 是 [visible] 的开头，1 是结尾）时点中了 [marks] 里的哪一个。没点中返回 -1。
     *
     * - 只在看得见的标记里找: 和 [visible] 有重叠，并且它的系列没有被隐藏。
     * - 离得最近的那个；一样近时取时间靠后的。离得比 [tolerance] 还远就算没点中。
     */
    fun hit(marks: List<TimelineMark>, visible: TimeWindow, hidden: Set<Int>, x: Float, tolerance: Float): Int {
        if (x.isNaN()) return -1
        var best = -1
        var bestDistance = Float.POSITIVE_INFINITY
        for (index in marks.indices) {
            val mark = marks[index]
            if (!visible.overlaps(mark.time, mark.end) || mark.series in hidden) continue
            val from = visible.fraction(mark.time)
            val to = visible.fraction(mark.end)
            val distance = when {
                x < from -> from - x
                x > to -> x - to
                else -> 0f
            }
            if (distance <= tolerance && distance <= bestDistance) {
                best = index
                bestDistance = distance
            }
        }
        return best
    }

    private class Pending {
        val ops = HashSet<String>()
        var durationMs = 0L
        var inferred = false
    }
}
