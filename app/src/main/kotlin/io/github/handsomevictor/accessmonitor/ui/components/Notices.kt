package io.github.handsomevictor.accessmonitor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.tabularNumbers
import kotlin.math.roundToInt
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

/** 列表里的空状态: 一句说明，可以带一个行动按钮。页面上还有别的内容时用；整页都空着时用 [EmptyPage]。 */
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

/**
 * 整页的空状态: 一个图标、一句标题、一两句说明，可以带一个行动按钮。页面上没有别的内容时用。
 *
 * - 内容放在中间偏上（上面的空白占 [EMPTY_PAGE_TOP_SHARE]）: 正中间看起来偏低。
 * - 能滚动: 字体放得很大、屏幕又矮时内容比一屏高。能滚动的东西也才接得住下拉刷新的手势。
 * - 图标只是装饰，读屏时不读；标题读成一个标题。
 */
@Composable
fun EmptyPage(
    icon: ImageVector,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        // 先占满再滚动: 里面那一列至少有一屏高，下面的排法才有"中间"可言。
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.xxl, vertical = Spacing.xl),
        verticalArrangement = AboveCentre,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyPageContent(icon = icon, title = title, text = text, actionLabel = actionLabel, onAction = onAction)
    }
}

/**
 * [EmptyPage] 里的那一块内容: 图标、标题、说明、按钮，竖着居中排。
 *
 * 单独拿出来，是因为同一段说明有时要放在列表的开头（下面还有别的内容），这时不能占满一屏、也不能自己滚动。
 */
@Composable
fun EmptyPageContent(
    icon: ImageVector,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(modifier = modifier.widthIn(max = EmptyPageMaxWidth), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Spacing.xl).semantics { heading() },
        )
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Spacing.m),
        )
        if (actionLabel != null && onAction != null) {
            FilledTonalButton(onClick = onAction, modifier = Modifier.padding(top = Spacing.xl)) { Text(actionLabel) }
        }
    }
}

/** 空状态上面的空白占全部空白的多少。 */
const val EMPTY_PAGE_TOP_SHARE: Float = 0.36f

/** 空状态的文字最宽这么多: 再宽一行太长，不好读。 */
private val EmptyPageMaxWidth = 360.dp

/** 竖着排: 把空白按 [EMPTY_PAGE_TOP_SHARE] 分到上面，其余在下面。内容比一屏高时从顶上开始。 */
private val AboveCentre = object : Arrangement.Vertical {
    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        var y = ((totalSize - sizes.sum()).coerceAtLeast(0) * EMPTY_PAGE_TOP_SHARE).roundToInt()
        for (index in sizes.indices) {
            outPositions[index] = y
            y += sizes[index]
        }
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
 * 这次没读到应用列表: 一句标题，下面说现在显示的是哪一次的结果，旁边一个"重试"。
 *
 * 读不到的原因、"刷新失败"不在旁边再各写一句: 对使用者是同一件事，说一次、给一个出路就够了。
 * 标题读成一个标题；字体放得很大时按钮放到文字下面，不把文字挤成很窄的一条。
 *
 * @param lastOk 上一次读成功是什么时候，已经写成文字。从来没有读成功过时是 null，不写那一句。
 */
@Composable
fun AppsUnreadNotice(lastOk: String?, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val stacked = isLargeText()
    val retry: @Composable () -> Unit = { TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) } }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                stringResource(R.string.apps_unread_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (lastOk != null) {
                Text(
                    stringResource(R.string.apps_unread_last, lastOk),
                    style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // 按钮自己带着留白，往左挪一点，字才和上面的文字对齐。
            if (stacked) Box(modifier = Modifier.offset(x = -Spacing.m)) { retry() }
        }
        if (!stacked) retry()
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
 * 一张图的骨架: 一行字的占位，下面几根柱子的占位。和 [SkeletonList] 一样先等 [SKELETON_DELAY_MS]、不闪动。
 *
 * 详情页的几张图各自查各自的，结果还没到时用它占着位置: 一行静止的"正在加载"看起来像卡住了。
 */
@Composable
fun SkeletonChart(modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SKELETON_DELAY_MS)
        shown = true
    }
    if (!shown) return
    val description = stringResource(R.string.loading)
    val block = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Box(Modifier.width(160.dp).height(14.dp).clip(MaterialTheme.shapes.small).background(block))
        Row(
            modifier = Modifier.fillMaxWidth().height(SkeletonChartHeight),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            verticalAlignment = Alignment.Bottom,
        ) {
            for (share in SKELETON_BARS) {
                Box(Modifier.weight(1f).fillMaxHeight(share).clip(MaterialTheme.shapes.small).background(block))
            }
        }
    }
}

private val SkeletonChartHeight = 96.dp

/** 骨架里几根柱子各有多高（占整块高度的多少）。高低错开，看得出是一张图。 */
private val SKELETON_BARS = listOf(0.35f, 0.6f, 0.45f, 0.8f, 0.55f, 0.7f, 0.4f)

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
