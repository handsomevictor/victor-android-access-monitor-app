package io.github.handsomevictor.accessmonitor.ui.capture

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.capture.AppGroup
import io.github.handsomevictor.accessmonitor.core.capture.ConnectionLine
import io.github.handsomevictor.accessmonitor.core.capture.Endpoint
import io.github.handsomevictor.accessmonitor.core.capture.SeenLine
import io.github.handsomevictor.accessmonitor.core.capture.SessionLine
import io.github.handsomevictor.accessmonitor.core.capture.Traffic
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.ui.charts.ChartText
import io.github.handsomevictor.accessmonitor.ui.components.WhenText
import java.time.ZoneId

/**
 * 抓包记录要写成文字的地方都在这里: 抓包页的"以前的抓包"、抓包结果页、详情页的"连接记录"。
 *
 * 时间、时长、字节数的写法和别的页面用同一套（[WhenText]、[ChartText]）。
 * 不是 Composable，所以可以直接在测试里用，也可以在 `remember` 里用。
 *
 * @param resources 当前语言的资源。
 * @param zone 时间按哪个时区写。
 */
// 同一种语言、同一个时区下，同样的输入永远给出同样的文字；里面没有会变的状态。
@Stable
class CaptureText(private val resources: Resources, zone: ZoneId = ZoneId.systemDefault()) {

    private val whenText = WhenText(resources, zone)
    private val chartText = ChartText(resources, zone)

    private fun text(@StringRes id: Int, vararg args: Any): String = resources.getString(id, *args)

    /** 带数量的句子。数量比 Int 的上限还大时，单复数按上限选，数字照原样写。 */
    private fun plural(@PluralsRes id: Int, count: Long, vararg args: Any): String =
        resources.getQuantityString(id, count.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), count, *args)

    private fun joined(vararg parts: String?): String = parts.filterNotNull().joinToString(SEPARATOR)

    private fun lines(vararg parts: String?): String = parts.filterNotNull().joinToString("\n")

    fun bytes(value: Long): String = chartText.bytes(value)

    // ---------------------------------------------------------------- 一次抓包

    /** 什么时候开始的，单独成行: "今天 09:00"。 */
    fun started(line: SessionLine, today: Long): String = whenText.moment(line.startedAt, today, sentenceStart = true)

    /** 什么时候开始的，放在一句话中间。 */
    fun startedInline(startedAt: Long, today: Long): String = whenText.moment(startedAt, today)

    /**
     * 持续了多久: "30 分钟"。没有正常结束的不知道，是 null。
     * 开始和结束在同一刻的写"不到 1 分钟"，不写成 0。
     */
    fun duration(line: SessionLine): String? = line.durationMs?.let { chartText.duration(it.coerceAtLeast(1)) }

    /** 抓了哪些应用: "全部应用""选中的 3 个应用"。 */
    fun scope(line: SessionLine): String {
        val selected = line.selectedApps ?: return text(R.string.capture_scope_all)
        return plural(R.plurals.capture_scope_selected, selected.toLong())
    }

    /** 记到了什么: "3 个应用 · 12 个域名 · 2 个不知道域名的地址"。一条连接都没有时是"没有记到连接"。 */
    fun found(line: SessionLine): String {
        if (line.empty) return text(R.string.capture_no_connections)
        return joined(
            // 一个认得出的应用都没有时，写"认不出是哪个应用"，不写"0 个应用"。
            if (line.apps > 0) plural(R.plurals.capture_count_apps, line.apps.toLong()) else text(R.string.capture_unknown_app),
            hosts(line.hosts),
            addresses(line.bareAddresses),
        )
    }

    /** 列表里一次抓包的摘要: 第一行是多久、抓了谁，第二行是记到了什么、多少流量。 */
    fun sessionSummary(line: SessionLine): String = lines(
        joined(duration(line)?.let { text(R.string.capture_duration, it) } ?: text(R.string.capture_unfinished), scope(line)),
        if (line.empty) found(line) else joined(found(line), bytes(line.traffic.bytes)),
    )

    /** 一共多少流量，发出、收到各多少。 */
    fun trafficValue(traffic: Traffic): String =
        text(R.string.session_traffic_value, bytes(traffic.bytes), bytes(traffic.bytesUp), bytes(traffic.bytesDown))

    /** 删除之前说明删的是哪一次。 */
    fun deleteDeleted(line: SessionLine, today: Long): String = text(R.string.session_delete_deleted, startedInline(line.startedAt, today))

    // ---------------------------------------------------------------- 一个应用、一个域名、一个地址

    /** 应用那一行的摘要: "4 个域名 · 1 个不知道域名的地址 · 3.1 MB"。 */
    fun groupSummary(group: AppGroup): String =
        joined(hosts(group.hosts.size), addresses(group.addresses.size), bytes(group.traffic.bytes))

    /**
     * 一个域名（或一个地址）那一行的摘要: 几次连接、收发多少；从什么时候到什么时候；域名是怎么知道的。
     * 只有地址的那些行不写最后一句: 它们上面已经有一段说明。
     */
    fun lineSummary(line: ConnectionLine, today: Long): String = lines(
        amounts(line.traffic),
        timeRange(line.firstSeen, line.lastSeen, today),
        if (line.source == HostSource.NONE) null else source(line.source),
    )

    /** 一个具体的地址: "192.0.2.10，端口 443（TCP）"。 */
    fun endpointTitle(endpoint: Endpoint): String =
        text(R.string.session_endpoint, endpoint.address, endpoint.port, endpoint.protocol.name)

    fun endpointSummary(endpoint: Endpoint, today: Long): String =
        lines(amounts(endpoint.traffic), timeRange(endpoint.firstSeen, endpoint.lastSeen, today))

    /** 域名是怎么知道的。 */
    fun source(source: HostSource): String = text(
        when (source) {
            HostSource.SNI -> R.string.capture_source_sni
            HostSource.DNS -> R.string.capture_source_dns
            HostSource.HTTP_HOST -> R.string.capture_source_http
            HostSource.NONE -> R.string.capture_source_none
        },
    )

    /**
     * 从什么时候到什么时候。同一天的，后一个只写几点几分；写出来一样的（同一分钟）只写一个。
     */
    fun timeRange(first: Long, last: Long, today: Long): String {
        val from = whenText.moment(first, today, sentenceStart = true)
        val sameDay = whenText.dayOf(first) == whenText.dayOf(last)
        if (sameDay && whenText.clock(first) == whenText.clock(last)) return from
        return text(R.string.capture_time_range, from, if (sameDay) whenText.clock(last) else whenText.moment(last, today))
    }

    // ---------------------------------------------------------------- 详情页的"连接记录"

    /** 这些记录来自几次抓包。 */
    fun connectionsIntro(sessions: Int): String = plural(R.plurals.detail_connections_intro, sessions.toLong())

    /** "查看全部 12 条"。 */
    fun showAll(count: Int): String = plural(R.plurals.detail_connections_show_all, count.toLong())

    /**
     * 详情页里一个域名（或地址）那一行的摘要: 几次连接、收发多少；最近一次是什么时候；是哪次抓包里见到的。
     * 只有地址的再加一句"不知道域名"。
     */
    fun seenSummary(line: SeenLine, today: Long): String {
        val started = line.lastSessionStartedAt?.let { startedInline(it, today) }
        return lines(
            amounts(line.traffic),
            text(R.string.detail_connections_last, whenText.moment(line.lastSeen, today)),
            when {
                // 那次会话读不出来时不知道它是什么时候开始的，只说见过几次。
                started == null -> plural(R.plurals.detail_connections_seen_count, line.sessions.toLong())
                line.sessions == 1 -> text(R.string.detail_connections_from, started)
                else -> plural(R.plurals.detail_connections_seen_in, line.sessions.toLong(), started)
            },
            if (line.addressOnly) source(HostSource.NONE) else null,
        )
    }

    private fun amounts(traffic: Traffic): String = joined(
        plural(R.plurals.capture_count_connections, traffic.connections),
        text(R.string.capture_sent_received, bytes(traffic.bytesUp), bytes(traffic.bytesDown)),
    )

    private fun hosts(count: Int): String? = if (count > 0) plural(R.plurals.capture_count_hosts, count.toLong()) else null

    private fun addresses(count: Int): String? = if (count > 0) plural(R.plurals.capture_count_addresses, count.toLong()) else null

    companion object {
        private const val SEPARATOR = " · "

        /**
         * 域名和地址里没有空格，一行放不下时会从中间随便一处断开。在每个点和冒号后面加一个看不见的断行位置，
         * 就在点（或冒号）后面断。只用在显示上: 读屏念的文字另外给，不带这些看不见的字符。
         */
        fun breakable(name: String): String = name.replace(".", ".\u200B").replace(":", ":\u200B")
    }
}
