package io.github.handsomevictor.accessmonitor.core.chart

import kotlin.math.roundToInt

/** 一部分占全部的多少。比例条和"占百分之几"都用它，两处的数对得上。 */
object Share {

    private const val FULL = 100

    /** [part] 占 [total] 的比例，0 到 1。 */
    fun fraction(part: Long, total: Long): Float =
        if (total <= 0 || part <= 0) 0f else (part.toDouble() / total).toFloat().coerceIn(0f, 1f)

    /**
     * [part] 占 [total] 的百分之几。
     *
     * 有一点的最少写 1，没到全部的最多写 99: 四舍五入不能把"有"写成"没有"，也不能把"几乎全部"写成"全部"。
     */
    fun percent(part: Long, total: Long): Int = when {
        total <= 0 || part <= 0 -> 0
        part >= total -> FULL
        else -> (part.toDouble() / total * FULL).roundToInt().coerceIn(1, FULL - 1)
    }
}
