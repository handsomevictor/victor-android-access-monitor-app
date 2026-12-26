package io.github.handsomevictor.accessmonitor.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.update.Release
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.GroupBox
import io.github.handsomevictor.accessmonitor.ui.components.GroupPosition
import io.github.handsomevictor.accessmonitor.ui.components.ListRow
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.SectionTitle
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.update.UpdateStatus

/** 更新页上用户能做的事。 */
@Stable
class UpdateActions(
    val onBack: () -> Unit = {},
    val onCheck: () -> Unit = {},
    val onDownload: () -> Unit = {},
    val onCancel: () -> Unit = {},

    /** 用浏览器打开发布页。联网的是浏览器，不是本 App。 */
    val onOpenReleases: () -> Unit = {},
    val onAutoCheck: (Boolean) -> Unit = {},
    val onSaveToken: (String) -> Unit = {},
    val onClearToken: () -> Unit = {},
)

/**
 * 更新页（docs/RELEASE.md 的"应用内更新"）: 现在的版本、检查和下载、自动检查的开关、私有仓库用的 token。
 *
 * 只有正式版有这一页。
 */
@Composable
fun UpdateScreen(state: UpdateUiState, actions: UpdateActions) {
    PageScaffold(title = stringResource(R.string.update_title), onBack = actions.onBack) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding),
        ) {
            ListRow(
                title = stringResource(R.string.update_installed),
                summary = state.currentVersion ?: stringResource(R.string.about_version_unknown),
                position = GroupPosition.FIRST,
            )
            GroupBox(position = GroupPosition.LAST) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        // 状态变了（查完了、下载完了、出错了）读屏软件会读出来。
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(TestTags.UPDATE_STATUS)
                        .padding(horizontal = Spacing.l, vertical = Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    Status(state.status, actions)
                }
            }

            Spacer(Modifier.height(Spacing.l))
            SwitchRow(
                title = stringResource(R.string.update_auto),
                summary = stringResource(R.string.update_auto_summary),
                checked = state.autoCheck,
                position = GroupPosition.ONLY,
                onChange = actions.onAutoCheck,
            )
            Note(stringResource(R.string.update_network_note))

            SectionTitle(stringResource(R.string.update_token_section))
            Token(state.hasToken, state.tokenRejected, actions)
            Note(stringResource(R.string.update_token_intro))
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

/** 一段说明文字，排在一组设置的下面。 */
@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.pageWidth().padding(horizontal = Spacing.l, vertical = Spacing.s),
    )
}

@Composable
private fun Status(status: UpdateStatus, actions: UpdateActions) {
    when (status) {
        UpdateStatus.Idle -> {
            Text(stringResource(R.string.update_idle), style = MaterialTheme.typography.bodyLarge)
            Button(onClick = actions.onCheck) { Text(stringResource(R.string.update_check)) }
        }
        UpdateStatus.Checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.update_checking), style = MaterialTheme.typography.bodyLarge)
        }
        UpdateStatus.UpToDate -> {
            Text(stringResource(R.string.update_latest), style = MaterialTheme.typography.bodyLarge)
            OutlinedButton(onClick = actions.onCheck) { Text(stringResource(R.string.update_check)) }
        }
        is UpdateStatus.Available -> {
            Offer(status.release)
            Button(onClick = actions.onDownload) { Text(stringResource(R.string.update_download, size(status.release.apk.size))) }
        }
        is UpdateStatus.Downloading -> {
            val total = status.release.apk.size
            Text(stringResource(R.string.update_downloading, size(status.bytes), size(total)), style = MaterialTheme.typography.bodyLarge)
            LinearProgressIndicator(
                progress = { if (total > 0) (status.bytes.toFloat() / total).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(onClick = actions.onCancel) { Text(stringResource(R.string.action_cancel)) }
        }
        is UpdateStatus.Installing -> {
            Text(stringResource(R.string.update_installing), style = MaterialTheme.typography.bodyLarge)
            OutlinedButton(onClick = actions.onCancel) { Text(stringResource(R.string.action_cancel)) }
        }
        is UpdateStatus.Failed -> {
            Text(stringResource(status.failure.message), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
            // 已经知道是哪个版本的（下载或安装这一步失败），再试就是重新下载；否则重新检查。
            if (status.release != null) {
                Button(onClick = actions.onDownload) { Text(stringResource(R.string.action_retry)) }
            } else {
                Button(onClick = actions.onCheck) { Text(stringResource(R.string.action_retry)) }
            }
            OutlinedButton(onClick = actions.onOpenReleases) { Text(stringResource(R.string.update_open_releases)) }
        }
    }
}

/** 新版本的版本号和发布说明。 */
@Composable
private fun Offer(release: Release) {
    Text(stringResource(R.string.update_available, release.version.toString()), style = MaterialTheme.typography.titleMedium)
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(stringResource(R.string.update_notes), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // 发布说明来自网络: 只当成纯文字显示，不解析里面的格式和链接。
        Text(
            release.notes.trim().ifEmpty { stringResource(R.string.update_notes_none) },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun size(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

/**
 * 私有仓库用的 token。没存时是一个不回显的输入框和"保存"；存了以后只显示"已设置"和"清除"。
 *
 * 正在输入的内容只留在这一页的内存里: 不放进"界面状态"（那会被系统存到磁盘上），所以转屏以后要重新粘贴。
 */
@Composable
private fun Token(hasToken: Boolean?, rejected: Boolean, actions: UpdateActions) {
    when (hasToken) {
        null -> ListRow(title = stringResource(R.string.update_token), summary = stringResource(R.string.settings_loading), position = GroupPosition.ONLY)
        true -> ListRow(
            title = stringResource(R.string.update_token),
            summary = stringResource(R.string.update_token_set),
            position = GroupPosition.ONLY,
            trailing = { TextButton(onClick = actions.onClearToken) { Text(stringResource(R.string.update_token_clear)) } },
        )
        false -> GroupBox(position = GroupPosition.ONLY) {
            // 用 remember 而不是 rememberTextFieldState: 后者会把输入的内容放进"界面状态"。
            val input = remember { TextFieldState() }
            val save = {
                actions.onSaveToken(input.text.toString())
                input.clearText()
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
                verticalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                // 专门给密码用的输入框: 全程不回显（连刚敲的那个字也不显示），不能复制和剪切，
                // 并且告诉输入法这是密码，不要记、不要联想。
                OutlinedSecureTextField(
                    state = input,
                    label = { Text(stringResource(R.string.update_token_field)) },
                    isError = rejected,
                    supportingText = if (rejected) {
                        { Text(stringResource(R.string.update_token_invalid)) }
                    } else {
                        null
                    },
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    onKeyboardAction = { if (input.text.isNotBlank()) save() },
                    modifier = Modifier.fillMaxWidth().testTag(TestTags.UPDATE_TOKEN_FIELD),
                )
                Button(onClick = save, enabled = input.text.isNotBlank()) { Text(stringResource(R.string.update_token_save)) }
            }
        }
    }
}

/** 每一种失败显示哪句话。 */
internal val UpdateFailure.message: Int
    get() = when (this) {
        UpdateFailure.NO_NETWORK -> R.string.update_fail_no_network
        UpdateFailure.TOKEN_NEEDED -> R.string.update_fail_token_needed
        UpdateFailure.TOKEN_REJECTED -> R.string.update_fail_token_rejected
        UpdateFailure.RATE_LIMITED -> R.string.update_fail_rate_limited
        UpdateFailure.SERVER_ERROR -> R.string.update_fail_server
        UpdateFailure.BAD_RESPONSE -> R.string.update_fail_bad_response
        UpdateFailure.HOST_NOT_ALLOWED -> R.string.update_fail_host
        UpdateFailure.SIZE_MISMATCH -> R.string.update_fail_size
        UpdateFailure.STORAGE -> R.string.update_fail_storage
        UpdateFailure.CHECKSUM_MISMATCH -> R.string.update_fail_checksum
        UpdateFailure.UNREADABLE_APK -> R.string.update_fail_unreadable
        UpdateFailure.WRONG_PACKAGE -> R.string.update_fail_package
        UpdateFailure.NOT_NEWER -> R.string.update_fail_not_newer
        UpdateFailure.SIGNER_MISMATCH -> R.string.update_fail_signer
        UpdateFailure.INSTALL_FAILED -> R.string.update_fail_install
        UpdateFailure.CANCELLED -> R.string.update_fail_cancelled
    }
