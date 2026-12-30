package io.github.handsomevictor.accessmonitor.ui.overview

import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.overview.TrafficRange
import io.github.handsomevictor.accessmonitor.ui.feed.FeedSamples
import io.github.handsomevictor.accessmonitor.ui.onboarding.MissingGrants

/** 测试和截图用的例子。名字和数字都是编的。 */
internal object OverviewSamples {

    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR
    private const val MB = 1_000_000L

    const val NOW: Long = FeedSamples.NOW
    const val TODAY: Long = FeedSamples.TODAY

    private const val MAPS = "com.example.maps"
    private const val CHAT = "com.example.chat"
    private const val NOTES = "com.example.notes"
    private const val SERVICE = "com.example.service"
    private const val WEATHER = "com.example.weather"

    /** 七条需要关注的提示（高和中），严重的在前。没展开时只显示前五条。 */
    val alerts: List<AlertRowUi> = listOf(
        AlertRowUi(CHAT, "Example Chat", 1, RuleId.R04, Severity.HIGH),
        AlertRowUi(MAPS, "Example Maps", 1, RuleId.R03, Severity.HIGH),
        AlertRowUi(CHAT, "Example Chat", 1, RuleId.R05, Severity.MEDIUM),
        AlertRowUi(NOTES, "示例笔记", 1, RuleId.R13, Severity.MEDIUM),
        AlertRowUi(SERVICE, SERVICE, 1, RuleId.R21, Severity.MEDIUM),
        AlertRowUi(WEATHER, "Example Weather", 1, RuleId.R14, Severity.MEDIUM),
        AlertRowUi(MAPS, "Example Maps", 1, RuleId.R16, Severity.MEDIUM),
    )

    /** 两条"知道就行"的提示（低和信息）: 另成一组，默认收着。 */
    val noted: List<AlertRowUi> = listOf(
        AlertRowUi(WEATHER, "Example Weather", 1, RuleId.R15, Severity.LOW),
        AlertRowUi(SERVICE, SERVICE, 1, RuleId.R17, Severity.INFO),
    )

    val access: List<AccessRowUi> = listOf(
        AccessRowUi(DataCategory.LOCATION, 3),
        AccessRowUi(DataCategory.CAMERA, 1),
        AccessRowUi(DataCategory.MICROPHONE, 2),
        AccessRowUi(DataCategory.CONTACTS, 1),
        AccessRowUi(DataCategory.CLIPBOARD, 4),
    )

    /** 五行: 一行是几个应用记在一起的，一行后台占全部，一行只占一点点。 */
    val traffic: List<TrafficRowUi> = listOf(
        TrafficRowUi(MAPS, "Example Maps", 1, others = 0, background = 412 * MB, percent = 86, bar = 1f),
        TrafficRowUi(CHAT, "Example Chat", 1, others = 2, background = 120 * MB, percent = 34, bar = 0.29f),
        TrafficRowUi(NOTES, "示例笔记", 1, others = 0, background = 18_400_000, percent = 100, bar = 0.045f),
        TrafficRowUi(SERVICE, SERVICE, 1, others = 0, background = 2_100_000, percent = 12, bar = 0.005f),
        TrafficRowUi(WEATHER, "Example Weather", 1, others = 0, background = 640_000, percent = 1, bar = 0.0016f),
    )

    /** 今天四条、昨天一条。 */
    val changes: List<ChangeRowUi> =
        FeedSamples.today.rows.map { ChangeRowUi(it, TODAY) } + ChangeRowUi(FeedSamples.yesterday.rows.first(), TODAY - 1)

    /** 更早的一条（右边写日期）。 */
    val oldChange: ChangeRowUi = ChangeRowUi(FeedSamples.earlier.rows.first(), TODAY - 5)

    /** 7 天那一档从什么时候算起（UTC 零点）。 */
    val weekStart: Long = (TODAY - 6) * DAY

    fun state(
        alerts: List<AlertRowUi> = this.alerts.take(5),
        alertCount: Int = this.alerts.size,
        alertsExpanded: Boolean = false,
        noted: List<AlertRowUi> = this.noted,
        notedExpanded: Boolean = false,
        access: List<AccessRowUi> = this.access,
        traffic: List<TrafficRowUi> = this.traffic,
        changes: List<ChangeRowUi> = this.changes,
        loading: Boolean = false,
        everRefreshed: Boolean = true,
        lastRefresh: Long? = NOW - 12 * 60_000L,
        lastRefreshDay: Long = TODAY,
        appCount: Int = 128,
        missingGrants: MissingGrants? = null,
        appsUnreadable: Reading.Reason? = null,
        appsLastOk: Long? = null,
        accessUnreadable: Reading.Reason? = null,
        trafficUnreadable: Reading.Reason? = null,
        range: TrafficRange = TrafficRange.WEEK,
        trafficSince: Long = weekStart,
        trafficRecordedSince: Long? = null,
        refreshing: Boolean = false,
        refreshFailed: Boolean = false,
    ) = OverviewUiState(
        loading = loading,
        everRefreshed = everRefreshed,
        lastRefresh = lastRefresh,
        lastRefreshDay = lastRefreshDay,
        today = TODAY,
        appCount = appCount,
        missingGrants = missingGrants,
        appsUnreadable = appsUnreadable,
        appsLastOk = appsLastOk,
        alerts = alerts,
        alertCount = alertCount,
        alertsExpanded = alertsExpanded,
        noted = noted,
        notedExpanded = notedExpanded,
        accessUnreadable = accessUnreadable,
        access = if (accessUnreadable != null) emptyList() else access,
        trafficUnreadable = trafficUnreadable,
        range = range,
        traffic = if (trafficUnreadable != null) emptyList() else traffic,
        trafficSince = trafficSince,
        trafficRecordedSince = trafficRecordedSince,
        changes = changes,
        refreshing = refreshing,
        refreshFailed = refreshFailed,
    )

    /** 两项授权都没给: 访问记录和流量两张卡片都说要授权，"需要关注"说明有些提示出不来。 */
    val noGrants: OverviewUiState = state(
        alerts = alerts.take(1),
        alertCount = 1,
        missingGrants = MissingGrants(usageAccess = true, accessRecords = true),
        accessUnreadable = Reading.Reason.NOT_GRANTED,
        trafficUnreadable = Reading.Reason.NOT_GRANTED,
    )

    /** 检查过，都读得到，什么事都没有。 */
    val allClear: OverviewUiState = state(alerts = emptyList(), alertCount = 0, noted = emptyList(), access = emptyList(), traffic = emptyList(), changes = emptyList())

    /** 一次都没检查过。 */
    val unchecked: OverviewUiState = OverviewUiState(loading = false, everRefreshed = false, today = TODAY)
}
