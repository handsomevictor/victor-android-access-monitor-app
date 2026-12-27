package io.github.handsomevictor.accessmonitor.ui

/**
 * 给界面元素起的固定名字，不随语言变。
 *
 * 性能基准（`:benchmark`）从 App 外面操作界面，只能靠这些名字找到要点、要滑的地方。
 * 改名要同时改 `benchmark/.../Journeys.kt`（两边不能共用代码: 基准是另一个 App）。
 */
object TestTags {
    /** 底部的标签。后面接页面的名字，比如 `tab_apps`。 */
    const val TAB_PREFIX: String = "tab_"
    const val APPS_LIST: String = "apps_list"

    /** 应用列表里的每一行都叫这个名字。 */
    const val APP_ROW: String = "app_row"
    const val FEED_LIST: String = "feed_list"

    /** 动态页里的每一条变化都叫这个名字。 */
    const val FEED_ROW: String = "feed_row"
    const val OVERVIEW_LIST: String = "overview_list"

    /** 总览页"需要关注"里的每一条提示。 */
    const val OVERVIEW_ALERT: String = "overview_alert"

    /** 总览页"敏感访问"里的每一类数据。 */
    const val OVERVIEW_ACCESS: String = "overview_access"

    /** 总览页"后台流量"里的每一行。 */
    const val OVERVIEW_TRAFFIC: String = "overview_traffic"
    const val DETAIL_LIST: String = "detail_list"
    const val DETAIL_SUMMARY: String = "detail_summary"
    const val ONBOARDING: String = "onboarding"
    const val ONBOARDING_DIVIDER: String = "onboarding_divider"

    /** 更新页上"现在进行到哪了"的那一块。 */
    const val UPDATE_STATUS: String = "update_status"
}
