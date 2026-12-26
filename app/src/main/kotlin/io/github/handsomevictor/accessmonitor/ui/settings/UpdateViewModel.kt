package io.github.handsomevictor.accessmonitor.ui.settings

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.handsomevictor.accessmonitor.data.settings.SettingsStore
import io.github.handsomevictor.accessmonitor.data.update.UpdateStore
import io.github.handsomevictor.accessmonitor.update.UpdateController
import io.github.handsomevictor.accessmonitor.update.UpdateStatus
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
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

    /** 存没存 token。界面只知道有没有，拿不到 token 本身。 */
    val hasToken: Boolean? = null,

    /** "打开 App 时自动检查"开没开。 */
    val autoCheck: Boolean? = null,

    /** 上一次粘贴的内容没被接受（不像 token，或者没存下来）。 */
    val tokenRejected: Boolean = false,
)

/**
 * 更新页的状态。更新的流程本身在 [UpdateController] 里（它跟着整个 App 走，页面关了下载照常进行）。
 *
 * token 只从界面经过这里交给 [UpdateStore]，不留在这个对象里，也不放进界面状态。
 *
 * @param currentVersion 现在装的版本号。
 */
// 整个 App 只有一个，不会被换掉；对外只有不会变的 Flow 和方法。
@Stable
class UpdateViewModel(
    private val controller: UpdateController,
    private val tokens: UpdateStore,
    private val settings: SettingsStore,
    currentVersion: String?,
) : ViewModel() {

    private val tokenRejected = MutableStateFlow(false)

    val state: StateFlow<UpdateUiState> =
        combine(controller.status, tokens.hasToken, settings.settings.map { it.autoUpdateCheck }, tokenRejected) { status, hasToken, auto, rejected ->
            UpdateUiState(currentVersion = currentVersion, status = status, hasToken = hasToken, autoCheck = auto, tokenRejected = rejected)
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

    /** 保存用户粘贴的内容。不被接受时界面上会有一句说明。 */
    fun saveToken(input: String) {
        val _ = viewModelScope.launch {
            tokenRejected.value = try {
                !tokens.saveToken(input)
            } catch (_: IOException) {
                true
            }
        }
    }

    fun clearToken() {
        val _ = viewModelScope.launch {
            tokenRejected.value = false
            try {
                tokens.clearToken()
            } catch (_: IOException) {
                // 删不掉: 界面上仍然显示"已设置"，用户可以再点一次。
            }
        }
    }

    companion object {
        private const val STOP_AFTER_MS = 5_000L

        fun factory(controller: UpdateController, tokens: UpdateStore, settings: SettingsStore, currentVersion: String?): ViewModelProvider.Factory =
            viewModelFactory { initializer { UpdateViewModel(controller, tokens, settings, currentVersion) } }
    }
}
