package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.capture.ConnectionLine
import io.github.handsomevictor.accessmonitor.core.capture.Endpoint
import io.github.handsomevictor.accessmonitor.core.capture.SessionLine
import io.github.handsomevictor.accessmonitor.core.capture.SessionSort
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.EmptyPage
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.RowIconSize
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.components.SkeletonList
import io.github.handsomevictor.accessmonitor.ui.components.isLargeText
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.components.scaledIconSize
import io.github.handsomevictor.accessmonitor.ui.icons.AppIconImage
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.monospace
import io.github.handsomevictor.accessmonitor.ui.theme.tabularNumbers

/** 抓包结果页上用户能做的事。 */
@Stable
class SessionActions(
    val onBack: () -> Unit = {},

    /** 去一个应用的详情页。参数是包名。 */
    val onOpenApp: (String) -> Unit = {},

    /** 用户在确认框里点了"删除": 删掉这一次抓包的记录。 */
    val onDelete: () -> Unit = {},

    /** 选了应用照什么排。 */
    val onSort: (SessionSort) -> Unit = {},

    /** 下拉，或者点了刷新按钮: 让正在进行的抓包把攒着的记录马上写进库。只在这一次正在抓的时候有。 */
    val onRefresh: () -> Unit = {},
)

/**
 * 页面刚打开时哪些地方是展开的、停在哪。从抓包页进来时都收着，从最上面看起；
 * 从一个应用的详情页进来时那个应用展开着，列表停在它那里。截图测试也用它直接拍展开的样子。
 *
 * @param apps 展开的应用（包名）。"认不出是哪个应用"的那一组用 [UNKNOWN_APP]，几个应用共用一个身份的组用 [sharedKey]。
 * @param lines 展开的域名或地址，写法见 [lineKey]。
 * @param deleting 删除的确认框开着。
 * @param sorting 选排序的菜单开着。
 * @param focus 打开时把这个应用（写法同 [apps]）那一行滚到列表的最上面。这次抓包里没有它时不滚。
 */
@Immutable
data class SessionExpansion(
    val apps: Set<String> = emptySet(),
    val lines: Set<String> = emptySet(),
    val deleting: Boolean = false,
    val focus: String? = null,
    val sorting: Boolean = false,
) {
    companion object {
        /** "认不出是哪个应用"那一组的名字。包名不会是空的，所以不会和真的应用撞上。 */
        const val UNKNOWN_APP: String = ""

        /** "几个应用共用一个身份"的一组的名字。包名里不会有冒号，所以不会和真的应用撞上。 */
        fun sharedKey(uid: Int): String = "uid:$uid"

        /**
         * 一个应用下面的一个域名（[addressOnly] 时是一个地址）的名字。
         *
         * @param owner 它在哪一组下面，写法同 [apps]。null 是"认不出是哪个应用"的那一组。
         */
        fun lineKey(owner: String?, name: String, addressOnly: Boolean = false): String =
            "${owner ?: UNKNOWN_APP}|${if (addressOnly) "a" else "h"}|$name"
    }
}

/**
 * 一次抓包的结果: 顶上是概况（什么时候、多久、抓了哪些应用、多少流量），下面按应用分组。
 * 应用默认流量多的在前，列表上面可以改成按名称或者按连接数排。
 *
 * - 点一个应用展开它连过的域名；点一个域名展开它具体连了哪些地址和端口。不知道域名的连接单独列在一起，写明为什么。
 * - 列表可能有几百行: 每个应用、每个域名、每个地址各是列表里的一项，只画屏幕上看得到的。
 * - 只显示和删除这一次的记录，别的什么都不改。
 * - 这一次还在进行时也能看: 内容跟着新记到的连接变，标题写"目前记到的连接"（还不是最后的结果），
 *   "持续多久"写"还在进行"，不能删除（先停止抓包）。概况最上面写着这些数是什么时候的，旁边是刷新按钮；
 *   也可以下拉刷新。已经结束的那些没有这一行，也拉不动: 它们不会再变。
 * - 这一次开得比保留期还久时（[SessionUiState.pastRetention]），概况里在合计的上面多一句:
 *   更早的连接记录会按保留期删除，合计里没有已经删掉的。
 *
 * @param initial 刚打开时哪些地方是展开的、停在哪。
 */
@Composable
fun SessionScreen(state: SessionUiState, actions: SessionActions, initial: SessionExpansion = SessionExpansion()) {
    val session = state.session
    var deleting by rememberSaveable { mutableStateOf(initial.deleting) }
    PageScaffold(
        title = stringResource(if (state.live) R.string.session_title_live else R.string.session_title),
        onBack = actions.onBack,
        actions = {
            // 没有这一次的记录时没有可删的。还在进行的不能删: 先停止抓包。
            if (session != null && !state.live) {
                IconButton(onClick = { deleting = true }, modifier = Modifier.testTag(TestTags.SESSION_DELETE)) {
                    Icon(AppIcons.Delete, contentDescription = stringResource(R.string.session_delete))
                }
            }
        },
        pinned = true,
    ) { padding ->
        when {
            state.loading -> SkeletonList(modifier = Modifier.padding(padding))
            session == null -> EmptyPage(
                icon = AppIcons.Capture,
                title = stringResource(R.string.session_missing_title),
                text = stringResource(R.string.session_missing),
                modifier = Modifier.padding(padding),
            )
            else -> SessionList(state = state, session = session, actions = actions, initial = initial, padding = padding)
        }
    }
    if (deleting && session != null && !state.live) {
        val resources = LocalResources.current
        val text = remember(resources) { CaptureText(resources) }
        DeleteDialog(
            what = remember(session, state.today, text) { text.deleteDeleted(session, state.today) },
            onConfirm = {
                deleting = false
                actions.onDelete()
            },
            onDismiss = { deleting = false },
        )
    }
}

/** 一组"现在展开着的东西"的名字，转屏和进程被回收以后还在。 */
@Composable
private fun rememberOpenKeys(initial: Set<String>): MutableState<Set<String>> =
    rememberSaveable(saver = listSaver({ it.value.toList() }, { mutableStateOf(it.toSet()) })) { mutableStateOf(initial) }

private fun MutableState<Set<String>>.toggle(key: String) {
    value = if (key in value) value - key else value + key
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionList(state: SessionUiState, session: SessionLine, actions: SessionActions, initial: SessionExpansion, padding: PaddingValues) {
    // 转圈由页面自己开: 手一松（或者点了按钮）就转。"马上写"常常几毫秒就做完，只看做没做完的话，
    // 开始和结束会落在同一帧里，转圈等不到"结束了"那一下，会一直停在那里。
    // 所以收起来不看"现在还在不在刷新"，看"做完的次数变了没有": 次数只增不减，合在一起送到也看得出变了。
    var refreshing by remember { mutableStateOf(false) }
    LaunchedEffect(state.refreshes, state.refreshable) { refreshing = false }
    val refresh = {
        refreshing = true
        actions.onRefresh()
    }
    val pull = rememberPullToRefreshState()
    Box(
        modifier = Modifier
            .fillMaxSize()
            // 只有正在抓的这一次拉得动。用同一个容器、只是关掉手势: 抓包一结束列表还停在原来的位置。
            .pullToRefresh(isRefreshing = refreshing, state = pull, enabled = state.refreshable, onRefresh = refresh),
    ) {
        SessionItems(state = state, session = session, actions = actions, initial = initial, padding = padding, onRefresh = refresh)
        PullToRefreshDefaults.Indicator(
            state = pull,
            isRefreshing = refreshing,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = padding.calculateTopPadding()),
        )
    }
}

@Composable
private fun SessionItems(
    state: SessionUiState,
    session: SessionLine,
    actions: SessionActions,
    initial: SessionExpansion,
    padding: PaddingValues,
    onRefresh: () -> Unit,
) {
    val resources = LocalResources.current
    val stacked = isLargeText()
    val text = remember(resources, stacked) { CaptureText(resources, stacked = stacked) }
    val openApps = rememberOpenKeys(initial.apps)
    val openLines = rememberOpenKeys(initial.lines)
    val listState = rememberLazyListState()
    // 只在刚打开时滚一次: 转屏、从别的页面回来以后，列表停在用户自己滚到的地方。
    var focused by rememberSaveable { mutableStateOf(initial.focus == null) }
    if (!focused) {
        LaunchedEffect(Unit) {
            val index = initial.focus?.let { appRowIndex(it, state.apps, openApps.value, openLines.value) } ?: NOT_LISTED
            if (index != NOT_LISTED) listState.scrollToItem(index)
            focused = true
        }
    }
    LazyColumn(modifier = Modifier.fillMaxSize().testTag(TestTags.SESSION_LIST), state = listState, contentPadding = padding) {
        item(key = "overview", contentType = "overview") {
            Overview(
                session = session,
                names = state.names,
                live = state.live,
                pastRetention = state.pastRetention,
                today = state.today,
                text = text,
                refreshable = state.refreshable,
                lastWrittenAt = state.lastWrittenAt,
                onRefresh = onRefresh,
            )
        }

        // 一条连接都没有记到时，概况里已经写明了，下面不再放"按应用看"。
        // 这里在应用前面放了几项，要和 ITEMS_ABOVE_APPS 对得上。
        if (state.apps.isNotEmpty()) {
            item(key = "h-apps", contentType = "heading") { SectionTitle(stringResource(R.string.session_apps_title)) }
            item(key = "apps-note", contentType = "note") { Note(stringResource(R.string.session_apps_note)) }
            item(key = "apps-sort", contentType = "sort") {
                SortChoice(current = state.sort, text = text, initiallyOpen = initial.sorting, onSort = actions.onSort)
            }
            for (app in state.apps) {
                val appKey = app.key
                val open = appKey in openApps.value
                item(key = "app:$appKey", contentType = "app") {
                    // 按连接数排的时候，每一组写出它有几次连接: 顺序是照它排的。
                    AppRow(app = app, open = open, counted = state.sort == SessionSort.CONNECTIONS, text = text, onToggle = { openApps.toggle(appKey) })
                }
                if (open) {
                    appPieces(
                        pieces = pieces(app, openLines.value),
                        today = state.today,
                        text = text,
                        onToggleLine = { key -> openLines.toggle(key) },
                        onOpenApp = actions.onOpenApp,
                    )
                }
            }
        }

        item(key = "h-limits", contentType = "heading") { SectionTitle(stringResource(R.string.session_limits_title)) }
        item(key = "limits", contentType = "limits") {
            Column {
                Note(stringResource(R.string.session_limits_sees))
                Note(stringResource(R.string.session_limits_content))
                Note(stringResource(R.string.session_limits_dns))
                Note(stringResource(R.string.session_limits_bypass))
                Note(stringResource(R.string.session_limits_judge))
            }
        }
        item(key = "bottom", contentType = "space") { Spacer(Modifier.size(Spacing.xl)) }
    }
}

/** 列表里排在第一个应用前面的有几项: 概况、"按应用看"的标题、它下面的说明、选排序的那一行。 */
private const val ITEMS_ABOVE_APPS = 4

private const val NOT_LISTED = -1

/**
 * [target] 这个应用（写法同 [SessionExpansion.apps]）那一行是列表里的第几项。这次抓包里没有它时是 [NOT_LISTED]。
 *
 * 排在它前面的应用里展开着的，下面的每一块也各占一项。
 */
private fun appRowIndex(target: String, apps: List<SessionAppUi>, openApps: Set<String>, openLines: Set<String>): Int {
    var index = ITEMS_ABOVE_APPS
    for (app in apps) {
        val key = app.key
        if (key == target) return index
        index += 1 + if (key in openApps) pieces(app, openLines).size else 0
    }
    return NOT_LISTED
}

/** 一个应用展开以后，它下面从上到下的每一块。 */
private sealed interface Piece {
    /** 在列表里的固定名字。 */
    val key: String

    /** "查看这个应用的详情"。 */
    data class OpenApp(val packageName: String) : Piece {
        override val key: String get() = "open:$packageName"
    }

    /** 这个应用是浏览器: 别的应用借它显示的网页，连接也记在这里。[owner] 是这一块属于哪个应用。 */
    data class BrowserNote(val owner: String) : Piece {
        override val key: String get() = "browser-note:$owner"
    }

    /** "认不出是哪个应用"那一组的说明。 */
    data object UnknownNote : Piece {
        override val key: String get() = "unknown-note"
    }

    /** "几个应用共用一个身份"的一组的说明，和共用这个身份的应用的名称。 */
    data class SharedNote(val owner: String, val names: List<String>) : Piece {
        override val key: String get() = "shared-note:$owner"
    }

    /** "只有地址，不知道域名"的小标题和说明。[owner] 是这一块属于哪个应用。 */
    data class AddressesNote(val owner: String) : Piece {
        override val key: String get() = "addresses-note:$owner"
    }

    /** 一个域名，或者一个不知道域名的地址。[id] 见 [SessionExpansion.lineKey]。 */
    data class Line(val id: String, val line: ConnectionLine, val open: Boolean) : Piece {
        override val key: String get() = "line:$id"
    }

    /**
     * 展开一个域名（或一个地址）以后，它连过的一个具体地址。
     *
     * @param first 是这一行下面的第一个: 它上面写一句"这是技术信息"。
     * @param addressOnly 展开的那一行是一个不知道域名的地址。
     */
    data class Target(val lineId: String, val endpoint: Endpoint, val first: Boolean, val addressOnly: Boolean) : Piece {
        override val key: String get() = "target:$lineId|${endpoint.address}|${endpoint.port}|${endpoint.protocol}"
    }
}

/** 把一个应用的内容排成从上到下的一块一块。[openLines] 是现在展开着的域名和地址。 */
private fun pieces(app: SessionAppUi, openLines: Set<String>): List<Piece> {
    val packageName = app.packageName
    val pieces = ArrayList<Piece>()
    // 去详情页的入口放在最前面: 一个应用可能连了上百个域名，放在最后要滑很久才够得着。
    pieces += when {
        packageName != null -> Piece.OpenApp(packageName)
        app.shared -> Piece.SharedNote(app.key, app.sharedNames)
        else -> Piece.UnknownNote
    }
    // 紧接着说明这一组里为什么会有别的应用的连接: 先知道这一点，再看下面的域名。
    if (app.browser) pieces += Piece.BrowserNote(app.key)
    fun add(lines: List<ConnectionLine>, addressOnly: Boolean) {
        for (line in lines) {
            val id = SessionExpansion.lineKey(app.key, line.name, addressOnly)
            val open = id in openLines
            pieces += Piece.Line(id, line, open)
            if (open) line.endpoints.mapIndexedTo(pieces) { index, endpoint -> Piece.Target(id, endpoint, first = index == 0, addressOnly) }
        }
    }
    add(app.group.hosts, addressOnly = false)
    if (app.group.addresses.isNotEmpty()) {
        pieces += Piece.AddressesNote(app.key)
        add(app.group.addresses, addressOnly = true)
    }
    return pieces
}

private fun LazyListScope.appPieces(
    pieces: List<Piece>,
    today: Long,
    text: CaptureText,
    onToggleLine: (String) -> Unit,
    onOpenApp: (String) -> Unit,
) {
    itemsIndexed(pieces, key = { _, piece -> piece.key }, contentType = { _, piece -> piece::class }) { index, piece ->
        // 上面紧挨着的是这个应用自己的那一行，所以这里没有"第一块"。
        val position = if (index == pieces.lastIndex) GroupPosition.LAST else GroupPosition.MIDDLE
        when (piece) {
            is Piece.OpenApp -> ListRow(
                title = stringResource(R.string.session_open_app),
                position = position,
                trailing = { Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                onClick = { onOpenApp(piece.packageName) },
            )
            is Piece.BrowserNote -> GroupBox(position = position) {
                Text(
                    stringResource(R.string.session_browser_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(TestTags.SESSION_BROWSER_NOTE).padding(horizontal = Spacing.l, vertical = Spacing.m),
                )
            }
            Piece.UnknownNote -> GroupBox(position = position) {
                Text(
                    stringResource(R.string.session_unknown_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m),
                )
            }
            is Piece.SharedNote -> GroupBox(position = position) {
                Column(
                    modifier = Modifier
                        .testTag(TestTags.SESSION_SHARED_NOTE)
                        .semantics(mergeDescendants = true) {}
                        .padding(horizontal = Spacing.l, vertical = Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Text(
                        stringResource(R.string.session_shared_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(remember(piece.names, text) { text.sharedList(piece.names) }, style = MaterialTheme.typography.bodyMedium)
                }
            }
            is Piece.AddressesNote -> GroupBox(position = position) {
                Column(
                    modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Text(
                        stringResource(R.string.session_addresses_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        stringResource(R.string.session_addresses_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            is Piece.Line -> LineRow(piece = piece, position = position, today = today, text = text, onToggle = onToggleLine)
            is Piece.Target -> TargetRow(piece = piece, position = position, today = today, text = text)
        }
    }
}

/**
 * 顶上的概况: 一项一项地写，每一项上面是它叫什么，下面是内容。读屏时每一项读成一句。
 *
 * @param pastRetention 这一次开得比这个保留期还久。不是 null 时在合计的上面写一句说明。
 * @param refreshable 这一次正在抓: 最上面写这些数是什么时候的（[lastWrittenAt]；还没写过库是 null），旁边是刷新按钮。
 *   已经结束的不画这一行。
 */
@Composable
private fun Overview(
    session: SessionLine,
    names: Map<String, String>,
    live: Boolean,
    pastRetention: RetentionPeriod?,
    today: Long,
    text: CaptureText,
    refreshable: Boolean,
    lastWrittenAt: Long?,
    onRefresh: () -> Unit,
) {
    val excluded = session.excluded
    GroupBox(position = GroupPosition.ONLY, modifier = Modifier.testTag(TestTags.SESSION_OVERVIEW)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            if (refreshable) UpdatedRow(lastWrittenAt = lastWrittenAt, text = text, onRefresh = onRefresh)
            Fact(stringResource(R.string.session_label_started), remember(session.startedAt, today, text) { text.started(session, today) })
            Fact(
                stringResource(R.string.session_label_duration),
                // 没有结束时间: 正在抓的这一次是还没结束；别的是被打断了，不知道持续了多久，不写成"正在进行"。
                remember(session, text) { text.duration(session) }
                    ?: stringResource(if (live) R.string.session_duration_live else R.string.session_duration_unknown),
            )
            Fact(
                stringResource(R.string.session_label_scope),
                remember(session.selected, excluded, names, text) { text.scope(session.selected, names, excluded) },
            )
            if (excluded != null) {
                Fact(stringResource(R.string.session_label_excluded), remember(excluded, names, text) { text.excluded(excluded, names) })
            }
            if (pastRetention != null) {
                // 放在合计的上面: 先知道下面的数不是从开始算起的全部，再看数。保留期的写法和设置页一样。
                Text(
                    stringResource(
                        R.string.session_retention_note,
                        pluralStringResource(R.plurals.settings_days, pastRetention.days, pastRetention.days),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(TestTags.SESSION_RETENTION_NOTE),
                )
            }
            if (session.empty) {
                // 没有记到连接: 流量那一项只会是三个零，不放；这一项写成完整的一句。
                Fact(
                    stringResource(R.string.session_label_found),
                    stringResource(if (live) R.string.session_empty_live else R.string.session_empty),
                )
            } else {
                Fact(stringResource(R.string.session_label_traffic), remember(session, text) { text.trafficValue(session.traffic) })
                Fact(stringResource(R.string.session_label_found), remember(session, text) { text.found(session) })
            }
        }
    }
}

@Composable
internal fun Fact(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge.tabularNumbers())
    }
}

/**
 * 正在抓的这一次，页面上的数是什么时候的: "上次更新 12:01:05"，右边是刷新按钮。抓包页和结果页都用它。
 *
 * 按钮一直看得到: 只能下拉的话，不知道这个手势的人没有办法刷新。字很大时字自己换行，按钮的大小不变。
 */
@Composable
internal fun UpdatedRow(lastWrittenAt: Long?, text: CaptureText, onRefresh: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            remember(lastWrittenAt, text) { text.updated(lastWrittenAt) },
            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).testTag(TestTags.CAPTURE_UPDATED),
        )
        IconButton(onClick = onRefresh, modifier = Modifier.testTag(TestTags.CAPTURE_REFRESH)) {
            Icon(AppIcons.Refresh, contentDescription = stringResource(R.string.action_refresh))
        }
    }
}

/**
 * 应用照什么排: 一个写着现在排法的按钮（"排序：流量"），点开是三个选项，现在用的那个前面有一个勾。
 *
 * 用一个按钮加菜单，不把三个选项并排摆出来: 字放到最大时三个并排放不下，会从词的中间断开。
 */
@Composable
private fun SortChoice(current: SessionSort, text: CaptureText, initiallyOpen: Boolean, onSort: (SessionSort) -> Unit) {
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    Box(modifier = Modifier.pageWidth().padding(horizontal = Spacing.xs)) {
        TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = Spacing.touch).testTag(TestTags.SESSION_SORT)) {
            Icon(AppIcons.Sort, contentDescription = null, modifier = Modifier.size(scaledIconSize(SORT_ICON)))
            Spacer(Modifier.size(Spacing.s))
            Text(remember(current, text) { text.sortLabel(current) })
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (sort in SessionSort.entries) {
                val checked = sort == current
                DropdownMenuItem(
                    text = { Text(remember(sort, text) { text.sortName(sort) }) },
                    onClick = {
                        open = false
                        onSort(sort)
                    },
                    modifier = Modifier.testTag(TestTags.SESSION_SORT_OPTION + sort.name).semantics { selected = checked },
                    leadingIcon = {
                        if (checked) {
                            Icon(AppIcons.Check, contentDescription = null, modifier = Modifier.size(scaledIconSize(SORT_ICON)))
                        } else {
                            Box(Modifier.size(scaledIconSize(SORT_ICON)))
                        }
                    },
                )
            }
        }
    }
}

private val SORT_ICON = 18.dp

/**
 * 一个应用: 图标、名称、连了几个域名和多少流量。点一下展开或收起。每个应用自己是一张卡片。
 *
 * 应用列表里查不到名称的（比如已经卸载）: 标题写包名，用等宽字，下面先写一行"查不到名称"。
 * 几个应用共用一个身份的一组: 标题写"分不清是其中哪一个应用"，下面先写是哪几个。
 * "认不出是哪个应用"的那一组收着的时候: 下面先写一行为什么认不出（展开以后有完整的说明）。
 */
@Composable
private fun AppRow(app: SessionAppUi, open: Boolean, counted: Boolean, text: CaptureText, onToggle: () -> Unit) {
    val state = stringResource(if (open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
    val packageName = app.packageName
    val name = app.name
    val unnamed = packageName != null && name == null
    val unknown = packageName == null && !app.shared && !open
    val summary = remember(app.group, unnamed, app.sharedNames, unknown, counted, text) {
        text.groupSummary(app.group, unnamed, app.sharedNames, unknown, connections = counted)
    }
    ListRow(
        title = when {
            app.shared -> stringResource(R.string.session_shared_title)
            packageName == null -> stringResource(R.string.capture_unknown_app)
            name != null -> name
            // 包名里没有空格，一行放不下时在点后面断。
            else -> remember(packageName) { CaptureText.breakable(packageName) }
        },
        titleStyle = if (unnamed) MaterialTheme.typography.bodyLarge.monospace() else MaterialTheme.typography.bodyLarge,
        position = if (open) GroupPosition.FIRST else GroupPosition.ONLY,
        modifier = Modifier.padding(top = Spacing.s).testTag(TestTags.SESSION_APP).semantics {
            stateDescription = state
            // 显示的包名里加了看不见的断行位置，读屏念原来的包名。
            if (unnamed) contentDescription = "$packageName\n$summary"
        },
        summary = summary,
        leading = {
            if (packageName != null) AppIconImage(packageName, app.versionCode, Modifier.size(RowIconSize)) else UnknownAppIcon()
        },
        trailing = { ExpandIcon(open) },
        onClick = onToggle,
    )
}

/** "认不出是哪个应用"那一组放图标的位置: 一个中性色的方块，和别的应用的图标对齐。只是装饰。 */
@Composable
private fun UnknownAppIcon() {
    Box(
        modifier = Modifier.size(RowIconSize).background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.small),
        contentAlignment = Alignment.Center,
    ) {
        Icon(AppIcons.Apps, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * 一个域名（或一个不知道域名的地址）: 几次连接、收发多少、从什么时候到什么时候、域名是怎么知道的。
 * 点一下展开它具体连了哪些地址和端口。
 */
@Composable
private fun LineRow(piece: Piece.Line, position: GroupPosition, today: Long, text: CaptureText, onToggle: (String) -> Unit) {
    val state = stringResource(if (piece.open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
    val line = piece.line
    val summary = remember(line, today, text) { text.lineSummary(line, today) }
    ListRow(
        title = remember(line.name) { CaptureText.breakable(line.name) },
        position = position,
        modifier = Modifier.testTag(TestTags.SESSION_LINE).semantics {
            stateDescription = state
            // 显示的名字里加了看不见的断行位置，读屏念原来的名字。
            contentDescription = "${line.name}\n$summary"
        },
        summary = summary,
        trailing = { ExpandIcon(piece.open) },
        onClick = { onToggle(piece.id) },
    )
}

/**
 * 一个具体的地址: 地址、端口、协议，下面是几次连接、收发多少、什么时候。比上面的域名往里缩一格。
 *
 * 第一个地址上面有一行小字，写明下面这些是技术信息。它不并进地址那一句里: 读屏时单独念一次，不跟着每个地址重复。
 */
@Composable
private fun TargetRow(piece: Piece.Target, position: GroupPosition, today: Long, text: CaptureText) {
    val endpoint = piece.endpoint
    val title = remember(endpoint, text) { text.endpointTitle(endpoint) }
    val summary = remember(endpoint, today, text) { text.endpointSummary(endpoint, today) }
    GroupBox(position = position) {
        if (piece.first) {
            Text(
                stringResource(if (piece.addressOnly) R.string.session_endpoints_note_address else R.string.session_endpoints_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.xxl, top = Spacing.m, end = Spacing.l),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(TestTags.SESSION_ENDPOINT)
                // 读成一句；显示的地址里加了看不见的断行位置，读屏念原来的。
                .semantics(mergeDescendants = true) { contentDescription = "$title\n$summary" }
                .padding(start = Spacing.xxl, top = Spacing.s, end = Spacing.l, bottom = Spacing.s),
        ) {
            Text(remember(title) { CaptureText.breakable(title) }, style = MaterialTheme.typography.bodyMedium.tabularNumbers())
            Text(summary, style = MaterialTheme.typography.bodySmall.tabularNumbers(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 能展开的行右边的小箭头。只是装饰: 展开还是收起由这一行自己读出来。 */
@Composable
internal fun ExpandIcon(open: Boolean) {
    Icon(
        AppIcons.ExpandMore,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.rotate(if (open) 180f else 0f),
    )
}

/** 页面上直接写的一段说明，和分区标题的字对齐。 */
@Composable
private fun Note(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.pageWidth().padding(horizontal = Spacing.l, vertical = Spacing.xs),
    )
}

/**
 * 删除之前的确认: 写明删的是哪一次、删了找不回来、不动什么。
 *
 * 确认按钮用错误色。用键盘或遥控器操作时，焦点一开始在"取消"上: 连按确认键不会把记录删掉。
 */
@Composable
private fun DeleteDialog(what: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onConfirm, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(stringResource(R.string.session_delete_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancelFocus)) { Text(stringResource(R.string.action_cancel)) }
        },
        title = { Text(stringResource(R.string.session_delete_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Text(what)
                Text(stringResource(R.string.session_delete_kept))
            }
        },
    )
    // 触摸操作时系统不给按钮焦点，这一句什么都不改。
    LaunchedEffect(cancelFocus) { val _ = cancelFocus.requestFocus() }
}
