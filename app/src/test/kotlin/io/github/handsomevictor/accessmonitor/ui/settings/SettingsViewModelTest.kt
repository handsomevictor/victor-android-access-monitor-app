package io.github.handsomevictor.accessmonitor.ui.settings

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.repo.TrustedRule
import io.github.handsomevictor.accessmonitor.data.settings.InMemorySettings
import io.github.handsomevictor.accessmonitor.data.settings.SettingsStore
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import io.github.handsomevictor.accessmonitor.export.ExportFailure
import io.github.handsomevictor.accessmonitor.export.ExportResult
import io.github.handsomevictor.accessmonitor.export.ExportTarget
import io.github.handsomevictor.accessmonitor.stopAndWait
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CompletableDeferred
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

/** 设置页的状态: 设置写进存储、读回来；占用空间只在要求时看；已信任的提示能移除。 */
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

    // 导出和清除: 记下被调了几次；默认马上给结果，要看"进行中"时先把门关上。
    private val exports = mutableListOf<ExportTarget>()
    private var exportResult: ExportResult = ExportResult.Done(42)
    private var exportGate = CompletableDeferred(Unit)
    private var clears = 0
    private var clearResult = true

    /** 系统里"变化提醒"这一类通知开没开。null 是看不出来。 */
    private var channelOn: Boolean? = true
    private var channelReads = 0
    private var clearGate = CompletableDeferred(Unit)

    /** 本应用现在有没有联网权限。null 是问不出来。 */
    private var networkAllowed: Boolean? = true
    private var networkReads = 0
    private var networkFails = false

    private object NoTarget : ExportTarget {
        override fun open(): OutputStream? = null
        override fun discard() = Unit
    }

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
            exportData = { target ->
                exports += target
                exportGate.await()
                exportResult
            },
            clearData = {
                clears++
                clearGate.await()
                clearResult
            },
            noticeChannel = {
                channelReads++
                channelOn
            },
            networkPermission = {
                networkReads++
                if (networkFails) throw SecurityException("system")
                networkAllowed
            },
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
        assertNull("已信任的提示还没读出来", state.trustCount)
        assertNull(viewModel!!.trusted.value)
        assertEquals("不主动去读磁盘", 0, storageReads)
    }

    @Test
    fun `这一类通知在系统里开没开 - 不主动去看；页面出现时看一次，再出现时再看一次`() {
        val viewModel = model()
        assertNull("没人要求看过", viewModel.state.value.noticeChannelOn)
        assertEquals(0, channelReads)

        channelOn = false
        viewModel.refreshNoticeChannel()
        idle()
        assertEquals(false, viewModel.state.value.noticeChannelOn)
        assertEquals(1, channelReads)

        // 用户去系统设置里打开了，回来以后再看一次。
        channelOn = true
        viewModel.refreshNoticeChannel()
        idle()
        assertEquals(true, viewModel.state.value.noticeChannelOn)
        assertEquals(2, channelReads)
    }

    @Test
    fun `联网权限 - 不主动去看，没看过是 null；页面出现时看一次，有和没有都照实写`() {
        val viewModel = model()
        assertNull("没人要求看过", viewModel.state.value.networkAllowed)
        assertEquals(0, networkReads)

        viewModel.refreshNetworkPermission()
        idle()
        assertEquals(true, viewModel.state.value.networkAllowed)
        assertEquals(1, networkReads)

        networkAllowed = false
        idle()
        assertEquals("没人要求就不重新看（没有轮询）", true, viewModel.state.value.networkAllowed)
        assertEquals(1, networkReads)

        // 用户去系统设置里把联网权限关了，回到设置页时再看一次。
        viewModel.refreshNetworkPermission()
        idle()
        assertEquals(false, viewModel.state.value.networkAllowed)
        assertEquals(2, networkReads)

        // 又打开了。
        networkAllowed = true
        viewModel.refreshNetworkPermission()
        idle()
        assertEquals(true, viewModel.state.value.networkAllowed)
        assertEquals(3, networkReads)
        // 别的内容不受影响。
        assertEquals(UserSettings(), viewModel.state.value.settings)
        assertNull(viewModel.state.value.noticeChannelOn)
    }

    @Test
    fun `联网权限 - 问不出来是 null，不当成有也不当成没有；问的时候出错不崩，保持上一次的值`() {
        val viewModel = model()
        networkAllowed = null
        viewModel.refreshNetworkPermission()
        idle()
        assertNull(viewModel.state.value.networkAllowed)

        networkAllowed = false
        viewModel.refreshNetworkPermission()
        idle()
        assertEquals(false, viewModel.state.value.networkAllowed)

        networkFails = true
        withoutCrash { viewModel.refreshNetworkPermission() }
        assertEquals(false, viewModel.state.value.networkAllowed)
        assertEquals(3, networkReads)
    }

    @Test
    fun `通知为什么发不出 - 先权限，再这一类通知，最后自动检查；不知道的不算发不出`() {
        val on = UserSettings()
        val off = on.copy(snapshotEnabled = false)
        val allowed = Grants(appOpsStats = true, usageAccess = true, notifications = true)
        val denied = allowed.copy(notifications = false)
        assertNull(NotifyBlock.of(allowed, channelOn = true, settings = on))
        assertEquals(NotifyBlock.PERMISSION, NotifyBlock.of(denied, channelOn = true, settings = on))
        assertEquals(NotifyBlock.CHANNEL, NotifyBlock.of(allowed, channelOn = false, settings = on))
        assertEquals(NotifyBlock.CHECKS_OFF, NotifyBlock.of(allowed, channelOn = true, settings = off))
        // 几个原因同时有: 只取最先要处理的。
        assertEquals(NotifyBlock.PERMISSION, NotifyBlock.of(denied, channelOn = false, settings = off))
        assertEquals(NotifyBlock.CHANNEL, NotifyBlock.of(allowed, channelOn = false, settings = off))
        // 还不知道的那几样不当成"发不出"。
        assertNull(NotifyBlock.of(null, channelOn = null, settings = null))
        assertNull(NotifyBlock.of(null, channelOn = null, settings = on))
        assertEquals(NotifyBlock.CHECKS_OFF, NotifyBlock.of(null, channelOn = null, settings = off))
        // 用户自己把通知关了不算"发不出": 那是他的选择，开关照常显示成关着、能拨。
        assertNull(NotifyBlock.of(allowed, channelOn = true, settings = on.copy(notificationsEnabled = false)))
    }

    @Test
    fun `状态里的发不出通知的原因 - 跟着授权、这一类通知和设置变`() {
        val viewModel = model()
        grants.value = Grants(appOpsStats = true, usageAccess = true, notifications = false)
        idle()
        assertEquals(NotifyBlock.PERMISSION, viewModel.state.value.notifyBlock)
        grants.value = Grants(appOpsStats = true, usageAccess = true, notifications = true)
        channelOn = false
        viewModel.refreshNoticeChannel()
        idle()
        assertEquals(NotifyBlock.CHANNEL, viewModel.state.value.notifyBlock)
        channelOn = true
        viewModel.refreshNoticeChannel()
        viewModel.setSnapshotEnabled(false)
        idle()
        assertEquals(NotifyBlock.CHECKS_OFF, viewModel.state.value.notifyBlock)
        // 整个过程里，通知的偏好没有被动过。
        assertEquals(true, stored().notificationsEnabled)
        viewModel.setSnapshotEnabled(true)
        idle()
        assertNull(viewModel.state.value.notifyBlock)
        assertEquals(true, viewModel.state.value.settings?.notificationsEnabled)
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

    // ---------------------------------------------------------------- 通知

    @Test
    fun `通知 - 总开关和每一种都写进存储；关一种、开一种只动那一种`() {
        val viewModel = model()
        viewModel.setNotificationsEnabled(false)
        idle()
        assertEquals(UserSettings(notificationsEnabled = false), stored())
        viewModel.setNotificationsEnabled(true)
        idle()

        viewModel.setNoticeKind(NoticeKind.SMS_SENT, false)
        idle()
        viewModel.setNoticeKind(NoticeKind.BACKGROUND_ACCESS, false)
        idle()
        assertEquals(NoticeKind.entries.toSet() - NoticeKind.SMS_SENT - NoticeKind.BACKGROUND_ACCESS, stored().noticeKinds)
        // 已经关着的再关一次、已经开着的再开一次: 不变。
        viewModel.setNoticeKind(NoticeKind.SMS_SENT, false)
        viewModel.setNoticeKind(NoticeKind.DENIED_ACCESS, true)
        idle()
        assertEquals(NoticeKind.entries.toSet() - NoticeKind.SMS_SENT - NoticeKind.BACKGROUND_ACCESS, stored().noticeKinds)
        viewModel.setNoticeKind(NoticeKind.SMS_SENT, true)
        idle()
        assertEquals(UserSettings(noticeKinds = NoticeKind.entries.toSet() - NoticeKind.BACKGROUND_ACCESS), viewModel.state.value.settings)
    }

    // ---------------------------------------------------------------- 导出和清除

    @Test
    fun `导出 - 进行中、成功都看得到；导出到的是用户选的那个位置`() {
        val viewModel = model()
        assertEquals(ExportStatus.Idle, viewModel.state.value.export)
        exportGate = CompletableDeferred()
        viewModel.export(NoTarget)
        idle()
        assertEquals(ExportStatus.Running, viewModel.state.value.export)
        // 还在导出时再点: 不重复开始；也不能同时清除。
        viewModel.export(NoTarget)
        viewModel.clearAll()
        idle()
        assertEquals(listOf<ExportTarget>(NoTarget), exports)
        assertEquals(0, clears)

        exportGate.complete(Unit)
        idle()
        assertEquals(ExportStatus.Done(42), viewModel.state.value.export)
        // 做完以后可以再导出一次。
        viewModel.export(NoTarget)
        idle()
        assertEquals(2, exports.size)
    }

    @Test
    fun `导出失败 - 每一种原因都原样到界面，不会显示成已导出`() {
        val viewModel = model()
        for (reason in ExportFailure.entries) {
            exportResult = ExportResult.Failed(reason)
            viewModel.export(NoTarget)
            idle()
            assertEquals(ExportStatus.Failed(reason), viewModel.state.value.export)
        }
    }

    @Test
    fun `清除 - 进行中、成功都看得到；清完重新看占用空间；上一次导出的结果收起来；设置不动`() {
        runBlocking { store.update { it.copy(themeMode = ThemeMode.DARK, onboardingDone = true) } }
        val viewModel = model()
        viewModel.export(NoTarget)
        idle()
        check(viewModel.state.value.export == ExportStatus.Done(42))
        assertEquals(ClearStatus.IDLE, viewModel.state.value.clear)

        clearGate = CompletableDeferred()
        viewModel.clearAll()
        idle()
        assertEquals(ClearStatus.RUNNING, viewModel.state.value.clear)
        assertEquals(ExportStatus.Idle, viewModel.state.value.export)
        // 还在清除时再点、或者点导出: 都不开始。
        viewModel.clearAll()
        viewModel.export(NoTarget)
        idle()
        assertEquals(1, clears)
        assertEquals(1, exports.size)
        assertEquals(0, storageReads)

        bytes = 100
        clearGate.complete(Unit)
        idle()
        assertEquals(ClearStatus.DONE, viewModel.state.value.clear)
        assertEquals(100L, viewModel.state.value.storageBytes)
        assertEquals(UserSettings(onboardingDone = true, themeMode = ThemeMode.DARK), stored())
    }

    @Test
    fun `清除失败 - 说没成功，不说已清除`() {
        val viewModel = model()
        clearResult = false
        viewModel.clearAll()
        idle()
        assertEquals(ClearStatus.FAILED, viewModel.state.value.clear)
        // 可以再试。
        clearResult = true
        viewModel.clearAll()
        idle()
        assertEquals(ClearStatus.DONE, viewModel.state.value.clear)
        assertEquals(2, clears)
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
    fun `已信任的提示 - 条数和内容跟着数据库走；空的是 0 不是 null`() {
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
