package io.github.handsomevictor.accessmonitor.diagnostics

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.data.diag.CheckItem
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheckReport
import io.github.handsomevictor.accessmonitor.data.refresh.Sources
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold

/**
 * 诊断页: 对每个数据源做一次真实调用，把"读不读得到、读到多少、花了多久"列出来。
 *
 * 读不到的项和读到了的项一样列出来，并写明原因，不藏起来。
 * 页面上只有数量和耗时，没有任何 App 的名字。
 */
@Composable
fun DiagnosticsRoute(run: suspend () -> SelfCheckReport, onBack: () -> Unit) {
    // 每次进入这个页面跑一次。调用本身在后台线程（见 AppContainer.runSelfCheck）。
    var report by remember { mutableStateOf<SelfCheckReport?>(null) }
    LaunchedEffect(Unit) { report = run() }
    DiagnosticsScreen(report, onBack)
}

/**
 * [report] 是 null 表示还在检查。
 *
 * 和设置、关于、信任列表一样用 [PageScaffold]: 左上角有返回箭头，不只靠系统的返回手势。
 */
@Composable
fun DiagnosticsScreen(report: SelfCheckReport?, onBack: () -> Unit = {}) {
    PageScaffold(title = stringResource(R.string.diag_title), onBack = onBack) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.diag_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (report == null) {
                item {
                    Row(modifier = Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.diag_running), modifier = Modifier.padding(start = 16.dp))
                    }
                }
            } else {
                content(report)
            }
        }
    }
}

private fun LazyListScope.content(report: SelfCheckReport) {
    item { Section(R.string.diag_section_grants) }
    item { Line(stringResource(R.string.diag_grant_appops), grantText(report.grants.appOpsStats), !report.grants.appOpsStats) }
    item { Line(stringResource(R.string.diag_grant_usage), grantText(report.grants.usageAccess), !report.grants.usageAccess) }
    // 通知是可选的: 没开不算有问题，不用警示色。
    item { Line(stringResource(R.string.diag_grant_notifications), grantText(report.grants.notifications), problem = false) }

    item { Section(R.string.diag_section_sources) }
    items(report.items, key = { it.source }) { item -> Line(sourceName(item.source), resultText(item), !item.ok) }

    item { Section(R.string.diag_section_job) }
    val job = report.job
    if (job == null) {
        item { Line(stringResource(R.string.diag_job), stringResource(R.string.diag_job_none), true) }
    } else {
        item { Line(stringResource(R.string.diag_job_period), stringResource(R.string.diag_hours, job.periodMs / TimeBuckets.HOUR), false) }
        item { Line(stringResource(R.string.diag_job_idle), yesNo(job.requiresIdle), false) }
        item { Line(stringResource(R.string.diag_job_battery), yesNo(job.requiresBatteryNotLow), false) }
        item { Line(stringResource(R.string.diag_job_charging), yesNo(job.requiresCharging), false) }
        item { Line(stringResource(R.string.diag_job_persisted), yesNo(job.persisted), false) }
    }

    item { Section(R.string.diag_section_store) }
    item { Line(stringResource(R.string.diag_store_apps), report.store.apps.toString(), false) }
    item { Line(stringResource(R.string.diag_store_snapshots), report.store.snapshots.toString(), false) }
    // 这次启动以后还没有刷新过就没有这个数，不写这一行。
    report.store.lastRefreshMs?.let { millis ->
        item { Line(stringResource(R.string.diag_store_last_refresh), stringResource(R.string.diag_millis, millis), false) }
    }
    item { Line(stringResource(R.string.diag_store_findings), report.store.findings.toString(), false) }
}

@Composable
private fun Section(@StringRes title: Int) {
    Text(
        text = stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 24.dp, bottom = 4.dp),
    )
}

/** 一行: 上面是名字，下面是结果。[problem] 为 true 时结果用警示色。 */
@Composable
private fun Line(title: String, result: String, problem: Boolean) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(
            text = result,
            style = MaterialTheme.typography.bodyMedium,
            color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun grantText(granted: Boolean): String =
    stringResource(if (granted) R.string.diag_granted else R.string.diag_not_granted)

@Composable
private fun yesNo(value: Boolean): String = stringResource(if (value) R.string.diag_yes else R.string.diag_no)

@Composable
private fun resultText(item: CheckItem): String {
    val unavailable = item.unavailable
        ?: return stringResource(R.string.diag_ok, item.count ?: 0, item.millis)
    val reason = stringResource(
        when (unavailable.reason) {
            Reading.Reason.NOT_GRANTED -> R.string.diag_reason_not_granted
            Reading.Reason.UNSUPPORTED -> R.string.diag_reason_unsupported
            Reading.Reason.FAILED -> R.string.diag_reason_failed
        },
    )
    val detail = unavailable.detail
    return stringResource(R.string.diag_unreadable, if (detail == null) reason else "$reason ($detail)")
}

@Composable
private fun sourceName(source: String): String {
    val id = when (source) {
        Sources.PACKAGES -> R.string.diag_source_packages
        Sources.APP_OPS -> R.string.diag_source_appops
        Sources.NET -> R.string.diag_source_net
        Sources.USAGE -> R.string.diag_source_usage
        else -> SpecialAccessType.entries.firstOrNull { Sources.special(it) == source }?.let(::specialName)
    }
    // 认不出的名字原样显示，不丢掉。
    return if (id == null) source else stringResource(id)
}

@StringRes
private fun specialName(type: SpecialAccessType): Int = when (type) {
    SpecialAccessType.ACCESSIBILITY -> R.string.diag_special_accessibility
    SpecialAccessType.NOTIFICATION_LISTENER -> R.string.diag_special_notification_listener
    SpecialAccessType.DEVICE_ADMIN -> R.string.diag_special_device_admin
    SpecialAccessType.INPUT_METHOD -> R.string.diag_special_input_method
    SpecialAccessType.OVERLAY -> R.string.diag_special_overlay
    SpecialAccessType.ALL_FILES -> R.string.diag_special_all_files
    SpecialAccessType.USAGE_ACCESS -> R.string.diag_special_usage_access
    SpecialAccessType.INSTALL_UNKNOWN_APPS -> R.string.diag_special_install_unknown
    SpecialAccessType.WRITE_SETTINGS -> R.string.diag_special_write_settings
    SpecialAccessType.DEFAULT_SMS -> R.string.diag_special_default_sms
    SpecialAccessType.DEFAULT_DIALER -> R.string.diag_special_default_dialer
    SpecialAccessType.DEFAULT_BROWSER -> R.string.diag_special_default_browser
    SpecialAccessType.DEFAULT_HOME -> R.string.diag_special_default_home
}
