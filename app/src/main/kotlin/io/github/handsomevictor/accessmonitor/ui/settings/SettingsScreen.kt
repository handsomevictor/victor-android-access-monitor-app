package io.github.handsomevictor.accessmonitor.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.export.ExportFailure
import io.github.handsomevictor.accessmonitor.ui.components.BulletPoint
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingStep
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import java.text.NumberFormat

/** 设置页上能弹出来的框。前三个是几选一；后面是通知哪些变化、导出之前的说明、清除之前的确认。 */
enum class SettingsDialog { RETENTION, THEME, LANGUAGE, NOTICE_KINDS, EXPORT, CLEAR }

/** 设置页上用户能做的事。 */
@Stable
class SettingsActions(
    val onBack: () -> Unit = {},

    /** 点了一项授权: 回到引导里对应的那一步。 */
    val onGrant: (OnboardingStep) -> Unit = {},
    val onSnapshot: (Boolean) -> Unit = {},
    val onRetention: (RetentionPeriod) -> Unit = {},
    val onTrustList: () -> Unit = {},
    val onThemeMode: (ThemeMode) -> Unit = {},
    val onLanguage: (AppLanguage) -> Unit = {},
    val onDynamicColor: (Boolean) -> Unit = {},
    val onNotifications: (Boolean) -> Unit = {},

    /** 打开系统设置里本 App 的通知页面（系统里把这一类通知关掉了时用）。 */
    val onNotificationSettings: () -> Unit = {},
    val onNoticeKind: (NoticeKind, Boolean) -> Unit = { _, _ -> },

    /** 用户看过导出之前的说明，点了"选择保存位置": 打开系统的文件选择器。 */
    val onExport: () -> Unit = {},

    /** 用户在确认框里点了"全部清除"。 */
    val onClear: () -> Unit = {},
    val onUpdate: () -> Unit = {},
    val onHowItWorks: () -> Unit = {},
    val onDiagnostics: () -> Unit = {},
    val onAbout: () -> Unit = {},
)

/**
 * 设置页。
 *
 * 导出和清除放在最下面单独一组: 平时用不到，清除又是不能撤回的操作，不和常用的设置混在一起。
 *
 * @param initialDialog 一打开就弹出哪个选择框。只给截图测试用。
 */
@Composable
fun SettingsScreen(state: SettingsUiState, actions: SettingsActions, initialDialog: SettingsDialog? = null) {
    // 存的是名字: 转屏以后选择框还在。
    var dialogName by rememberSaveable { mutableStateOf(initialDialog?.name) }
    val dialog = SettingsDialog.entries.firstOrNull { it.name == dialogName }
    val settings = state.settings
    val loading = stringResource(R.string.settings_loading)

    PageScaffold(title = stringResource(R.string.settings_title), onBack = actions.onBack) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding),
        ) {
            SectionTitle(stringResource(R.string.settings_grants))
            // 这一组排在最前面: 授权没给全时，用户要能一眼找到去哪里补、每一项是干什么的。
            Text(
                stringResource(R.string.settings_grants_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.pageWidth().padding(start = Spacing.l, bottom = Spacing.s),
            )
            val grants = state.grants
            GrantRow(R.string.onboarding_usage_title, grants?.usageAccess, R.string.grant_on, R.string.grant_off, GroupPosition.FIRST) {
                actions.onGrant(OnboardingStep.USAGE)
            }
            // 这一项要用电脑才能给，很多人给不了: 没给不算出错，不用醒目的颜色。
            GrantRow(R.string.onboarding_access_title, grants?.appOpsStats, R.string.grant_granted, R.string.grant_not_granted, GroupPosition.MIDDLE, required = false) {
                actions.onGrant(OnboardingStep.ACCESS)
            }
            // 通知是可选的: 没允许不算缺东西，不用醒目的颜色。
            GrantRow(R.string.onboarding_notify_title, grants?.notifications, R.string.grant_allowed, R.string.grant_not_allowed, GroupPosition.MIDDLE, required = false) {
                actions.onGrant(OnboardingStep.NOTIFICATIONS)
            }
            // 从第一页重新走一遍引导。
            LinkRow(
                title = stringResource(R.string.settings_setup_guide),
                summary = stringResource(R.string.settings_setup_guide_summary),
                position = GroupPosition.LAST,
            ) { actions.onGrant(OnboardingStep.INTRO) }

            SectionTitle(stringResource(R.string.settings_section_monitoring))
            SwitchRow(
                title = stringResource(R.string.settings_snapshot),
                summary = when (settings?.snapshotEnabled) {
                    null -> loading
                    true -> stringResource(R.string.settings_snapshot_on)
                    false -> stringResource(R.string.settings_snapshot_off)
                },
                checked = settings?.snapshotEnabled,
                position = GroupPosition.FIRST,
                onChange = actions.onSnapshot,
            )
            LinkRow(
                title = stringResource(R.string.settings_retention),
                summary = settings?.let { days(it.retention) } ?: loading,
                position = GroupPosition.MIDDLE,
                onClick = { dialogName = SettingsDialog.RETENTION.name },
            )
            LinkRow(
                title = stringResource(R.string.settings_trust),
                summary = when (val count = state.trustCount) {
                    null -> loading
                    0 -> stringResource(R.string.settings_trust_none)
                    else -> pluralStringResource(R.plurals.settings_trust_count, count, count)
                },
                position = GroupPosition.MIDDLE,
                onClick = actions.onTrustList,
            )
            // 只是显示，点不了。
            ListRow(
                title = stringResource(R.string.settings_storage),
                summary = state.storageBytes?.let { stringResource(R.string.settings_storage_note, Formatter.formatShortFileSize(LocalContext.current, it)) } ?: loading,
                position = GroupPosition.LAST,
            )

            NotificationRows(state, actions, loading, onKinds = { dialogName = SettingsDialog.NOTICE_KINDS.name })

            NetworkRows(state, loading)

            SectionTitle(stringResource(R.string.settings_section_appearance))
            LinkRow(
                title = stringResource(R.string.settings_language),
                summary = state.language?.let { stringResource(it.label) } ?: loading,
                position = GroupPosition.FIRST,
                onClick = { dialogName = SettingsDialog.LANGUAGE.name },
            )
            LinkRow(
                title = stringResource(R.string.settings_theme),
                summary = settings?.let { stringResource(it.themeMode.label) } ?: loading,
                position = GroupPosition.MIDDLE,
                onClick = { dialogName = SettingsDialog.THEME.name },
            )
            SwitchRow(
                title = stringResource(R.string.settings_dynamic_color),
                summary = stringResource(R.string.settings_dynamic_color_summary),
                checked = settings?.dynamicColor,
                position = GroupPosition.LAST,
                onChange = actions.onDynamicColor,
            )

            SectionTitle(stringResource(R.string.settings_section_more))
            // 只有正式版有应用内更新（调试版的包名和签名都不同），没有时这一行不出现。
            val update = state.update
            if (update != null) {
                val newer = update.available
                LinkRow(
                    title = stringResource(R.string.update_title),
                    summary = when {
                        newer != null -> stringResource(R.string.update_row_available, newer)
                        update.current != null -> stringResource(R.string.update_row_current, update.current)
                        else -> stringResource(R.string.about_version_unknown)
                    },
                    position = GroupPosition.FIRST,
                    summaryColor = if (newer != null) MaterialTheme.colorScheme.primary else Color.Unspecified,
                    onClick = actions.onUpdate,
                )
            }
            LinkRow(
                title = stringResource(R.string.how_title),
                summary = stringResource(R.string.how_summary),
                position = if (update != null) GroupPosition.MIDDLE else GroupPosition.FIRST,
                onClick = actions.onHowItWorks,
            )
            LinkRow(
                title = stringResource(R.string.diag_title),
                summary = stringResource(R.string.settings_diag_summary),
                position = GroupPosition.MIDDLE,
                onClick = actions.onDiagnostics,
            )
            LinkRow(
                title = stringResource(R.string.settings_about),
                summary = stringResource(R.string.settings_about_summary),
                position = GroupPosition.LAST,
                onClick = actions.onAbout,
            )

            DataRows(
                state = state,
                onExport = { dialogName = SettingsDialog.EXPORT.name },
                onClear = { dialogName = SettingsDialog.CLEAR.name },
            )
            Spacer(Modifier.height(Spacing.xl))
        }
    }

    // 还没读出设置时不弹: 不知道现在选的是哪个。
    if (settings != null) {
        when (dialog) {
            SettingsDialog.RETENTION -> ChoiceDialog(
                title = stringResource(R.string.settings_retention),
                options = RetentionPeriod.entries.map { it to days(it) },
                selected = settings.retention,
                note = stringResource(R.string.settings_retention_note),
                onSelect = { choice ->
                    dialogName = null
                    actions.onRetention(choice)
                },
                onDismiss = { dialogName = null },
            )
            SettingsDialog.THEME -> ChoiceDialog(
                title = stringResource(R.string.settings_theme),
                options = ThemeMode.entries.map { it to stringResource(it.label) },
                selected = settings.themeMode,
                note = null,
                onSelect = { choice ->
                    dialogName = null
                    actions.onThemeMode(choice)
                },
                onDismiss = { dialogName = null },
            )
            SettingsDialog.NOTICE_KINDS -> NoticeKindsDialog(
                selected = settings.noticeKinds,
                onChange = actions.onNoticeKind,
                onDismiss = { dialogName = null },
            )
            SettingsDialog.LANGUAGE, SettingsDialog.EXPORT, SettingsDialog.CLEAR, null -> Unit
        }
    }
    // 这两个框不看设置的内容，设置还没读出来也能弹。
    when (dialog) {
        SettingsDialog.EXPORT -> ExportNoticeDialog(
            onConfirm = {
                dialogName = null
                actions.onExport()
            },
            onDismiss = { dialogName = null },
        )
        SettingsDialog.CLEAR -> ClearDialog(
            onConfirm = {
                dialogName = null
                actions.onClear()
            },
            onDismiss = { dialogName = null },
        )
        else -> Unit
    }
    // 语言不在设置文件里（由系统记着），单独判断读没读出来。
    val language = state.language
    if (dialog == SettingsDialog.LANGUAGE && language != null) {
        ChoiceDialog(
            title = stringResource(R.string.settings_language),
            options = AppLanguage.entries.map { it to stringResource(it.label) },
            selected = language,
            note = null,
            onSelect = { choice ->
                dialogName = null
                actions.onLanguage(choice)
            },
            onDismiss = { dialogName = null },
        )
    }
}

/**
 * "通知"那一组。
 *
 * 发不发得出去要几样都满足: 系统里允许了通知、系统里没把这一类通知关掉、自动检查开着（通知只在自动检查跑完时发）、
 * 这里的开关开着。前三样里有一样不满足（[NotifyBlock]）时:
 * - 开关置灰、显示成关的样子: 这时它开着也没有用，显示成"开"会让人以为会收到通知。
 *   用户原来选的不改，条件恢复以后开关回到原来的选择。
 * - 只写一句原因、给一个去处理的入口；几个原因同时成立时只说最先要处理的那一个。
 * - "通知哪些变化"也置灰: 发不出通知时选哪几种没有意义。
 */
@Composable
private fun NotificationRows(state: SettingsUiState, actions: SettingsActions, loading: String, onKinds: () -> Unit) {
    val settings = state.settings
    SectionTitle(stringResource(R.string.settings_section_notifications))
    val block = state.notifyBlock
    if (settings != null && block != null) {
        BlockedSwitchRow(
            title = stringResource(R.string.settings_notify),
            reason = stringResource(
                when (block) {
                    NotifyBlock.PERMISSION -> R.string.settings_notify_need_permission
                    NotifyBlock.CHANNEL -> R.string.settings_notify_channel_off
                    NotifyBlock.CHECKS_OFF -> R.string.settings_notify_no_snapshot
                },
            ),
            // 自动检查的开关就在上面那一组里，不用跳到别处，所以只写去哪里开，不放按钮。
            action = when (block) {
                NotifyBlock.PERMISSION -> stringResource(R.string.onboarding_notify_allow)
                NotifyBlock.CHANNEL -> stringResource(R.string.onboarding_notify_settings)
                NotifyBlock.CHECKS_OFF -> null
            },
            onAction = when (block) {
                NotifyBlock.PERMISSION -> ({ actions.onGrant(OnboardingStep.NOTIFICATIONS) })
                NotifyBlock.CHANNEL -> actions.onNotificationSettings
                NotifyBlock.CHECKS_OFF -> ({})
            },
            position = GroupPosition.FIRST,
        )
    } else {
        SwitchRow(
            title = stringResource(R.string.settings_notify),
            summary = when {
                settings == null -> loading
                !settings.notificationsEnabled -> stringResource(R.string.settings_notify_off)
                else -> stringResource(R.string.settings_notify_on)
            },
            checked = settings?.notificationsEnabled,
            position = GroupPosition.FIRST,
            onChange = actions.onNotifications,
        )
    }
    val total = NoticeKind.entries.size
    val kinds = when (val chosen = settings?.noticeKinds?.size) {
        null -> loading
        total -> pluralStringResource(R.plurals.settings_notify_kinds_all, total, total)
        0 -> stringResource(R.string.settings_notify_kinds_none)
        else -> pluralStringResource(R.plurals.settings_notify_kinds_some, total, chosen, total)
    }
    if (block != null) {
        val unavailable = stringResource(R.string.settings_unavailable)
        val faded = MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
        // 点不了: 没有箭头，颜色变淡，读屏时读成"不可用"。
        ListRow(
            title = stringResource(R.string.settings_notify_kinds),
            summary = kinds,
            position = GroupPosition.LAST,
            titleColor = faded,
            summaryColor = faded,
            modifier = Modifier.semantics {
                disabled()
                stateDescription = unavailable
            },
        )
    } else {
        LinkRow(title = stringResource(R.string.settings_notify_kinds), summary = kinds, position = GroupPosition.LAST, onClick = onKinds)
    }
}

/**
 * "联网"那一组: 本应用什么时候联网、记录发不发出去、现在有没有联网权限、怎么让它完全不联网。只是说明，哪一段都点不了。
 *
 * 说的是这个版本实际会联网的每一种时候，所以跟着版本走: 有应用内更新的版本说两种（更新、抓包），没有的只说抓包。
 * 联网权限那一行写的是系统现在给没给: 清单里一直声明着，但有的系统可以单独关掉一个应用的这项权限。
 */
@Composable
private fun NetworkRows(state: SettingsUiState, loading: String) {
    val updates = state.update != null
    SectionTitle(stringResource(R.string.settings_section_network))
    GroupBox(position = GroupPosition.FIRST) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            Text(
                stringResource(if (updates) R.string.settings_network_intro_two else R.string.settings_network_intro_one),
                style = MaterialTheme.typography.bodyLarge,
            )
            if (updates) BulletPoint(stringResource(R.string.settings_network_updates))
            BulletPoint(stringResource(R.string.settings_network_capture))
            Text(
                stringResource(R.string.settings_network_records),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    // 没有联网权限是用户自己在系统里选的，不算出错: 不用醒目的颜色。
    ListRow(
        title = stringResource(R.string.settings_network_permission),
        summary = when (state.networkAllowed) {
            null -> loading
            true -> stringResource(R.string.settings_network_allowed)
            false -> stringResource(if (updates) R.string.settings_network_denied else R.string.settings_network_denied_no_update)
        },
        position = GroupPosition.MIDDLE,
    )
    GroupBox(position = GroupPosition.LAST) {
        Text(
            // 更新页、开关和按钮的名字直接取它们自己的那几条文字: 那边改了名，这里跟着改。
            if (updates) {
                stringResource(
                    R.string.settings_network_off_how,
                    stringResource(R.string.update_title),
                    stringResource(R.string.update_auto),
                    stringResource(R.string.update_check),
                )
            } else {
                stringResource(R.string.settings_network_off_how_no_update)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m),
        )
    }
}

/** 置灰的文字有多淡。和 Material 3 里不可用的控件一样。 */
private const val DISABLED_ALPHA = 0.38f

/**
 * 现在用不了的开关: 置灰、显示成关的样子，下面一句原因，可以带一个去处理的按钮。
 *
 * 读屏时这一行读成一个不可用的开关，连同原因一起读出来；按钮单独是一个可以点的东西。
 *
 * @param action 按钮上的字。null 是不放按钮。
 */
@Composable
private fun BlockedSwitchRow(title: String, reason: String, action: String?, onAction: () -> Unit, position: GroupPosition) {
    val unavailable = stringResource(R.string.settings_unavailable)
    GroupBox(position = position) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = false, enabled = false, role = Role.Switch, onValueChange = {})
                .semantics { stateDescription = unavailable }
                .heightIn(min = 64.dp)
                .padding(start = Spacing.l, top = Spacing.m, end = Spacing.l, bottom = if (action != null) Spacing.xs else Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = Spacing.l)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA))
                // 原因不置灰: 这是现在最要紧的一句话，要看得清。
                Text(reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = false, onCheckedChange = null, enabled = false)
        }
        if (action != null) {
            // 按钮自己带着留白: 往左挪一点，字才和上面的文字对齐。
            TextButton(onClick = onAction, modifier = Modifier.padding(start = Spacing.xs, bottom = Spacing.xs)) { Text(action) }
        }
    }
}

/** 最下面的"数据"那一组: 导出、清除。进行中和结果都直接写在各自那一行上。 */
@Composable
private fun DataRows(state: SettingsUiState, onExport: () -> Unit, onClear: () -> Unit) {
    SectionTitle(stringResource(R.string.settings_section_data))
    val export = state.export
    LinkRow(
        title = stringResource(R.string.settings_export),
        summary = when (export) {
            ExportStatus.Idle -> stringResource(R.string.settings_export_summary)
            ExportStatus.Running -> stringResource(R.string.settings_export_running)
            // 条数常常上万: 按当前语言加上千位分隔，好读。
            is ExportStatus.Done -> pluralStringResource(
                R.plurals.settings_export_done,
                export.rows,
                NumberFormat.getIntegerInstance(LocalResources.current.configuration.locales[0]).format(export.rows),
            )
            is ExportStatus.Failed -> stringResource(
                when (export.reason) {
                    ExportFailure.OPEN -> R.string.settings_export_failed_open
                    ExportFailure.WRITE -> R.string.settings_export_failed_write
                    ExportFailure.READ -> R.string.settings_export_failed_read
                },
            )
        },
        position = GroupPosition.FIRST,
        summaryColor = if (export is ExportStatus.Failed) MaterialTheme.colorScheme.error else Color.Unspecified,
        onClick = onExport,
    )
    LinkRow(
        title = stringResource(R.string.settings_clear),
        summary = stringResource(
            when (state.clear) {
                ClearStatus.IDLE -> R.string.settings_clear_summary
                ClearStatus.RUNNING -> R.string.settings_clear_running
                ClearStatus.DONE -> R.string.settings_clear_done
                ClearStatus.FAILED -> R.string.settings_clear_failed
            },
        ),
        position = GroupPosition.LAST,
        titleColor = MaterialTheme.colorScheme.error,
        summaryColor = if (state.clear == ClearStatus.FAILED) MaterialTheme.colorScheme.error else Color.Unspecified,
        onClick = onClear,
    )
}

internal val NoticeKind.label: Int
    get() = when (this) {
        NoticeKind.DENIED_ACCESS -> R.string.notify_kind_denied_access
        NoticeKind.SMS_SENT -> R.string.notify_kind_sms_sent
        NoticeKind.SIGNATURE_REPLACED -> R.string.notify_kind_signature_replaced
        NoticeKind.SPECIAL_ACCESS -> R.string.notify_kind_special_access
        NoticeKind.PERMISSION_GRANTED -> R.string.notify_kind_permission_granted
        NoticeKind.BACKGROUND_ACCESS -> R.string.notify_kind_background_access
    }

private val AppLanguage.label: Int
    get() = when (this) {
        AppLanguage.SYSTEM -> R.string.language_system
        AppLanguage.ENGLISH -> R.string.language_english
        AppLanguage.CHINESE -> R.string.language_chinese
    }

@Composable
private fun days(period: RetentionPeriod): String = pluralStringResource(R.plurals.settings_days, period.days, period.days)

private val ThemeMode.label: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
    }

/** 一项授权: 名称，下面是现在的状态。读数据要用的授权（[required]）没有时，状态用醒目的颜色。 */
@Composable
private fun GrantRow(title: Int, granted: Boolean?, yes: Int, no: Int, position: GroupPosition, required: Boolean = true, onClick: () -> Unit) {
    val status = when (granted) {
        true -> yes
        false -> no
        null -> R.string.grant_unknown
    }
    LinkRow(
        title = stringResource(title),
        summary = stringResource(status),
        position = position,
        summaryColor = if (granted == false && required) MaterialTheme.colorScheme.error else Color.Unspecified,
        onClick = onClick,
    )
}

/** 点了会去别的页面或弹出选择框的一行: 右边有个箭头。 */
@Composable
private fun LinkRow(
    title: String,
    summary: String,
    position: GroupPosition,
    summaryColor: Color = Color.Unspecified,
    titleColor: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    ListRow(
        title = title,
        position = position,
        summary = summary,
        summaryColor = summaryColor,
        titleColor = titleColor,
        trailing = { Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        onClick = onClick,
    )
}

/**
 * 带开关的一行。整行都能点，读屏软件把它读成一个开关。
 *
 * @param checked null 是还没读出设置: 开关先不显示，也点不了。
 */
@Composable
internal fun SwitchRow(title: String, summary: String, checked: Boolean?, position: GroupPosition, onChange: (Boolean) -> Unit) {
    GroupBox(position = position) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (checked != null) Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange) else Modifier)
                .heightIn(min = 64.dp)
                .padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = Spacing.l)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // 点击由整行处理，开关自己不接。
            if (checked != null) Switch(checked = checked, onCheckedChange = null)
        }
    }
}

/** 几选一的选择框: 点一项就生效并关掉，不用再点"确定"。 */
@Composable
private fun <T> ChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    note: String?,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        title = { Text(title) },
        text = {
            // 字体放得很大、屏幕又矮时内容可能比选择框高，所以能滚动。
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Column(modifier = Modifier.selectableGroup()) {
                    for ((value, label) in options) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(selected = value == selected, role = Role.RadioButton, onClick = { onSelect(value) })
                                .heightIn(min = Spacing.touch)
                                .padding(vertical = Spacing.s),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = value == selected, onClick = null)
                            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = Spacing.l))
                        }
                    }
                }
                if (note != null) {
                    Text(
                        note,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.m),
                    )
                }
            }
        },
    )
}

/** 通知哪些变化: 每一种一个勾，点了马上生效。 */
@Composable
private fun NoticeKindsDialog(selected: Set<NoticeKind>, onChange: (NoticeKind, Boolean) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.onboarding_done)) } },
        title = { Text(stringResource(R.string.settings_notify_kinds)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                for (kind in NoticeKind.entries) {
                    val checked = kind in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onChange(kind, it) })
                            .heightIn(min = Spacing.touch)
                            .padding(vertical = Spacing.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 点击由整行处理，勾自己不接。
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(stringResource(kind.label), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = Spacing.l))
                    }
                }
                Text(
                    stringResource(R.string.settings_notify_kinds_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.m),
                )
            }
        },
    )
}

/** 导出之前: 先说清楚文件里是隐私信息、只写到用户选的位置，再去选位置。 */
@Composable
private fun ExportNoticeDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.export_notice_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        title = { Text(stringResource(R.string.export_notice_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Text(stringResource(R.string.export_notice_body))
                Text(stringResource(R.string.export_notice_where))
            }
        },
    )
}

/**
 * 清除之前的确认: 写明删什么、不动什么、设置留不留。
 *
 * 确认按钮用错误色。用键盘或遥控器操作时，焦点一开始在"取消"上: 连按确认键不会把数据删掉。
 */
@Composable
private fun ClearDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onConfirm, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(stringResource(R.string.clear_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancelFocus)) { Text(stringResource(R.string.action_cancel)) }
        },
        title = { Text(stringResource(R.string.clear_dialog_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Text(stringResource(R.string.clear_dialog_deleted))
                Text(stringResource(R.string.clear_dialog_kept))
                Text(stringResource(R.string.clear_dialog_next))
            }
        },
    )
    // 触摸操作时系统不给按钮焦点，这一句什么都不改。
    LaunchedEffect(cancelFocus) { val _ = cancelFocus.requestFocus() }
}
