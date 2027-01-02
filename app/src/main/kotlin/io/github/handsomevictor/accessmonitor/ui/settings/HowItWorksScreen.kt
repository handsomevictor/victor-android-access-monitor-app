package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.BulletPoint
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.detail.ExpandIcon
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing

/** 说明页最下面"名词解释"里的词，从上到下。每一条是"词：解释"。 */
internal val HowItWorksTerms: List<Int> = listOf(
    R.string.how_term_alert,
    R.string.how_term_foreground,
    R.string.how_term_access,
    R.string.how_term_traffic,
    R.string.how_term_special,
    R.string.how_term_signature,
    R.string.how_term_system,
    R.string.how_term_domain,
    R.string.how_term_vpn,
    R.string.how_term_shared,
)

/**
 * "它是怎么工作的": 它读什么、什么时候读、存在哪、联不联网、抓包时做什么、查不到什么，最下面是名词解释。
 *
 * 这些话在引导、设置、关于、抓包页里各有一部分，这一页是讲全的一份；"查不到什么"只有这里有。
 * 全部是写死的文字，不读数据，所以没有加载中，也不会读不到。
 *
 * @param updates 这个版本有没有应用内更新。没有时"联不联网"只说抓包这一种，和设置页的"联网"一组一致。
 * @param initialTermsOpen 名词解释一开始是不是展开的。平时收着；截图测试用它直接拍展开的样子。
 */
@Composable
fun HowItWorksScreen(updates: Boolean, onBack: () -> Unit, initialTermsOpen: Boolean = false) {
    PageScaffold(title = stringResource(R.string.how_title), onBack = onBack) { padding ->
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)) {
            Section(R.string.how_reads_title) {
                Point(stringResource(R.string.how_reads_permissions))
                Point(stringResource(R.string.how_reads_access))
                Point(stringResource(R.string.how_reads_usage))
                Point(stringResource(R.string.how_reads_not))
            }
            Section(R.string.how_when_title) {
                Point(stringResource(R.string.how_when_open))
                Point(stringResource(R.string.how_when_auto))
                Point(stringResource(R.string.how_when_rest))
                Point(stringResource(R.string.how_when_capture))
            }
            Section(R.string.how_store_title) {
                Point(stringResource(R.string.how_store_local))
                // 那个按钮叫什么，直接取设置页上的字: 用户照着字去找。
                Point(stringResource(R.string.how_store_keep, stringResource(R.string.settings_clear)))
            }
            Section(R.string.how_network_title) {
                Point(stringResource(if (updates) R.string.how_network_two else R.string.how_network_one))
                Point(stringResource(R.string.how_network_none))
                Point(stringResource(R.string.how_network_more, stringResource(R.string.settings_section_network)))
            }
            Section(R.string.how_capture_title) {
                Point(stringResource(R.string.how_capture_vpn))
                Point(stringResource(R.string.how_capture_content))
            }
            Section(R.string.how_limits_title) {
                Point(stringResource(R.string.how_limits_sensors))
                Point(stringResource(R.string.how_limits_bypass))
                Point(stringResource(R.string.how_limits_baseband))
                Point(stringResource(R.string.how_limits_privileged))
                // 这一句是上面四条的结论，不是第五条: 不带圆点，加粗。
                // 用 SemiBold，不用 Medium: 中文字体常常没有 Medium 这一档，那样这一句在中文下和正文一样粗。
                Text(
                    stringResource(R.string.how_limits_so),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Terms(initiallyOpen = initialTermsOpen)
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

/** 一节: 小标题（读屏时算一个标题），下面一个圆角容器装着几条短句。 */
@Composable
private fun Section(@StringRes title: Int, content: @Composable ColumnScope.() -> Unit) {
    SectionTitle(stringResource(title))
    GroupBox(position = GroupPosition.ONLY) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
            content = content,
        )
    }
}

/** 一条短句。整页都是这样的条目，所以用正文的颜色，不用次要色。 */
@Composable
private fun Point(text: String) {
    BulletPoint(text, color = MaterialTheme.colorScheme.onSurface)
}

/**
 * 名词解释: 平时是收着的一行，点开是一行一个词。
 *
 * 十个词全摆出来会让页面长一倍，而多数人只是偶尔来查一个词。
 */
@Composable
private fun Terms(initiallyOpen: Boolean) {
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    val state = stringResource(if (open) R.string.detail_state_expanded else R.string.detail_state_collapsed)
    Column(modifier = Modifier.padding(top = Spacing.xl).testTag(TestTags.HOW_TERMS)) {
        ListRow(
            title = stringResource(R.string.how_terms),
            position = if (open) GroupPosition.FIRST else GroupPosition.ONLY,
            // 展开还是收起是这一行的"状态"，读屏时会念出来；箭头只是装饰。
            modifier = Modifier.semantics { stateDescription = state },
            trailing = { ExpandIcon(open) },
            onClick = { open = !open },
        )
        if (open) {
            GroupBox(position = GroupPosition.LAST) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    for (term in HowItWorksTerms) {
                        val text = stringResource(term)
                        Text(remember(text) { termText(text) }, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

/**
 * 把"词：解释"里的词加粗，一眼能找到要查的那个词。
 *
 * 第一个冒号（中文的全角或英文的半角）前面是词。没有冒号就原样显示。
 */
internal fun termText(text: String): AnnotatedString {
    val end = text.indexOfFirst { it == '：' || it == ':' }
    if (end <= 0) return AnnotatedString(text)
    return buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(0, end)) }
        append(text.substring(end))
    }
}
