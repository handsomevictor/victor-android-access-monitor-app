package io.github.handsomevictor.accessmonitor

import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.ui.apps.AppsViewModel
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureViewModel
import io.github.handsomevictor.accessmonitor.ui.detail.AppDetailViewModel
import io.github.handsomevictor.accessmonitor.ui.feed.FeedViewModel
import io.github.handsomevictor.accessmonitor.ui.icons.LocalAppIconLoader
import io.github.handsomevictor.accessmonitor.ui.nav.Navigator
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import io.github.handsomevictor.accessmonitor.ui.nav.rememberNavigator
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewViewModel
import io.github.handsomevictor.accessmonitor.ui.settings.SettingsViewModel
import io.github.handsomevictor.accessmonitor.ui.settings.SystemLanguageSwitch
import io.github.handsomevictor.accessmonitor.ui.settings.UpdateRow
import io.github.handsomevictor.accessmonitor.ui.settings.UpdateViewModel
import io.github.handsomevictor.accessmonitor.ui.shell.AppDetailPage
import io.github.handsomevictor.accessmonitor.ui.shell.AppShell
import io.github.handsomevictor.accessmonitor.ui.shell.AppsPage
import io.github.handsomevictor.accessmonitor.ui.shell.CapturePage
import io.github.handsomevictor.accessmonitor.ui.shell.CapturePickerPage
import io.github.handsomevictor.accessmonitor.ui.shell.CaptureSessionPage
import io.github.handsomevictor.accessmonitor.ui.shell.FeedPage
import io.github.handsomevictor.accessmonitor.ui.shell.OnboardingPage
import io.github.handsomevictor.accessmonitor.ui.shell.OverviewPage
import io.github.handsomevictor.accessmonitor.ui.shell.SettingsPage
import io.github.handsomevictor.accessmonitor.ui.shell.TrustListPage
import io.github.handsomevictor.accessmonitor.ui.shell.UpdateNotice
import io.github.handsomevictor.accessmonitor.ui.shell.UpdatePage
import io.github.handsomevictor.accessmonitor.ui.theme.AccessMonitorTheme
import io.github.handsomevictor.accessmonitor.update.UpdateStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** App 唯一的 Activity。所有页面都是 Compose。 */
class MainActivity : ComponentActivity() {

    private val container: AppContainer get() = (application as MonitorApp).container

    // 总览页选的流量范围、"需要关注"展没展开在这里面，转屏和切到别的标签再回来都不丢。
    private val overviewViewModel: OverviewViewModel by viewModels {
        OverviewViewModel.factory(container.repository, container.refresher, container.grantMonitor)
    }
    // 跟着 Activity 走，转屏不丢: 筛选、排序、搜索的文字都在里面。
    private val appsViewModel: AppsViewModel by viewModels {
        AppsViewModel.factory(container.repository, container.refresher, container.grantMonitor)
    }
    // 动态页的筛选也在这里面，转屏不丢。
    private val feedViewModel: FeedViewModel by viewModels { FeedViewModel.factory(container.repository, container.refresher) }
    private val detailViewModel: AppDetailViewModel by viewModels { AppDetailViewModel.factory(container.repository, container.captures) }
    // 开始之前选的时长、范围、选中的应用在这里面，转屏和切到别的标签再回来都不丢。
    private val captureViewModel: CaptureViewModel by viewModels {
        CaptureViewModel.factory(
            captures = container.captures,
            repository = container.repository,
            control = container.captureControl,
            grants = container.grantMonitor.state,
            channelOn = container::captureChannelOn,
            retention = container.settings.settings.map { it.retention }.distinctUntilChanged(),
            browsers = container::webBrowsers,
            ownPackage = packageName,
        )
    }
    private val settingsViewModel: SettingsViewModel by viewModels {
        SettingsViewModel.factory(
            store = container.settings,
            grants = container.grantMonitor.state,
            trusts = container.repository.trusts,
            storage = container::storageBytes,
            setTrusted = container.repository::setTrusted,
            language = SystemLanguageSwitch(applicationContext),
            update = updateRow(),
            exportData = container.userData::export,
            clearData = container.userData::clear,
            noticeChannel = container::noticeChannelOn,
            networkPermission = container::networkAllowed,
        )
    }
    private val updateViewModel: UpdateViewModel by viewModels {
        UpdateViewModel.factory(container.updates, container.settings, container.versionName)
    }

    /** 设置页上"更新"那一行。这个版本没有应用内更新（调试版）时一直是 null，那一行不出现。 */
    private fun updateRow(): Flow<UpdateRow?> {
        val updates = container.updates
        if (!updates.supported) return flowOf(null)
        return updates.status.map { status ->
            UpdateRow(current = container.versionName, available = (status as? UpdateStatus.Available)?.release?.version?.toString())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 只有调试版认这个启动参数: 冒烟测试用它直接打开诊断页（见 docs/TESTING.md 的"数据源冒烟测试"）。
        // 正式版里别的 App 不能靠带参数启动来让本 App 干活。
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val openDiagnostics = debuggable && intent.getBooleanExtra(EXTRA_SELFCHECK, false)
        // 点通知进来的: 直接到动态页。只是换一个起始页面，谁带这个参数启动都不会让本 App 多做任何事。
        val openFeed = intent.getBooleanExtra(EXTRA_OPEN_FEED, false)
        setContent {
            // 设置（引导看过没有、外观）要从文件里读，刚启动的一瞬间还不知道（null）。知道之前先不画页面:
            // 不然第一次打开会先闪一下总览再跳到引导，选了深色的用户会先看到一下浅色。这一瞬间屏幕上是窗口的背景色。
            val stored by container.userSettings.collectAsStateWithLifecycle()
            val settings = stored ?: return@setContent
            val dark = when (settings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // 状态栏和导航栏上的图标（时间、电量）要和 App 的深浅相反才看得清。用户选的深浅可以和系统的不一样，所以跟着 App 走。
            LaunchedEffect(dark) { applySystemBars(dark) }
            AccessMonitorTheme(darkTheme = dark, dynamicColor = settings.dynamicColor) {
                val start = when {
                    openDiagnostics -> listOf(Route.Overview, Route.Settings, Route.Diagnostics)
                    !settings.onboardingDone -> listOf(Route.Overview, Route.Onboarding())
                    openFeed -> listOf(Route.Overview, Route.Feed)
                    else -> listOf(Route.Overview)
                }
                val navigator = rememberNavigator(start)
                FinishOnboardingWhenLeft(navigator, container::finishOnboarding)
                // 抓包现在是不是开着: 开着时底部的抓包标签上有一个小点。状态变了才重画，没有定时去看。
                val captureState by container.captureControl.state.collectAsStateWithLifecycle()
                CompositionLocalProvider(LocalAppIconLoader provides container.iconLoader) {
                    AppShell(
                        navigator = navigator,
                        runSelfCheck = container::runSelfCheck,
                        overview = { nav ->
                            OverviewPage(
                                viewModel = overviewViewModel,
                                nav = nav,
                                onShowAccessed = appsViewModel::showAccessed,
                                notice = {
                                    val status by container.updates.status.collectAsStateWithLifecycle()
                                    UpdateNotice(status = status, onOpen = nav.openUpdate)
                                },
                            )
                        },
                        apps = { nav -> AppsPage(viewModel = appsViewModel, nav = nav) },
                        feed = { nav -> FeedPage(viewModel = feedViewModel, nav = nav) },
                        detail = { packageName, nav -> AppDetailPage(viewModel = detailViewModel, packageName = packageName, nav = nav) },
                        onboarding = { step, nav -> OnboardingPage(grants = container.grantMonitor, updates = container.updates.supported, start = step, onClose = nav.back) },
                        settings = { nav -> SettingsPage(viewModel = settingsViewModel, nav = nav) },
                        trustList = { nav -> TrustListPage(viewModel = settingsViewModel, nav = nav) },
                        update = { nav -> UpdatePage(viewModel = updateViewModel, nav = nav) },
                        capture = { nav -> CapturePage(viewModel = captureViewModel, nav = nav) },
                        captureSession = { id, focusApp, nav -> CaptureSessionPage(viewModel = captureViewModel, sessionId = id, focusApp = focusApp, nav = nav) },
                        capturePicker = { nav -> CapturePickerPage(viewModel = captureViewModel, nav = nav) },
                        capturing = captureState.busy,
                        inAppUpdates = container.updates.supported,
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // 进入前台: 距上次刷新超过 15 分钟才真的刷新。界面这时已经在显示数据库里的缓存了。
        container.refresher.onForeground()
        // 用户可能刚从系统设置里改完授权回来: 看一次。
        container.grantMonitor.check()
        // 超出保留期的历史记录: 一天最多清一次。
        container.cleanHistoryIfDue()
        // 应用内更新（只有正式版有）: 清掉上次留下的安装包；设置里开着自动检查、并且距上次满 24 小时，就查一次。
        container.updates.onForeground()
    }

    /** 状态栏和导航栏: 背景透明（页面画到它们下面），图标的深浅跟着 App 现在的主题。 */
    private fun applySystemBars(dark: Boolean) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
        )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 系统的授权弹窗、通知栏盖在上面时 App 没有离开前台，关掉以后只有这里知道。每次只是看一眼，不是轮询。
        if (hasFocus) container.grantMonitor.check()
    }

    companion object {
        /** `am start -n <调试包名>/io.github.handsomevictor.accessmonitor.MainActivity --ez selfcheck true` */
        const val EXTRA_SELFCHECK: String = "selfcheck"

        /** 通知带的参数: 打开以后直接显示动态页。 */
        const val EXTRA_OPEN_FEED: String = "open_feed"
    }
}

/**
 * 引导页从"在显示"变成"不在了"（走完、跳过、按返回，怎么离开都算）: 记下"看过了"，下次打开不再自动出现。
 *
 * 从设置页或横幅再进引导、再离开，也会走到这里；那时已经记过了，再记一次不会真的写文件。
 */
@Composable
private fun FinishOnboardingWhenLeft(navigator: Navigator, onFinished: () -> Unit) {
    LaunchedEffect(navigator) {
        snapshotFlow { navigator.backStack.any { it is Route.Onboarding } }
            .dropWhile { showing -> !showing }
            .filter { showing -> !showing }
            .collect { onFinished() }
    }
}
