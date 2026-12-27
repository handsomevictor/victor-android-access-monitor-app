package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.runtime.Immutable
import io.github.handsomevictor.accessmonitor.core.chart.BarChartData
import io.github.handsomevictor.accessmonitor.core.chart.TimelineData
import io.github.handsomevictor.accessmonitor.core.chart.UsageTotals
import io.github.handsomevictor.accessmonitor.core.model.Reading

/**
 * 详情页上一个带图的分区现在是什么情况。
 *
 * 读不到（没授权、系统不支持、调用失败）和"读到了，但是没有"是两回事: 读不到时不画图，写明原因。
 */
@Immutable
sealed interface SectionUi<out T> {
    /** 数据库的结果还没到。 */
    data object Loading : SectionUi<Nothing>

    /** 这一项数据现在读不到，数据库里的是以前的: 不拿它画图。 */
    data class Unreadable(val reason: Reading.Reason) : SectionUi<Nothing>

    data class Ready<T>(val content: T) : SectionUi<T>
}

/** 访问时间线分区的内容。 */
@Immutable
data class TimelineUi(
    val data: TimelineData,

    /** 访问记录从什么时候起才不间断。比图的范围开始得晚时才有值: 这时更早的可能不全，要说明。 */
    val recordedSince: Long?,
)

/** 流量分区的内容。 */
@Immutable
data class TrafficUi(
    /** 按天的柱，已经按选中的分法（前台后台，或者网络）分好系列。 */
    val chart: BarChartData,

    /** 这段时间后台一共多少、前台一共多少。不管图按什么分，合计那一行都按前台后台写。 */
    val background: Long,
    val foreground: Long,

    /** 另外还有几个应用和它的流量记在一起。 */
    val others: Int,

    /** 流量的存档从哪一天才开始有。比图的范围开始得晚时才有值。 */
    val recordedSince: Long?,

    /** 流量的一天从什么时候开始（一个 UTC 零点）。手机的时区正好是 UTC 时是 null: 那就是通常说的一天，不用解释。 */
    val dayBoundary: Long?,
) {
    val total: Long get() = chart.total
}

/** 使用时长分区的内容。 */
@Immutable
data class UsageUi(
    val chart: BarChartData,
    val totals: UsageTotals,

    /** 使用情况的存档从什么时候才开始有。比图的范围开始得晚时才有值。 */
    val recordedSince: Long?,
)
