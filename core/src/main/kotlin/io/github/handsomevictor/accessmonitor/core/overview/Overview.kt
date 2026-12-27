package io.github.handsomevictor.accessmonitor.core.overview

import io.github.handsomevictor.accessmonitor.core.feed.FeedEntries
import io.github.handsomevictor.accessmonitor.core.feed.FeedEntry
import io.github.handsomevictor.accessmonitor.core.feed.RecordedChange
import io.github.handsomevictor.accessmonitor.core.list.AppList
import io.github.handsomevictor.accessmonitor.core.list.AppListItem
import io.github.handsomevictor.accessmonitor.core.list.AppSort
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.rules.Findings
import io.github.handsomevictor.accessmonitor.core.rules.Trust
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import java.util.EnumMap
import kotlin.math.roundToInt

/** "需要关注"里的一条: 哪个 App 的哪条提示。 */
data class AlertEntry(val app: AppListItem, val finding: Finding)

/** 一类敏感数据最近被几个 App 访问过。 */
data class AccessCount(val category: DataCategory, val apps: Int)

/**
 * 后台流量的统计范围。
 *
 * 流量是按天（UTC）存的，分不到小时。所以每一档都是"含今天在内的 [days] 个 UTC 天"，从零点算起。
 */
enum class TrafficRange(val days: Int) {
    /**
     * 最近 24 小时。取昨天和今天两天: 一定盖住最近 24 小时，不会少算；多出来的那一段由界面写明从什么时候算起。
     * 只取今天的话，刚过 UTC 零点时几乎是空的，会把"还没到"显示成"没有"。
     */
    DAY(2),

    /** 和应用列表一行摘要里的后台流量是同一个范围，两处的数字对得上。 */
    WEEK(AppList.TRAFFIC_WINDOW_DAYS),
    MONTH(30),
}

/** 一个 UID 在统计范围里的流量（字节）。共用 UID 的几个 App 在系统里就是记在一起的。 */
data class UidTraffic(val uid: Int, val background: Long, val total: Long)

/** "后台流量前几名"里的一行。 */
data class TrafficEntry(
    /** 这一行写的是哪个 App。几个 App 共用 UID 时，是名称排在最前的那个。 */
    val app: AppListItem,

    /** 另外还有几个 App 和它共用 UID。它们的流量合在这一行里，分不开。 */
    val others: Int,
    val background: Long,

    /** 前台加后台。不比 [background] 小。 */
    val total: Long,
) {
    val uid: Int get() = app.uid

    /** 后台占全部流量的比例，0 到 1。 */
    val share: Float get() = if (total <= 0 || background <= 0) 0f else (background.toDouble() / total).toFloat().coerceIn(0f, 1f)

    /**
     * 后台占全部流量的百分之几。
     *
     * 有一点的最少写 1，没到全部的最多写 99: 四舍五入不能把"有"写成"没有"，也不能把"几乎全部"写成"全部"。
     */
    val percent: Int
        get() = when {
            total <= 0 || background <= 0 -> 0
            background >= total -> FULL
            else -> (background.toDouble() / total * FULL).roundToInt().coerceIn(1, FULL - 1)
        }

    private companion object {
        const val FULL = 100
    }
}

/** 总览页四张卡片的计算。纯函数，结果和输入的顺序无关。 */
object Overview {

    /** "需要关注"先显示几条，其余的要展开才看得到。 */
    const val ALERT_LIMIT: Int = 5

    /** 后台流量列前几名。 */
    const val TRAFFIC_LIMIT: Int = 5

    /** "最近变化"显示几条。 */
    const val CHANGE_LIMIT: Int = 5

    /**
     * 要提示的全部提示: 去掉用户标了"我信任"的，严重的在前；一样严重的按 App 名称，再按规则编号。
     *
     * 不在 [apps] 里的 App（已经卸载）的提示不算: 它说的是一个已经不在手机上的 App。
     *
     * @param names 名称怎么比。界面传按当前语言排序的比较器。
     */
    fun alerts(
        findings: List<Finding>,
        trusted: Set<Trust>,
        apps: List<AppListItem>,
        names: Comparator<String> = String.CASE_INSENSITIVE_ORDER,
    ): List<AlertEntry> {
        val installed = apps.associateBy { it.packageName }
        return Findings.toAlert(findings, trusted)
            .mapNotNull { finding -> installed[finding.packageName]?.let { AlertEntry(it, finding) } }
            .sortedWith(
                compareByDescending<AlertEntry> { it.finding.severity }
                    .thenBy(AppList.order(AppSort.NAME, names)) { it.app }
                    .thenBy { it.finding.rule },
            )
    }

    /** 没展开时只取前 [ALERT_LIMIT] 条。 */
    fun <T> visible(alerts: List<T>, expanded: Boolean): List<T> = if (expanded) alerts else alerts.take(ALERT_LIMIT)

    /**
     * 每类敏感数据从 [since] 起（含）被几个 App 访问过，按类别的固定顺序。没有 App 访问过的类别不在结果里。
     *
     * 和应用列表的"最近访问过"筛选是同一个算法: 这里数出来几个，按这一类筛出来就是几行。
     */
    fun accessCounts(apps: List<AppListItem>, since: Long): List<AccessCount> {
        val counts = EnumMap<DataCategory, Int>(DataCategory::class.java)
        for (app in apps) {
            for ((category, time) in app.lastAccess) {
                if (time >= since) counts[category] = (counts[category] ?: 0) + 1
            }
        }
        return counts.map { (category, count) -> AccessCount(category, count) }
    }

    /** [range] 这一档从哪一天（UTC 零点）开始算。 */
    fun trafficSince(now: Long, range: TrafficRange): Long =
        Math.floorDiv(now, TimeBuckets.DAY) * TimeBuckets.DAY - (range.days - 1) * TimeBuckets.DAY

    /**
     * 后台流量最多的前 [TRAFFIC_LIMIT] 名，多的在前；一样多的按名称。
     *
     * - 没有后台流量的不列。
     * - 流量是按 UID 记的。几个 App 共用一个 UID 时合成一行，不拆（拆不开），也不重复列。
     * - [apps] 里查不到的 UID（系统进程、已经卸载的 App）不列: 说不出它是谁。
     *
     * @param traffic 每个 UID 一项。
     */
    fun topTraffic(
        traffic: List<UidTraffic>,
        apps: List<AppListItem>,
        names: Comparator<String> = String.CASE_INSENSITIVE_ORDER,
    ): List<TrafficEntry> {
        val order = AppList.order(AppSort.NAME, names)
        val byUid = apps.groupBy { it.uid }
        return traffic
            .filter { it.background > 0 }
            .mapNotNull { row ->
                val sharing = byUid[row.uid] ?: return@mapNotNull null
                TrafficEntry(sharing.minWith(order), sharing.size - 1, row.background, maxOf(row.total, row.background))
            }
            .sortedWith(compareByDescending<TrafficEntry> { it.background }.thenBy(order) { it.app })
            .take(TRAFFIC_LIMIT)
    }

    /** 最近的 [CHANGE_LIMIT] 条变化，新的在前。整理的方法和动态页一样（一批权限算一条）。 */
    fun recentChanges(changes: List<RecordedChange>): List<FeedEntry> = FeedEntries.of(changes).take(CHANGE_LIMIT)
}
