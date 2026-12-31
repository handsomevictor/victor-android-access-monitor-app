package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.capture.CaptureDefaults
import io.github.handsomevictor.accessmonitor.capture.StopReason
import io.github.handsomevictor.accessmonitor.core.capture.SessionLine
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing

/** 抓包页上用户能做的事。 */
@Stable
class CaptureActions(
    /** 点了以前的一次抓包，或者"查看这次的结果": 去看它的结果。参数是那次会话的编号。 */
    val onOpenSession: (Long) -> Unit = {},

    /** 选了一个时长（分钟；不限时是 [CaptureDefaults.UNLIMITED]）。 */
    val onDuration: (Int) -> Unit = {},

    /** 选了范围。true 是只抓选中的应用。 */
    val onSelectedOnly: (Boolean) -> Unit = {},

    /** 去挑应用。 */
    val onPickApps: () -> Unit = {},
    val onStart: () -> Unit = {},
    val onStop: () -> Unit = {},

    /** 看完"手机会先问你一次"的说明，点了继续: 这时才请系统去问。 */
    val onConsentContinue: () -> Unit = {},
    val onConsentCancel: () -> Unit = {},

    /** 把"没能开始"或者"上一次是怎么结束的"那段说明关掉。 */
    val onDismiss: () -> Unit = {},

    /** 去把通知打开。参数是现在为什么显示不出来。 */
    val onSetUpNotifications: (StopNotification) -> Unit = {},
)

/**
 * 页面刚打开时的样子。截图测试用它直接拍展开的样子。
 *
 * @param limitsOpen "抓包要知道的几件事"展开着。
 */
@Immutable
data class CaptureExpansion(val limitsOpen: Boolean = false)

/**
 * 抓包页。从上到下:
 *
 * - 没有在抓时: 抓包是什么；选抓多久、抓哪些应用；"开始抓包"。点了以后系统还没允许建 VPN 的话，
 *   先在原地说明接下来系统会问什么，点了"继续"才弹系统的确认框。没能开始的原因写在按钮上面。
 * - 正在抓时: 什么时候开始的、什么时候自己停、抓哪些应用、目前记到了什么；"停止抓包"。
 * - 上一次是怎么结束的（刚停下来时在最上面），可以直接去看结果。
 * - 抓包做不到的事（收着，点开看）。
 * - 以前的每一次抓包（新的在前），点一行看那一次的结果；下面写明这些记录会按保留期自动删除。
 *
 * 上面的开始区不等数据库: 页面一出来就能用。
 */
@Composable
fun CaptureScreen(state: CaptureUiState, actions: CaptureActions, initial: CaptureExpansion = CaptureExpansion()) {
    val resources = LocalResources.current
    val text = remember(resources) { CaptureText(resources) }
    var limitsOpen by rememberSaveable { mutableStateOf(initial.limitsOpen) }
    val listState = rememberLazyListState()
    val ended = state.ended?.takeUnless { state.phase.busy }
    // "正在抓包"和"抓包已经停止"都在最上面。它们出现时列表可能停在下面（开始按钮在说明和两个选择的下面；
    // 到时间的那一刻用户可能正看着以前的抓包）: 滚回最上面，不然看不到。
    // 只在刚出现时滚一次: 记着已经为哪一个滚过，从别的页面回来、转屏以后不再滚。
    val topKey = when {
        ended != null -> "ended:${ended.reason}:${ended.sessionId}"
        state.phase is CapturePhase.Running || state.phase == CapturePhase.Stopping -> "live"
        else -> null
    }
    var scrolledFor by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(topKey) {
        if (topKey != null && topKey != scrolledFor) listState.animateScrollToItem(0)
        scrolledFor = topKey
    }
    PageScaffold(title = stringResource(R.string.tab_capture), pinned = true) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag(TestTags.CAPTURE_LIST),
            state = listState,
            contentPadding = PaddingValues(top = Spacing.s, bottom = Spacing.xl),
        ) {
            // 刚停下来的那一次放在最上面: 停止按钮原来就在这个位置，点完不用找。
            if (ended != null) {
                item(key = "ended", contentType = "notice") { EndedNotice(ended = ended, actions = actions) }
            }
            when (val phase = state.phase) {
                is CapturePhase.Running -> running(phase = phase, state = state, text = text, actions = actions)
                CapturePhase.Stopping -> item(key = "stopping", contentType = "stopping") { StoppingCard() }
                else -> setup(state = state, text = text, actions = actions)
            }
            limits(open = limitsOpen, onToggle = { limitsOpen = !limitsOpen })
            if (state.sessions.isNotEmpty()) history(state = state, text = text, actions = actions)
        }
    }
}

/** 抓包正在开始、正在进行或者正在收尾。 */
private val CapturePhase.busy: Boolean
    get() = this is CapturePhase.Starting || this is CapturePhase.Running || this is CapturePhase.Stopping

// ---------------------------------------------------------------- 开始之前

private fun LazyListScope.setup(state: CaptureUiState, text: CaptureText, actions: CaptureActions) {
    val setup = state.setup
    item(key = "intro", contentType = "intro") { Intro() }

    item(key = "h-duration", contentType = "heading") { SectionTitle(stringResource(R.string.capture_duration_title)) }
    item(key = "duration", contentType = "duration") { DurationChoice(setup = setup, text = text, onDuration = actions.onDuration) }

    item(key = "h-scope", contentType = "heading") { SectionTitle(stringResource(R.string.capture_scope_title)) }
    item(key = "scope", contentType = "scope") { ScopeChoice(setup = setup, text = text, actions = actions) }

    if (state.notification != StopNotification.SHOWN) {
        item(key = "notify", contentType = "notice") { NotificationNote(state.notification, actions.onSetUpNotifications) }
    }
    val problem = state.problem
    if (problem != null) {
        item(key = "problem", contentType = "notice") { ProblemNotice(problem = problem, onDismiss = actions.onDismiss) }
    }
    if (state.phase == CapturePhase.Consent) {
        // 说明放在开始按钮原来的位置上，"继续"就是它的下一步。
        item(key = "consent", contentType = "notice") { ConsentCard(actions = actions) }
    } else {
        item(key = "start", contentType = "start") {
            StartButton(starting = state.phase == CapturePhase.Starting, enabled = setup.canStart, onStart = actions.onStart)
        }
    }
}

/** 抓包是什么: 一句标题，两段话。第二段是它不做什么。 */
@Composable
private fun Intro() {
    Column(
        modifier = Modifier.pageWidth().padding(horizontal = Spacing.l, vertical = Spacing.s),
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Text(
            stringResource(R.string.capture_intro_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        Text(stringResource(R.string.capture_intro), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(R.string.capture_intro_private),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 抓多久: 几个选项排成一排（放不下就换行），只能选一个；下面一句话写明选的这一个意味着什么。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DurationChoice(setup: CaptureSetup, text: CaptureText, onDuration: (Int) -> Unit) {
    Column(modifier = Modifier.pageWidth().padding(horizontal = Spacing.l)) {
        FlowRow(modifier = Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            for (minutes in CaptureDefaults.DURATION_OPTIONS_MINUTES) {
                FilterChip(
                    selected = minutes == setup.durationMinutes,
                    onClick = { onDuration(minutes) },
                    label = { Text(remember(minutes, text) { text.durationOption(minutes) }) },
                    // 几个里只能选一个: 读屏时读成单选，不读成"勾选"。
                    modifier = Modifier.semantics { role = Role.RadioButton }.testTag(TestTags.CAPTURE_DURATION + minutes),
                )
            }
        }
        Text(
            stringResource(if (setup.unlimited) R.string.capture_duration_unlimited_note else R.string.capture_duration_timed_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Spacing.xs),
        )
    }
}

/**
 * 抓哪些应用: 全部，还是只抓选中的。选了"只抓我选的应用"以后下面多一行去挑应用，写着选了几个、是哪几个。
 * 一个都没选时在下面写明为什么不能开始。
 */
@Composable
private fun ScopeChoice(setup: CaptureSetup, text: CaptureText, actions: CaptureActions) {
    Column {
        Column(modifier = Modifier.selectableGroup()) {
            ChoiceRow(
                title = stringResource(R.string.capture_scope_all),
                selected = !setup.selectedOnly,
                position = GroupPosition.FIRST,
                tag = TestTags.CAPTURE_SCOPE_ALL,
                onClick = { actions.onSelectedOnly(false) },
            )
            ChoiceRow(
                title = stringResource(R.string.capture_scope_option_selected),
                selected = setup.selectedOnly,
                position = if (setup.selectedOnly) GroupPosition.MIDDLE else GroupPosition.LAST,
                tag = TestTags.CAPTURE_SCOPE_SELECTED,
                onClick = { actions.onSelectedOnly(true) },
            )
        }
        if (setup.selectedOnly) {
            ListRow(
                title = stringResource(R.string.capture_pick_row),
                position = GroupPosition.LAST,
                modifier = Modifier.testTag(TestTags.CAPTURE_PICK),
                summary = remember(setup.selected, setup.selectedNames, text) { text.picked(setup.selected, setup.selectedNames) },
                trailing = { Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                onClick = actions.onPickApps,
            )
            if (!setup.canStart) {
                Text(
                    stringResource(R.string.capture_nothing_selected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.pageWidth().padding(horizontal = Spacing.l).padding(top = Spacing.s),
                )
            }
        }
    }
}

/** 几个里选一个的一行: 左边一个圆点，整行可点。 */
@Composable
private fun ChoiceRow(title: String, selected: Boolean, position: GroupPosition, tag: String, onClick: () -> Unit) {
    GroupBox(position = position) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .testTag(tag)
                .heightIn(min = Spacing.touch)
                .padding(horizontal = Spacing.l, vertical = Spacing.m),
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 点击由整行处理，圆点自己不接。
            RadioButton(selected = selected, onClick = null)
            Text(title, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/**
 * "开始抓包"。占满一行，是这一页上最显眼的东西。
 *
 * @param starting 已经点过了，VPN 还没建好: 这一小段不能再点。
 * @param enabled 现在能不能开始（只抓选中的应用时至少要选一个；原因写在上面）。
 */
@Composable
private fun StartButton(starting: Boolean, enabled: Boolean, onStart: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Button(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            onStart()
        },
        enabled = enabled && !starting,
        modifier = Modifier.pageWidth().padding(top = Spacing.l).heightIn(min = Spacing.touch).testTag(TestTags.CAPTURE_START),
    ) {
        Text(stringResource(if (starting) R.string.capture_starting else R.string.capture_start))
    }
}

// ---------------------------------------------------------------- 说明

/**
 * 页面里的一块说明: 一句标题，下面几段话，最下面靠右是按钮。
 *
 * @param announce 出现时读屏要念出来（它是点了按钮以后的结果，不念的话看不见屏幕的人不知道发生了什么）。
 */
@Composable
private fun Notice(
    title: String?,
    paragraphs: List<String>,
    tag: String,
    modifier: Modifier = Modifier,
    announce: Boolean = false,
    buttons: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .pageWidth()
            .padding(top = Spacing.l)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .testTag(tag)
            .padding(start = Spacing.l, top = Spacing.l, end = Spacing.s, bottom = Spacing.s),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = Spacing.s)
                .semantics(mergeDescendants = true) { if (announce) liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            if (title != null) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.semantics { heading() },
                )
            }
            for (paragraph in paragraphs) {
                Text(paragraph, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
        NoticeButtons(buttons)
    }
}

/** 说明里的按钮。和别的能点的东西一样至少 48dp 高。 */
@Composable
private fun NoticeButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = Spacing.touch)) { Text(text) }
}

/** 说明下面的按钮: 靠右排；字体很大、一行放不下时换行，不截断。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoticeButtons(buttons: @Composable () -> Unit) {
    FlowRow(
        // 右边和上面的字对齐；实心的按钮不贴着卡片的边。
        modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs, end = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.End),
    ) { buttons() }
}

/** 出现的时候把自己滚进屏幕里: 它是点了按钮以后才出来的，可能有一半在屏幕下面。 */
@Composable
private fun rememberShownOnAppear(): BringIntoViewRequester {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(requester) { requester.bringIntoView() }
    return requester
}

/** 系统的确认框弹出来之前的说明: 接下来手机会问什么，这个 VPN 是什么，同意和不同意各会怎样。 */
@Composable
private fun ConsentCard(actions: CaptureActions) {
    Notice(
        title = stringResource(R.string.capture_consent_title),
        paragraphs = listOf(stringResource(R.string.capture_consent_body), stringResource(R.string.capture_consent_after)),
        tag = TestTags.CAPTURE_CONSENT,
        modifier = Modifier.bringIntoViewRequester(rememberShownOnAppear()),
        announce = true,
    ) {
        NoticeButton(stringResource(R.string.action_cancel), onClick = actions.onConsentCancel)
        // 往下走的那一个是实心的: 两个都是文字按钮时分不出该点哪个。
        Button(onClick = actions.onConsentContinue, modifier = Modifier.heightIn(min = Spacing.touch)) {
            Text(stringResource(R.string.capture_consent_continue))
        }
    }
}

/** 没能开始: 为什么，下一步怎么办。就写在开始按钮上面，不弹窗。 */
@Composable
private fun ProblemNotice(problem: StartProblem, onDismiss: () -> Unit) {
    Notice(
        title = stringResource(R.string.capture_problem_title),
        paragraphs = listOf(stringResource(problem.text)),
        tag = TestTags.CAPTURE_PROBLEM,
        modifier = Modifier.bringIntoViewRequester(rememberShownOnAppear()),
        announce = true,
    ) {
        NoticeButton(stringResource(R.string.action_dismiss), onClick = onDismiss)
    }
}

/** 上一次抓包停了: 是怎么停的，记到的东西还在不在；有结果可看时给一个入口。 */
@Composable
private fun EndedNotice(ended: CaptureEnded, actions: CaptureActions) {
    val sessionId = ended.sessionId
    // 没建起来的那一次根本没开始过: 标题写"没有开始"，不写"已经停止"。
    val neverStarted = ended.reason == StopReason.START_FAILED
    Notice(
        title = stringResource(if (neverStarted) R.string.capture_problem_title else R.string.capture_ended_title),
        paragraphs = listOf(stringResource(ended.reason.text)),
        tag = TestTags.CAPTURE_ENDED,
        // 下面紧接着是页面的说明: 留出空，不让两段话的标题贴在一起。
        modifier = Modifier.padding(bottom = Spacing.m),
        announce = true,
    ) {
        NoticeButton(stringResource(R.string.action_dismiss), onClick = actions.onDismiss)
        // 没开始过的、记录被删掉的那一次没有结果可看。
        if (sessionId != null && !neverStarted && ended.reason != StopReason.RECORD_DELETED) {
            Button(
                onClick = { actions.onOpenSession(sessionId) },
                modifier = Modifier.heightIn(min = Spacing.touch).testTag(TestTags.CAPTURE_VIEW_RESULT),
            ) { Text(stringResource(R.string.capture_view_result)) }
        }
    }
}

/** 通知栏里不会有带"停止"按钮的那条通知: 写明后果（要回到这一页来停），给一个去打开通知的入口。不拦着开始。 */
@Composable
private fun NotificationNote(notification: StopNotification, onSetUp: (StopNotification) -> Unit) {
    Notice(
        title = null,
        paragraphs = listOf(
            stringResource(
                if (notification == StopNotification.CHANNEL_OFF) R.string.capture_notify_channel_off else R.string.capture_notify_blocked,
            ),
        ),
        tag = TestTags.CAPTURE_NOTIFY,
    ) {
        NoticeButton(stringResource(R.string.capture_notify_allow)) { onSetUp(notification) }
    }
}

private val StartProblem.text: Int
    get() = when (this) {
        StartProblem.ALREADY_RUNNING -> R.string.capture_problem_already_running
        StartProblem.NO_NETWORK_PERMISSION -> R.string.capture_problem_no_network_permission
        StartProblem.OTHER_VPN_ACTIVE -> R.string.capture_problem_other_vpn
        StartProblem.NO_NETWORK -> R.string.capture_problem_no_network
        StartProblem.NO_APP_TO_CAPTURE -> R.string.capture_problem_no_app
        StartProblem.NOT_IN_FOREGROUND -> R.string.capture_problem_not_in_foreground
        StartProblem.CONSENT_DECLINED -> R.string.capture_problem_consent_declined
        StartProblem.CONSENT_UNAVAILABLE -> R.string.capture_problem_consent_unavailable
    }

private val StopReason.text: Int
    get() = when (this) {
        StopReason.USER -> R.string.capture_ended_user
        StopReason.TIME_UP -> R.string.capture_ended_time_up
        StopReason.REVOKED -> R.string.capture_ended_revoked
        StopReason.START_FAILED -> R.string.capture_ended_start_failed
        StopReason.TUNNEL_ERROR -> R.string.capture_ended_tunnel_error
        StopReason.STORAGE_ERROR -> R.string.capture_ended_storage_error
        StopReason.RECORD_DELETED -> R.string.capture_ended_record_deleted
        StopReason.SERVICE_DESTROYED -> R.string.capture_ended_service_destroyed
    }

// ---------------------------------------------------------------- 正在抓

private fun LazyListScope.running(phase: CapturePhase.Running, state: CaptureUiState, text: CaptureText, actions: CaptureActions) {
    item(key = "running", contentType = "running") {
        RunningCard(phase = phase, live = state.live, today = state.today, text = text, onStop = actions.onStop)
    }
    item(key = "view-live", contentType = "link") {
        ListRow(
            title = stringResource(R.string.capture_view_live),
            position = GroupPosition.ONLY,
            modifier = Modifier.padding(top = Spacing.s).testTag(TestTags.CAPTURE_VIEW_LIVE),
            trailing = { Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            onClick = { actions.onOpenSession(phase.sessionId) },
        )
    }
    if (state.notification != StopNotification.SHOWN) {
        item(key = "notify", contentType = "notice") { NotificationNote(state.notification, actions.onSetUpNotifications) }
    }
}

/**
 * 正在抓的这一次: 什么时候开始的、什么时候自己停（不限时的写明要手动停）、抓哪些应用、目前记到了什么；下面是"停止抓包"。
 *
 * "目前记到"跟着数据库里新写进来的记录变，不是定时去查的。
 */
@Composable
private fun RunningCard(phase: CapturePhase.Running, live: SessionLine?, today: Long, text: CaptureText, onStop: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    GroupBox(position = GroupPosition.ONLY, modifier = Modifier.testTag(TestTags.CAPTURE_RUNNING)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Text(
                stringResource(R.string.capture_running_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Fact(stringResource(R.string.session_label_started), remember(phase.startedAt, today, text) { text.moment(phase.startedAt, today) })
            Fact(stringResource(R.string.capture_label_stops), remember(phase.endsAt, today, text) { text.stops(phase.endsAt, today) })
            Fact(stringResource(R.string.capture_label_scope), remember(phase.selectedApps, text) { text.scope(phase.selectedApps) })
            Fact(stringResource(R.string.capture_label_recorded), remember(live, text) { text.recorded(live) })
            Text(
                stringResource(R.string.capture_running_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onStop()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touch).testTag(TestTags.CAPTURE_STOP),
            ) {
                Text(stringResource(R.string.capture_stop))
            }
        }
    }
}

/** 正在收尾: 写明在做什么，按钮是灰的，不能再点。 */
@Composable
private fun StoppingCard() {
    GroupBox(position = GroupPosition.ONLY, modifier = Modifier.testTag(TestTags.CAPTURE_RUNNING)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Text(
                stringResource(R.string.capture_stopping),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                },
            )
            Text(
                stringResource(R.string.capture_stopping_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = {},
                enabled = false,
                modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touch).testTag(TestTags.CAPTURE_STOP),
            ) {
                Text(stringResource(R.string.capture_stopping))
            }
        }
    }
}

// ---------------------------------------------------------------- 限制

private val LIMITS: List<Int> = listOf(
    R.string.capture_limit_one_vpn,
    R.string.capture_limit_battery,
    R.string.capture_limit_dns,
    R.string.capture_limit_shared,
    R.string.capture_limit_bypass,
    R.string.capture_limit_brief,
    R.string.capture_limit_ping,
)

/** 抓包做不到的事: 平时收着，点一下展开。 */
private fun LazyListScope.limits(open: Boolean, onToggle: () -> Unit) {
    item(key = "limits", contentType = "limits") {
        val state = stringResource(if (open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
        ListRow(
            title = stringResource(R.string.capture_limits_title),
            position = if (open) GroupPosition.FIRST else GroupPosition.ONLY,
            modifier = Modifier.padding(top = Spacing.xl).testTag(TestTags.CAPTURE_LIMITS).semantics { stateDescription = state },
            trailing = { ExpandIcon(open) },
            onClick = onToggle,
        )
    }
    if (open) {
        item(key = "limits-text", contentType = "limits-text") {
            GroupBox(position = GroupPosition.LAST) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    for (limit in LIMITS) {
                        Text(stringResource(limit), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 以前的抓包

private fun LazyListScope.history(state: CaptureUiState, text: CaptureText, actions: CaptureActions) {
    item(key = "h-history", contentType = "heading") { SectionTitle(stringResource(R.string.capture_history_title)) }
    itemsIndexed(state.sessions, key = { _, line -> "session:${line.id}" }, contentType = { _, _ -> "session" }) { index, line ->
        SessionRow(
            line = line,
            position = GroupPosition.of(index, state.sessions.size),
            today = state.today,
            text = text,
            onOpen = actions.onOpenSession,
        )
    }
    item(key = "retention", contentType = "note") {
        // 设置项的名字直接取设置页用的那一条文字: 那边改了名，这里跟着改。
        Text(
            text = stringResource(R.string.capture_history_retention, stringResource(R.string.settings_retention)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.pageWidth().padding(horizontal = Spacing.l).padding(top = Spacing.s),
        )
    }
}

/**
 * 一次抓包: 什么时候开始的，下面是持续多久、抓的范围，记到了什么，多少流量。
 *
 * 没有结束时间的写"没有正常结束"（正在进行的那一次不在这个列表里）。整行是一个可点的整体，读屏时读成一句话。
 */
@Composable
private fun SessionRow(line: SessionLine, position: GroupPosition, today: Long, text: CaptureText, onOpen: (Long) -> Unit) {
    ListRow(
        title = remember(line.startedAt, today, text) { text.started(line, today) },
        position = position,
        modifier = Modifier.testTag(TestTags.CAPTURE_SESSION),
        summary = remember(line, text) { text.sessionSummary(line) },
        trailing = { Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        onClick = { onOpen(line.id) },
    )
}
