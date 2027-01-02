package io.github.handsomevictor.accessmonitor.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheckReport
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.diagnostics.DiagnosticsRoute
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureActions
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureScreen
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureUiState
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.nav.Navigator
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import io.github.handsomevictor.accessmonitor.ui.onboarding.OnboardingStep
import io.github.handsomevictor.accessmonitor.ui.settings.HowItWorksScreen

/**
 * App 的外壳: 底部四个标签，加上中间那块"现在显示哪个页面"。
 *
 * 页面需要的东西从参数传进来，这里不碰数据层。
 *
 * @param capturing 现在正在抓包: 抓包标签上多一个小点，在别的页面上也看得出来。
 * @param inAppUpdates 这个版本有没有应用内更新。关于页和说明页里"什么时候联网"那几句按它来写。
 */
@Composable
fun AppShell(
    navigator: Navigator,
    runSelfCheck: suspend () -> SelfCheckReport,
    overview: @Composable (nav: ShellNav) -> Unit,
    apps: @Composable (nav: ShellNav) -> Unit,
    feed: @Composable (nav: ShellNav) -> Unit,
    detail: @Composable (packageName: String, nav: ShellNav) -> Unit,
    onboarding: @Composable (start: OnboardingStep, nav: ShellNav) -> Unit,
    settings: @Composable (nav: ShellNav) -> Unit,
    trustList: @Composable (nav: ShellNav) -> Unit,
    update: @Composable (nav: ShellNav) -> Unit = {},
    // 不给时画的是"一次都没抓过"的抓包页。
    capture: @Composable (nav: ShellNav) -> Unit = { CaptureScreen(state = CaptureUiState(loading = false), actions = CaptureActions()) },
    captureSession: @Composable (sessionId: Long, focusApp: String?, nav: ShellNav) -> Unit = { _, _, _ -> },
    capturePicker: @Composable (nav: ShellNav) -> Unit = {},
    capturing: Boolean = false,
    inAppUpdates: Boolean = false,
) {
    val nav = remember(navigator) {
        ShellNav(
            back = { val _ = navigator.back() },
            openApp = { packageName -> navigator.open(Route.AppDetail(packageName)) },
            openOnboarding = { step -> navigator.open(Route.Onboarding(step.ordinal)) },
            openDiagnostics = { navigator.open(Route.Diagnostics) },
            openTrustList = { navigator.open(Route.TrustList) },
            openAbout = { navigator.open(Route.About) },
            openHowItWorks = { navigator.open(Route.HowItWorks) },
            openUpdate = { navigator.open(Route.Update) },
            openSettings = { navigator.open(Route.Settings) },
            openTab = navigator::selectTab,
            openSession = { id, focusApp -> navigator.open(Route.CaptureSession(id, focusApp)) },
            openCapturePicker = { navigator.open(Route.CapturePicker) },
        )
    }
    Scaffold(
        // 让 TestTags 里的名字能被 App 外面的工具（性能基准）当成元素的名字看到。
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        // 每个页面自己处理状态栏和导航栏的留白（它们各有各的顶栏）。
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            // 滑进滑出，不改变高度。原来是"展开/收起"（高度每一帧都在变），
            // 中间那块页面跟着每一帧重新排版，真机上进出详情页的那半秒掉帧（性能指标 PF-04）。
            AnimatedVisibility(
                visible = navigator.showsTabs,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                TabBar(current = navigator.currentTab, capturing = capturing, onSelect = navigator::selectTab)
            }
        },
    ) { padding ->
        NavDisplay(
            backStack = navigator.backStack,
            onBack = { navigator.back() },
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            // 进出设置、详情这些页面: 新页面从右边推进来，返回时向右滑出去（见下面的 PagePush）。
            // 不写的话用的是导航组件自带的: 进入是 0.7 秒的淡入淡出，手势返回是整页缩小再消失
            // （不这样的话返回的动画很僵硬）。
            transitionSpec = { PagePush.forward },
            popTransitionSpec = { PagePush.back },
            predictivePopTransitionSpec = { PagePush.back },
            entryProvider = entryProvider {
                entry<Route.Overview>(metadata = TabTransitions) { overview(nav) }
                entry<Route.Apps>(metadata = TabTransitions) { apps(nav) }
                entry<Route.Feed>(metadata = TabTransitions) { feed(nav) }
                entry<Route.Capture>(metadata = TabTransitions) { capture(nav) }
                entry<Route.Settings> { settings(nav) }
                entry<Route.TrustList> { trustList(nav) }
                entry<Route.About> { AboutPage(updates = inAppUpdates, onBack = nav.back, onHowItWorks = nav.openHowItWorks) }
                entry<Route.HowItWorks> { HowItWorksScreen(updates = inAppUpdates, onBack = nav.back) }
                entry<Route.Update> { update(nav) }
                entry<Route.Diagnostics> { DiagnosticsRoute(run = runSelfCheck, onBack = nav.back) }
                entry<Route.AppDetail> { route -> detail(route.packageName, nav) }
                entry<Route.CaptureSession> { route -> captureSession(route.id, route.focusApp, nav) }
                entry<Route.CapturePicker> { capturePicker(nav) }
                entry<Route.Onboarding> { route -> onboarding(OnboardingStep.of(route.start), nav) }
            },
        )
    }
}

/** 页面之间怎么走。页面只拿到这几个动作，拿不到整个导航状态。 */
@Stable
class ShellNav(
    val back: () -> Unit = {},
    val openApp: (String) -> Unit = {},

    /** 打开引导，停在指定的那一步。 */
    val openOnboarding: (OnboardingStep) -> Unit = {},
    val openDiagnostics: () -> Unit = {},
    val openTrustList: () -> Unit = {},
    val openAbout: () -> Unit = {},
    val openHowItWorks: () -> Unit = {},
    val openUpdate: () -> Unit = {},
    val openSettings: () -> Unit = {},

    /** 换到底部的另一个标签。 */
    val openTab: (Route.Tab) -> Unit = {},

    /** 打开一次抓包的结果。参数是那次会话的编号，和打开时要展开并滚到的应用（包名；null 是全部收着）。 */
    val openSession: (Long, String?) -> Unit = { _, _ -> },

    /** 去挑要抓哪些应用。 */
    val openCapturePicker: () -> Unit = {},
)

/**
 * 进出设置、详情、引导这些页面的动画（docs/DESIGN.md 的"动效"）。
 *
 * - 进入: 新页面从右边整页滑进来；原来的页面向左退四分之一，同时变淡一点。
 * - 返回: 反过来。手势返回时进度跟着手指走，松手才完成。
 * - 只移动和改透明度，不改大小: 页面不用重新排版，每一帧都便宜。
 */
private object PagePush {
    private const val MS = 320
    private const val PARALLAX = 4
    private const val DIMMED = 0.6f
    private val slide = tween<IntOffset>(MS, easing = FastOutSlowInEasing)
    private val fade = tween<Float>(MS, easing = FastOutSlowInEasing)

    val forward: ContentTransform =
        slideInHorizontally(slide) { it } togetherWith
            slideOutHorizontally(slide) { -it / PARALLAX } + fadeOut(fade, targetAlpha = DIMMED)

    val back: ContentTransform =
        slideInHorizontally(slide) { -it / PARALLAX } + fadeIn(fade, initialAlpha = DIMMED) togetherWith
            slideOutHorizontally(slide) { it }
}

/** 标签之间切换用淡入淡出（docs/DESIGN.md）。 */
private val TabTransitions: Map<String, Any> =
    NavDisplay.transitionSpec { fadeIn(tween(TAB_FADE_MS)) togetherWith fadeOut(tween(TAB_FADE_MS)) } +
        NavDisplay.popTransitionSpec { fadeIn(tween(TAB_FADE_MS)) togetherWith fadeOut(tween(TAB_FADE_MS)) } +
        NavDisplay.predictivePopTransitionSpec { fadeIn(tween(TAB_FADE_MS)) togetherWith fadeOut(tween(TAB_FADE_MS)) }

private const val TAB_FADE_MS = 200
private const val TAB_LABEL_MAX_FONT_SCALE = 1.3f

/**
 * @param capturing 现在正在抓包: 抓包标签的图标右上角多一个小点。它不是"有几条未读"，所以没有数字，也不用红色。
 */
@Composable
private fun TabBar(current: Route.Tab, capturing: Boolean, onSelect: (Route.Tab) -> Unit) {
    // 底部导航的文字最多放大到 130%: 四个标签并排，每个的宽度是固定的，再大就会被截断（docs/DESIGN.md）。
    val density = LocalDensity.current
    val capped = remember(density) { Density(density.density, density.fontScale.coerceAtMost(TAB_LABEL_MAX_FONT_SCALE)) }
    CompositionLocalProvider(LocalDensity provides capped) {
        NavigationBar {
            val running = stringResource(R.string.tab_capture_running)
            for (tab in Route.tabs) {
                val marked = capturing && tab == Route.Capture
                NavigationBarItem(
                    selected = tab == current,
                    onClick = { onSelect(tab) },
                    modifier = Modifier
                        .testTag(TestTags.TAB_PREFIX + tab.encode())
                        // 小点只是画出来的，读屏时在标签的名字后面念"正在抓包"。
                        .then(if (marked) Modifier.semantics { stateDescription = running } else Modifier),
                    // 文字已经说明了这个标签是什么，图标不用再读一遍。
                    icon = {
                        if (marked) {
                            BadgedBox(
                                badge = {
                                    Badge(containerColor = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag(TestTags.TAB_CAPTURE_DOT))
                                },
                            ) {
                                Icon(tab.icon, contentDescription = null)
                            }
                        } else {
                            Icon(tab.icon, contentDescription = null)
                        }
                    },
                    label = { Text(stringResource(tab.label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
}

private val Route.Tab.icon: ImageVector
    get() = when (this) {
        Route.Overview -> AppIcons.Overview
        Route.Apps -> AppIcons.Apps
        Route.Feed -> AppIcons.Feed
        Route.Capture -> AppIcons.Capture
    }

private val Route.Tab.label: Int
    get() = when (this) {
        Route.Overview -> R.string.tab_overview
        Route.Apps -> R.string.tab_apps
        Route.Feed -> R.string.tab_feed
        Route.Capture -> R.string.tab_capture
    }
