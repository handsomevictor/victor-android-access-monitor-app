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
 * @param onOpenSource 点"源码": 用浏览器打开仓库的网页（是浏览器去联网，不是本 App）。
 */
@Composable
fun AboutScreen(version: String?, onBack: () -> Unit, onOpenSource: () -> Unit) {
    PageScaffold(title = stringResource(R.string.about_title), onBack = onBack) { padding ->
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)) {
            Spacer(Modifier.height(Spacing.s))
            ListRow(
                title = stringResource(R.string.about_version),
                summary = version ?: stringResource(R.string.about_version_unknown),
                position = GroupPosition.FIRST,
            )
            ListRow(
                title = stringResource(R.string.about_source),
                // 整个地址原样显示。不在代码里拆协议头: 联网主机的检查（T-HOSTS）不允许把协议头和主机分开处理。
                summary = stringResource(R.string.about_source_url),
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
                R.string.about_privacy_local,
                R.string.about_privacy_readonly,
                R.string.about_privacy_no_tracking,
                R.string.about_privacy_network,
            )
            privacy.forEachIndexed { index, line ->
                GroupBox(position = GroupPosition.of(index, privacy.size)) {
                    Text(
                        stringResource(line),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m),
                    )
                }
            }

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
