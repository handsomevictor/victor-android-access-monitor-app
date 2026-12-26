package io.github.handsomevictor.accessmonitor.ui.settings

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.repo.TrustedRule
import io.github.handsomevictor.accessmonitor.data.settings.InMemorySettings
import io.github.handsomevictor.accessmonitor.data.settings.SettingsStore
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import io.github.handsomevictor.accessmonitor.stopAndWait
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 设置页的状态: 设置写进存储、读回来；占用空间只在要求时看；信任列表能移除。 */
@RunWith(AndroidJUnit4::class)
class SettingsViewModelTest {

    private val store = InMemorySettings()
    private val grants = MutableStateFlow<Grants?>(null)
    private val trusts = MutableSharedFlow<List<TrustedRule>>(replay = 1)
    private var bytes = 4_096L
    private var storageFails = false
    private var storageReads = 0
    private val trustChanges = mutableListOf<Triple<String, RuleId, Boolean>>()
    private val language = FakeLanguageSwitch()
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var viewModel: SettingsViewModel? = null

    private val updateRow = MutableStateFlow<UpdateRow?>(null)

    private fun model(settings: SettingsStore = store): SettingsViewModel {
        val created = SettingsViewModel(
            store = settings,
            grants = grants,
            trusts = trusts,
            storage = {
                storageReads++
                if (storageFails) throw IOException("disk")
                bytes
            },
            setTrusted = { packageName, rule, trusted -> trustChanges += Triple(packageName, rule, trusted) },
            language = language,
            update = updateRow,
        )
        viewModel = created
        // 页面在的时候一直有人订阅；这里模拟它。
        val _ = scope.launch { created.state.collect { } }
        val _ = scope.launch { created.trusted.collect { } }
        idle()
        return created
    }

    /** 假的"系统记着的语言": 记下被改成了什么。 */
    private class FakeLanguageSwitch(var value: AppLanguage = AppLanguage.SYSTEM) : LanguageSwitch {
        val selections = mutableListOf<AppLanguage>()

        override fun current(): AppLanguage = value

        override fun select(language: AppLanguage) {
            selections += language
            value = language
        }
    }

    @After
    fun stop() {
        viewModel?.stopAndWait()
        scope.stopAndWait()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun stored(): UserSettings = runBlocking { store.settings.first() }

    /**
     * 做 [block]，期间不许有没人接的异常。
     *
     * 协程里没人接的异常不会让测试失败（它交给了线程的异常处理，在 App 里就是崩溃），所以要自己盯着。
     * 不盯的后果: 把"写不进去"的处理拿掉，原来的测试照样通过，就是因为没盯这个。
     */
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

    @Test
    fun `更新那一行 - 没有时是 null；有了以后跟着变`() {
        val model = model()
        assertNull(model.state.value.update)

        updateRow.value = UpdateRow(current = "0.1.0", available = null)
        idle()
        assertEquals(UpdateRow("0.1.0", null), model.state.value.update)

        updateRow.value = UpdateRow(current = "0.1.0", available = "0.1.1")
        idle()
        assertEquals(UpdateRow("0.1.0", "0.1.1"), model.state.value.update)
        // 别的内容不受影响。
        assertEquals(UserSettings(), model.state.value.settings)
    }

    private fun trusted(name: String, rule: RuleId) = TrustedRule(name, rule, since = 1, app = null)

    @Test
    fun `一开始 - 设置是存着的那份；没看过的都是 null，不拿默认值冒充`() {
        val state = model().state.value
        assertEquals(UserSettings(), state.settings)
        assertNull("授权状态还没看过", state.grants)
        assertNull("占用空间没人要求看过", state.storageBytes)
        assertNull("信任列表还没读出来", state.trustCount)
        assertNull(viewModel!!.trusted.value)
        assertEquals("不主动去读磁盘", 0, storageReads)
    }

    @Test
    fun `每一项设置 - 改了就写进存储，状态跟着变，别的项不动`() {
        val viewModel = model()
        viewModel.setSnapshotEnabled(false)
        idle()
        assertEquals(UserSettings(snapshotEnabled = false), stored())
        viewModel.setRetention(RetentionPeriod.DAYS_30)
        idle()
        viewModel.setThemeMode(ThemeMode.DARK)
        idle()
        viewModel.setDynamicColor(false)
        idle()
        val expected = UserSettings(snapshotEnabled = false, retention = RetentionPeriod.DAYS_30, themeMode = ThemeMode.DARK, dynamicColor = false)
        assertEquals(expected, stored())
        assertEquals(expected, viewModel.state.value.settings)

        viewModel.setSnapshotEnabled(true)
        idle()
        assertEquals(expected.copy(snapshotEnabled = true), viewModel.state.value.settings)
    }

    @Test
    fun `引导看过没有不归设置页管 - 改别的设置不会把它冲掉`() {
        runBlocking { store.update { it.copy(onboardingDone = true) } }
        val viewModel = model()
        viewModel.setThemeMode(ThemeMode.LIGHT)
        idle()
        assertEquals(UserSettings(onboardingDone = true, themeMode = ThemeMode.LIGHT), stored())
    }

    @Test
    fun `设置在别处被改了（比如引导走完）- 状态跟着变`() {
        val viewModel = model()
        runBlocking { store.update { it.copy(onboardingDone = true, retention = RetentionPeriod.DAYS_365) } }
        idle()
        assertEquals(UserSettings(onboardingDone = true, retention = RetentionPeriod.DAYS_365), viewModel.state.value.settings)
    }

    @Test
    fun `写不进去 - 不崩，状态还是文件里的旧值`() {
        val broken = object : SettingsStore {
            override val settings: Flow<UserSettings> = flowOf(UserSettings())
            override suspend fun update(change: (UserSettings) -> UserSettings) = throw IOException("full")
        }
        val viewModel = model(broken)
        withoutCrash {
            viewModel.setSnapshotEnabled(false)
            viewModel.setThemeMode(ThemeMode.DARK)
        }
        assertEquals(UserSettings(), viewModel.state.value.settings)
    }

    @Test
    fun `占用空间 - 要求时看一次；再要求再看；看不了就保持上一次的值`() {
        val viewModel = model()
        viewModel.refreshStorage()
        idle()
        assertEquals(4_096L, viewModel.state.value.storageBytes)
        assertEquals(1, storageReads)

        bytes = 8_192
        idle()
        assertEquals("没人要求就不重新看（没有轮询）", 4_096L, viewModel.state.value.storageBytes)
        viewModel.refreshStorage()
        idle()
        assertEquals(8_192L, viewModel.state.value.storageBytes)

        storageFails = true
        withoutCrash { viewModel.refreshStorage() }
        assertEquals(8_192L, viewModel.state.value.storageBytes)
        assertEquals(3, storageReads)
    }

    @Test
    fun `授权状态 - 跟着授权监视器走`() {
        val viewModel = model()
        val some = Grants(appOpsStats = false, usageAccess = true, notifications = false)
        grants.value = some
        idle()
        assertEquals(some, viewModel.state.value.grants)
    }

    @Test
    fun `信任列表 - 条数和内容跟着数据库走；空的是 0 不是 null`() {
        val viewModel = model()
        check(trusts.tryEmit(emptyList()))
        idle()
        assertEquals(0, viewModel.state.value.trustCount)
        assertEquals(emptyList<TrustedRule>(), viewModel.trusted.value)

        val two = listOf(trusted("com.example.a", RuleId.R17), trusted("com.example.b", RuleId.R01))
        check(trusts.tryEmit(two))
        idle()
        assertEquals(2, viewModel.state.value.trustCount)
        assertEquals(two, viewModel.trusted.value)
    }

    @Test
    fun `移除一项信任 - 只取消那一个 App 的那一条规则`() {
        val viewModel = model()
        viewModel.removeTrust("com.example.b", RuleId.R01)
        idle()
        assertEquals(listOf(Triple("com.example.b", RuleId.R01, false)), trustChanges)
    }

    @Test
    fun `语言 - 没问过系统以前是还没读出来，问了以后是系统记着的那个`() {
        language.value = AppLanguage.CHINESE
        val model = model()
        assertNull(model.state.value.language)

        model.refreshLanguage()
        idle()
        assertEquals(AppLanguage.CHINESE, model.state.value.language)
    }

    @Test
    fun `语言 - 选了就交给系统，页面上马上是新选的`() {
        val model = model()
        model.refreshLanguage()
        model.setLanguage(AppLanguage.ENGLISH)
        idle()
        assertEquals(listOf(AppLanguage.ENGLISH), language.selections)
        assertEquals(AppLanguage.ENGLISH, model.state.value.language)
    }

    @Test
    fun `语言 - 用户在系统设置里改了，回到设置页再问一次就跟上`() {
        val model = model()
        model.refreshLanguage()
        idle()
        assertEquals(AppLanguage.SYSTEM, model.state.value.language)

        language.value = AppLanguage.CHINESE
        model.refreshLanguage()
        idle()
        assertEquals(AppLanguage.CHINESE, model.state.value.language)
    }
}
