package io.github.handsomevictor.accessmonitor.ui.charts

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.chart.BarChartData
import io.github.handsomevictor.accessmonitor.core.chart.BarCharts
import io.github.handsomevictor.accessmonitor.core.chart.TimeWindow
import io.github.handsomevictor.accessmonitor.core.chart.Timeline
import io.github.handsomevictor.accessmonitor.core.chart.TimelineData
import io.github.handsomevictor.accessmonitor.core.chart.TrafficSplit
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpEventSource
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import java.time.ZoneOffset

/** 图表的测试和截图用的例子。名字、时间和数字都是编的。 */
internal object ChartSamples {

    const val MINUTE: Long = 60_000L
    const val HOUR: Long = 60 * MINUTE
    const val DAY: Long = 24 * HOUR

    /** 例子里的"现在": 六月十五日中午（UTC），和详情页的例子用的是同一个时刻。 */
    const val NOW: Long = 1_781_524_800_000L

    /** 今天的零点（UTC）。 */
    const val TODAY: Long = NOW - 12 * HOUR

    const val PACKAGE: String = "com.example.chat"
    const val UID: Int = 10_234

    private const val MB = 1_000_000L

    private fun event(op: String, ago: Long, background: Boolean = false, durationMs: Long? = null) =
        OpEvent(PACKAGE, op, NOW - ago, background, OpEventSource.SNAPSHOT, durationMs)

    /** 一周里的访问: 位置前台后台都有，相机只在后台，麦克风有一次带时长，剪贴板一次。 */
    val events: List<OpEvent> = listOf(
        event(OpCatalog.FINE_LOCATION, 5 * HOUR, background = true),
        event(OpCatalog.FINE_LOCATION, 26 * HOUR),
        event(OpCatalog.COARSE_LOCATION, 26 * HOUR),
        event(OpCatalog.FINE_LOCATION, 2 * DAY + 3 * HOUR, background = true),
        event(OpCatalog.FINE_LOCATION, 3 * DAY + 8 * HOUR),
        event(OpCatalog.FINE_LOCATION, 4 * DAY + 2 * HOUR, background = true),
        event(OpCatalog.FINE_LOCATION, 4 * DAY + 2 * HOUR),
        event(OpCatalog.FINE_LOCATION, 6 * DAY + 5 * HOUR),
        event(OpCatalog.CAMERA, 3 * HOUR, background = true),
        event(OpCatalog.CAMERA, 5 * DAY + 20 * HOUR, background = true),
        event(OpCatalog.RECORD_AUDIO, 2 * DAY, durationMs = 3 * HOUR),
        event(OpCatalog.RECORD_AUDIO, 20 * HOUR, durationMs = 90 * MINUTE),
        event(OpCatalog.RECORD_AUDIO, 4 * DAY + 10 * HOUR),
        event(OpCatalog.READ_CLIPBOARD, 6 * HOUR),
    )

    /** 从现在往前数 [days] 天的时间线。 */
    fun timeline(days: Int = 7, events: List<OpEvent> = this.events): TimelineData =
        Timeline.build(events, TimeWindow(NOW + 1 - days * DAY, NOW + 1))

    /** 位置那一行里 26 小时前的那次前台访问（两个操作合成的一个标记）。 */
    val LOCATION_FOREGROUND = ChartSelection(row = 0, time = NOW - 26 * HOUR, series = Timeline.FOREGROUND)

    /**
     * 30 天的流量。每天的数按固定的式子算出来，高高低低，有几天是 0。
     * 第 [offset] 天前（0 是今天）: Wi-Fi 和移动网络各一条，前台后台都有。
     */
    val net: List<NetUsage> = (0 until 30).flatMap { offset ->
        val day = TODAY - offset * DAY
        val wave = (offset * 37 + 11) % 17
        if (wave < 2) {
            emptyList()
        } else {
            listOf(
                NetUsage(UID, day, day + DAY, NetworkType.WIFI, rxForeground = wave * 9 * MB, txForeground = wave * MB, rxBackground = (17 - wave) * 2 * MB, txBackground = MB / 2),
                NetUsage(UID, day, day + DAY, NetworkType.MOBILE, rxForeground = (wave % 5) * 3 * MB, rxBackground = (wave % 7) * MB),
            )
        }
    }

    /**
     * 按天的流量柱状图。
     *
     * @param recordedDays 存档有多少天。比 [days] 少时，前面的几天是"没有记录"。
     */
    fun traffic(
        days: Int = 30,
        split: TrafficSplit = TrafficSplit.GROUND,
        recordedDays: Int = 24,
        usage: List<NetUsage> = net,
    ): BarChartData {
        val since = BarCharts.trafficSince(NOW, days)
        val recordedSince = BarCharts.trafficSince(NOW, recordedDays)
        return BarCharts.traffic(usage.filter { it.startTime >= recordedSince }, since, NOW, split, recordedSince)
    }

    /** 30 天里每天用了多久。有几天没打开。 */
    val usageDays: List<UsageDay> = (0 until 30).mapNotNull { offset ->
        val day = TODAY - offset * DAY
        val wave = (offset * 29 + 5) % 13
        if (wave < 3) {
            null
        } else {
            UsageDay(PACKAGE, day, day + DAY, foregroundMs = wave * 9 * MINUTE + offset % 4 * MINUTE, foregroundServiceMs = if (wave > 10) 20 * MINUTE else 0, lastUsed = day + 9 * HOUR + wave * 30 * MINUTE)
        }
    }

    /** 按天的使用时长柱状图。 */
    fun usage(days: Int = 30, recordedDays: Int = 21, list: List<UsageDay> = usageDays): BarChartData {
        val since = BarCharts.usageSince(NOW, days, ZoneOffset.UTC)
        val recordedSince = BarCharts.usageSince(NOW, recordedDays, ZoneOffset.UTC)
        return BarCharts.usage(list.filter { it.startTime >= recordedSince }, since, NOW, ZoneOffset.UTC, recordedSince)
    }

    /** 数值差得很远的一周: 有一天只有 1 KB，有一天 5 GB。 */
    val wideSpan: BarChartData = BarCharts.traffic(
        listOf(
            NetUsage(UID, TODAY - 5 * DAY, TODAY - 4 * DAY, NetworkType.WIFI, rxForeground = 600, rxBackground = 400),
            NetUsage(UID, TODAY - 3 * DAY, TODAY - 2 * DAY, NetworkType.WIFI, rxForeground = 4_200 * MB, rxBackground = 800 * MB),
            NetUsage(UID, TODAY - DAY, TODAY, NetworkType.WIFI, rxForeground = 120 * MB, rxBackground = 30 * MB),
        ),
        BarCharts.trafficSince(NOW, 7),
        NOW,
        TrafficSplit.GROUND,
        BarCharts.trafficSince(NOW, 7),
    )

    /** 只有一天有数的一周。 */
    val singleDay: BarChartData = BarCharts.traffic(
        listOf(NetUsage(UID, TODAY, TODAY + DAY, NetworkType.WIFI, rxForeground = 12 * MB, rxBackground = 3 * MB)),
        BarCharts.trafficSince(NOW, 7),
        NOW,
        TrafficSplit.GROUND,
        BarCharts.trafficSince(NOW, 7),
    )
}
