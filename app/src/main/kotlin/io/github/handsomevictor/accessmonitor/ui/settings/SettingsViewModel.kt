package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.repo.TrustedRule
import io.github.handsomevictor.accessmonitor.data.settings.SettingsStore
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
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
 * 设置页要显示的全部内容。每一项的 null 都是"还没读出来"，界面上写"正在查看"，不写成默认值。
 */
@Immutable
data class SettingsUiState(
    val settings: UserSettings? = null,

    /** 本 App 自己的三项授权现在有没有。 */
    val grants: Grants? = null,

    /** 数据库占多少字节。 */
    val storageBytes: Long? = null,

    /** 信任列表里有几项。 */
    val trustCount: Int? = null,

    /** 界面用哪种语言。 */
    val language: AppLanguage? = null,

    /** 设置页上"更新"那一行。null 是这个版本没有应用内更新（调试版），那一行不出现。 */
    val update: UpdateRow? = null,
)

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
) : ViewModel() {

    private val storageBytes = MutableStateFlow<Long?>(null)
    private val selectedLanguage = MutableStateFlow<AppLanguage?>(null)

    /** 信任列表。null 是还没读出来。 */
    val trusted: StateFlow<List<TrustedRule>?> =
        trusts.map<List<TrustedRule>, List<TrustedRule>?> { it }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), null)

    val state: StateFlow<SettingsUiState> =
        combine(store.settings, grants, storageBytes, trusted, selectedLanguage) { settings, granted, bytes, list, chosen ->
            SettingsUiState(settings = settings, grants = granted, storageBytes = bytes, trustCount = list?.size, language = chosen)
        }.combine(update) { state, row -> state.copy(update = row) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), SettingsUiState())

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
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(store, grants, trusts, storage, setTrusted, language, update) }
        }
    }
}
