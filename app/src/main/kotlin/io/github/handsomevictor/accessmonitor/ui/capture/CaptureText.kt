package io.github.handsomevictor.accessmonitor.ui.capture

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.capture.CaptureDefaults
import io.github.handsomevictor.accessmonitor.core.capture.AppGroup
import io.github.handsomevictor.accessmonitor.core.capture.ConnectionLine
import io.github.handsomevictor.accessmonitor.core.capture.Endpoint
import io.github.handsomevictor.accessmonitor.core.capture.SeenLine
import io.github.handsomevictor.accessmonitor.core.capture.SessionLine
import io.github.handsomevictor.accessmonitor.core.capture.SessionSort
import io.github.handsomevictor.accessmonitor.core.capture.Traffic
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.ui.charts.ChartText
import io.github.handsomevictor.accessmonitor.ui.components.WhenText
import java.time.ZoneId

/**
 * 抓包要写成文字的地方都在这里: 抓包页（开始之前的选择、正在抓的样子、"以前的抓包"）、抓包结果页、详情页的"连接记录"。
 *
 * 时间、时长、字节数的写法和别的页面用同一套（[WhenText]、[ChartText]）。
 * 不是 Composable，所以可以直接在测试里用，也可以在 `remember` 里用。
 *
 * @param resources 当前语言的资源。
 * @param zone 时间按哪个时区写。
 * @param stacked 并排写的几项（"3 个应用 · 12 个域名"）改成各占一行，不用分隔点。字体放得很大时用:
 *   那时一行放不下，分隔点会跟着后一项掉到下一行的行首。
 */
// 同一种语言、同一个时区下，同样的输入永远给出同样的文字；里面没有会变的状态。
@Stable
class CaptureText(private val resources: Resources, zone: ZoneId = ZoneId.systemDefault(), private val stacked: Boolean = false) {

    private val whenText = WhenText(resources, zone)
    private val chartText = ChartText(resources, zone)

    private fun text(@StringRes id: Int, vararg args: Any): String = resources.getString(id, *args)

    /** 带数量的句子。数量比 Int 的上限还大时，单复数按上限选，数字照原样写。 */
    private fun plural(@PluralsRes id: Int, count: Long, vararg args: Any): String =
        resources.getQuantityString(id, count.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), count, *args)

    private fun joined(vararg parts: String?): String = parts.filterNotNull().joinToString(if (stacked) "\n" else SEPARATOR)

    private fun lines(vararg parts: String?): String = parts.filterNotNull().joinToString("\n")

    fun bytes(value: Long): String = chartText.bytes(value)

    // ---------------------------------------------------------------- 开始之前、正在抓

    /** 时长的选项上写什么: "30 分钟""不限时"。 */
    fun durationOption(minutes: Int): String =
        if (minutes == CaptureDefaults.UNLIMITED) text(R.string.capture_option_unlimited) else text(R.string.capture_option_minutes, minutes)

    /**
     * 选了哪些应用，两行: "已选 5 个应用"，下面是名称"甲、乙、丙，还有 2 个"。一个都没选时是"还没有选"。
     *
     * @param names 要写出来的那几个名称。比 [count] 少时，后面写还有几个。
     * @param excluding 挑的是不抓的应用: 第一行写"不抓 5 个应用"。
     */
    fun picked(count: Int, names: List<String>, excluding: Boolean = false): String {
        if (count <= 0) return text(R.string.capture_pick_none)
        return lines(pickedCount(count, excluding), names(names, count))
    }

    /** "已选 5 个应用"；挑的是不抓的应用时是"不抓 5 个应用"。一个都没选时是"还没有选"。 */
    fun pickedCount(count: Int, excluding: Boolean = false): String = when {
        count <= 0 -> text(R.string.capture_pick_none)
        excluding -> plural(R.plurals.capture_except_count, count.toLong())
        else -> plural(R.plurals.capture_pick_count, count.toLong())
    }

    /**
     * 几个名称连成一句: "甲、乙、丙"。一共有 [total] 个而只写出来一部分时: "甲、乙、丙，还有 2 个"。
     * 一个名称都没有时是 null。
     */
    fun names(names: List<String>, total: Int = names.size): String? {
        if (names.isEmpty()) return null
        val listed = names.reduce { all, name -> text(R.string.list_join, all, name) }
        val more = total - names.size
        return if (more > 0) plural(R.plurals.capture_pick_more, more.toLong(), listed) else listed
    }

    /** 正在抓的这一次什么时候停: "今天 10:30 自动停止"。不限时的写明要手动停、在那之前一直耗电。 */
    fun stops(endsAt: Long?, today: Long): String =
        if (endsAt == null) text(R.string.capture_stops_unlimited) else text(R.string.capture_stops_timed, whenText.moment(endsAt, today))

    /** 一个时刻单独成行: "今天 10:00"。 */
    fun moment(time: Long, today: Long): String = whenText.moment(time, today, sentenceStart = true)

    /** 正在抓的这一次目前记到了什么。库里还没有它的记录、或者一条连接都还没有时是"还没有记到连接"。 */
    fun recorded(line: SessionLine?): String = if (line == null || line.empty) text(R.string.capture_recorded_none) else found(line)

    /**
     * 正在抓的这一次，页面上的数是什么时候的: "上次更新 12:01:05"。还没有写过库时是"还没有更新"。
     *
     * 写到秒: 记录隔几秒写一次，只写到分的话刷新前后看不出变化。只写时刻不写日期: 它只在正在抓的时候出现，说的总是刚才。
     */
    fun updated(lastWrittenAt: Long?): String =
        if (lastWrittenAt == null) text(R.string.capture_updated_never) else text(R.string.capture_updated, whenText.clockSeconds(lastWrittenAt))

    /** 结果页里一种排法的名字: "流量""名称""连接数"。 */
    fun sortName(sort: SessionSort): String = text(
        when (sort) {
            SessionSort.TRAFFIC -> R.string.session_sort_traffic
            SessionSort.NAME -> R.string.sort_name
            SessionSort.CONNECTIONS -> R.string.session_sort_connections
        },
    )

    /** 选排序的按钮上写的字: "排序：流量"。 */
    fun sortLabel(sort: SessionSort): String = text(R.string.session_sort, sortName(sort))

    // ---------------------------------------------------------------- 一次抓包

    /** 什么时候开始的，单独成行: "今天 09:00"。 */
    fun started(line: SessionLine, today: Long): String = whenText.moment(line.startedAt, today, sentenceStart = true)

    /** 什么时候开始的，放在一句话中间。 */
    fun startedInline(startedAt: Long, today: Long): String = whenText.moment(startedAt, today)

    /**
     * 持续了多久: "30 分钟"；不限时的可以开很多天，超过 48 小时的写成"40 天 2 小时"。没有正常结束的不知道，是 null。
     * 开始和结束在同一刻的写"不到 1 分钟"，不写成 0。
     */
    fun duration(line: SessionLine): String? = line.durationMs?.let { chartText.longDuration(it.coerceAtLeast(1)) }

    /**
     * 抓了哪些应用: "全部应用"，或者选中的那几个的名称"甲、乙、丙，还有 2 个"。放在写着"抓了哪些应用"的小标题下面。
     *
     * 只写个数的话，过几天回来看已经不记得选的是谁。名称按字母排，最多写 [SCOPE_NAMES] 个。
     *
     * 范围是"全部应用，除了指定的"时只写这一句，不在这里列名称: 没有抓的那几个另起一项写（[excluded]），
     * 接在"除了"后面的话，"还有 2 个"读不出是抓了还是没抓。
     *
     * @param selected 选中的应用（包名）。null 是全部应用，或者全部应用里去掉几个。
     * @param names 包名对应的名称。里面查不到的（已经卸载的、没有名称的）写包名。
     * @param excluded 没有抓的应用（包名）。null 是没有这回事。
     */
    fun scope(selected: Set<String>?, names: Map<String, String> = emptyMap(), excluded: Set<String>? = null): String {
        if (selected == null) return text(if (excluded == null) R.string.capture_scope_all else R.string.capture_scope_all_except)
        return named(selected, names)
    }

    /** 没有抓的是哪些应用: "甲、乙、丙，还有 2 个"。写法和选中的那几个一样。放在写着"没有抓的应用"的小标题下面。 */
    fun excluded(excluded: Set<String>, names: Map<String, String> = emptyMap()): String = named(excluded, names)

    /** 点了名的几个应用的名称，按字母排，最多写 [SCOPE_NAMES] 个；查不到名称的写包名。 */
    private fun named(packages: Set<String>, names: Map<String, String>): String {
        val shown = packages.map { names[it] ?: it }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        return names(shown.take(SCOPE_NAMES), shown.size).orEmpty()
    }

    /** 记到了什么: "3 个应用 · 12 个域名 · 2 个不知道域名的地址"。放在写着"记到了什么"的小标题下面。一条连接都没有时是"没有记到连接"。 */
    fun found(line: SessionLine): String = found(line, R.plurals.capture_count_apps)

    private fun found(line: SessionLine, @PluralsRes apps: Int): String {
        if (line.empty) return text(R.string.capture_no_connections)
        return joined(
            // 一个认得出的应用都没有时，写"认不出是哪个应用"，不写"0 个应用"。
            if (line.apps > 0) plural(apps, line.apps.toLong()) else text(R.string.capture_unknown_app),
            hosts(line.hosts),
            addresses(line.bareAddresses),
        )
    }

    /**
     * 列表里一次抓包的摘要: 第一行是多久、抓的范围，第二行是记到了什么，第三行是多少流量。
     *
     * 这里没有小标题，范围和有连接的应用数挨在一起，各自写明是哪一个。
     * 范围是选中的几个应用、或者全部应用里去掉几个时写出名称，单独一行: 名称接在时长后面一行放不下。
     * 流量单独一行: 接在第二行后面的话，字体大时它会被单独挤到下一行，前面留一个分隔点。
     *
     * @param names 包名对应的名称，见 [scope]。
     */
    fun sessionSummary(line: SessionLine, names: Map<String, String> = emptyMap()): String {
        val lasted = duration(line)?.let { text(R.string.capture_duration, it) } ?: text(R.string.capture_unfinished)
        val selected = line.selected
        val excluded = line.excluded
        return lines(
            if (selected == null && excluded == null) joined(lasted, text(R.string.capture_row_scope_all)) else lasted,
            when {
                selected != null -> text(R.string.capture_row_scope_named, scope(selected, names))
                excluded != null -> text(R.string.capture_row_scope_except, excluded(excluded, names))
                else -> null
            },
            found(line, R.plurals.capture_row_apps),
            if (line.empty) null else trafficLine(line.traffic),
        )
    }

    /** 单独成行的流量: "流量：18 MB"。 */
    private fun trafficLine(traffic: Traffic): String = text(R.string.capture_traffic_line, bytes(traffic.bytes))

    /** 一共多少流量，发出、收到各多少。 */
    fun trafficValue(traffic: Traffic): String =
        text(R.string.session_traffic_value, bytes(traffic.bytes), bytes(traffic.bytesUp), bytes(traffic.bytesDown))

    /** 删除之前说明删的是哪一次。 */
    fun deleteDeleted(line: SessionLine, today: Long): String = text(R.string.session_delete_deleted, startedInline(line.startedAt, today))

    // ---------------------------------------------------------------- 一个应用、一个域名、一个地址

    /**
     * 应用那一行的摘要: 第一行"4 个域名 · 1 个不知道域名的地址"，第二行"流量：3.1 MB"。
     *
     * @param unnamed 应用列表里查不到它的名称，标题写的是包名: 最前面加一行说明。
     * @param sharedNames 这一组是几个应用共用一个身份的: 最前面写它们的名称，多了只写前几个。
     * @param unknown 这一组是"认不出是哪个应用"的，现在收着: 最前面加一行为什么认不出。
     *   这一组常常流量最大，只有数字的话像是有不明的东西在用网；展开以后下面有完整的说明，不用再写。
     * @param connections 把连接次数也写出来。按连接数排的时候用: 不写的话，看不出为什么是这个顺序。
     */
    fun groupSummary(
        group: AppGroup,
        unnamed: Boolean = false,
        sharedNames: List<String> = emptyList(),
        unknown: Boolean = false,
        connections: Boolean = false,
    ): String = lines(
        if (unnamed) text(R.string.session_unnamed_app) else null,
        if (unknown) text(R.string.session_unknown_brief) else null,
        names(sharedNames.take(SHARED_NAMES_IN_SUMMARY), sharedNames.size),
        joined(
            if (connections) plural(R.plurals.capture_count_connections, group.traffic.connections) else null,
            hosts(group.hosts.size),
            addresses(group.addresses.size),
        ).ifEmpty { null },
        trafficLine(group.traffic),
    )

    /**
     * 一个域名（或一个地址）那一行的摘要: 几次连接、收发多少；从什么时候到什么时候；域名是怎么知道的。
     * 最后一句只在不寻常的时候写，见 [source]。
     */
    fun lineSummary(line: ConnectionLine, today: Long): String = lines(
        amounts(line.traffic),
        timeRange(line.firstSeen, line.lastSeen, today),
        source(line.source),
    )

    /** 一个具体的地址: "192.0.2.10，端口 443（TCP）"。 */
    fun endpointTitle(endpoint: Endpoint): String =
        text(R.string.session_endpoint, endpoint.address, endpoint.port, endpoint.protocol.name)

    fun endpointSummary(endpoint: Endpoint, today: Long): String =
        lines(amounts(endpoint.traffic), timeRange(endpoint.firstSeen, endpoint.lastSeen, today))

    /**
     * 域名是怎么知道的。只有不寻常的两种才有话说: 从域名查询推断的（可能不准），和没加密的网页请求里看到的。
     *
     * 建立连接时看到的是最常见的，每一行都写一遍没有信息量，是 null。
     * 只有地址的那些行也是 null: 它们上面已经有一段说明。
     */
    fun source(source: HostSource): String? = when (source) {
        HostSource.DNS -> text(R.string.capture_source_dns)
        HostSource.HTTP_HOST -> text(R.string.capture_source_http)
        HostSource.SNI, HostSource.NONE -> null
    }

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

    /** 详情页里一行的标题: 域名；只有地址的写成"198.51.100.7（不知道域名）"。 */
    fun seenTitle(line: SeenLine): String = seenTitle(line, line.name)

    /** 同 [seenTitle]，名字用 [name] 这个写法（比如加了断行位置的）。 */
    fun seenTitle(line: SeenLine, name: String): String = if (line.addressOnly) text(R.string.detail_connections_address, name) else name

    /**
     * 详情页里一个域名（或地址）那一行的摘要，两行: 几次连接、收发多少；最近一次是什么时候，在不止一次抓包里见过时接着写见过几次。
     *
     * 是哪次抓包不写在这里: 点这一行就去那一次。
     */
    fun seenSummary(line: SeenLine, today: Long): String = lines(
        amounts(line.traffic),
        joined(
            text(R.string.detail_connections_last, whenText.moment(line.lastSeen, today)),
            if (line.sessions > 1) plural(R.plurals.detail_connections_seen_count, line.sessions.toLong()) else null,
        ),
    )

    private fun amounts(traffic: Traffic): String = joined(
        plural(R.plurals.capture_count_connections, traffic.connections),
        text(R.string.capture_sent_received, bytes(traffic.bytesUp), bytes(traffic.bytesDown)),
    )

    private fun hosts(count: Int): String? = if (count > 0) plural(R.plurals.capture_count_hosts, count.toLong()) else null

    private fun addresses(count: Int): String? = if (count > 0) plural(R.plurals.capture_count_addresses, count.toLong()) else null

    /** 共用一个身份的应用，展开以后列出来的名称。很多时只列前面的一部分，后面写还有几个。 */
    fun sharedList(names: List<String>): String = names(names.take(SHARED_NAMES_LISTED), names.size).orEmpty()

    companion object {
        /** 抓的范围是选中的几个应用时，最多写几个名称。 */
        const val SCOPE_NAMES: Int = 3

        /** 共用一个身份的那一组，收着的时候摘要里写几个名称。 */
        const val SHARED_NAMES_IN_SUMMARY: Int = 3

        /** 展开以后最多列几个名称。系统自己的那个身份下面可以有几十个应用，全列出来是一整屏的名字。 */
        const val SHARED_NAMES_LISTED: Int = 20

        /**
         * 几项并排写时中间的分隔点。点后面是不断行的空格: 一行放不下时点跟着后一项到下一行，不单独挂在行尾。
         */
        private const val SEPARATOR = " ·\u00A0"

        /**
         * 域名、地址和包名里没有空格，一行放不下时会从中间随便一处断开。在每个点、冒号和连字符后面加一个看不见的断行位置，
         * 就在这些符号后面断（域名里的一段比一行还长时，在连字符后面断，不把一个词拆开）。
         * 只用在显示上: 读屏念的文字另外给，不带这些看不见的字符。
         */
        fun breakable(name: String): String = name.replace(".", ".\u200B").replace(":", ":\u200B").replace("-", "-\u200B")
    }
}
