package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.capture.SessionLine
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.EmptyPage
import io.github.handsomevictor.accessmonitor.ui.components.EmptyPageContent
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
    /** 点了以前的一次抓包: 去看它的结果。参数是那次会话的编号。 */
    val onOpenSession: (Long) -> Unit = {},
)

/**
 * 抓包页: 一段说明，下面是以前的每一次抓包（新的在前），点一行看那一次的结果；列表下面写明这些记录会按保留期自动删除。
 *
 * 一次抓包都没有时只有那段说明，占一整页。数据库的第一批结果还没到时也先画成这样:
 * 绝大多数时候库里本来就是空的，这样打开页面时不会先空一下再出现说明。
 */
@Composable
fun CaptureScreen(state: CaptureUiState, actions: CaptureActions) {
    PageScaffold(title = stringResource(R.string.tab_capture), pinned = true) { padding ->
        if (state.sessions.isEmpty()) {
            EmptyPage(
                icon = AppIcons.Capture,
                title = stringResource(R.string.capture_later_title),
                text = stringResource(R.string.capture_later),
                modifier = Modifier.padding(padding),
            )
        } else {
            History(state = state, actions = actions, padding = padding)
        }
    }
}

@Composable
private fun History(state: CaptureUiState, actions: CaptureActions, padding: PaddingValues) {
    val resources = LocalResources.current
    val text = remember(resources) { CaptureText(resources) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding).testTag(TestTags.CAPTURE_LIST),
        contentPadding = PaddingValues(bottom = Spacing.xl),
    ) {
        // 和一次都没抓过时是同一段说明，只是不再占一整页。
        item(key = "intro", contentType = "intro") {
            Box(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xxl, vertical = Spacing.xl),
                contentAlignment = Alignment.Center,
            ) {
                EmptyPageContent(
                    icon = AppIcons.Capture,
                    title = stringResource(R.string.capture_later_title),
                    text = stringResource(R.string.capture_later),
                )
            }
        }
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
}

/**
 * 一次抓包: 什么时候开始的，下面是持续多久、抓的范围，记到了什么，多少流量。
 *
 * 没有结束时间的写"没有正常结束"，不写成正在进行。整行是一个可点的整体，读屏时读成一句话。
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
