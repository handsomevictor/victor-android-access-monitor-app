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
import io.github.handsomevictor.accessmonitor.data.update.UpdateStore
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 更新页的状态: 流程的状态、有没有 token、自动检查的开关合成一份；token 存得进、清得掉、存不进时有说法。
 *
 * 联网、下载、安装都是假的。测试里的 token 只写 `example` 这个词。
 */
@RunWith(AndroidJUnit4::class)
class UpdateViewModelTest {

    private val release: Release = UpdateSamples.release
    private var latest: Outcome<Release> = Outcome.Ok(release)
    private var fetches = 0
    private val tokens = InMemoryUpdateStore()
    private val settings = InMemorySettings()
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var viewModel: UpdateViewModel? = null

    private val controller = UpdateController(
        scope = CoroutineScope(Dispatchers.Unconfined),
        io = Dispatchers.Unconfined,
        supported = true,
        store = tokens,
        backend = UpdateBackend(
            installed = { ApkFacts("com.example.app", 100, setOf("ab")) },
            latest = { latest },
            fetch = { _, _, _, _, _ ->
                fetches++
                Outcome.Failed(UpdateFailure.CHECKSUM_MISMATCH)
            },
            clear = { },
        ),
        installer = UpdateInstaller { _: File -> Outcome.Failed(UpdateFailure.INSTALL_FAILED) },
        autoCheck = { false },
        now = { 0L },
    )

    private fun model(store: UpdateStore = tokens, settingsStore: SettingsStore = settings, version: String? = "0.1.0"): UpdateViewModel {
        val created = UpdateViewModel(controller, store, settingsStore, version)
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

    /** 存不进去、删不掉的 token 存储。 */
    private class BrokenTokens(private val inner: UpdateStore) : UpdateStore by inner {
        override suspend fun saveToken(input: String): Boolean = throw IOException("disk")

        override suspend fun clearToken(): Unit = throw IOException("disk")
    }

    /** 写不进去的设置。 */
    private class BrokenSettings(private val inner: SettingsStore) : SettingsStore {
        override val settings: Flow<UserSettings> = inner.settings

        override suspend fun update(change: (UserSettings) -> UserSettings): Unit = throw IOException("disk")
    }

    @Test
    fun `一开始 - 版本号、还没检查过、没有 token、自动检查开着`() {
        val state = model().state.value
        assertEquals(UpdateUiState(currentVersion = "0.1.0", status = UpdateStatus.Idle, hasToken = false, autoCheck = true), state)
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
        latest = Outcome.Failed(UpdateFailure.TOKEN_NEEDED)
        val model = model()
        model.check()
        idle()
        assertEquals(UpdateStatus.Failed(UpdateFailure.TOKEN_NEEDED, null), model.state.value.status)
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

    @Test
    fun `保存 token - 存进去了，页面只知道有`() {
        val model = model()
        model.saveToken("  example\n")
        idle()
        assertEquals("example", runBlocking { tokens.token() })
        assertEquals(true, model.state.value.hasToken)
        assertFalse(model.state.value.tokenRejected)
        assertFalse("页面的状态里不能有 token 本身", model.state.value.toString().contains("example"))
    }

    @Test
    fun `粘贴的内容不像 token - 不存，页面上有说明；再存一个对的，说明消失`() {
        val model = model()
        model.saveToken("exa mple")
        idle()
        assertNull(runBlocking { tokens.token() })
        assertEquals(false, model.state.value.hasToken)
        assertTrue(model.state.value.tokenRejected)

        model.saveToken("example")
        idle()
        assertEquals(true, model.state.value.hasToken)
        assertFalse(model.state.value.tokenRejected)
    }

    @Test
    fun `token 存不进去 - 不崩，页面上有说明`() {
        val model = model(store = BrokenTokens(tokens))
        withoutCrash { model.saveToken("example") }
        assertTrue(model.state.value.tokenRejected)
        assertEquals(false, model.state.value.hasToken)
    }

    @Test
    fun `清除 token - 删掉了，之前的说明也消失`() {
        val model = model()
        model.saveToken("example")
        idle()
        model.saveToken("exa mple")
        idle()
        assertTrue(model.state.value.tokenRejected)

        model.clearToken()
        idle()
        assertNull(runBlocking { tokens.token() })
        assertEquals(false, model.state.value.hasToken)
        assertFalse(model.state.value.tokenRejected)
    }

    @Test
    fun `token 删不掉 - 不崩，页面上仍然是已设置`() {
        runBlocking { assertTrue(tokens.saveToken("example")) }
        val model = model(store = BrokenTokens(tokens))
        withoutCrash { model.clearToken() }
        assertEquals(true, model.state.value.hasToken)
    }
}
