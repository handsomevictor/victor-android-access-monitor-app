package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.data.settings.SettingsStore
import io.github.handsomevictor.accessmonitor.update.UpdateController
import io.github.handsomevictor.accessmonitor.update.UpdateStatus
import java.io.IOException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 更新页要显示的全部内容。null 都是"还没读出来"。 */
@Immutable
data class UpdateUiState(
    /** 现在装的版本号。读不到是 null。 */
    val currentVersion: String? = null,
    val status: UpdateStatus = UpdateStatus.Idle,

    /** "打开 App 时自动检查"开没开。 */
    val autoCheck: Boolean? = null,
)

/**
 * 更新页的状态。更新的流程本身在 [UpdateController] 里（它跟着整个 App 走，页面关了下载照常进行）。
 *
 * @param currentVersion 现在装的版本号。
 */
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。
@Stable
class UpdateViewModel(
    private val controller: UpdateController,
    private val settings: SettingsStore,
    currentVersion: String?,
) : ViewModel() {

    val state: StateFlow<UpdateUiState> =
        combine(controller.status, settings.settings.map { it.autoUpdateCheck }) { status, auto ->
            UpdateUiState(currentVersion = currentVersion, status = status, autoCheck = auto)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), UpdateUiState(currentVersion = currentVersion))

    fun check() = controller.check()

    fun download() = controller.download()

    fun cancel() = controller.cancel()

    fun setAutoCheck(enabled: Boolean) {
        val _ = viewModelScope.launch {
            try {
                settings.update { it.copy(autoUpdateCheck = enabled) }
            } catch (_: IOException) {
                // 写不进去: 开关会弹回去。不当成错误。
            }
        }
    }

    companion object {
        private const val STOP_AFTER_MS = 5_000L

        fun factory(controller: UpdateController, settings: SettingsStore, currentVersion: String?): ViewModelProvider.Factory =
            viewModelFactory { initializer { UpdateViewModel(controller, settings, currentVersion) } }
    }
}
