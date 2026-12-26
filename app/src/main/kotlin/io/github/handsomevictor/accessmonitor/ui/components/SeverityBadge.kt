package io.github.handsomevictor.accessmonitor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.AppTheme
import io.github.handsomevictor.accessmonitor.ui.theme.SeverityTone
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing

/**
 * 提示标记: 小圆角标签，图标加文字（高 / 中 / 低 / 信息）。
 *
 * 不只靠颜色: 每个严重程度的图标形状不同，并且总是带文字。
 * 不吓人: "高"也只是这么一个小标签（docs/DESIGN.md）。
 */
@Composable
fun SeverityBadge(severity: Severity, modifier: Modifier = Modifier) {
    val tone = severity.tone
    Row(
        modifier = modifier
            .background(tone.container, MaterialTheme.shapes.small)
            .padding(horizontal = Spacing.s, vertical = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 旁边的文字已经说了是哪一级，图标不用再读一遍。
        Icon(severity.icon, contentDescription = null, tint = tone.onContainer, modifier = Modifier.size(scaledIconSize(16.dp)))
        Text(stringResource(severity.label), style = MaterialTheme.typography.labelMedium, color = tone.onContainer, maxLines = 1)
    }
}

val Severity.tone: SeverityTone
    @Composable @ReadOnlyComposable
    get() = when (this) {
        Severity.HIGH -> AppTheme.severity.high
        Severity.MEDIUM -> AppTheme.severity.medium
        Severity.LOW -> AppTheme.severity.low
        Severity.INFO -> AppTheme.severity.info
    }

val Severity.icon: ImageVector
    get() = when (this) {
        Severity.HIGH -> AppIcons.SeverityHigh
        Severity.MEDIUM -> AppIcons.SeverityMedium
        Severity.LOW -> AppIcons.SeverityLow
        Severity.INFO -> AppIcons.SeverityInfo
    }

val Severity.label: Int
    get() = when (this) {
        Severity.HIGH -> R.string.severity_high
        Severity.MEDIUM -> R.string.severity_medium
        Severity.LOW -> R.string.severity_low
        Severity.INFO -> R.string.severity_info
    }
