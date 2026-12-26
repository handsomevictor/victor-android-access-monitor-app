package io.github.handsomevictor.accessmonitor.ui.settings

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.update.ApkFacts
import io.github.handsomevictor.accessmonitor.core.update.Outcome
import io.github.handsomevictor.accessmonitor.core.update.Release
import io.github.handsomevictor.accessmonitor.core.update.UpdateFailure
import io.github.handsomevictor.accessmonitor.data.settings.InMemorySettings
import io.github.handsomevictor.accessmonitor.data.settings.SettingsStore
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import io.github.handsomevictor.accessmonitor.data.update.InMemoryUpdateStore
import io.github.handsomevictor.accessmonitor.data.update.UpdateInstaller
import io.github.handsomevictor.accessmonitor.stopAndWait
import io.github.handsomevictor.accessmonitor.update.UpdateBackend
import io.github.handsomevictor.accessmonitor.update.UpdateController
import io.github.handsomevictor.accessmonitor.update.UpdateStatus
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 更新页的状态: 流程的状态和自动检查的开关合成一份。
 *
 * 联网、下载、安装都是假的。
 */
@RunWith(AndroidJUnit4::class)
class UpdateViewModelTest {

    private val release: Release = UpdateSamples.release
    private var latest: Outcome<Release> = Outcome.Ok(release)
    private var fetches = 0
    private val settings = InMemorySettings()
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var viewModel: UpdateViewModel? = null

    private val controller = UpdateController(
        scope = CoroutineScope(Dispatchers.Unconfined),
        io = Dispatchers.Unconfined,
        supported = true,
        store = InMemoryUpdateStore(),
        backend = UpdateBackend(
            installed = { ApkFacts("com.example.app", 100, setOf("ab")) },
            latest = { latest },
            fetch = { _, _, _, _ ->
                fetches++
                Outcome.Failed(UpdateFailure.CHECKSUM_MISMATCH)
            },
            clear = { },
        ),
        installer = UpdateInstaller { _: File -> Outcome.Failed(UpdateFailure.INSTALL_FAILED) },
        autoCheck = { false },
        now = { 0L },
    )

    private fun model(settingsStore: SettingsStore = settings, version: String? = "0.1.0"): UpdateViewModel {
        val created = UpdateViewModel(controller, settingsStore, version)
        viewModel = created
        // 页面在的时候一直有人订阅；这里模拟它。
        val _ = scope.launch { created.state.collect { } }
        idle()
        return created
    }

    @After
    fun stop() {
        viewModel?.stopAndWait()
        scope.stopAndWait()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** 做 [block]，期间不许有没人接的异常（在 App 里就是崩溃）。 */
    private fun withoutCrash(block: () -> Unit) {
        val crashes = mutableListOf<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> crashes += error }
        try {
            block()
            idle()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
        assertEquals("有没人接的异常（在 App 里就是崩溃）", emptyList<Throwable>(), crashes)
    }

    /** 写不进去的设置。 */
    private class BrokenSettings(private val inner: SettingsStore) : SettingsStore {
        override val settings: Flow<UserSettings> = inner.settings

        override suspend fun update(change: (UserSettings) -> UserSettings): Unit = throw IOException("disk")
    }

    @Test
    fun `一开始 - 版本号、还没检查过、自动检查开着`() {
        val state = model().state.value
        assertEquals(UpdateUiState(currentVersion = "0.1.0", status = UpdateStatus.Idle, autoCheck = true), state)
    }

    @Test
    fun `读不到版本号时是 null`() {
        assertNull(model(version = null).state.value.currentVersion)
    }

    @Test
    fun `检查、下载的结果都反映到页面上`() {
        val model = model()
        model.check()
        idle()
        assertEquals(UpdateStatus.Available(release), model.state.value.status)

        model.download()
        idle()
        assertEquals(1, fetches)
        assertEquals(UpdateStatus.Failed(UpdateFailure.CHECKSUM_MISMATCH, release), model.state.value.status)
    }

    @Test
    fun `检查失败也反映到页面上`() {
        val model = model()
        for (failure in listOf(UpdateFailure.NO_RELEASE, UpdateFailure.REFUSED)) {
            latest = Outcome.Failed(failure)
            model.check()
            idle()
            assertEquals(UpdateStatus.Failed(failure, null), model.state.value.status)
        }
    }

    @Test
    fun `关掉自动检查 - 写进设置，页面跟着变`() {
        val model = model()
        model.setAutoCheck(false)
        idle()
        assertFalse(runBlocking { settings.settings.first() }.autoUpdateCheck)
        assertEquals(false, model.state.value.autoCheck)

        model.setAutoCheck(true)
        idle()
        assertEquals(true, model.state.value.autoCheck)
    }

    @Test
    fun `设置写不进去 - 不崩，开关保持原样`() {
        val model = model(settingsStore = BrokenSettings(settings))
        withoutCrash { model.setAutoCheck(false) }
        assertEquals(true, model.state.value.autoCheck)
    }
}
