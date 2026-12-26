package io.github.handsomevictor.accessmonitor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import kotlinx.coroutines.delay

/**
 * 横幅: 页面顶部的一条提示，带一个去处理的按钮，可以关掉。
 * 用在"缺少某项授权"这类事上。
 */
@Composable
fun Banner(
    text: String,
    actionLabel: String,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .pageWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(start = Spacing.l, top = Spacing.xs, end = Spacing.xs, bottom = Spacing.xs),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f).padding(top = Spacing.m),
            )
            IconButton(onClick = onDismiss) {
                Icon(
                    AppIcons.Close,
                    contentDescription = stringResource(R.string.action_dismiss),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
        TextButton(onClick = onAction, modifier = Modifier.align(Alignment.End)) { Text(actionLabel) }
    }
}

/** 空状态: 一句说明，可以带一个行动按钮。不用大插画。 */
@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        modifier = modifier.pageWidth().padding(vertical = Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Spacing.l),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (actionLabel != null && onAction != null) FilledTonalButton(onClick = onAction) { Text(actionLabel) }
    }
}

/** 出错: 就地一句话加重试按钮，不弹对话框。 */
@Composable
fun ErrorLine(text: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier = modifier.pageWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
    }
}

/**
 * "读不到"的说明: 一个小图标加一句话，写明读不到什么、为什么。
 *
 * 界面上凡是读不到的数据都要用它明说，不能显示成"没有": "读不到"和"没有"对使用者是两回事。
 */
@Composable
fun UnreadableNote(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            AppIcons.SeverityLow,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp).size(scaledIconSize(16.dp)),
        )
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 加载超过这么久才显示骨架屏。界面先显示数据库里的缓存，所以通常根本看不到它。 */
const val SKELETON_DELAY_MS: Long = 300

/**
 * 列表的骨架屏: 几行灰色的占位块。不闪动（没有循环动画）。
 *
 * 先等 [SKELETON_DELAY_MS]，这段时间里什么都不画: 数据来得快时不会闪一下。
 */
@Composable
fun SkeletonList(modifier: Modifier = Modifier, rows: Int = 6) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SKELETON_DELAY_MS)
        shown = true
    }
    if (!shown) return
    val description = stringResource(R.string.loading)
    Column(
        modifier = modifier.pageWidth().clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        val block = MaterialTheme.colorScheme.surfaceContainerHigh
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.l), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(RowIconSize).clip(CircleShape).background(block))
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Box(Modifier.width(160.dp).height(14.dp).clip(MaterialTheme.shapes.small).background(block))
                    Box(Modifier.fillMaxWidth(0.8f).height(12.dp).clip(MaterialTheme.shapes.small).background(block))
                }
            }
        }
    }
}
