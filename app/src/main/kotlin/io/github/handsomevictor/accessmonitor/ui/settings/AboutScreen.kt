package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing

/**
 * 发布版里带着的开源库，按来源分组。全部是 Apache License 2.0。
 *
 * 新增依赖时要在这里加上: `scripts/static_checks.py` 的 T-DEPS 会核对发布版的依赖清单里每个库都能在这里找到出处。
 */
internal val AboutLibraries: List<Int> = listOf(
    R.string.about_lib_androidx,
    R.string.about_lib_compose_mp,
    R.string.about_lib_kotlin,
    R.string.about_lib_coil,
    R.string.about_lib_okio,
    R.string.about_lib_accompanist,
    R.string.about_lib_guava,
    R.string.about_lib_jspecify,
)

/**
 * 关于: 版本、源码、许可、隐私声明、用到的开源库。全部是写死的文字，不读数据。
 *
 * @param version 现在装的版本。读不到时是 null。
 * @param updates 这个版本有没有应用内更新。没有时"什么时候联网"只说抓包这一种，和设置页的"联网"一组一致。
 * @param onOpenSource 点"源码": 用浏览器打开仓库的网页（是浏览器去联网，不是本 App）。
 * @param onHowItWorks 点隐私声明最下面那一行: 去"它是怎么工作的"说明页，那里是讲全的一份。
 */
@Composable
fun AboutScreen(version: String?, updates: Boolean, onBack: () -> Unit, onOpenSource: () -> Unit, onHowItWorks: () -> Unit) {
    PageScaffold(title = stringResource(R.string.about_title), onBack = onBack) { padding ->
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)) {
            Spacer(Modifier.height(Spacing.s))
            ListRow(
                title = stringResource(R.string.about_version),
                summary = version ?: stringResource(R.string.about_version_unknown),
                position = GroupPosition.FIRST,
            )
            // 只写去哪里看，不把整个地址摆出来: 一长串地址字体一大就占好几行，也没有人会照着它输入。
            ListRow(
                title = stringResource(R.string.about_source),
                position = GroupPosition.MIDDLE,
                trailing = { Icon(AppIcons.OpenExternal, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                onClick = onOpenSource,
            )
            ListRow(
                title = stringResource(R.string.about_license),
                summary = stringResource(R.string.about_license_summary),
                position = GroupPosition.LAST,
            )

            SectionTitle(stringResource(R.string.about_privacy))
            val privacy = listOf(
                stringResource(R.string.about_privacy_local),
                stringResource(R.string.about_privacy_readonly),
                stringResource(R.string.about_privacy_no_tracking),
                if (updates) {
                    // 关掉哪个开关，直接取更新页的标题和那个开关的文字: 用户照着字去找，字要和那边一样。
                    stringResource(R.string.about_privacy_network, stringResource(R.string.update_title), stringResource(R.string.update_auto))
                } else {
                    stringResource(R.string.about_privacy_network_no_update)
                },
            )
            privacy.forEachIndexed { index, line ->
                // 下面还有去说明页的那一行，所以这几段都不是"最后一行"。
                GroupBox(position = GroupPosition.of(index, privacy.size + 1)) {
                    Text(
                        line,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m),
                    )
                }
            }
            ListRow(
                title = stringResource(R.string.how_title),
                summary = stringResource(R.string.how_summary),
                position = GroupPosition.LAST,
                trailing = { Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                onClick = onHowItWorks,
            )

            SectionTitle(stringResource(R.string.about_libraries))
            AboutLibraries.forEachIndexed { index, name ->
                ListRow(
                    title = stringResource(name),
                    summary = stringResource(R.string.about_libraries_license),
                    position = GroupPosition.of(index, AboutLibraries.size),
                )
            }
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}
