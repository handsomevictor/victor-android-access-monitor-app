package io.github.handsomevictor.accessmonitor.ui.components

import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * 几选一的分段按钮: 几个选项连成一条，选中的那一段填色并带一个勾（不只靠底色区分）。
 * 图表上面换时间范围、换分法用它。
 *
 * - 几段一样宽，占满整行: 选项只有两三个，一眼看得全，也比小标签好点。
 * - 文字不限行数: 字体放得很大时一段里的字折成两行，这一条跟着变高，不截断。
 *   几段始终一样高: 只有一段折行时，别的段跟着它变高，不会一高一低。
 * - 读屏时每一段是一个单选项，读得出选没选中。
 *
 * @param label 一个选项上写什么。
 * @param tag 一个选项的测试标记。不需要时返回 null。
 */
@Composable
fun <T> SegmentedChoice(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    tag: (T) -> String? = { null },
) {
    // 字体放得很大时两边的留白收窄: 三段并排时，一段里连一个短词都放不下，会从词中间断开。
    val padding = if (isLargeText()) PaddingValues(horizontal = TightPadding) else SegmentedButtonDefaults.ContentPadding
    // 高度取几段里最高的那一段，每一段再占满这个高度。
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth().height(IntrinsicSize.Max)) {
        options.forEachIndexed { index, option ->
            val name = tag(option)
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                modifier = Modifier.fillMaxHeight().then(if (name != null) Modifier.testTag(name) else Modifier),
                contentPadding = padding,
                label = { Text(label(option), textAlign = TextAlign.Center, modifier = Modifier.leaveRoomForCheck()) },
            )
        }
    }
}

/**
 * 给选中时的那个勾留出位置。
 *
 * 分段按钮量文字时用的是整段的宽度，没有扣掉勾: 文字正好占满一段时，勾会被挤到边框上。
 * 这里量文字时先把勾和间距的宽度扣掉。选没选中都扣: 换一个选项时文字的折行不会跟着变。
 */
private fun Modifier.leaveRoomForCheck(): Modifier = layout { measurable, constraints ->
    val room = (SegmentedButtonDefaults.IconSize + CheckSpacing).roundToPx()
    val placeable = measurable.measure(
        constraints.copy(minWidth = 0, maxWidth = (constraints.maxWidth - room).coerceAtLeast(0)),
    )
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** 勾和文字之间的间距，和分段按钮自己用的一样。 */
private val CheckSpacing = 8.dp

/** 字体放得很大时一段两边的留白。 */
private val TightPadding = 4.dp
