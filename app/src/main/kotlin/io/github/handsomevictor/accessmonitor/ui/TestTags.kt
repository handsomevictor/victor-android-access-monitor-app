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

    /** 总览页"其他（知道就行）"那一行。 */
    const val OVERVIEW_NOTED: String = "overview_noted"

    /** 总览页"敏感访问"里的每一类数据。 */
    const val OVERVIEW_ACCESS: String = "overview_access"

    /** 总览页"需要关注"最下面那一行"这些级别是什么意思"，连同它展开的内容。 */
    const val OVERVIEW_LEVELS: String = "overview_levels"

    /** 总览页"后台流量"里的每一行。 */
    const val OVERVIEW_TRAFFIC: String = "overview_traffic"
    const val DETAIL_LIST: String = "detail_list"
    const val DETAIL_SUMMARY: String = "detail_summary"

    /** 说明页最下面"名词解释"那一行，连同它展开的内容。 */
    const val HOW_TERMS: String = "how_terms"

    /** 详情页权限分区里"这些状态是什么意思"那一行，连同它展开的内容。 */
    const val DETAIL_STATUSES: String = "detail_statuses"
    const val ONBOARDING: String = "onboarding"
    const val ONBOARDING_DIVIDER: String = "onboarding_divider"

    /** 更新页上"现在进行到哪了"的那一块。 */
    const val UPDATE_STATUS: String = "update_status"

    /** 页面顶上的标题栏。列表是铺到它下面的: 测试里要知道它的下沿在哪，才知道列表里的哪一项被它盖着。 */
    const val TOP_BAR: String = "top_bar"

    /** 详情页上放访问时间线、流量合计、每天的流量、使用时长的四张卡片，和连接记录的那句说明。 */
    const val DETAIL_TIMELINE: String = "detail_timeline"
    const val DETAIL_TRAFFIC_SUMMARY: String = "detail_traffic_summary"
    const val DETAIL_TRAFFIC: String = "detail_traffic"
    const val DETAIL_USAGE: String = "detail_usage"
    const val DETAIL_CONNECTIONS: String = "detail_connections"
    /** 详情页"连接记录"里的每一行，和"查看全部"那个按钮。 */
    const val DETAIL_CONNECTION: String = "detail_connection"
    const val DETAIL_CONNECTIONS_MORE: String = "detail_connections_more"
    /** 抓包页的列表，和"以前的抓包"里的每一行。 */
    const val CAPTURE_LIST: String = "capture_list"
    const val CAPTURE_SESSION: String = "capture_session"
    /**
     * 抓包页上开始和停止用到的东西: 开始按钮、停止按钮、时长的每个选项（后面接分钟数，比如 `capture_duration_30`）、
     * 范围的两个选项、去挑应用的那一行、"没能开始"的说明、"上一次是怎么结束的"的说明和它里面的"查看这次的结果"、
     * 系统询问之前的说明、正在抓的那一块、"查看目前记到的连接"、关于通知的说明、"抓包要知道的几件事"。
     */
    const val CAPTURE_START: String = "capture_start"
    const val CAPTURE_STOP: String = "capture_stop"
    const val CAPTURE_DURATION: String = "capture_duration_"
    const val CAPTURE_SCOPE_ALL: String = "capture_scope_all"
    const val CAPTURE_SCOPE_SELECTED: String = "capture_scope_selected"
    const val CAPTURE_SCOPE_EXCEPT: String = "capture_scope_except"
    const val CAPTURE_PICK: String = "capture_pick"
    const val CAPTURE_PROBLEM: String = "capture_problem"
    const val CAPTURE_OPEN_APP_INFO: String = "capture_open_app_info"
    const val CAPTURE_AFTER: String = "capture_after"
    const val CAPTURE_ENDED: String = "capture_ended"
    const val CAPTURE_VIEW_RESULT: String = "capture_view_result"
    const val CAPTURE_CONSENT: String = "capture_consent"
    const val CAPTURE_RUNNING: String = "capture_running"
    const val CAPTURE_VIEW_LIVE: String = "capture_view_live"

    /** "上次更新 12:01:05"那一行字，和它旁边的刷新按钮。抓包页和结果页都有。 */
    const val CAPTURE_UPDATED: String = "capture_updated"
    const val CAPTURE_REFRESH: String = "capture_refresh"
    const val CAPTURE_NOTIFY: String = "capture_notify"
    const val CAPTURE_LIMITS: String = "capture_limits"
    /** 挑应用的页面: 列表、搜索框、每个应用的那一行、"全部取消"、"完成"。 */
    const val PICKER_LIST: String = "picker_list"
    const val PICKER_SEARCH: String = "picker_search"
    const val PICKER_APP: String = "picker_app"
    const val PICKER_CLEAR: String = "picker_clear"
    const val PICKER_DONE: String = "picker_done"
    /** 底部导航里抓包标签上的小点（正在抓包时才有）。 */
    const val TAB_CAPTURE_DOT: String = "tab_capture_dot"
    /** 抓包结果页: 列表、顶上的概况、每个应用的那一行、应用下面的每个域名或地址、展开后的每个具体地址、删除按钮。 */
    const val SESSION_LIST: String = "session_list"
    const val SESSION_OVERVIEW: String = "session_overview"
    const val SESSION_APP: String = "session_app"
    const val SESSION_LINE: String = "session_line"
    const val SESSION_ENDPOINT: String = "session_endpoint"
    const val SESSION_DELETE: String = "session_delete"

    /** 结果页: 选排序的按钮，和点开以后的每一个选项（后面接排法的名字）。 */
    const val SESSION_SORT: String = "session_sort"
    const val SESSION_SORT_OPTION: String = "session_sort_"

    /** 结果页: 浏览器那一组展开以后的说明。 */
    const val SESSION_BROWSER_NOTE: String = "session_browser_note"
    /** 抓包结果页的概况里"开得比保留期还久"的那一句说明（只有这种抓包才有）。 */
    const val SESSION_RETENTION_NOTE: String = "session_retention_note"
    /** 抓包结果页上"几个应用共用一个身份"那一组展开以后的说明。 */
    const val SESSION_SHARED_NOTE: String = "session_shared_note"
    /** 详情页"连接记录"还是空的时候，去抓包页的按钮。 */
    const val DETAIL_CONNECTIONS_GO: String = "detail_connections_go"

    /** 选时间范围的按钮: [section] 是它管的那张卡片的名字，[range] 是范围的名字，比如 `detail_timeline:range_WEEK`。 */
    fun rangeChip(section: String, range: String): String = "$section:range_$range"

    /** 选流量怎么分的按钮。后面接分法的名字，比如 `split_NETWORK`。 */
    const val SPLIT_CHIP: String = "split_"

    /** 三种图各自最外面的一层。 */
    const val CHART_TIMELINE: String = "chart_timeline"
    const val CHART_BARS: String = "chart_bars"
    const val CHART_MINI: String = "chart_mini"

    /** 图里画数据的那一块: 手势落在它上面，读屏时念整张图的摘要。 */
    const val CHART_CANVAS: String = "chart_canvas"

    /** 时间线上的每一个标记、柱状图里的每一天、比例条里的每一段。 */
    const val CHART_MARK: String = "chart_mark"
    const val CHART_BAR: String = "chart_bar"
    const val CHART_SEGMENT: String = "chart_segment"

    /** 图例里的一项。后面接系列的编号，比如 `chart_legend_0`。 */
    const val CHART_LEGEND_ITEM: String = "chart_legend_"

    /** 点了以后显示数值和时间的那一行。 */
    const val CHART_READOUT: String = "chart_readout"

    /** 现在看的是哪一段时间。 */
    const val CHART_CAPTION: String = "chart_caption"
    const val CHART_ZOOM_IN: String = "chart_zoom_in"
    const val CHART_ZOOM_OUT: String = "chart_zoom_out"
    const val CHART_RESET: String = "chart_reset"
}
