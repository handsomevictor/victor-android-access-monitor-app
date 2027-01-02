package io.github.handsomevictor.accessmonitor.ui.capture

import io.github.handsomevictor.accessmonitor.capture.StopReason
import io.github.handsomevictor.accessmonitor.core.capture.AppConnections
import io.github.handsomevictor.accessmonitor.core.capture.CaptureViews
import io.github.handsomevictor.accessmonitor.core.capture.SessionSort
import io.github.handsomevictor.accessmonitor.core.net.CaptureFlow
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.CaptureSession
import io.github.handsomevictor.accessmonitor.core.net.FlowProtocol
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod

/**
 * 抓包页、抓包结果页、详情页"连接记录"的测试和截图共用的样例。
 *
 * 全是编的: 包名用 `com.example.*`，域名用保留给示例的，地址用保留给文档的网段。
 * 页面的状态是用和 ViewModel 一样的整理函数从这些记录算出来的，不是手写的。
 */
internal object CaptureSamples {
    const val MINUTE: Long = 60_000L
    const val HOUR: Long = 60 * MINUTE
    const val DAY: Long = 24 * HOUR

    /** 2026 年 6 月 15 日（星期一）12:00，UTC。 */
    const val NOW: Long = 1_781_524_800_000L
    const val TODAY: Long = NOW / DAY

    const val CHAT: String = "com.example.chat"
    const val MAPS: String = "com.example.maps"

    /** 应用列表里没有它（比如已经卸载）: 查不到名称，页面上写包名。 */
    const val OLD: String = "com.example.old"

    /** 71 个字符的域名: 一行放不下，要在点后面断开。 */
    const val LONG_HOST: String = "edge-cache-frankfurt-de-07.video-streaming-platform.content.example.net"

    /** 八组都写全的 IPv6 地址（保留给文档的网段里最长的写法）。 */
    const val LONG_ADDRESS: String = "2001:db8:85a3:8d3a:1319:8a2e:8370:7348"

    /** 今天 10:00 开始，抓了 30 分钟，全部应用。 */
    const val RECENT: Long = 3

    /** 昨天 09:00 开始，只抓了两个应用，没有正常结束。 */
    const val UNFINISHED: Long = 2

    /** 6 月 6 日的一次，一条连接都没有记到。 */
    const val EMPTY: Long = 1

    /** 今天 11:40 开始，正在进行。不在 [sessions] 里: 只有拍"正在抓"的样子时才用。 */
    const val LIVE: Long = 4

    /** 40 天前开始的不限时抓包，比 30 天的保留期还久。不在 [sessions] 里: 只有拍"开得比保留期还久"的样子时才用。 */
    const val LONG_RUN: Long = 5

    /** 三个应用共用的一个身份（应用列表里它们的 UID 一样）。 */
    const val SUITE_UID: Int = 10_077
    const val SUITE_MAIL: String = "com.example.suite.mail"
    const val SUITE_CALENDAR: String = "com.example.suite.calendar"
    const val SUITE_TASKS: String = "com.example.suite.tasks"

    private const val RECENT_START = NOW - 2 * HOUR
    private const val UNFINISHED_START = NOW - DAY - 3 * HOUR
    const val LIVE_START: Long = NOW - 20 * MINUTE
    private const val LONG_RUN_START = NOW - 40 * DAY - 3 * HOUR

    /** 正在进行的那一次最近一次把记录写进库的时刻: 今天 11:59:42。 */
    const val LIVE_WRITTEN: Long = NOW - 18_000

    /** 开了很久的那一次里，例子里的记录从什么时候算起: 三天前。更早的当成已经被保留期清理删掉了。 */
    private const val LONG_RUN_RECENT = NOW - 3 * DAY

    val sessions: List<CaptureSession> = listOf(
        CaptureSession(RECENT, RECENT_START, RECENT_START + 30 * MINUTE, CaptureScope.All),
        CaptureSession(UNFINISHED, UNFINISHED_START, null, CaptureScope.Selected(setOf(CHAT, MAPS))),
        CaptureSession(EMPTY, NOW - 9 * DAY, NOW - 9 * DAY + 5 * MINUTE, CaptureScope.All),
    )

    /** 应用列表里查得到的名称和版本。 */
    private val names: Map<String, Pair<String, Long>> = mapOf(
        CHAT to ("Example Chat" to 201L),
        MAPS to ("Example Maps" to 420L),
        SUITE_MAIL to ("Suite Mail" to 5L),
        SUITE_CALENDAR to ("Suite Calendar" to 5L),
        SUITE_TASKS to ("Suite Tasks" to 5L),
    )

    /** 应用列表里查得到的名称（包名 → 名称）。页面用它把"只抓选中的应用"写成名称。 */
    val labels: Map<String, String> = names.mapValues { it.value.first }

    /** 应用列表里哪些应用共用一个 UID。 */
    private val sharers: Map<Int, List<String>> = mapOf(SUITE_UID to listOf(SUITE_MAIL, SUITE_CALENDAR, SUITE_TASKS))

    private var nextId = 0L

    private fun flow(
        session: Long,
        packageName: String?,
        host: String?,
        address: String,
        up: Long,
        down: Long,
        first: Long,
        last: Long = first,
        count: Long = 1,
        port: Int = 443,
        protocol: FlowProtocol = FlowProtocol.TCP,
        source: HostSource = if (host == null) HostSource.NONE else HostSource.SNI,
        ownerUid: Int? = null,
    ): CaptureFlow {
        val start = when (session) {
            RECENT -> RECENT_START
            LIVE -> LIVE_START
            LONG_RUN -> LONG_RUN_RECENT
            else -> UNFINISHED_START
        }
        val uid = ownerUid ?: when (packageName) {
            CHAT -> 10_002
            MAPS -> 10_001
            OLD -> 10_050
            else -> 1_051
        }
        return CaptureFlow(
            id = ++nextId,
            sessionId = session,
            flow = MergedFlow(
                uid, packageName, protocol, IpAddress.parse(address)!!, port, host, source,
                bytesUp = up, bytesDown = down, firstSeen = start + first * MINUTE, lastSeen = start + last * MINUTE, count = count,
            ),
        )
    }

    val flows: List<CaptureFlow> = listOf(
        // 今天的这一次: 聊天连了三个域名（其中一个有三个地址和端口）和两个不知道域名的地址。
        flow(RECENT, CHAT, "example.com", "192.0.2.10", up = 120_000, down = 2_400_000, first = 1, last = 25, count = 14),
        flow(RECENT, CHAT, "example.com", "192.0.2.11", up = 40_000, down = 800_000, first = 2, last = 20, count = 5),
        flow(RECENT, CHAT, "example.com", "192.0.2.10", up = 2_000, down = 30_000, first = 3, port = 80, source = HostSource.HTTP_HOST),
        flow(RECENT, CHAT, "api.example.net", "2001:db8::10", up = 300_000, down = 150_000, first = 1, last = 29, count = 3, protocol = FlowProtocol.UDP, source = HostSource.DNS),
        flow(RECENT, CHAT, "cdn.example.org", "203.0.113.20", up = 10_000, down = 5_000_000, first = 5, last = 6, count = 2),
        flow(RECENT, CHAT, null, "198.51.100.7", up = 8_000, down = 12_000, first = 0, last = 29, count = 6, port = 853),
        flow(RECENT, CHAT, null, "198.51.100.8", up = 1_000, down = 1_000, first = 10),
        // 地图: 流量最多，排在最前。
        flow(RECENT, MAPS, "tiles.example.com", "192.0.2.40", up = 50_000, down = 9_000_000, first = 4, last = 12, count = 8),
        flow(RECENT, MAPS, "www.example.org", "192.0.2.41", up = 3_000, down = 40_000, first = 4, port = 80, source = HostSource.HTTP_HOST),
        // 应用列表里没有的应用。
        flow(RECENT, OLD, "legacy.example.net", "203.0.113.9", up = 500, down = 700, first = 7),
        // 认不出是哪个应用的。
        flow(RECENT, null, null, "203.0.113.53", up = 2_000, down = 3_000, first = 0, last = 28, count = 20, port = 53, protocol = FlowProtocol.UDP),
        flow(RECENT, null, "time.example.net", "203.0.113.60", up = 100, down = 100, first = 9, port = 123, protocol = FlowProtocol.UDP, source = HostSource.DNS),
        // 昨天的那一次。
        flow(UNFINISHED, CHAT, "example.com", "192.0.2.10", up = 10_000, down = 200_000, first = 1, last = 40, count = 4),
        flow(UNFINISHED, CHAT, "login.example.org", "192.0.2.77", up = 900, down = 1_500, first = 2),
        flow(UNFINISHED, CHAT, null, "198.51.100.7", up = 100, down = 100, first = 3, port = 853),
    )

    /** 抓包页: 没有在抓，下面是三次以前的抓包。 */
    fun history(sessions: List<CaptureSession> = this.sessions): CaptureUiState =
        CaptureUiState(loading = false, today = TODAY, sessions = CaptureViews.sessionLines(sessions, flows), names = labels)

    /** 抓包页: 没有在抓，一次都没抓过。 */
    fun ready(): CaptureUiState = CaptureUiState(loading = false, today = TODAY)

    /** 抓包页: 选了"只抓我选的应用"，挑了 [selected] 个。 */
    fun picked(selected: Int): CaptureUiState = ready().copy(
        setup = CaptureSetup(
            mode = ScopeMode.ONLY,
            selected = selected,
            selectedNames = listOf("Example Chat", "Example Maps", "Suite Calendar").take(selected),
        ),
    )

    /** 抓包页: 选了"全部应用，除了我选的"，挑了 [excluded] 个不抓的。 */
    fun excepting(excluded: Int): CaptureUiState = ready().copy(
        setup = CaptureSetup(
            mode = ScopeMode.EXCEPT,
            selected = excluded,
            selectedNames = listOf("Example Chat", "Example Maps", "Suite Calendar").take(excluded),
        ),
    )

    /** 正在进行的那一次到现在记到的: 两个应用，三个域名，一个不知道域名的地址。 */
    private val liveFlows: List<CaptureFlow> = listOf(
        flow(LIVE, CHAT, "example.com", "192.0.2.10", up = 30_000, down = 600_000, first = 1, last = 19, count = 6),
        flow(LIVE, CHAT, "api.example.net", "2001:db8::10", up = 9_000, down = 4_000, first = 2, count = 1, protocol = FlowProtocol.UDP, source = HostSource.DNS),
        flow(LIVE, CHAT, null, "198.51.100.7", up = 800, down = 1_200, first = 0, port = 853),
        flow(LIVE, MAPS, "tiles.example.com", "192.0.2.40", up = 12_000, down = 2_100_000, first = 4, last = 12, count = 3),
    )

    /**
     * 抓包页: 正在抓，今天 11:40 开始的。下面是三次以前的抓包。
     *
     * @param endsAt 什么时候自己停。null 是不限时。
     * @param selected 只抓选中的这些应用（包名）。null 是全部应用。
     * @param recorded 已经记到了连接。false 是刚开始，一条都还没有，也还没有往库里写过。
     * @param excluded 抓全部应用，只有这些（包名）不抓。null 是没有这回事。
     */
    fun running(
        endsAt: Long? = LIVE_START + 30 * MINUTE,
        selected: Set<String>? = null,
        recorded: Boolean = true,
        excluded: Set<String>? = null,
    ): CaptureUiState {
        val scope = when {
            selected != null -> CaptureScope.Selected(selected)
            excluded != null -> CaptureScope.AllExcept(excluded)
            else -> CaptureScope.All
        }
        val live = CaptureViews.sessionLines(listOf(CaptureSession(LIVE, LIVE_START, null, scope)), if (recorded) liveFlows else emptyList()).single()
        return history().copy(
            phase = CapturePhase.Running(LIVE, LIVE_START, endsAt, selected, excluded, lastWrittenAt = LIVE_WRITTEN.takeIf { recorded }),
            live = live,
        )
    }

    /** 选中的五个应用: 四个查得到名称，一个已经卸载（[OLD]，写包名）。写出来是前三个加"还有 2 个"。 */
    val FIVE_SELECTED: Set<String> = setOf(CHAT, MAPS, SUITE_MAIL, SUITE_CALENDAR, OLD)

    /** 抓包页: 刚停下来。今天 11:40 开始的那一次也已经在"以前的抓包"里了。 */
    fun ended(reason: StopReason, sessionId: Long? = LIVE): CaptureUiState {
        val all = listOf(CaptureSession(LIVE, LIVE_START, NOW - MINUTE, CaptureScope.All)) + sessions
        return CaptureUiState(
            loading = false,
            today = TODAY,
            sessions = CaptureViews.sessionLines(all, flows + liveFlows),
            ended = CaptureEnded(reason, sessionId),
            names = labels,
        )
    }

    /** 挑不抓的应用的页面: 和 [picker] 是同一批应用，勾着的两个是不抓的。 */
    fun pickerExcept(): PickerUiState = picker().copy(excluding = true)

    /** 挑应用的页面: 六个桌面上有图标的（两个同名），两个没有图标的（一个没有名称）。选了两个。 */
    fun picker(): PickerUiState {
        fun app(packageName: String, name: String, selected: Boolean = false, showPackage: Boolean = false) =
            PickerApp(packageName, name, versionCode = 1, selected = selected, showPackage = showPackage)
        return PickerUiState(
            loading = false,
            apps = listOf(
                app(CHAT, "Example Chat", selected = true),
                app(MAPS, "Example Maps"),
                app("com.example.notes", "Notes", showPackage = true),
                app("com.example.vendor.notes.workprofile", "Notes", showPackage = true),
                app(SUITE_CALENDAR, "Suite Calendar", selected = true),
                app(SUITE_MAIL, "Suite Mail"),
            ),
            hidden = listOf(
                app("com.example.system.provider.downloads", "com.example.system.provider.downloads", showPackage = true),
                app("com.example.system.webview", "System WebView"),
            ),
            selected = 2,
            total = 8,
        )
    }

    /**
     * 一次抓包的结果。
     *
     * @param sort 应用照什么排。
     * @param browsers 哪些应用是浏览器（包名）。
     * @param excluded 这一次抓的是全部应用，只有这些（包名）没有抓。null 是照 [sessions] 里原来的范围。
     */
    fun session(
        id: Long = RECENT,
        flows: List<CaptureFlow> = this.flows,
        live: Boolean = false,
        sort: SessionSort = SessionSort.TRAFFIC,
        browsers: Set<String> = emptySet(),
        excluded: Set<String>? = null,
    ): SessionUiState {
        val stored = if (id == LIVE) CaptureSession(LIVE, LIVE_START, null, CaptureScope.All) else sessions.single { it.id == id }
        val session = if (excluded == null) stored else stored.copy(scope = CaptureScope.AllExcept(excluded))
        return result(session, if (id == LIVE) liveFlows else flows, live, sort = sort, browsers = browsers)
    }

    /** 正在进行的那一次的结果，抓包开始以后还没有往库里写过: 一条记录都没有，写的是"还没有更新"。 */
    fun liveUnwritten(): SessionUiState =
        result(CaptureSession(LIVE, LIVE_START, null, CaptureScope.All), emptyList(), live = true).copy(lastWrittenAt = null)

    /** 四个没有抓的应用: 三个查得到名称，一个已经卸载（[OLD]，写包名）。写出来是前三个加"还有 1 个"。 */
    val FOUR_EXCLUDED: Set<String> = setOf(SUITE_MAIL, SUITE_CALENDAR, SUITE_TASKS, OLD)

    /**
     * 不限时、开了 40 天的那一次的结果。保留期是 30 天，所以概况里多一句说明；记录只有最近三天里的。
     *
     * @param live 还在进行。false 是它一小时前停了的样子。
     */
    fun outlasting(live: Boolean = true): SessionUiState {
        val session = CaptureSession(LONG_RUN, LONG_RUN_START, if (live) null else NOW - HOUR, CaptureScope.All)
        val period = RetentionPeriod.DAYS_30
        return result(session, longRunFlows, live, pastRetention = period.takeIf { CaptureViews.outlastsRetention(session, NOW, it) })
    }

    private fun result(
        session: CaptureSession,
        flows: List<CaptureFlow>,
        live: Boolean,
        pastRetention: RetentionPeriod? = null,
        sort: SessionSort = SessionSort.TRAFFIC,
        browsers: Set<String> = emptySet(),
    ): SessionUiState {
        val result = CaptureViews.result(session, flows, sharers)
        return SessionUiState(
            sessionId = session.id,
            loading = false,
            today = TODAY,
            session = result.session,
            apps = CaptureViews.sortGroups(result.apps, sort, labels).map { group ->
                val known = names[group.packageName]
                SessionAppUi(
                    name = known?.first,
                    versionCode = known?.second ?: 0,
                    group = group,
                    sharedNames = group.sharedBy.map { names[it]?.first ?: it }.sorted(),
                    browser = group.packageName?.let { it in browsers } == true,
                )
            },
            sort = sort,
            live = live,
            // 还在进行的那一次是正在抓的: 可以刷新，记录是今天 11:59:42 写进库的。
            refreshable = live,
            lastWrittenAt = LIVE_WRITTEN.takeIf { live },
            names = labels,
            pastRetention = pastRetention,
        )
    }

    /** 今天的那一次，多了几条只知道来自"三个应用共用的那个身份"的连接。 */
    fun shared(): SessionUiState = session(
        flows = flows + listOf(
            flow(RECENT, null, "sync.example.org", "192.0.2.50", up = 30_000, down = 300_000, first = 3, last = 22, count = 9, ownerUid = SUITE_UID),
            flow(RECENT, null, "push.example.net", "192.0.2.51", up = 1_000, down = 2_000, first = 5, ownerUid = SUITE_UID),
            flow(RECENT, null, null, "198.51.100.50", up = 500, down = 500, first = 6, ownerUid = SUITE_UID),
        ),
    )

    /** 一个应用在所有抓包里的连接记录。聊天有 6 条，比先列出来的多 1 条。 */
    fun connections(packageName: String = CHAT): AppConnections = CaptureViews.connectionsOf(packageName, flows, sessions)

    /** 一个应用连了 [hosts] 个域名的记录，每个域名一条。 */
    fun manyFlows(hosts: Int): List<CaptureFlow> = (1..hosts).map { index ->
        flow(RECENT, CHAT, "h$index.example.com", "192.0.2.${index % 250 + 1}", up = 1_000L * index, down = 2_000L * index, first = index % 30L)
    }

    /** 一个应用连了很多域名的一次抓包。 */
    fun manyHosts(hosts: Int): SessionUiState = session(flows = manyFlows(hosts))

    /**
     * 名字很长的记录: 聊天连了一个很长的域名（背后是一个写全的 IPv6 地址），又直接连了那个地址（不知道域名）。
     * 用来看这些放不下一行的名字在哪里断开。
     */
    val longFlows: List<CaptureFlow> = listOf(
        flow(RECENT, CHAT, LONG_HOST, LONG_ADDRESS, up = 64_000, down = 7_300_000, first = 2, last = 27, count = 12),
        flow(RECENT, CHAT, null, LONG_ADDRESS, up = 4_000, down = 9_000, first = 3, last = 21, count = 2, port = 5228),
        flow(UNFINISHED, CHAT, LONG_HOST, LONG_ADDRESS, up = 1_000, down = 80_000, first = 5),
    )

    /** 名字很长的那一次抓包的结果。 */
    fun longNames(): SessionUiState = session(flows = longFlows)

    /** 名字很长的记录在详情页"连接记录"里的样子。 */
    fun longConnections(): AppConnections = CaptureViews.connectionsOf(CHAT, longFlows, sessions)

    /** 开了很久的那一次现在还留着的记录: 两个应用，最近三天里的。时间是从三天前算起的分钟数。 */
    private val longRunFlows: List<CaptureFlow> = listOf(
        flow(LONG_RUN, CHAT, "example.com", "192.0.2.10", up = 900_000, down = 21_000_000, first = 0, last = 4_200, count = 310),
        flow(LONG_RUN, CHAT, "api.example.net", "2001:db8::10", up = 80_000, down = 60_000, first = 45, last = 4_100, count = 24, protocol = FlowProtocol.UDP, source = HostSource.DNS),
        flow(LONG_RUN, MAPS, "tiles.example.com", "192.0.2.40", up = 150_000, down = 30_000_000, first = 600, last = 3_000, count = 42),
        flow(LONG_RUN, null, null, "203.0.113.53", up = 6_000, down = 9_000, first = 2, last = 4_250, count = 75, port = 53, protocol = FlowProtocol.UDP),
    )
}
