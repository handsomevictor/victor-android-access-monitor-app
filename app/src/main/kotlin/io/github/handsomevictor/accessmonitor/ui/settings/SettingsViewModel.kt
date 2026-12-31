package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.repo.TrustedRule
import io.github.handsomevictor.accessmonitor.data.settings.SettingsStore
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import io.github.handsomevictor.accessmonitor.export.ExportFailure
import io.github.handsomevictor.accessmonitor.export.ExportResult
import io.github.handsomevictor.accessmonitor.export.ExportTarget
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 现在为什么发不出通知。几个原因同时成立时只说最先要处理的那一个（排在前面的先处理）:
 * 权限没给时，别的开着也没用；权限给了、这一类被关了，同理；最后才轮到自动检查。
 */
enum class NotifyBlock {
    /** 系统里没有允许本 App 发通知。 */
    PERMISSION,

    /** 允许了，但系统设置里把本 App 的这一类通知关掉了。 */
    CHANNEL,

    /** 自动检查关着: 通知只在自动检查跑完时发，所以不会有。 */
    CHECKS_OFF,
    ;

    companion object {
        /**
         * @param grants 本 App 的授权。null 是还不知道。
         * @param channelOn 这一类通知在系统里是不是开着。null 是还不知道。
         * @param settings 用户的设置。null 是还没读出来。
         * @return 发得出去、或者还不知道发不发得出去时是 null: 不知道的时候不说"发不出"。
         */
        fun of(grants: Grants?, channelOn: Boolean?, settings: UserSettings?): NotifyBlock? = when {
            grants?.notifications == false -> PERMISSION
            channelOn == false -> CHANNEL
            settings?.snapshotEnabled == false -> CHECKS_OFF
            else -> null
        }
    }
}

/**
 * 设置页要显示的全部内容。每一项的 null 都是"还没读出来"，界面上写"正在查看"，不写成默认值。
 */
@Immutable
data class SettingsUiState(
    val settings: UserSettings? = null,

    /** 本 App 自己的三项授权现在有没有。 */
    val grants: Grants? = null,

    /** 系统设置里本 App 的那一类通知是不是开着。null 是还不知道。 */
    val noticeChannelOn: Boolean? = null,

    /** 本 App 现在有没有联网权限（有的系统可以单独关掉一个应用的）。null 是还没读出来。 */
    val networkAllowed: Boolean? = null,

    /** 数据库占多少字节。 */
    val storageBytes: Long? = null,

    /** 信任列表里有几项。 */
    val trustCount: Int? = null,

    /** 界面用哪种语言。 */
    val language: AppLanguage? = null,

    /** 设置页上"更新"那一行。null 是这个版本没有应用内更新（调试版），那一行不出现。 */
    val update: UpdateRow? = null,

    /** 导出进行到哪了。 */
    val export: ExportStatus = ExportStatus.Idle,

    /** 清除全部数据进行到哪了。 */
    val clear: ClearStatus = ClearStatus.IDLE,
) {
    /** 现在发不出通知的原因。发得出去（或者还不知道）时是 null。 */
    val notifyBlock: NotifyBlock? get() = NotifyBlock.of(grants, noticeChannelOn, settings)
}

/** "导出数据"那一行现在的状态。结果一直留在那一行上，直到下一次导出或离开设置页。 */
@Immutable
sealed interface ExportStatus {
    data object Idle : ExportStatus
    data object Running : ExportStatus

    /** 写完了。[rows] 是导出了几行记录。 */
    data class Done(val rows: Int) : ExportStatus
    data class Failed(val reason: ExportFailure) : ExportStatus
}

/** "清除所有数据"那一行现在的状态。 */
enum class ClearStatus { IDLE, RUNNING, DONE, FAILED }

/**
 * 设置页上"更新"那一行要显示的。
 *
 * @param current 现在装的版本号。
 * @param available 已经知道有的新版本号；没有就是 null。
 */
@Immutable
data class UpdateRow(val current: String?, val available: String?)

/**
 * 设置页和信任列表页共用的状态。
 *
 * - 设置改了就写进 [store]；改了以后要做的事（比如取消定时任务）不在这里，由盯着设置的那一处做（见 `AppContainer`）。
 * - 占用空间不是一直盯着的: 页面出现时看一次（[refreshStorage]），没有轮询。
 *
 * @param storage 数据库现在占多少字节。要读磁盘，调用方负责放到后台线程。
 * @param setTrusted 改信任标记。
 * @param language 读、改本 App 的语言（由系统记着，不在 [store] 里）。
 * @param update "更新"那一行。一直是 null 就是这个版本没有应用内更新。
 * @param exportData 把全部数据导出到用户选的位置。自己负责放到后台线程。
 * @param clearData 清除全部监控数据，返回成没成功。自己负责放到后台线程。
 * @param noticeChannel 系统设置里本 App 的那一类通知是不是开着（null: 问不到）。自己负责放到后台线程。
 * @param networkPermission 本 App 现在有没有联网权限（null: 问不到）。自己负责放到后台线程。
 */
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。标成稳定，界面拿着它不会因此多重画。
@Stable
class SettingsViewModel(
    private val store: SettingsStore,
    grants: StateFlow<Grants?>,
    trusts: Flow<List<TrustedRule>>,
    private val storage: suspend () -> Long,
    private val setTrusted: suspend (packageName: String, rule: RuleId, trusted: Boolean) -> Unit,
    private val language: LanguageSwitch,
    update: Flow<UpdateRow?> = flowOf(null),
    private val exportData: suspend (ExportTarget) -> ExportResult,
    private val clearData: suspend () -> Boolean,
    private val noticeChannel: suspend () -> Boolean? = { null },
    private val networkPermission: suspend () -> Boolean? = { null },
) : ViewModel() {

    private val storageBytes = MutableStateFlow<Long?>(null)
    private val selectedLanguage = MutableStateFlow<AppLanguage?>(null)
    private val exportStatus = MutableStateFlow<ExportStatus>(ExportStatus.Idle)
    private val clearStatus = MutableStateFlow(ClearStatus.IDLE)
    private val channelOn = MutableStateFlow<Boolean?>(null)
    private val networkAllowed = MutableStateFlow<Boolean?>(null)

    /** 信任列表。null 是还没读出来。 */
    val trusted: StateFlow<List<TrustedRule>?> =
        trusts.map<List<TrustedRule>, List<TrustedRule>?> { it }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), null)

    val state: StateFlow<SettingsUiState> =
        combine(store.settings, grants, storageBytes, trusted, selectedLanguage) { settings, granted, bytes, list, chosen ->
            SettingsUiState(settings = settings, grants = granted, storageBytes = bytes, trustCount = list?.size, language = chosen)
        }.combine(update) { state, row -> state.copy(update = row) }
            .combine(exportStatus) { state, status -> state.copy(export = status) }
            .combine(clearStatus) { state, status -> state.copy(clear = status) }
            .combine(channelOn) { state, on -> state.copy(noticeChannelOn = on) }
            .combine(networkAllowed) { state, allowed -> state.copy(networkAllowed = allowed) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), SettingsUiState())

    /** 设置页出现时调用: 看一次数据库现在有多大。 */
    fun refreshStorage() {
        val _ = viewModelScope.launch {
            try {
                storageBytes.value = storage()
            } catch (_: IOException) {
                // 看不了就保持原样（"正在查看"或上一次的值），不让页面崩。
            }
        }
    }

    /**
     * 设置页出现时调用: 看一次系统设置里这一类通知是不是开着（用户可能刚从系统设置回来）。不是一直盯着的。
     */
    fun refreshNoticeChannel() {
        val _ = viewModelScope.launch {
            try {
                channelOn.value = noticeChannel()
            } catch (_: RuntimeException) {
                // 系统调用失败: 保持原来的值，下次再看。
            }
        }
    }

    /**
     * 设置页出现时调用: 看一次本 App 现在有没有联网权限（用户可能刚在系统设置里关掉或打开）。不是一直盯着的。
     */
    fun refreshNetworkPermission() {
        val _ = viewModelScope.launch {
            try {
                networkAllowed.value = networkPermission()
            } catch (_: RuntimeException) {
                // 系统调用失败: 保持原来的值，下次再看。
            }
        }
    }

    /** 设置页出现时调用: 问一次系统现在选的是哪种语言（用户也可能是在系统设置里改的）。 */
    fun refreshLanguage() {
        selectedLanguage.value = language.current()
    }

    /** 换语言。系统会让页面用新语言重新显示。 */
    fun setLanguage(chosen: AppLanguage) {
        language.select(chosen)
        selectedLanguage.value = chosen
    }

    fun setSnapshotEnabled(enabled: Boolean) = change { it.copy(snapshotEnabled = enabled) }

    fun setRetention(period: RetentionPeriod) = change { it.copy(retention = period) }

    fun setThemeMode(mode: ThemeMode) = change { it.copy(themeMode = mode) }

    fun setDynamicColor(enabled: Boolean) = change { it.copy(dynamicColor = enabled) }

    fun setNotificationsEnabled(enabled: Boolean) = change { it.copy(notificationsEnabled = enabled) }

    /** 某一种变化通知还是不通知。 */
    fun setNoticeKind(kind: NoticeKind, enabled: Boolean) =
        change { it.copy(noticeKinds = if (enabled) it.noticeKinds + kind else it.noticeKinds - kind) }

    /**
     * 把全部数据导出到 [target]（用户刚在系统的文件选择器里选的位置）。
     *
     * 在跟着 ViewModel 走的范围里跑: 转屏不会打断。正在导出或正在清除时再点一次不会重复开始。
     */
    fun export(target: ExportTarget) {
        if (busy()) return
        exportStatus.value = ExportStatus.Running
        val _ = viewModelScope.launch {
            exportStatus.value = when (val result = exportData(target)) {
                is ExportResult.Done -> ExportStatus.Done(result.rows)
                is ExportResult.Failed -> ExportStatus.Failed(result.reason)
            }
        }
    }

    /** 清除全部监控数据（用户已经在确认框里点了确认）。设置不动。 */
    fun clearAll() {
        if (busy()) return
        clearStatus.value = ClearStatus.RUNNING
        // 上一次导出的结果说的是已经不存在的数据了。
        exportStatus.value = ExportStatus.Idle
        val _ = viewModelScope.launch {
            clearStatus.value = if (clearData()) ClearStatus.DONE else ClearStatus.FAILED
            refreshStorage()
        }
    }

    private fun busy(): Boolean = exportStatus.value == ExportStatus.Running || clearStatus.value == ClearStatus.RUNNING

    /** 从信任列表里移除一项: 这条提示以后重新计入。 */
    fun removeTrust(packageName: String, rule: RuleId) {
        val _ = viewModelScope.launch { setTrusted(packageName, rule, false) }
    }

    private fun change(change: (UserSettings) -> UserSettings) {
        val _ = viewModelScope.launch {
            try {
                store.update(change)
            } catch (_: IOException) {
                // 写不进去（比如空间满了）: 界面显示的仍然是文件里的旧值，开关会弹回去。不当成错误。
            }
        }
    }

    companion object {
        /** 转屏时页面会短暂消失再回来，这段时间里不停掉数据库的订阅。 */
        private const val STOP_AFTER_MS = 5_000L

        fun factory(
            store: SettingsStore,
            grants: StateFlow<Grants?>,
            trusts: Flow<List<TrustedRule>>,
            storage: suspend () -> Long,
            setTrusted: suspend (String, RuleId, Boolean) -> Unit,
            language: LanguageSwitch,
            update: Flow<UpdateRow?> = flowOf(null),
            exportData: suspend (ExportTarget) -> ExportResult,
            clearData: suspend () -> Boolean,
            noticeChannel: suspend () -> Boolean? = { null },
            networkPermission: suspend () -> Boolean? = { null },
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SettingsViewModel(store, grants, trusts, storage, setTrusted, language, update, exportData, clearData, noticeChannel, networkPermission)
            }
        }
    }
}
