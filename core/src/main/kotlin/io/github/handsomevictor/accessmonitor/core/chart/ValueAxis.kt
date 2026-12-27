package io.github.handsomevictor.accessmonitor.core.chart

import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets

/** 柱状图竖轴上的数是什么。决定刻度取哪些"整"数。 */
enum class ValueUnit {
    /** 字节数，1000 进位。 */
    BYTES,

    /** 时长，毫秒。 */
    DURATION,
}

/**
 * 竖轴: 最上面是 [top]，[ticks] 是要画刻度线的数值（从小到大，第一个是 0，最后一个是 [top]）。
 */
data class ValueAxis(val top: Long, val ticks: List<Long>)

/**
 * 给竖轴挑刻度: 最上面的数不小于图里最大的数，并且是一个念得出来的整数（"500 MB""2 小时"），不是"483 MB"。
 *
 * 一共三条刻度线: 0、一半、最上面。再多的话字体放大以后会挤在一起。
 */
object ValueAxes {

    fun of(unit: ValueUnit, max: Long): ValueAxis = when (unit) {
        ValueUnit.BYTES -> bytes(max)
        ValueUnit.DURATION -> duration(max)
    }

    /** 字节数的竖轴。一格的大小取 1、1.5、2、2.5、3、4、5、7.5 乘以 10 的几次方: 和 1000 进位的单位对得上。 */
    fun bytes(max: Long): ValueAxis = axis(max, BYTE_STEPS)

    /** 时长的竖轴。一格的大小取几分钟、几小时这样的数。 */
    fun duration(maxMs: Long): ValueAxis = axis(maxMs, DURATION_STEPS)

    private fun axis(max: Long, steps: List<Long>): ValueAxis {
        val need = max.coerceAtLeast(0)
        // 两格盖住最大的数: 一格至少是它的一半（向上取整）。
        val half = need / 2 + need % 2
        val step = steps.firstOrNull { it >= half } ?: return ValueAxis(Long.MAX_VALUE, listOf(0, Long.MAX_VALUE / 2, Long.MAX_VALUE))
        return ValueAxis(step * 2, listOf(0, step, step * 2))
    }

    /** 1 到 5，然后是 10、15、20、25、30、40、50、75，再各乘 10、100……一直到两格不超出 Long 的范围。 */
    private val BYTE_STEPS: List<Long> = buildList {
        addAll(listOf(1L, 2L, 3L, 4L, 5L))
        val scales = generateSequence(1L) { scale -> if (scale <= Long.MAX_VALUE / 100) scale * 10 else null }
        for (scale in scales) {
            for (base in listOf(10L, 15L, 20L, 25L, 30L, 40L, 50L, 75L)) {
                if (base <= Long.MAX_VALUE / 2 / scale) add(base * scale)
            }
        }
    }

    /** 最小一格 1 分钟。超过 12 小时的（一天的时长不会超过 24 小时，正常用不到）按 1、2、4……天往上加。 */
    private val DURATION_STEPS: List<Long> = buildList {
        for (minutes in listOf(1L, 2L, 5L, 10L, 15L, 30L)) add(minutes * TimeBuckets.MINUTE)
        for (hours in listOf(1L, 2L, 3L, 4L, 6L, 8L, 12L)) add(hours * TimeBuckets.HOUR)
        for (days in generateSequence(1L) { it * 2 }.takeWhile { it <= MAX_DURATION_DAYS }) add(days * TimeBuckets.DAY)
    }

    private const val MAX_DURATION_DAYS = 1L shl 30
}
