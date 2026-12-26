package io.github.handsomevictor.accessmonitor.ui.settings

import io.github.handsomevictor.accessmonitor.core.update.AppVersion
import io.github.handsomevictor.accessmonitor.core.update.Release
import io.github.handsomevictor.accessmonitor.core.update.ReleaseAsset
import io.github.handsomevictor.accessmonitor.update.UpdateStatus

/** 更新页测试和截图共用的样例。 */
internal object UpdateSamples {

    private const val API = "https://api.github.com/repos/example/example/releases/assets"

    fun release(notes: String = "- Alerts can be filtered by severity.\n- Fixed a crash when the app list is empty.") = Release(
        AppVersion(0, 1, 1),
        notes,
        ReleaseAsset("access-monitor-0.1.1.apk", "$API/1", 3_145_728),
        ReleaseAsset("access-monitor-0.1.1.apk.sha256", "$API/2", 90),
    )

    val release: Release = release()

    fun state(status: UpdateStatus, hasToken: Boolean? = false, autoCheck: Boolean? = true, tokenRejected: Boolean = false) =
        UpdateUiState(currentVersion = "0.1.0", status = status, hasToken = hasToken, autoCheck = autoCheck, tokenRejected = tokenRejected)
}
