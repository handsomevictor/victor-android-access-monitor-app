package io.github.handsomevictor.accessmonitor.ui.shell

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.handsomevictor.accessmonitor.GrantMonitor
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.update.UpdateSource
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.export.DocumentTarget
import io.github.handsomevictor.accessmonitor.export.UserData
import io.github.handsomevictor.accessmonitor.ui.apps.AppsActions
import io.github.handsomevictor.accessmonitor.ui.apps.AppsScreen
import io.github.handsomevictor.accessmonitor.ui.apps.AppsViewModel
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureActions
import io.github.handsomevictor.accessmonitor.ui.capture.CapturePickerScreen
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureScreen
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureViewModel
import io.github.handsomevictor.accessmonitor.ui.capture.PickerActions
import io.github.handsomevictor.accessmonitor.ui.capture.SessionActions
import io.github.handsomevictor.accessmonitor.ui.capture.SessionExpansion
import io.github.handsomevictor.accessmonitor.ui.capture.SessionScreen
import io.github.handsomevictor.accessmonitor.ui.capture.SessionUiState
import io.github.handsomevictor.accessmonitor.ui.capture.StopNotification
import io.github.handsomevictor.accessmonitor.ui.components.Banner
import io.github.handsomevictor.accessmonitor.ui.detail.AppDetailScreen
import io.github.handsomevictor.accessmonitor.ui.detail.AppDetailUiState
import io.github.handsomevictor.accessmonitor.ui.detail.AppDetailViewModel
import io.github.handsomevictor.accessmonitor.ui.detail.DetailActions
import io.github.handsomevictor.accessmonitor.ui.feed.FeedActions
import io.github.handsomevictor.accessmonitor.ui.feed.FeedScreen
import io.github.handsomevictor.accessmonitor.ui.feed.FeedViewModel
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingActions
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingScreen
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingStep
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingUiState
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewActions
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewScreen
import io.github.handsomevictor.accessmonitor.ui.overview.OverviewViewModel
import io.github.handsomevictor.accessmonitor.ui.settings.AboutScreen
import io.github.handsomevictor.accessmonitor.ui.settings.SettingsActions
import io.github.handsomevictor.accessmonitor.ui.settings.SettingsScreen
import io.github.handsomevictor.accessmonitor.ui.settings.SettingsViewModel
import io.github.handsomevictor.accessmonitor.ui.settings.TrustListScreen
import io.github.handsomevictor.accessmonitor.ui.settings.UpdateActions
import io.github.handsomevictor.accessmonitor.ui.settings.UpdateScreen
import io.github.handsomevictor.accessmonitor.ui.settings.UpdateViewModel
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.monospace
import io.github.handsomevictor.accessmonitor.update.UpdateStatus
import java.time.LocalDate

/**
 * 总览页接上 ViewModel 和导航。
 *
 * @param onShowAccessed 点了一类敏感数据: 让应用页只列最近访问过这一类的 App。切到应用页由这里做。
 * @param notice 标题下面的横幅（"有新版本"）。没有新版本时什么都不画。
 */
@Composable
fun OverviewPage(
    viewModel: OverviewViewModel,
    nav: ShellNav,
    onShowAccessed: (DataCategory) -> Unit,
    notice: @Composable () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // 告诉系统"首页画完了"（启动基准的 timeToFullDisplay 量到这里）: 数据库里的内容显示出来了才算，只画出一个空壳不算。
    ReportDrawnWhen { !state.loading }
    val actions = remember(viewModel, nav, onShowAccessed) {
        OverviewActions(
            onRefresh = viewModel::refresh,
            onSettings = nav.openSettings,
            onOpenApp = nav.openApp,
            onToggleAlerts = viewModel::toggleAlerts,
            onToggleNoted = viewModel::toggleNoted,
            onShowAccessed = { category ->
                onShowAccessed(category)
                nav.openTab(Route.Apps)
            },
            onSelectRange = viewModel::selectRange,
            onOpenFeed = { nav.openTab(Route.Feed) },
            onSetUp = nav.openOnboarding,
        )
    }
    OverviewScreen(state = state, actions = actions, notice = notice)
}

/** 总览顶上"有新版本"的横幅。关掉以后这次打开 App 不再出现；下次打开还有新版本就再出现。 */
@Composable
fun UpdateNotice(status: UpdateStatus, onOpen: () -> Unit) {
    val version = (status as? UpdateStatus.Available)?.release?.version?.toString() ?: return
    var dismissed by rememberSaveable { mutableStateOf<String?>(null) }
    if (dismissed == version) return
    Banner(
        text = stringResource(R.string.update_banner, version),
        actionLabel = stringResource(R.string.update_banner_action),
        onAction = onOpen,
        onDismiss = { dismissed = version },
        modifier = Modifier.padding(vertical = Spacing.s),
    )
}

/**
 * 更新页接上 ViewModel。
 *
 * "在浏览器中打开发布页"只是把一个固定的网址交给浏览器，联网的是浏览器。
 */
@Composable
fun UpdatePage(viewModel: UpdateViewModel, nav: ShellNav) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val actions = remember(viewModel, nav, context) {
        UpdateActions(
            onBack = nav.back,
            onCheck = viewModel::check,
            onDownload = viewModel::download,
            onCancel = viewModel::cancel,
            onOpenReleases = { openInBrowser(context, UpdateSource.RELEASES_PAGE_URL) },
            onAutoCheck = viewModel::setAutoCheck,
        )
    }
    UpdateScreen(state = state, actions = actions)
}

@Composable
fun AppsPage(viewModel: AppsViewModel, nav: ShellNav) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel, nav) {
        AppsActions(
            onQuery = viewModel::onQuery,
            onToggleKind = viewModel::toggleKind,
            onToggleWithFindings = viewModel::toggleWithFindings,
            onToggleNoLauncher = viewModel::toggleNoLauncher,
            onToggleGranted = viewModel::toggleGranted,
            onToggleAccessed = viewModel::toggleAccessed,
            onClearFilters = viewModel::clearFilters,
            onSort = viewModel::sortBy,
            onRefresh = viewModel::refresh,
            onOpenApp = nav.openApp,
            onSetUpGrant = nav.openOnboarding,
            onDismissBanner = viewModel::dismissBanner,
        )
    }
    AppsScreen(state = state, query = viewModel.query, actions = actions)
}

/** 动态页接上 ViewModel。点一条变化去那个 App 的详情页。 */
@Composable
fun FeedPage(viewModel: FeedViewModel, nav: ShellNav) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel, nav) {
        FeedActions(
            onToggleKind = viewModel::toggleKind,
            onSelectApp = viewModel::selectApp,
            onClearFilters = viewModel::clearFilters,
            onRefresh = viewModel::refresh,
            onOpenApp = nav.openApp,
        )
    }
    FeedScreen(state = state, actions = actions)
}

/**
 * 抓包页接上 ViewModel 和系统的"允许建 VPN"确认框。
 *
 * 确认框只在用户看完页面上的说明、点了"继续"以后才弹。它关掉以后把结果交给 ViewModel: 同意了接着开始，没同意就在页面上说明。
 * 通知发不出来时的入口: 整个通知权限没给的去引导里"允许通知"那一步；只是"正在抓包"这一类被关掉的去系统的通知设置。
 * 没有联网权限时的入口: 系统里本应用的"应用信息"页。
 */
@Composable
fun CapturePage(viewModel: CaptureViewModel, nav: ShellNav) {
    val state by viewModel.page.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val askConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onConsentResult(result.resultCode == Activity.RESULT_OK)
    }
    // 用户可能刚从系统设置里改完通知回来: 再看一次。
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshChannel()
        onPauseOrDispose { }
    }
    val actions = remember(viewModel, nav, context, askConsent) {
        CaptureActions(
            onOpenSession = { id -> nav.openSession(id, null) },
            onDuration = viewModel::setDuration,
            onScope = viewModel::setScopeMode,
            onPickApps = nav.openCapturePicker,
            onStart = viewModel::start,
            onStop = viewModel::stop,
            onConsentContinue = {
                val intent = viewModel.consentIntent()
                if (intent == null) {
                    // 这期间已经允许过了（比如在另一个窗口里）: 不用再问。
                    viewModel.onConsentResult(true)
                } else {
                    try {
                        askConsent.launch(intent)
                    } catch (_: ActivityNotFoundException) {
                        viewModel.onConsentUnavailable()
                    }
                }
            },
            onConsentCancel = viewModel::cancelConsent,
            onDismiss = viewModel::dismiss,
            onSetUpNotifications = { why ->
                if (why == StopNotification.CHANNEL_OFF) openNotificationSettings(context) else nav.openOnboarding(OnboardingStep.NOTIFICATIONS)
            },
            onOpenAppInfo = { openAppSettings(context, context.packageName) },
            onRefresh = viewModel::refresh,
        )
    }
    CaptureScreen(state = state, actions = actions)
}

/** 挑应用的页面接上 ViewModel。选了什么点一下就记在 ViewModel 里，返回就行。 */
@Composable
fun CapturePickerPage(viewModel: CaptureViewModel, nav: ShellNav) {
    val state by viewModel.picker.collectAsStateWithLifecycle()
    val actions = remember(viewModel, nav) {
        PickerActions(onBack = nav.back, onQuery = viewModel::onPickerQuery, onToggle = viewModel::toggleApp, onClear = viewModel::clearSelection)
    }
    CapturePickerScreen(state = state, query = viewModel.pickerQuery, actions = actions)
}

/**
 * 抓包结果页接上 ViewModel。
 *
 * ViewModel 整个 App 只有一个，所以它手里可能还是上一次看的那次抓包: 不是 [sessionId] 的就先当成"还在加载"。
 * 删除以后回到上一页: 这一次已经没有内容可看了。
 *
 * @param focusApp 打开时把这个应用（包名）展开并滚到它那里。null 是全部收着，从最上面看起。
 */
@Composable
fun CaptureSessionPage(viewModel: CaptureViewModel, sessionId: Long, focusApp: String?, nav: ShellNav) {
    LaunchedEffect(viewModel, sessionId) { viewModel.showSession(sessionId) }
    val current by viewModel.session.collectAsStateWithLifecycle()
    val state = if (current.sessionId == sessionId) current else SessionUiState(sessionId = sessionId)
    val actions = remember(viewModel, sessionId, nav) {
        SessionActions(
            onBack = nav.back,
            onOpenApp = nav.openApp,
            onDelete = {
                viewModel.delete(sessionId)
                nav.back()
            },
            onSort = viewModel::setSessionSort,
            onRefresh = viewModel::refresh,
        )
    }
    val initial = remember(focusApp) { if (focusApp == null) SessionExpansion() else SessionExpansion(apps = setOf(focusApp), focus = focusApp) }
    SessionScreen(state = state, actions = actions, initial = initial)
}

/**
 * 应用详情页接上 ViewModel。
 *
 * ViewModel 整个 App 只有一个，所以它手里可能还是上一个 App 的内容: 不是 [packageName] 的就先当成"还在加载"。
 */
@Composable
fun AppDetailPage(viewModel: AppDetailViewModel, packageName: String, nav: ShellNav) {
    LaunchedEffect(viewModel, packageName) { viewModel.show(packageName) }
    val current by viewModel.state.collectAsStateWithLifecycle()
    val state = if (current.packageName == packageName) current else AppDetailUiState(packageName = packageName)
    val context = LocalContext.current
    val actions = remember(viewModel, nav, context, packageName) {
        DetailActions(
            onBack = nav.back,
            onSetUpAccess = { nav.openOnboarding(OnboardingStep.ACCESS) },
            onSetUpUsage = { nav.openOnboarding(OnboardingStep.USAGE) },
            onTimelineRange = viewModel::setTimelineRange,
            onTrafficRange = viewModel::setTrafficRange,
            onTrafficSplit = viewModel::setTrafficSplit,
            onUsageRange = viewModel::setUsageRange,
            onCopyPackage = { text -> copyText(context, text) },
            onSetTrusted = viewModel::setTrusted,
            onLoadComponents = viewModel::loadComponents,
            onOpenSettings = { name -> openAppSettings(context, name) },
            // 进去以后把这个应用展开并滚到它那里: 点的是它的一条连接，不该落在一个全部收着的页面上。
            onOpenSession = { id -> nav.openSession(id, packageName) },
            onOpenCapture = { nav.openTab(Route.Capture) },
        )
    }
    AppDetailScreen(state = state, actions = actions)
}

/**
 * 引导页接上授权状态和系统界面。
 *
 * 走到第几步记在页面自己这里（转屏不丢）。授权都由用户在系统界面或电脑上完成；这里只负责打开对应的系统页面，
 * 用户回来以后（或点"检查"以后）再看一次状态。
 *
 * @param updates 这个版本有没有应用内更新。第 1 步里"什么时候联网"那一句按它来写。
 * @param start 打开时停在哪一步。
 * @param onClose 走完了，或者在打开时的那一步上按了返回。
 */
@Composable
fun OnboardingPage(grants: GrantMonitor, updates: Boolean, start: OnboardingStep, onClose: () -> Unit) {
    val current by grants.state.collectAsStateWithLifecycle()
    var stepIndex by rememberSaveable { mutableIntStateOf(start.ordinal) }
    var checked by rememberSaveable { mutableStateOf(false) }
    val step = OnboardingStep.of(stepIndex)
    val context = LocalContext.current
    var notificationsDenied by rememberSaveable { mutableStateOf(false) }
    // 系统的询问弹窗关掉以后看一次结果。用户拒绝过两次以后系统不再弹，这时结果直接是"没有"。
    // 结果是"没有"以后再问多半不会再弹窗，所以记下来: 页面把按钮换成"打开通知设置"。
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) notificationsDenied = true
        grants.check()
    }
    // 系统的返回手势: 不在打开时的那一步上，就先退一步。在那一步上就交给导航，退出引导。
    BackHandler(enabled = stepIndex > start.ordinal) { stepIndex-- }
    val actions = remember(grants, start, onClose, context) {
        OnboardingActions(
            onBack = { if (stepIndex > start.ordinal) stepIndex-- else onClose() },
            onNext = { if (OnboardingStep.of(stepIndex).isLast) onClose() else stepIndex++ },
            onOpenUsageSettings = { openUsageAccessSettings(context) },
            onOpenAppInfo = { openAppSettings(context, context.packageName) },
            onCopyCommand = { text -> copyText(context, text) },
            onCheck = {
                checked = true
                grants.check()
            },
            onRequestNotifications = { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
            onOpenNotificationSettings = { openNotificationSettings(context) },
        )
    }
    OnboardingScreen(
        state = OnboardingUiState(
            step = step,
            grants = current,
            // 包名用这个 App 实际的（调试版和正式版不一样）。
            command = stringResource(R.string.onboarding_access_command, context.packageName),
            checkedWithoutGrant = checked && current?.appOpsStats == false,
            notificationsDenied = notificationsDenied,
            // Android 15 起系统才限制"使用情况访问"的开关；更早的系统上这段说明用不上。
            restrictedSettingsHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM,
            updates = updates,
        ),
        actions = actions,
    )
}

/**
 * 打开系统的"使用情况访问"设置。只是打开页面，开关由用户自己拨。
 *
 * 先试着直接打开本 App 的那一页；系统不支持就打开列表；连列表都没有就什么都不做。
 */
private fun openUsageAccessSettings(context: Context) {
    val direct = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    val list = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
    for (intent in listOf(direct, list)) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: ActivityNotFoundException) {
            // 试下一个。
        }
    }
}

/** 打开系统设置里本 App 的通知页面。只是打开页面。 */
private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // 有的系统不提供这个页面: 不崩溃。
    }
}

/** 复制到剪贴板。系统自己会弹出"已复制"的提示，这里不再提示。 */
private fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
}

/** 打开系统设置里这个 App 的页面。只是打开，不改任何东西；系统没有这个页面时什么都不做。 */
private fun openAppSettings(context: Context, packageName: String) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // 有的系统不提供这个页面: 不崩溃。
    }
}

/**
 * 设置页: 把状态接到界面上。
 *
 * 占用空间、这一类通知开没开、有没有联网权限，都在页面出现时看一次（包括从别的页面返回、从后台回来），不是一直盯着。
 */
@Composable
fun SettingsPage(viewModel: SettingsViewModel, nav: ShellNav) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshStorage()
        viewModel.refreshLanguage()
        viewModel.refreshNoticeChannel()
        viewModel.refreshNetworkPermission()
        onPauseOrDispose { }
    }
    val context = LocalContext.current
    // 系统的文件选择器: 用户选好位置，系统只把那一个文件的写权限交给本 App。用户取消时什么都不做。
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(UserData.MIME_TYPE)) { uri ->
        if (uri != null) viewModel.export(DocumentTarget(context.applicationContext.contentResolver, uri))
    }
    val actions = remember(viewModel, nav, picker, context) {
        SettingsActions(
            onBack = nav.back,
            onGrant = nav.openOnboarding,
            onSnapshot = viewModel::setSnapshotEnabled,
            onRetention = viewModel::setRetention,
            onTrustList = nav.openTrustList,
            onThemeMode = viewModel::setThemeMode,
            onLanguage = viewModel::setLanguage,
            onDynamicColor = viewModel::setDynamicColor,
            onNotifications = viewModel::setNotificationsEnabled,
            onNotificationSettings = { openNotificationSettings(context) },
            onNoticeKind = viewModel::setNoticeKind,
            onExport = {
                try {
                    picker.launch(UserData.fileName(LocalDate.now()))
                } catch (_: ActivityNotFoundException) {
                    // 这台手机上没有文件选择器: 没有地方可选，什么都不做。
                }
            },
            onClear = viewModel::clearAll,
            onUpdate = nav.openUpdate,
            onHowItWorks = nav.openHowItWorks,
            onDiagnostics = nav.openDiagnostics,
            onAbout = nav.openAbout,
        )
    }
    SettingsScreen(state = state, actions = actions)
}

/** 信任列表页。 */
@Composable
fun TrustListPage(viewModel: SettingsViewModel, nav: ShellNav) {
    val items by viewModel.trusted.collectAsStateWithLifecycle()
    TrustListScreen(items = items, onBack = nav.back, onRemove = viewModel::removeTrust, onOpenApp = nav.openApp)
}

/**
 * 关于页。版本号问系统要（本 App 自己的安装信息），读不到就写"未知"。
 *
 * @param updates 这个版本有没有应用内更新（隐私声明里"什么时候联网"按它写）。
 */
@Composable
fun AboutPage(updates: Boolean, onBack: () -> Unit, onHowItWorks: () -> Unit) {
    val context = LocalContext.current
    val version = remember(context) {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
    val url = stringResource(R.string.about_source_url)
    AboutScreen(
        version = version,
        updates = updates,
        onBack = onBack,
        onOpenSource = { openInBrowser(context, url) },
        onHowItWorks = onHowItWorks,
    )
}

/** 用浏览器打开一个网页。联网的是浏览器，不是本 App。没有浏览器时什么都不做。 */
private fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // 见上面的说明。
    }
}
