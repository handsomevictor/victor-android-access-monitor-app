package io.github.handsomevictor.accessmonitor.ui.nav

import androidx.compose.runtime.Immutable

/**
 * App 里能去的每一个页面。
 *
 * 带参数的页面把参数放在自己身上（[AppDetail] 带包名），所以"现在在哪"只靠一个列表就能说清楚。
 */
@Immutable
sealed interface Route {

    /** 底部导航的四个标签。 */
    sealed interface Tab : Route

    data object Overview : Tab

    data object Apps : Tab

    /** 动态: 按时间排列的变化记录。 */
    data object Feed : Tab

    data object Capture : Tab

    data object Settings : Route

    data object Diagnostics : Route

    /** 信任列表（从设置页进）。 */
    data object TrustList : Route

    /** 关于（从设置页进）。 */
    data object About : Route

    /** "它是怎么工作的"说明页（从设置页进，或者从关于页进）。 */
    data object HowItWorks : Route

    /** 更新（从设置页进，或者从总览上"有新版本"的横幅进）。只有正式版有。 */
    data object Update : Route

    data class AppDetail(val packageName: String) : Route

    /**
     * 一次抓包的结果（从抓包页的"以前的抓包"进，或者从详情页的"连接记录"进）。[id] 是那次会话的编号。
     *
     * @param focusApp 打开时把这个应用（包名）展开并滚到它那里。从详情页进来时是那个应用；从抓包页进来时是 null，全部收着。
     */
    data class CaptureSession(val id: Long, val focusApp: String? = null) : Route

    /** 挑要抓哪些应用（从抓包页进）。 */
    data object CapturePicker : Route

    /** 引导。[start] 是打开时停在第几步（从 0 数）: 第一次打开是 0，从横幅和设置页进来是缺授权的那一步。 */
    data class Onboarding(val start: Int = 0) : Route

    /** 存进系统的"界面状态"里的写法。App 被系统回收再回来时靠它回到原来的页面。 */
    fun encode(): String = when (this) {
        Overview -> "overview"
        Apps -> "apps"
        Feed -> "feed"
        Capture -> "capture"
        Settings -> "settings"
        Diagnostics -> "diagnostics"
        TrustList -> "trust"
        About -> "about"
        HowItWorks -> "how-it-works"
        Update -> "update"
        CapturePicker -> "capture-apps"
        is AppDetail -> APP_PREFIX + packageName
        is CaptureSession -> SESSION_PREFIX + id + focusApp?.let { FOCUS_SEPARATOR + it }.orEmpty()
        is Onboarding -> ONBOARDING_PREFIX + start
    }

    companion object {
        /**
         * 底部导航里从左到右的顺序。
         *
         * 用到时才建（lazy），不能直接写成 `listOf(...)`: 如果程序最先碰到的是 `Route.Overview`，
         * 这个列表会在 `Overview` 自己还没建好时就被初始化，里面装进去的是 null。AppShellTest 守着这件事。
         */
        val tabs: List<Tab> by lazy { listOf(Overview, Apps, Feed, Capture) }

        private const val APP_PREFIX = "app:"
        private const val SESSION_PREFIX = "session:"
        private const val ONBOARDING_PREFIX = "onboarding:"

        /** 会话编号和要展开的应用之间的分隔。包名里不会有冒号。 */
        private const val FOCUS_SEPARATOR = ":"

        /** 读不懂的返回 null（比如升级后某个页面没了）。 */
        fun decode(text: String): Route? = when {
            text == "overview" -> Overview
            text == "apps" -> Apps
            text == "feed" -> Feed
            text == "capture" -> Capture
            text == "settings" -> Settings
            text == "diagnostics" -> Diagnostics
            text == "trust" -> TrustList
            text == "about" -> About
            text == "how-it-works" -> HowItWorks
            text == "update" -> Update
            text == "capture-apps" -> CapturePicker
            text.startsWith(APP_PREFIX) && text.length > APP_PREFIX.length -> AppDetail(text.removePrefix(APP_PREFIX))
            text.startsWith(SESSION_PREFIX) -> session(text.removePrefix(SESSION_PREFIX))
            text.startsWith(ONBOARDING_PREFIX) -> text.removePrefix(ONBOARDING_PREFIX).toIntOrNull()?.takeIf { it >= 0 }?.let(::Onboarding)
            else -> null
        }

        /** "7"，或者"7:com.example.app"。分隔后面是空的读不懂。 */
        private fun session(text: String): CaptureSession? {
            val id = text.substringBefore(FOCUS_SEPARATOR).toLongOrNull() ?: return null
            if (FOCUS_SEPARATOR !in text) return CaptureSession(id)
            return text.substringAfter(FOCUS_SEPARATOR).takeIf { it.isNotEmpty() }?.let { CaptureSession(id, it) }
        }
    }
}
