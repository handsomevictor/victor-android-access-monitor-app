package io.github.handsomevictor.accessmonitor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing

/** 横屏和大屏上，内容最宽这么多，居中。 */
val PageMaxWidth: Dp = 640.dp

/** 页面里的一块内容: 占满宽度，左右留页边距；屏幕太宽时最宽 [PageMaxWidth]，整块居中。 */
fun Modifier.pageWidth(): Modifier =
    fillMaxWidth()
        .wrapContentWidth(Alignment.CenterHorizontally)
        .widthIn(max = PageMaxWidth)
        .fillMaxWidth()
        .padding(horizontal = Spacing.page)

/** 跟着系统字体一起放大的图标边长（[base] 是字体 100% 时的大小）。小图标紧挨着文字时用，不然字大了图标显得太小。 */
@Composable
fun scaledIconSize(base: Dp): Dp = base * LocalDensity.current.fontScale.coerceIn(1f, 2f)

/** 一行在它那一组里的位置。决定哪几个角是圆的、下面有没有分隔线。 */
enum class GroupPosition {
    ONLY, FIRST, MIDDLE, LAST;

    companion object {
        fun of(index: Int, count: Int): GroupPosition = when {
            count <= 1 -> ONLY
            index == 0 -> FIRST
            index == count - 1 -> LAST
            else -> MIDDLE
        }
    }
}

private val GroupCorner = 16.dp
private val Square = 0.dp

private fun GroupPosition.shape(): Shape = when (this) {
    GroupPosition.ONLY -> RoundedCornerShape(GroupCorner)
    GroupPosition.FIRST -> RoundedCornerShape(GroupCorner, GroupCorner, Square, Square)
    GroupPosition.MIDDLE -> RoundedCornerShape(Square)
    GroupPosition.LAST -> RoundedCornerShape(Square, Square, GroupCorner, GroupCorner)
}

/** 系统字体放大到 150% 以上。这时横着排不下的东西改成竖着排。 */
@Composable
fun isLargeText(): Boolean = LocalDensity.current.fontScale >= 1.5f

/** 列表项左边图标的边长。 */
val RowIconSize: Dp = 40.dp

/**
 * 列表项: 左边图标（可以没有），中间名称和一行摘要，右边提示标记或数值（可以没有）。
 *
 * 一组列表项连在一起像一个圆角容器，中间用细线隔开。每一项单独是一个 Composable，
 * 所以 600 个 App 的长列表也能只画屏幕上看得到的那几项。
 *
 * 整行是一个可点的整体，读屏时读成一句话。
 *
 * @param below 摘要下面再放一排东西（比如小标签）。可以没有。
 * @param trailingBelow 把右边的东西改放到文字下面。字体放得很大时用（见 [isLargeText]）: 不然它会把文字挤成很窄的一条。
 * @param shape 这一行的外形。默认按 [position] 来；放在卡片里时由卡片给（卡片的圆角和列表组的不一样）。
 * @param divider 下面画不画分隔线。默认按 [position] 来。
 * @param titleColor 标题的颜色。默认是正文的颜色；删除数据这类不能撤回的操作用错误色。
 * @param titleStyle 标题的字。默认是正文的大号字；标题是包名时用等宽的。
 */
@Composable
fun ListRow(
    title: String,
    position: GroupPosition,
    modifier: Modifier = Modifier,
    summary: String? = null,
    summaryColor: Color = Color.Unspecified,
    leading: (@Composable () -> Unit)? = null,
    below: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    trailingBelow: Boolean = false,
    shape: Shape = position.shape(),
    divider: Boolean = position == GroupPosition.FIRST || position == GroupPosition.MIDDLE,
    titleColor: Color = Color.Unspecified,
    titleStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    onClick: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .pageWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier.semantics(mergeDescendants = true) {}),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = Spacing.l, vertical = Spacing.m),
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) Box(modifier = Modifier.size(RowIconSize), contentAlignment = Alignment.Center) { leading() }
            Column(modifier = Modifier.weight(1f)) {
                // 不限制行数: 字体放大到 200% 时宁可多占几行，也不截断。
                Text(title, style = titleStyle, color = titleColor)
                if (summary != null) {
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (summaryColor == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else summaryColor,
                    )
                }
                if (below != null) Box(modifier = Modifier.padding(top = Spacing.s)) { below() }
                if (trailing != null && trailingBelow) Box(modifier = Modifier.padding(top = Spacing.s)) { trailing() }
            }
            if (trailing != null && !trailingBelow) trailing()
        }
        if (divider) {
            // 分隔线从文字的左边开始，不穿过图标。
            val inset = if (leading != null) Spacing.l + RowIconSize + Spacing.l else Spacing.l
            HorizontalDivider(modifier = Modifier.padding(start = inset), color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/**
 * 一组里的一块，内容自己定（[ListRow] 放不下的时候用，比如能展开的提示）。
 * 和 [ListRow] 用同一套圆角、底色和分隔线，所以可以和它排在同一组里。
 */
@Composable
fun GroupBox(position: GroupPosition, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .pageWidth()
            .clip(position.shape())
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        content()
        if (position == GroupPosition.FIRST || position == GroupPosition.MIDDLE) {
            HorizontalDivider(modifier = Modifier.padding(start = Spacing.l), color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** 分区标题: 小号、加粗、次要色。读屏时算一个标题，可以按标题跳着听。 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .pageWidth()
            .padding(start = Spacing.l, top = Spacing.xl, bottom = Spacing.s)
            .semantics { heading() },
    )
}

/**
 * 一段说明里并列的一条: 前面一个圆点，文字换行以后和第一行对齐。
 *
 * @param color 文字的颜色。默认是次要色（卡片里的补充说明）；整页都是这样的条目时用正文的颜色。
 */
@Composable
fun BulletPoint(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        // 圆点只是版式: 读屏时不念。
        Text(
            stringResource(R.string.list_bullet),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (color == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else color,
        )
    }
}

/** 小标签: 圆角 8dp（docs/DESIGN.md）。写一个事实（系统应用、已卸载），不带颜色的含义。 */
@Composable
fun Tag(text: String, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.small) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = Spacing.s, vertical = Spacing.xs))
    }
}
