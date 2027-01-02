package io.github.handsomevictor.accessmonitor.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.chart.ChartRange
import io.github.handsomevictor.accessmonitor.core.chart.TrafficSplit
import io.github.handsomevictor.accessmonitor.core.detail.AccessLine
import io.github.handsomevictor.accessmonitor.core.detail.DetailNotes
import io.github.handsomevictor.accessmonitor.core.detail.DetailSummary
import io.github.handsomevictor.accessmonitor.core.detail.PermissionLine
import io.github.handsomevictor.accessmonitor.core.detail.PermissionSections
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.apps.grantedSummary
import io.github.handsomevictor.accessmonitor.ui.apps.label
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureText
import io.github.handsomevictor.accessmonitor.ui.charts.ChartInitial
import io.github.handsomevictor.accessmonitor.ui.charts.rememberChartState
import io.github.handsomevictor.accessmonitor.ui.components.EmptyState
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.components.SeverityBadge
import io.github.handsomevictor.accessmonitor.ui.components.SkeletonList
import io.github.handsomevictor.accessmonitor.ui.components.Tag
import io.github.handsomevictor.accessmonitor.ui.components.UnreadableNote
import io.github.handsomevictor.accessmonitor.ui.components.isLargeText
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.components.scaledIconSize
import io.github.handsomevictor.accessmonitor.ui.icons.AppIconImage
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.monospace

/** 详情页上用户能做的事。 */
@Stable
class DetailActions(
    val onBack: () -> Unit = {},
    val onCopyPackage: (String) -> Unit = {},
    val onSetTrusted: (RuleId, Boolean) -> Unit = { _, _ -> },
    val onLoadComponents: () -> Unit = {},
    val onOpenSettings: (String) -> Unit = {},

    /** 读不到访问记录是因为没授权: 去引导里补。 */
    val onSetUpAccess: () -> Unit = {},

    /** 读不到流量和使用情况是因为没授权: 去引导里补。 */
    val onSetUpUsage: () -> Unit = {},

    /** 换访问时间线、流量、使用时长看多长时间，换流量按什么分。 */
    val onTimelineRange: (ChartRange) -> Unit = {},
    val onTrafficRange: (ChartRange) -> Unit = {},
    val onTrafficSplit: (TrafficSplit) -> Unit = {},
    val onUsageRange: (ChartRange) -> Unit = {},

    /** 点了"连接记录"里的一行: 去看记到它的那次抓包的结果。参数是那次会话的编号。 */
    val onOpenSession: (Long) -> Unit = {},

    /** 还没有连接记录时点了"去抓包页"。 */
    val onOpenCapture: () -> Unit = {},
)

/** 页面刚打开时哪些地方是展开的。平时都收着；截图测试用它直接拍展开的样子。 */
@Immutable
data class DetailExpansion(
    val findings: Set<RuleId> = emptySet(),

    /** 权限分区里"这些状态是什么意思"那一行。 */
    val statuses: Boolean = false,
    val rest: Boolean = false,
    val technical: Boolean = false,

    /** "连接记录"列出了全部，不只是前几条。 */
    val connections: Boolean = false,

    /** 几张图刚出现时的样子（选中了哪个、隐藏了哪个系列、放大到哪）。 */
    val timeline: ChartInitial = ChartInitial.Default,
    val share: ChartInitial = ChartInitial.Default,
    val traffic: ChartInitial = ChartInitial.Default,
    val usage: ChartInitial = ChartInitial.Default,
)

/**
 * 应用详情页: 头部、摘要、提示、权限、访问时间线、流量、使用时长、连接记录、应用信息、技术信息，最下面是"在系统设置中打开"。
 *
 * 先结论后细节: 摘要是一眼能看完的三句话，下面各个分区是依据。全部摊开的话信息太多，抓不到重点。
 * 只显示，不改任何东西: 要改权限，由用户自己去系统设置里改。
 */
@Composable
fun AppDetailScreen(state: AppDetailUiState, actions: DetailActions, initial: DetailExpansion = DetailExpansion()) {
    val app = state.app
    val listState = rememberLazyListState()
    // 顶栏上写应用的名称。正文的第一块已经是图标、名称和包名，所以它还在屏幕上时顶栏先空着；
    // 往下滚、那一块看不见了，顶栏才显示名称: 这样往下翻的时候一直知道看的是哪个应用，又不会同一个名字上下各写一遍。
    val headerGone by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    PageScaffold(
        title = when {
            app != null -> app.label.ifBlank { app.packageName }
            // 没有这个应用的记录时没有名称可写，写这是什么页面。
            !state.loading -> stringResource(R.string.detail_title)
            else -> ""
        },
        onBack = actions.onBack,
        pinned = true,
        titleVisible = app == null || headerGone,
    ) { padding ->
        when {
            state.loading -> SkeletonList(modifier = Modifier.padding(padding))
            app == null -> EmptyState(text = stringResource(R.string.detail_loading_missing), modifier = Modifier.padding(padding))
            else -> DetailList(state = state, app = app, actions = actions, initial = initial, listState = listState, padding = padding)
        }
    }
}

@Composable
private fun DetailList(
    state: AppDetailUiState,
    app: AppRecord,
    actions: DetailActions,
    initial: DetailExpansion,
    listState: LazyListState,
    padding: PaddingValues,
) {
    val resources = LocalResources.current
    val text = remember(resources) { DetailText(resources) }
    var restOpen by rememberSaveable { mutableStateOf(initial.rest) }
    var technicalOpen by rememberSaveable { mutableStateOf(initial.technical) }
    var connectionsOpen by rememberSaveable { mutableStateOf(initial.connections) }
    val stackedText = isLargeText()
    val captureText = remember(resources, stackedText) { CaptureText(resources, stacked = stackedText) }
    val charts = DetailChartStates(
        timeline = rememberChartState(initial.timeline),
        share = rememberChartState(initial.share),
        traffic = rememberChartState(initial.traffic),
        usage = rememberChartState(initial.usage),
    )
    // 展开"技术信息"时才去读声明的组件（一次系统调用）。转屏、进程被回收再回来时如果还开着，也会补读。
    // 已经卸载的 App 没有组件可读，不去读。
    val removed = state.removedAt != null
    LaunchedEffect(technicalOpen, state.packageName, removed) {
        if (technicalOpen && !removed) actions.onLoadComponents()
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag(TestTags.DETAIL_LIST), contentPadding = padding) {
        item(key = "header", contentType = "header") {
            Header(app = app, removedAt = state.removedAt, today = state.today, text = text, onCopy = actions.onCopyPackage)
        }
        if (removed) {
            item(key = "removed", contentType = "text") { Paragraph(stringResource(R.string.detail_removed_note)) }
        }
        item(key = "summary", contentType = "summary") {
            Summary(
                summary = state.summary,
                removed = removed,
                accessUnreadable = state.accessUnreadable != null,
                usageUnreadable = state.usageUnreadable,
                text = text,
            )
        }

        item(key = "h-findings", contentType = "heading") { Heading(stringResource(R.string.detail_section_findings)) }
        if (state.findings.isEmpty()) {
            item(key = "findings-none", contentType = "text") { Paragraph(stringResource(R.string.detail_findings_none)) }
        } else {
            itemsIndexed(state.findings, key = { _, finding -> "finding:${finding.rule}" }, contentType = { _, _ -> "finding" }) { index, finding ->
                FindingItem(
                    finding = finding,
                    position = GroupPosition.of(index, state.findings.size),
                    initiallyOpen = finding.rule in initial.findings,
                    text = text,
                    today = state.today,
                    installerLabel = state.installerLabel,
                    // 已经卸载的应用在系统设置里没有页面可开。
                    onManage = if (removed) null else actions.onOpenSettings.let { open -> { open(app.packageName) } },
                    onSetTrusted = actions.onSetTrusted,
                )
            }
        }

        if (!removed) {
            permissions(
                state = state,
                text = text,
                statusesOpen = initial.statuses,
                restOpen = restOpen,
                onToggleRest = { restOpen = !restOpen },
                onSetUpAccess = actions.onSetUpAccess,
            )
        }

        // 访问记录和使用情况是按包名记的，卸载以后以前的还查得到。流量是按 UID 记的，卸载以后这个 UID 可能已经给了别的应用，不显示。
        timelineSection(state = state, chart = charts.timeline, text = text, actions = actions)
        if (!removed) trafficSection(state = state, share = charts.share, chart = charts.traffic, text = text, actions = actions)
        usageSection(
            state = state,
            chart = charts.usage,
            text = text,
            actions = actions,
            // 流量和使用时长缺的是同一项授权。流量分区（已经卸载的应用没有这个分区）放了入口，这里就不再放一个。
            grantOfferedAbove = !removed && (state.traffic as? SectionUi.Unreadable)?.reason == Reading.Reason.NOT_GRANTED,
        )
        // 卸载以后，以前抓到的连接还在，照常列出来。一条都没有时那句"要靠抓包才有"对已经卸载的应用没有用，不显示。
        if (!removed || state.connections.lines.isNotEmpty()) {
            connectionsSection(
                connections = state.connections,
                today = state.today,
                open = connectionsOpen,
                text = captureText,
                onToggle = { connectionsOpen = !connectionsOpen },
                onOpenSession = actions.onOpenSession,
                onOpenCapture = actions.onOpenCapture,
            )
        }

        item(key = "h-info", contentType = "heading") { Heading(stringResource(R.string.detail_section_info)) }
        item(key = "facts", contentType = "facts") {
            Facts(app = app, installerLabel = state.installerLabel, firstSeen = state.firstSeen, today = state.today, text = text)
        }

        technical(state = state, app = app, text = text, open = technicalOpen, onToggle = { technicalOpen = !technicalOpen })

        if (!removed) {
            item(key = "open-settings", contentType = "button") {
                FilledTonalButton(
                    onClick = { actions.onOpenSettings(app.packageName) },
                    modifier = Modifier.pageWidth().padding(top = Spacing.xl),
                ) {
                    Icon(AppIcons.OpenExternal, contentDescription = null, modifier = Modifier.size(scaledIconSize(18.dp)))
                    Spacer(Modifier.width(Spacing.s))
                    Text(stringResource(R.string.detail_open_settings))
                }
            }
        }
        item(key = "bottom", contentType = "space") { Spacer(Modifier.size(Spacing.xl)) }
    }
}

/** 页面里的大分区标题（提示、权限、访问时间线……）。读屏时算一个标题。 */
@Composable
internal fun Heading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.pageWidth().padding(top = Spacing.xl, bottom = Spacing.xs).semantics { heading() },
    )
}

@Composable
internal fun Paragraph(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.pageWidth().padding(vertical = Spacing.xs),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(app: AppRecord, removedAt: Long?, today: Long, text: DetailText, onCopy: (String) -> Unit) {
    Column(modifier = Modifier.pageWidth().padding(top = Spacing.xs, bottom = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.l)) {
            AppIconImage(app.packageName, app.versionCode, Modifier.size(56.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label.ifBlank { app.packageName },
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    // 包名里没有空格，一行放不下时会从一个词的中间断开。在每个点后面加一个看不见的断行位置，就在点后面断。
                    // 读屏念的还是原来的包名，不带那些看不见的字符。
                    text = remember(app.packageName) { app.packageName.replace(".", ".\u200B") },
                    style = MaterialTheme.typography.bodyMedium.monospace(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // 长按包名复制。旁边还有一个复制按钮: 长按不容易被发现，读屏时也按不了。
                    modifier = Modifier
                        .clearAndSetSemantics { this.text = AnnotatedString(app.packageName) }
                        .pointerInput(app.packageName) { detectTapGestures(onLongPress = { onCopy(app.packageName) }) },
                )
            }
            IconButton(onClick = { onCopy(app.packageName) }) {
                Icon(AppIcons.Copy, contentDescription = stringResource(R.string.detail_copy_package))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Tag(stringResource(if (app.isSystem) R.string.detail_tag_system else R.string.detail_tag_user))
            if (!app.hasLauncher) Tag(stringResource(R.string.detail_tag_no_launcher))
            if (removedAt != null) Tag(stringResource(R.string.detail_tag_removed, text.time(removedAt, today)))
        }
    }
}

/**
 * 摘要: 有几条提示、最严重的是哪一条、拿到了哪几类数据。
 *
 * 只有一条提示时不写"最严重的一条": 它就是下面"提示"里唯一的那一条，再写一遍只是重复。级别的标记照常带着。
 *
 * 只数事实，不写"安全"或"危险"。已经卸载的 App 查不到权限，不写第三句。
 */
@Composable
private fun Summary(summary: DetailSummary, removed: Boolean, accessUnreadable: Boolean, usageUnreadable: Boolean, text: DetailText) {
    val stacked = isLargeText()
    val top = summary.top
    GroupBox(position = GroupPosition.ONLY, modifier = Modifier.testTag(TestTags.DETAIL_SUMMARY)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (summary.open == 0) {
                        stringResource(R.string.detail_summary_no_alerts)
                    } else {
                        pluralStringResource(R.plurals.detail_summary_alerts, summary.open, summary.open)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (top != null && !stacked) SeverityBadge(top.severity)
            }
            if (top != null) {
                if (stacked) SeverityBadge(top.severity)
                // 只有一条时它就是全部，说"最严重的一条"反而让人以为还有别的: 直接写是哪一条。
                Detail(if (summary.open > 1) stringResource(R.string.detail_summary_top, text.rule(top.rule)) else text.rule(top.rule))
            }
            // 读不到访问记录时，依赖它的规则查不了。"没有提示"不等于"查过了没问题": 在摘要里就说清楚。
            if (accessUnreadable) UnreadableNote(stringResource(R.string.detail_summary_access_unreadable))
            // 流量和使用情况也一样: 有一样读不到，靠它们的规则就查不了。
            if (usageUnreadable) UnreadableNote(stringResource(R.string.detail_summary_usage_unreadable))
            if (summary.trusted > 0) Detail(pluralStringResource(R.plurals.detail_summary_trusted, summary.trusted, summary.trusted))
            if (!removed) {
                val names = summary.granted.map { stringResource(it.label) }
                Detail(
                    if (names.isEmpty()) {
                        stringResource(R.string.detail_summary_granted_none)
                    } else {
                        grantedSummary(LocalResources.current, names)
                    },
                )
            }
        }
    }
}

@Composable
private fun Facts(app: AppRecord, installerLabel: String?, firstSeen: Long, today: Long, text: DetailText) {
    Column {
        val version = app.versionName?.takeIf { it.isNotBlank() }
            ?.let { stringResource(R.string.detail_version_value, it, app.versionCode) }
            ?: app.versionCode.toString()
        ListRow(title = stringResource(R.string.detail_version), summary = version, position = GroupPosition.FIRST)
        ListRow(
            title = stringResource(R.string.detail_installer),
            summary = text.installer(app.installer, installerLabel, app.isSystem),
            position = GroupPosition.MIDDLE,
        )
        ListRow(title = stringResource(R.string.detail_first_install), summary = text.time(app.firstInstall, today, sentenceStart = true), position = GroupPosition.MIDDLE)
        ListRow(title = stringResource(R.string.detail_last_update), summary = text.time(app.lastUpdate, today, sentenceStart = true), position = GroupPosition.MIDDLE)
        ListRow(title = stringResource(R.string.detail_first_seen), summary = text.time(firstSeen, today, sentenceStart = true), position = GroupPosition.LAST)
    }
}

/**
 * 一条提示: 点一下展开。展开以后从上到下是: 这个级别是什么意思、这条提示是什么意思、可以怎么做、依据，
 * 然后是去系统设置的按钮和"我信任"的开关。
 *
 * 字的轻重按这个顺序递减: 标题 > 两段说明 > 依据 > 小字。说明是给人看懂用的，放在依据前面；
 * 依据是用来核对的，颜色淡一档。
 *
 * @param onManage 打开系统里这个应用的页面。应用已经卸载时是 null，不显示按钮。
 */
@Composable
private fun FindingItem(
    finding: FindingUi,
    position: GroupPosition,
    initiallyOpen: Boolean,
    text: DetailText,
    today: Long,
    installerLabel: String?,
    onManage: (() -> Unit)?,
    onSetTrusted: (RuleId, Boolean) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    val title = text.rule(finding.rule).let { if (finding.trusted) stringResource(R.string.detail_finding_trusted, it) else it }
    val stacked = isLargeText()
    val state = stringResource(if (open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
    GroupBox(position = position) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 展开还是收起是这一行的"状态"，读屏时会念出来。
                .semantics { stateDescription = state }
                .clickable { open = !open }
                .heightIn(min = 64.dp)
                .padding(horizontal = Spacing.l, vertical = Spacing.m),
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (stacked) SeverityBadge(finding.severity)
            }
            if (!stacked) SeverityBadge(finding.severity)
            ExpandIcon(open)
        }
        if (open) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.s),
                verticalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Fine(text.severityNote(finding.severity))
                    if (finding.downgraded) Fine(stringResource(R.string.detail_finding_downgraded))
                }
                Explained(label = stringResource(R.string.detail_finding_meaning), body = text.meaning(finding.rule))
                // 应用已经卸载时没有什么可做的: "你可以怎么做"和去系统设置的按钮都不显示。
                if (onManage != null) Explained(label = stringResource(R.string.detail_finding_action), body = text.action(finding.rule))
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Fine(stringResource(R.string.detail_finding_evidence))
                    for (evidence in finding.evidence) Detail("• " + text.evidence(evidence, today, installerLabel))
                    Detail(stringResource(R.string.detail_finding_since, text.time(finding.firstSeen, today)))
                }
                if (onManage != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        FilledTonalButton(onClick = onManage) {
                            Icon(AppIcons.OpenExternal, contentDescription = null, modifier = Modifier.size(scaledIconSize(18.dp)))
                            Spacer(Modifier.width(Spacing.s))
                            Text(stringResource(R.string.detail_finding_manage))
                        }
                        Fine(stringResource(R.string.detail_finding_manage_note))
                    }
                }
                // 打开以后会怎样写在开关那一行的下面，和它读成一项: 不用先去别的页面才知道后果。
                // 说明占满整行，不和开关并排: 并排时大字体下它被挤成很窄的一列。
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = finding.trusted, role = Role.Switch) { onSetTrusted(finding.rule, it) },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touch),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.detail_finding_trust),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(checked = finding.trusted, onCheckedChange = null)
                    }
                    Fine(stringResource(R.string.detail_finding_trust_note))
                }
            }
        }
    }
}

/** 提示展开区里的一段说明: 一个小标题，下面是正文。正文用正文的颜色，比依据重一档。 */
@Composable
private fun Explained(label: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Detail(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** 最轻的一档字: 级别的解释、"依据"两个字、按钮下面的说明。 */
@Composable
private fun Fine(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

/** 一行能展开的标题（"其余权限"、"技术信息"）。 */
@Composable
private fun ExpandRow(title: String, open: Boolean, onToggle: () -> Unit) {
    val state = stringResource(if (open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
    ListRow(
        title = title,
        position = if (open) GroupPosition.FIRST else GroupPosition.ONLY,
        modifier = Modifier.semantics { stateDescription = state },
        trailing = { ExpandIcon(open) },
        onClick = onToggle,
    )
}

/**
 * "这些状态是什么意思": 平时是收着的一行小字，点开是四句。
 *
 * 每一行的状态只有几个字（"被系统拒绝""没有访问记录"），好坏和含义都不在字面上；
 * 逐行解释会让每一行都变长，所以收成一处。
 */
@Composable
private fun Statuses(initiallyOpen: Boolean) {
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    val state = stringResource(if (open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
    Column(modifier = Modifier.pageWidth().testTag(TestTags.DETAIL_STATUSES)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 展开还是收起由这一行自己读出来，箭头只是装饰。
                .semantics { stateDescription = state }
                .clickable { open = !open }
                .heightIn(min = Spacing.touch),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.detail_statuses),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                AppIcons.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(scaledIconSize(20.dp)).rotate(if (open) 180f else 0f),
            )
        }
        if (open) {
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                for (line in STATUS_NOTES) Fine(stringResource(line))
            }
        }
    }
}

private val STATUS_NOTES: List<Int> = listOf(
    R.string.detail_statuses_last,
    R.string.detail_statuses_reject,
    R.string.detail_statuses_none,
    R.string.detail_statuses_foreground_only,
)

/** 小分区标题下面的一句说明。紧跟着标题，和标题左边对齐。 */
@Composable
private fun SectionNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.pageWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.s),
    )
}

/** 展开的一组最上面的一句说明: 和下面的行在同一个容器里，所以用同一个底色，下面有分隔线。 */
@Composable
private fun ExpandedNote(text: String) {
    GroupBox(position = GroupPosition.MIDDLE) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
        )
    }
}

private fun LazyListScope.permissions(
    state: AppDetailUiState,
    text: DetailText,
    statusesOpen: Boolean,
    restOpen: Boolean,
    onToggleRest: () -> Unit,
    onSetUpAccess: () -> Unit,
) {
    val sections: PermissionSections = state.permissions
    val accessReadable = state.accessUnreadable == null
    item(key = "h-permissions", contentType = "heading") { Heading(stringResource(R.string.detail_section_permissions)) }
    state.accessUnreadable?.let { reason ->
        item(key = "access-unreadable", contentType = "note") {
            Column(modifier = Modifier.pageWidth().padding(vertical = Spacing.xs)) {
                UnreadableNote(text = stringResource(R.string.unreadable_access, text.reason(reason)))
                // 没授权是用户能解决的: 给一个去引导的入口。别的原因（系统不支持、调用失败）没有可点的。
                if (reason == Reading.Reason.NOT_GRANTED) {
                    TextButton(onClick = onSetUpAccess) { Text(stringResource(R.string.grant_set_up)) }
                }
            }
        }
    }
    if (sections.permissionCount == 0 && sections.categories.isEmpty()) {
        item(key = "permissions-none", contentType = "text") { Paragraph(stringResource(R.string.detail_permissions_none)) }
    }
    // 下面每一行的状态只有几个字，是好是坏看不出来。读不到访问记录时那几种状态根本不出现，就不放。
    if (accessReadable && sections.categories.isNotEmpty()) {
        item(key = "statuses", contentType = "note") { Statuses(initiallyOpen = statusesOpen) }
    }
    for (section in sections.categories) {
        val count = section.permissions.size + section.accesses.size
        item(key = "c:${section.category}", contentType = "section") { SectionTitle(stringResource(section.category.label)) }
        itemsIndexed(section.permissions, key = { _, line -> "p:${line.permission}" }, contentType = { _, _ -> "row" }) { index, line ->
            PermissionRow(
                line = line,
                position = GroupPosition.of(index, count),
                text = text,
                accessReadable = accessReadable,
                today = state.today,
                alerted = state.deniedAlerted,
                // 这一类只有这一行、名称又和类别的标题一样（"相机 / 相机"）时，不再写一遍名称。
                titled = count > 1 || text.permission(line.permission) != stringResource(section.category.label),
            )
        }
        itemsIndexed(section.accesses, key = { _, line -> "a:${line.op}" }, contentType = { _, _ -> "row" }) { index, line ->
            AccessRow(
                line = line,
                position = GroupPosition.of(section.permissions.size + index, count),
                text = text,
                today = state.today,
                titled = count > 1 || text.op(line.op) != stringResource(section.category.label),
            )
        }
    }
    if (sections.otherDangerous.isNotEmpty()) {
        item(key = "c:other", contentType = "section") { SectionTitle(stringResource(R.string.detail_other_dangerous)) }
        itemsIndexed(sections.otherDangerous, key = { _, line -> "p:${line.permission}" }, contentType = { _, _ -> "row" }) { index, line ->
            PermissionRow(
                line = line,
                position = GroupPosition.of(index, sections.otherDangerous.size),
                text = text,
                accessReadable = accessReadable,
                today = state.today,
                showRawName = true,
            )
        }
    }

    item(key = "c:special", contentType = "section") {
        Column {
            SectionTitle(stringResource(R.string.detail_special))
            SectionNote(stringResource(R.string.detail_special_note))
        }
    }
    if (state.special.isEmpty() && state.specialUnreadable.isEmpty()) {
        item(key = "special-none", contentType = "text") { Paragraph(stringResource(R.string.detail_special_none)) }
    }
    itemsIndexed(state.special, key = { _, type -> "s:$type" }, contentType = { _, _ -> "row" }) { index, type ->
        ListRow(
            title = stringResource(type.label),
            summary = stringResource(R.string.detail_special_on),
            position = GroupPosition.of(index, state.special.size),
        )
    }
    itemsIndexed(state.specialUnreadable, key = { _, item -> "su:${item.type}" }, contentType = { _, _ -> "note" }) { _, item ->
        UnreadableNote(
            text = stringResource(R.string.detail_special_unreadable, stringResource(item.type.label), text.reason(item.reason)),
            modifier = Modifier.pageWidth().padding(vertical = Spacing.xs),
        )
    }

    if (sections.rest.isNotEmpty()) {
        item(key = "rest", contentType = "expand") {
            Column(modifier = Modifier.padding(top = Spacing.l)) {
                ExpandRow(title = stringResource(R.string.detail_rest, sections.rest.size), open = restOpen, onToggle = onToggleRest)
            }
        }
        if (restOpen) {
            item(key = "rest-note", contentType = "note") { ExpandedNote(stringResource(R.string.detail_rest_note)) }
            itemsIndexed(sections.rest, key = { _, line -> "p:${line.permission}" }, contentType = { _, _ -> "row" }) { index, line ->
                // 前面有标题和那句说明，所以这些行都不是"第一行"。
                PermissionRow(
                    line = line,
                    position = GroupPosition.of(index + 1, sections.rest.size + 1),
                    text = text,
                    accessReadable = accessReadable,
                    today = state.today,
                    showRawName = true,
                )
            }
        }
    }
}

/**
 * 一项权限: 通俗的名称在上，状态在下。
 *
 * @param showRawName 在最下面用小字写出原始的权限名。归了类的权限不写（名称已经够清楚）；
 *   "其他"和"其余"两组里写，要对照系统设置或文档的人找得到。
 * @param titled 写不写名称。上面的类别标题已经是同一个词时不写: 这时状态的第一行当标题，其余的在下面。
 */
@Composable
private fun PermissionRow(
    line: PermissionLine,
    position: GroupPosition,
    text: DetailText,
    accessReadable: Boolean,
    today: Long,
    showRawName: Boolean = false,
    titled: Boolean = true,
    alerted: Set<String> = emptySet(),
) {
    val status = remember(line, accessReadable, today, text) { text.permissionStatus(line, accessReadable, today) }
    val raw = if (showRawName) text.permissionRawName(line.permission) else null
    // 权限关着、下面却写着访问时间: 两行看着矛盾，补一句这通常是怎么回事。别的行不补。
    val note = remember(line, alerted, text) { DetailNotes.deniedAccess(line, alerted)?.let(text::deniedAccess) }
    ListRow(
        title = if (titled) text.permission(line.permission) else status.substringBefore('\n'),
        summary = if (titled) status else status.substringAfter('\n', "").ifEmpty { null },
        position = position,
        below = if (raw == null && note == null) {
            null
        } else {
            {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    if (note != null) Fine(note)
                    if (raw != null) {
                        Text(raw, style = MaterialTheme.typography.labelSmall.monospace(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
    )
}

/**
 * 一项没有对应权限的访问。
 *
 * @param titled 写不写名称（见 [PermissionRow]）。不写时"没有对应权限的访问"那一句当标题。
 */
@Composable
private fun AccessRow(line: AccessLine, position: GroupPosition, text: DetailText, today: Long, titled: Boolean = true) {
    val records = remember(line, today, text) { text.accessLines(line.access, today).joinToString("\n") }
    val why = text.accessOnly(line.op)
    if (titled) {
        ListRow(title = text.op(line.op), summary = (listOf(why) + records).filter(String::isNotEmpty).joinToString("\n"), position = position)
    } else {
        ListRow(title = why, summary = records.ifEmpty { null }, position = position)
    }
}

private fun LazyListScope.technical(state: AppDetailUiState, app: AppRecord, text: DetailText, open: Boolean, onToggle: () -> Unit) {
    // 这一行自己就是分区标题: 技术信息默认折叠，不再另外放一个标题。
    item(key = "technical", contentType = "expand") {
        Column(modifier = Modifier.padding(top = Spacing.xl)) {
            ExpandRow(title = stringResource(R.string.detail_section_technical), open = open, onToggle = onToggle)
        }
    }
    if (!open) return
    val formerSigners = state.findings.firstNotNullOfOrNull { finding ->
        finding.evidence.firstNotNullOfOrNull { (it as? Evidence.SignatureChange)?.old?.takeIf(Set<String>::isNotEmpty) }
    }
    item(key = "technical-body", contentType = "technical") {
        Column {
            ExpandedNote(stringResource(R.string.detail_technical_note))
            ListRow(title = stringResource(R.string.detail_uid), summary = app.uid.toString(), position = GroupPosition.MIDDLE)
            ListRow(title = stringResource(R.string.detail_target_sdk), summary = app.targetSdk.toString(), position = GroupPosition.MIDDLE)
            ListRow(
                title = stringResource(R.string.detail_shared_uid),
                summary = app.sharedUserId ?: stringResource(R.string.detail_none),
                position = GroupPosition.MIDDLE,
            )
            ListRow(
                title = stringResource(R.string.detail_persistent),
                summary = stringResource(if (app.persistent) R.string.detail_yes else R.string.detail_no),
                position = GroupPosition.MIDDLE,
            )
            ListRow(
                title = stringResource(R.string.detail_signers),
                summary = if (app.signingSha256.isEmpty()) {
                    stringResource(R.string.detail_signers_unread)
                } else {
                    app.signingSha256.sorted().joinToString("\n")
                },
                position = if (state.removedAt == null || formerSigners != null) GroupPosition.MIDDLE else GroupPosition.LAST,
            )
            // 签名换过时，换之前的也列在这里: 提示的依据里只说"换了"，要核对的人在这里看得到两边。
            if (formerSigners != null) {
                ListRow(
                    title = stringResource(R.string.detail_signers_before),
                    summary = formerSigners.sorted().joinToString("\n"),
                    position = if (state.removedAt == null) GroupPosition.MIDDLE else GroupPosition.LAST,
                )
            }
            if (state.removedAt == null) Components(components = state.components, text = text)
        }
    }
}

/** 声明的服务和开机自启接收器。读不到时写明原因，不显示成"0 个"。 */
@Composable
private fun Components(components: ComponentsUi, text: DetailText) {
    when (components) {
        ComponentsUi.Idle, ComponentsUi.Loading -> ListRow(
            title = stringResource(R.string.detail_components_loading),
            position = GroupPosition.LAST,
        )
        is ComponentsUi.Unreadable -> {
            ListRow(title = stringResource(R.string.detail_components_unreadable, text.reason(components.reason)), position = GroupPosition.LAST)
        }
        is ComponentsUi.Loaded -> {
            val services = components.components.services
            val receivers = components.components.bootReceivers
            ListRow(
                title = stringResource(R.string.detail_services, services.size),
                summary = services.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                position = GroupPosition.MIDDLE,
            )
            ListRow(
                title = stringResource(R.string.detail_boot_receivers, receivers.size),
                summary = receivers.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                position = GroupPosition.LAST,
            )
        }
    }
}
