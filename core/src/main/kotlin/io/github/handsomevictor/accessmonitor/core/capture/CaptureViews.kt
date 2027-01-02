package io.github.handsomevictor.accessmonitor.core.capture

import io.github.handsomevictor.accessmonitor.core.net.CaptureFlow
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.CaptureSession
import io.github.handsomevictor.accessmonitor.core.net.FlowMerge
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.core.net.saturatingPlus
import io.github.handsomevictor.accessmonitor.core.time.Retention
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod

/*
 * 把库里读出来的抓包会话和连接记录整理成界面要画的内容: 会话列表的一行、一次会话的结果、
 * 一个应用在所有会话里连过的地方。界面和 ViewModel 照着画，不再做判断。
 *
 * 全部是纯函数，结果和输入的顺序无关。数量相加到 Long 的上限为止，不会绕成负数。
 */

/** 一批连接的合计: 几条连接，上行、下行各多少字节。 */
data class Traffic(val connections: Long, val bytesUp: Long, val bytesDown: Long) {

    /** 收发合计，加到 Long 的上限为止。 */
    val bytes: Long get() = saturatingPlus(bytesUp, bytesDown)

    internal operator fun plus(other: Traffic): Traffic = Traffic(
        saturatingPlus(connections, other.connections),
        saturatingPlus(bytesUp, other.bytesUp),
        saturatingPlus(bytesDown, other.bytesDown),
    )

    companion object {
        val NONE: Traffic = Traffic(0, 0, 0)

        internal fun of(flow: MergedFlow): Traffic = Traffic(flow.count, flow.bytesUp, flow.bytesDown)
    }
}

/** 会话列表的一行，也是会话结果页顶上的概况。 */
data class SessionLine(
    val id: Long,
    val startedAt: Long,

    /**
     * 持续了多久（毫秒）。库里没有结束时间时是 null: 这次抓包没有正常结束，不知道它是什么时候停的。
     * 不当成"正在进行": 正在进行的抓包由发起它的那一方自己显示，存下来的记录里没有结束时间只说明没来得及收尾。
     */
    val durationMs: Long?,

    /** 只抓了选中的这些应用（包名，至少一个）。null 是抓了全部应用。 */
    val selected: Set<String>?,

    /** 有连接的应用有几个。认不出是哪个应用的连接不算在里面，见 [unknownOwner]。 */
    val apps: Int,

    /** 有认不出是哪个应用的连接。 */
    val unknownOwner: Boolean,

    /** 连过几个不同的域名。 */
    val hosts: Int,

    /** 不知道域名、只有地址的连接连过几个不同的地址。 */
    val bareAddresses: Int,
    val traffic: Traffic,

    /** 抓了全部应用，只有这些没有抓（包名，至少一个）。不是这种范围时是 null。和 [selected] 不会同时有。 */
    val excluded: Set<String>? = null,
) {
    /** 一条连接都没有记到。 */
    val empty: Boolean get() = apps == 0 && !unknownOwner
}

/** 一条连接记录落在的那个具体地址: 地址、端口、协议。 */
data class Endpoint(
    /** 地址的文字写法。 */
    val address: String,
    val port: Int,
    val protocol: FlowProtocol,
    val traffic: Traffic,
    val firstSeen: Long,
    val lastSeen: Long,
)

/** 一个应用连过的一个域名（或者一个不知道域名的地址）。 */
data class ConnectionLine(
    /** 域名。只有地址的那些行里是地址的文字写法。 */
    val name: String,

    /** 域名是怎么知道的。只有地址的行是 [HostSource.NONE]。几条连接来源不同时取最直接的那个。 */
    val source: HostSource,
    val traffic: Traffic,
    val firstSeen: Long,
    val lastSeen: Long,

    /** 这一行合并了哪些地址、端口和协议，流量多的在前。至少一个。 */
    val endpoints: List<Endpoint>,
)

/**
 * 一次会话里一个应用的全部连接。三种:
 * - 知道是哪个应用: [packageName] 不是 null。
 * - 知道是哪个 UID，但这个 UID 是几个应用共用的，分不清是其中哪一个: [packageName] 是 null，[sharedUid] 不是 null。
 * - 认不出是哪个应用: 两个都是 null。全部归在一组。
 */
data class AppGroup(
    /** 包名。不知道是哪一个应用时是 null。 */
    val packageName: String?,
    val traffic: Traffic,

    /** 知道域名的连接，每个域名一行，流量多的在前。 */
    val hosts: List<ConnectionLine>,

    /** 不知道域名的连接，每个地址一行，流量多的在前。 */
    val addresses: List<ConnectionLine>,

    /** 这一组的连接来自几个应用共用的这个 UID。不是这种情况时是 null。 */
    val sharedUid: Int? = null,

    /** 共用 [sharedUid] 的应用（包名，按字母排，不重复）。[sharedUid] 不是 null 时至少两个。 */
    val sharedBy: List<String> = emptyList(),
) {
    /** 认不出是哪个应用的那一组。 */
    val unknown: Boolean get() = packageName == null && sharedUid == null
}

/** 结果页里按应用分的那些组怎么排。 */
enum class SessionSort {
    /** 流量（上行加下行）多的在前。 */
    TRAFFIC,

    /** 按应用显示的名称。 */
    NAME,

    /** 连接数多的在前。 */
    CONNECTIONS,
}

/** 一次会话的结果。 */
data class SessionResult(
    val session: SessionLine,

    /**
     * 按应用分组，流量多的在前。后面是几个应用共用一个 UID 的那些组（也是流量多的在前），
     * 认不出是哪个应用的那一组（如果有）排在最后。
     */
    val apps: List<AppGroup>,
)

/** 一个应用在所有会话里连过的一个域名（或者地址）。 */
data class SeenLine(
    val name: String,

    /** 不知道域名，[name] 是地址。 */
    val addressOnly: Boolean,
    val source: HostSource,
    val traffic: Traffic,
    val firstSeen: Long,
    val lastSeen: Long,

    /** 在几次抓包里见过。 */
    val sessions: Int,

    /** 最近见到它的那一次抓包。 */
    val lastSessionId: Long,

    /** 那一次抓包是什么时候开始的。那次会话读不出来时是 null。 */
    val lastSessionStartedAt: Long?,
)

/** 一个应用在所有会话里的连接记录。 */
data class AppConnections(
    /** 合并去重以后的全部行，最近连过的在前。 */
    val lines: List<SeenLine>,

    /** 这些记录来自几次抓包。 */
    val sessions: Int,
) {
    /** 条数多时先列出来的那几条。 */
    val preview: List<SeenLine> get() = lines.take(CaptureViews.PREVIEW_LINES)

    /** 没列出来的还有几条。 */
    val more: Int get() = lines.size - preview.size

    companion object {
        val NONE: AppConnections = AppConnections(emptyList(), 0)
    }
}

object CaptureViews {

    /** 详情页的"连接记录"先列几条。 */
    const val PREVIEW_LINES: Int = 5

    /**
     * 会话列表: 每次会话一行，新的在前（开始得晚的在前；同一刻开始的编号大的在前）。
     *
     * @param flows 这些会话的连接记录，可以混在一起给。不属于 [sessions] 里任何一次的记录不算。
     */
    fun sessionLines(sessions: Collection<CaptureSession>, flows: Collection<CaptureFlow>): List<SessionLine> {
        val bySession = flows.groupBy({ it.sessionId }, { it.flow })
        return sessions.sortedWith(SESSION_ORDER).map { sessionLine(it, bySession[it.id].orEmpty()) }
    }

    /** 一次会话的概况。[flows] 是这一次的全部连接记录。 */
    fun sessionLine(session: CaptureSession, flows: Collection<MergedFlow>): SessionLine = SessionLine(
        id = session.id,
        startedAt = session.startedAt,
        // 手机的时钟被往回调过时结束可能早于开始: 当成 0，不显示成负数。
        durationMs = session.endedAt?.let { (it - session.startedAt).coerceAtLeast(0) },
        selected = (session.scope as? CaptureScope.Selected)?.packages,
        apps = flows.mapNotNullTo(HashSet()) { it.packageName }.size,
        unknownOwner = flows.any { it.packageName == null },
        hosts = flows.mapNotNullTo(HashSet()) { it.host }.size,
        bareAddresses = flows.filter { it.host == null }.mapTo(HashSet()) { it.remoteAddress }.size,
        traffic = total(flows),
        excluded = (session.scope as? CaptureScope.AllExcept)?.packages,
    )

    /**
     * 一次会话的结果: 按应用分组，每个应用下面每个域名一行，不知道域名的每个地址一行。
     *
     * - 同一个应用按包名认（包名一样、UID 不同的算同一个应用）。
     * - 包名不知道、但 UID 在 [sharers] 里查得到至少两个应用的: 每个这样的 UID 一组，
     *   带着共用它的应用（[AppGroup.sharedBy]）。记录的时候就是因为分不清是其中哪一个，才没有记包名。
     * - 其余包名不知道的（查不到 UID，或者这个 UID 下面查不到两个以上的应用）全部归到一组，排在最后。
     *   只查得到一个应用时也归在这里: 记录的时候系统没有说它就是那一个，这里不替它认。
     * - 同一个域名连过的几个地址、几个端口合成一行；具体连了哪些地址在 [ConnectionLine.endpoints] 里。
     * - 每条记录正好落在一个组的一行的一个地址上，一条不丢，一条不重。
     *
     * @param flows 连接记录。不是这一次会话的（[CaptureFlow.sessionId] 对不上）不算。
     * @param sharers 每个 UID 下面现在有哪些应用（包名）。不给时没有"共用"的组。
     */
    fun result(
        session: CaptureSession,
        flows: Collection<CaptureFlow>,
        sharers: Map<Int, Collection<String>> = emptyMap(),
    ): SessionResult {
        val own = flows.filter { it.sessionId == session.id }.map { it.flow }
        val shared = HashMap<Int, List<String>>()
        fun sharedBy(uid: Int): List<String>? = shared.getOrPut(uid) { sharers[uid].orEmpty().distinct().sorted() }.takeIf { it.size >= 2 }
        val groups = own.groupBy { Owner(it.packageName, if (it.packageName == null && sharedBy(it.uid) != null) it.uid else null) }.map { (owner, rows) ->
            val (named, bare) = rows.partition { it.host != null }
            AppGroup(
                packageName = owner.packageName,
                traffic = total(rows),
                hosts = named.groupBy { it.host.orEmpty() }.map { (host, same) -> line(host, same) }.sortedWith(LINE_ORDER),
                addresses = bare.groupBy { it.remoteAddress.toString() }.map { (address, same) -> line(address, same) }.sortedWith(LINE_ORDER),
                sharedUid = owner.sharedUid,
                sharedBy = owner.sharedUid?.let(::sharedBy).orEmpty(),
            )
        }
        return SessionResult(sessionLine(session, own), groups.sortedWith(GROUP_ORDER))
    }

    /**
     * 把结果里的组按 [sort] 重新排。只换顺序，不增不减；结果和输入的顺序无关。
     *
     * - 哪一种排法都分三段: 知道是哪个应用的在前，几个应用共用一个 UID 的在后，认不出是哪个应用的那一组在最后。
     *   后两段不是某一个应用，排进应用中间会看不出它们是另一回事。
     * - [SessionSort.TRAFFIC]: 流量多的在前。和 [result] 给出的顺序是同一个。
     * - [SessionSort.CONNECTIONS]: 连接数多的在前。
     * - [SessionSort.NAME]: 按显示的名称（[names] 里查得到、不是空白的；没有的用包名），用 [order] 比。
     *   共用一个 UID 的那些组没有一个名称可比，照流量排。
     * - 比不出先后的再按包名、按 UID，所以同样的输入总是同样的顺序。
     *
     * @param names 包名对应的显示名称。
     * @param order 名称怎么比。默认不分大小写；界面给的是当前语言的排序规则。
     */
    fun sortGroups(
        groups: Collection<AppGroup>,
        sort: SessionSort,
        names: Map<String, String> = emptyMap(),
        order: Comparator<String> = String.CASE_INSENSITIVE_ORDER,
    ): List<AppGroup> {
        val primary: Comparator<AppGroup> = when (sort) {
            SessionSort.TRAFFIC -> BY_TRAFFIC
            SessionSort.CONNECTIONS -> compareByDescending { it.traffic.connections }
            SessionSort.NAME -> Comparator { a, b ->
                val left = a.packageName
                val right = b.packageName
                // 同一段里要么都有包名，要么都没有（见 SECTION）。
                if (left == null || right == null) BY_TRAFFIC.compare(a, b) else order.compare(shownName(left, names), shownName(right, names))
            }
        }
        return groups.sortedWith(SECTION.then(primary).then(TIE_BREAK))
    }

    private fun shownName(packageName: String, names: Map<String, String>): String = names[packageName]?.ifBlank { null } ?: packageName

    /**
     * 这次会话是不是开得比保留期还久: 从开始到结束（还没结束就到 [now]）的时长超过了 [period]。
     *
     * 保留期清理对还没结束的会话按记录删: 超过保留期没有再出现的连接记录会被删掉。
     * 所以开得比保留期还久的会话，合计可能不是从开始算起的全部，结果页据此写一行说明。
     * 开始时间不早于保留期的起点时，这样的记录一条都不会有，不用说明。
     *
     * - 正好等于保留期的不算。
     * - 结束（或者 [now]）早于开始的不算: 手机的时钟被往回调过，时长当成 0。
     * - 时间极大极小时不溢出。
     */
    fun outlastsRetention(session: CaptureSession, now: Long, period: RetentionPeriod): Boolean =
        session.startedAt < Retention.cutoff(session.endedAt ?: now, period)

    /** 一组连接算在谁头上: 一个应用、几个应用共用的一个 UID，或者（两个都是 null）认不出。 */
    private data class Owner(val packageName: String?, val sharedUid: Int?)

    /**
     * 一个应用在所有会话里连过的域名和地址，合并去重，最近连过的在前。
     *
     * - 同一个域名在几次抓包里都出现过，合成一行；不知道域名的按地址合。
     * - 每一行记着在几次抓包里见过，和最近见到它的是哪一次。
     *
     * @param flows 连接记录。不是这个应用的不算。
     * @param sessions 库里的会话，用来查每一次是什么时候开始的。
     */
    fun connectionsOf(packageName: String, flows: Collection<CaptureFlow>, sessions: Collection<CaptureSession>): AppConnections {
        val own = flows.filter { it.flow.packageName == packageName }
        val started = sessions.associate { it.id to it.startedAt }
        val lines = own.groupBy { Place(it.flow.host == null, it.flow.host ?: it.flow.remoteAddress.toString()) }.map { (place, rows) ->
            // 最近见到它的那一条: 时间最晚的；同一刻的取编号大的那次会话。
            val latest = rows.maxWith(compareBy<CaptureFlow> { it.flow.lastSeen }.thenBy { it.sessionId })
            SeenLine(
                name = place.name,
                addressOnly = place.addressOnly,
                source = rows.fold(HostSource.NONE) { best, row -> FlowMerge.stronger(best, row.flow.hostSource) },
                traffic = total(rows.map { it.flow }),
                firstSeen = rows.minOf { it.flow.firstSeen },
                lastSeen = latest.flow.lastSeen,
                sessions = rows.mapTo(HashSet()) { it.sessionId }.size,
                lastSessionId = latest.sessionId,
                lastSessionStartedAt = started[latest.sessionId],
            )
        }
        return AppConnections(lines.sortedWith(SEEN_ORDER), own.mapTo(HashSet()) { it.sessionId }.size)
    }

    /** 一个应用连过的一个地方: 域名，或者不知道域名时的地址。 */
    private data class Place(val addressOnly: Boolean, val name: String)

    private data class Target(val address: String, val port: Int, val protocol: FlowProtocol)

    private fun total(flows: Collection<MergedFlow>): Traffic = flows.fold(Traffic.NONE) { sum, flow -> sum + Traffic.of(flow) }

    /** 同一个域名（或同一个地址）的几条记录合成一行。[rows] 不是空的。 */
    private fun line(name: String, rows: List<MergedFlow>): ConnectionLine = ConnectionLine(
        name = name,
        source = rows.fold(HostSource.NONE) { best, row -> FlowMerge.stronger(best, row.hostSource) },
        traffic = total(rows),
        firstSeen = rows.minOf { it.firstSeen },
        lastSeen = rows.maxOf { it.lastSeen },
        // 包名一样、UID 不同的两条记录可以落在同一个地址上，所以这里还要再合一次。
        endpoints = rows.groupBy { Target(it.remoteAddress.toString(), it.remotePort, it.protocol) }.map { (target, same) ->
            Endpoint(target.address, target.port, target.protocol, total(same), same.minOf { it.firstSeen }, same.maxOf { it.lastSeen })
        }.sortedWith(ENDPOINT_ORDER),
    )

    private val SESSION_ORDER: Comparator<CaptureSession> = compareByDescending<CaptureSession> { it.startedAt }.thenByDescending { it.id }

    /** 先是知道是哪个应用的，再是几个应用共用一个 UID 的，认不出是哪个应用的那一组在最后。 */
    private val SECTION: Comparator<AppGroup> = compareBy { if (it.packageName != null) 0 else if (it.sharedUid != null) 1 else 2 }

    private val BY_TRAFFIC: Comparator<AppGroup> = compareByDescending { it.traffic.bytes }

    /** 比不出先后时: 按包名，共用的按 UID。 */
    private val TIE_BREAK: Comparator<AppGroup> = compareBy<AppGroup> { it.packageName.orEmpty() }.thenBy { it.sharedUid ?: 0 }

    /** 每一段里流量多的在前，一样多时按包名（共用的按 UID）。 */
    private val GROUP_ORDER: Comparator<AppGroup> = SECTION.then(BY_TRAFFIC).then(TIE_BREAK)

    private val LINE_ORDER: Comparator<ConnectionLine> = compareByDescending<ConnectionLine> { it.traffic.bytes }.thenBy { it.name }

    private val ENDPOINT_ORDER: Comparator<Endpoint> = compareByDescending<Endpoint> { it.traffic.bytes }
        .thenBy { it.address }
        .thenBy { it.port }
        .thenBy { it.protocol }

    private val SEEN_ORDER: Comparator<SeenLine> = compareByDescending<SeenLine> { it.lastSeen }
        .thenBy { it.addressOnly }
        .thenBy { it.name }
}
