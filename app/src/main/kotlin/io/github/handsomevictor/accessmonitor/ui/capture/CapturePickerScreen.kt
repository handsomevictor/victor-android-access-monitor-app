package io.github.handsomevictor.accessmonitor.ui.capture

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.EmptyPage
import io.github.handsomevictor.accessmonitor.ui.components.EmptyState
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.RowIconSize
import io.github.handsomevictor.accessmonitor.ui.components.SearchField
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.components.SkeletonList
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.icons.AppIconImage
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.monospace

/** 挑应用的页面上用户能做的事。 */
@Stable
class PickerActions(
    /** 返回抓包页。左上角的箭头和右上角的"完成"都是它: 选了什么是点一下就记住的，不用另外保存。 */
    val onBack: () -> Unit = {},
    val onQuery: (String) -> Unit = {},

    /** 点了一个应用: 选上，或者取消。参数是包名。 */
    val onToggle: (String) -> Unit = {},

    /** 一个都不选。 */
    val onClear: () -> Unit = {},
)

/**
 * 挑要抓哪些应用: 上面是搜索框和"已选几个"，下面是手机上的全部应用，点一行选上或者取消，可以选很多个。
 *
 * - 桌面上有图标的排在前面；没有图标的（多半是系统自带的部件）单独一组放在后面。
 * - 选了什么点一下就生效，返回就行。
 * - 范围是"全部应用，除了我选的"时挑的是不抓的应用（[PickerUiState.excluding]）: 标题和"选了几个"那一行换成相应的说法，
 *   搜索框下面多一句"勾选的不抓，其余的都抓"。勾的意思和平常相反，不写明的话容易选反。
 *
 * @param query 搜索框里现在的字。
 */
@Composable
fun CapturePickerScreen(state: PickerUiState, query: String, actions: PickerActions) {
    val resources = LocalResources.current
    val text = remember(resources) { CaptureText(resources) }
    PageScaffold(
        title = stringResource(if (state.excluding) R.string.picker_title_except else R.string.picker_title),
        onBack = actions.onBack,
        actions = {
            TextButton(onClick = actions.onBack, modifier = Modifier.heightIn(min = Spacing.touch).testTag(TestTags.PICKER_DONE)) {
                Text(stringResource(R.string.onboarding_done))
            }
        },
        pinned = true,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // 应用列表是空的时候没有可搜的，只留说明。
            if (state.loading || state.total > 0) {
                SearchField(query = query, onQuery = actions.onQuery, modifier = Modifier.testTag(TestTags.PICKER_SEARCH))
                if (state.excluding) {
                    Text(
                        stringResource(R.string.picker_except_note),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.pageWidth().padding(horizontal = Spacing.l).padding(top = Spacing.s),
                    )
                }
                SelectedLine(count = state.selected, excluding = state.excluding, text = text, onClear = actions.onClear)
            }
            when {
                state.loading -> SkeletonList(modifier = Modifier.padding(top = Spacing.s))
                state.total == 0 -> EmptyPage(
                    icon = AppIcons.Apps,
                    title = stringResource(R.string.picker_empty_title),
                    text = stringResource(R.string.picker_empty),
                )
                state.noMatch -> EmptyState(text = stringResource(R.string.picker_no_match, query.trim()))
                else -> AppList(state = state, onToggle = actions.onToggle)
            }
        }
    }
}

/**
 * 搜索框下面的一行: 选了几个（挑的是不抓的应用时写"不抓几个"），右边是"全部取消"（一个都没选时没有）。
 * 选的数目变了读屏会念。
 */
@Composable
private fun SelectedLine(count: Int, excluding: Boolean, text: CaptureText, onClear: () -> Unit) {
    Row(
        modifier = Modifier.pageWidth().heightIn(min = Spacing.touch).padding(start = Spacing.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            remember(count, excluding, text) { text.pickedCount(count, excluding) },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (count > 0) {
            TextButton(onClick = onClear, modifier = Modifier.heightIn(min = Spacing.touch).testTag(TestTags.PICKER_CLEAR)) {
                Text(stringResource(R.string.picker_clear))
            }
        }
    }
}

@Composable
private fun AppList(state: PickerUiState, onToggle: (String) -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxSize().testTag(TestTags.PICKER_LIST), contentPadding = PaddingValues(bottom = Spacing.xl)) {
        appRows(state.apps, hidden = false, onToggle = onToggle)
        if (state.hidden.isNotEmpty()) {
            item(key = "h-hidden", contentType = "heading") { SectionTitle(stringResource(R.string.picker_hidden_title)) }
            item(key = "hidden-note", contentType = "note") {
                Text(
                    stringResource(R.string.picker_hidden_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.pageWidth().padding(horizontal = Spacing.l).padding(bottom = Spacing.s),
                )
            }
            appRows(state.hidden, hidden = true, onToggle = onToggle)
        }
    }
}

/** @param hidden 这一组是桌面上没有图标的应用。 */
private fun LazyListScope.appRows(apps: List<PickerApp>, hidden: Boolean, onToggle: (String) -> Unit) {
    itemsIndexed(apps, key = { _, app -> "app:${app.packageName}" }, contentType = { _, _ -> "app" }) { index, app ->
        PickerRow(app = app, hidden = hidden, position = GroupPosition.of(index, apps.size), onToggle = onToggle)
    }
}

/**
 * 一个应用: 图标、名称，右边一个勾。整行可点，读屏时读成一个能勾选的项。
 *
 * 有同名的应用时，名称下面写包名，不然分不清点的是哪一个。没有名称的应用，标题就写包名（等宽字）。
 * 桌面上没有图标、又没有名称的: 包名下面写一行它是什么。只有一串包名的话，不知道它是什么，也不知道该不该选。
 *
 * @param hidden 它在"桌面上没有图标的应用"那一组里。
 */
@Composable
private fun PickerRow(app: PickerApp, hidden: Boolean, position: GroupPosition, onToggle: (String) -> Unit) {
    // 没有名称的应用: 标题写的就是包名。
    val unnamed = app.name == app.packageName
    // 桌面上有图标而没有名称的应用不一定是系统的部件: 不替它下这个结论。
    val note = if (unnamed && hidden) stringResource(R.string.picker_unnamed_note) else null
    GroupBox(position = position) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = app.selected, role = Role.Checkbox, onValueChange = { onToggle(app.packageName) })
                .testTag(TestTags.PICKER_APP)
                // 显示的包名里加了看不见的断行位置，读屏念原来的。
                .semantics {
                    if (app.showPackage) {
                        contentDescription = when {
                            !unnamed -> "${app.name}\n${app.packageName}"
                            note != null -> "${app.packageName}\n$note"
                            else -> app.packageName
                        }
                    }
                }
                .heightIn(min = 64.dp)
                .padding(horizontal = Spacing.l, vertical = Spacing.m),
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIconImage(app.packageName, app.versionCode, Modifier.size(RowIconSize))
            Column(modifier = Modifier.weight(1f)) {
                if (unnamed) {
                    // 包名里没有空格，一行放不下时在点后面断。
                    Text(remember(app.packageName) { CaptureText.breakable(app.packageName) }, style = MaterialTheme.typography.bodyLarge.monospace())
                } else {
                    Text(app.name, style = MaterialTheme.typography.bodyLarge)
                }
                if (app.showPackage && !unnamed) {
                    Text(
                        remember(app.packageName) { CaptureText.breakable(app.packageName) },
                        style = MaterialTheme.typography.bodySmall.monospace(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (note != null) {
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // 点击由整行处理，勾自己不接。
            Checkbox(checked = app.selected, onCheckedChange = null)
        }
    }
}
