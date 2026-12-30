package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.data.repo.TrustedRule
import io.github.handsomevictor.accessmonitor.ui.components.EmptyState
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.RowIconSize
import io.github.handsomevictor.accessmonitor.ui.components.Tag
import io.github.handsomevictor.accessmonitor.ui.components.isLargeText
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.detail.title
import io.github.handsomevictor.accessmonitor.ui.icons.AppIconImage
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing

/**
 * 信任列表: 用户标过"我信任"的每一项，可以一项一项移除。
 *
 * 移除不用确认: 随时可以在那个 App 的详情页里重新标上。
 *
 * @param items null 是还没读出来，这时只有标题，不写"还没有"。
 * 已经卸载的应用写卸载前的名称（查得到的话），后面标"已卸载": 光摆一个包名，认不出是哪个应用。
 *
 * @param onOpenApp 点一行: 去那个 App 的详情页。本 App 已经没有记录的 App 点不了。
 */
@Composable
fun TrustListScreen(
    items: List<TrustedRule>?,
    onBack: () -> Unit,
    onRemove: (packageName: String, rule: RuleId) -> Unit,
    onOpenApp: (packageName: String) -> Unit,
) {
    PageScaffold(title = stringResource(R.string.trust_title), onBack = onBack) { padding ->
        when {
            items == null -> Unit
            items.isEmpty() -> Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)) {
                EmptyState(text = stringResource(R.string.trust_empty))
            }
            else -> LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = padding) {
                item(key = "intro", contentType = "text") {
                    Text(
                        stringResource(R.string.trust_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.pageWidth().padding(start = Spacing.l, end = Spacing.l, top = Spacing.s, bottom = Spacing.l),
                    )
                }
                itemsIndexed(items, key = { _, item -> item.packageName + "/" + item.rule.name }, contentType = { _, _ -> "row" }) { index, item ->
                    val name = item.app?.label ?: item.packageName
                    val rule = stringResource(item.rule.title)
                    val describe = stringResource(R.string.trust_remove_description, name, rule)
                    ListRow(
                        title = name,
                        position = GroupPosition.of(index, items.size),
                        summary = rule,
                        leading = { AppIconImage(item.packageName, item.app?.versionCode ?: 0, Modifier.size(RowIconSize)) },
                        below = if (item.removed) ({ Tag(stringResource(R.string.feed_tag_removed)) }) else null,
                        trailing = {
                            // 每一行的按钮都叫"移除"，读屏软件要知道移除的是哪一项。
                            TextButton(onClick = { onRemove(item.packageName, item.rule) }, modifier = Modifier.semantics { contentDescription = describe }) {
                                Text(stringResource(R.string.trust_remove))
                            }
                        },
                        trailingBelow = isLargeText(),
                        onClick = if (item.recorded) ({ onOpenApp(item.packageName) }) else null,
                    )
                }
                item(key = "end", contentType = "space") { Spacer(Modifier.height(Spacing.xl)) }
            }
        }
    }
}
