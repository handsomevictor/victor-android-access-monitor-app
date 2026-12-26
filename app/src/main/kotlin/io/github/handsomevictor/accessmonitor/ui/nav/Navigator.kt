package io.github.handsomevictor.accessmonitor.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot

/**
 * "现在在哪个页面、按返回会去哪"。就是一个列表，最后一个是正在显示的页面。
 *
 * 规则:
 * - 列表的第一个永远是总览。
 * - 选别的标签时，列表变成 [总览, 那个标签]。所以在别的标签上按返回会先回到总览，在总览上按返回才退出 App。
 *   这样系统的返回手势（含预测性返回的动画）不需要任何特殊处理。
 * - 设置、详情这些页面接在后面，按返回一层一层退。
 */
@Stable
class Navigator(initial: List<Route> = listOf(Route.Overview)) {

    private val stack = mutableStateListOf<Route>().apply { addAll(normalized(initial)) }

    /** 交给导航组件显示。只读；要改用下面的函数。 */
    val backStack: List<Route> get() = stack

    val current: Route get() = stack.last()

    /** 底部导航里该亮的那一个。 */
    val currentTab: Route.Tab get() = stack.last { it is Route.Tab } as Route.Tab

    /** 底部导航只在四个标签页上显示，进了设置或详情就收起。 */
    val showsTabs: Boolean get() = current is Route.Tab

    fun selectTab(tab: Route.Tab) {
        replaceWith(if (tab == Route.Overview) listOf(Route.Overview) else listOf(Route.Overview, tab))
    }

    /** 打开一个非标签页。已经在这个页面上就不重复打开（防连点）。 */
    fun open(route: Route) {
        require(route !is Route.Tab) { "标签页用 selectTab" }
        if (current != route) stack.add(route)
    }

    /** 返回 false 表示已经在总览，没有可退的了。 */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    private fun replaceWith(target: List<Route>) {
        if (stack == target) return
        // 一次改完: 界面不会看到"清空了还没填上"的中间状态。
        Snapshot.withMutableSnapshot {
            stack.clear()
            stack.addAll(target)
        }
    }

    companion object {
        /** 保证第一个是总览。存下来的状态读回来时可能少了读不懂的页面。 */
        internal fun normalized(routes: List<Route>): List<Route> =
            if (routes.firstOrNull() == Route.Overview) routes else listOf(Route.Overview) + routes
    }
}

/** 记住导航状态。旋转屏幕、App 被系统回收再回来，都回到原来的页面。 */
@Composable
fun rememberNavigator(initial: List<Route> = listOf(Route.Overview)): Navigator =
    rememberSaveable(
        saver = listSaver(
            save = { navigator -> navigator.backStack.map(Route::encode) },
            restore = { saved -> Navigator(saved.mapNotNull(Route::decode)) },
        ),
    ) { Navigator(initial) }
