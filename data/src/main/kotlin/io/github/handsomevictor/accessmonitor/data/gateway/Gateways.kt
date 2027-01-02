package io.github.handsomevictor.accessmonitor.data.gateway

import io.github.handsomevictor.accessmonitor.core.capture.WebLinkHandlers
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay

/*
 * 网关: 系统接口的封装。数据层只通过这些接口读系统，测试里换成假实现。
 *
 * 所有网关共同遵守:
 * - 只读。不调用任何会改变其他 App 或系统状态的接口。
 * - 会做 Binder 调用，只能在后台线程调。
 * - 读不到时返回 [Reading.Unavailable] 并带原因，不抛异常，也不用空的结果代替。
 * - 只返回当前用户空间的数据。
 * - 系统用来表示"没有记录"的特殊值（-1、0）在这里换成 null，不往外传。
 */

/** S1 的补充: 一个 App 声明的服务和开机自启接收器。只在打开详情页时按单个 App 读。 */
fun interface ComponentGateway {

    /** [packageName] 声明的组件。App 已经不在了、或者系统不让读时返回读不到和原因。 */
    fun components(packageName: String): Reading<AppComponents>
}

/** 谁能打开任意网页链接。只在打开一次抓包的结果时读，用来认出哪些应用是浏览器（规则见 `WebBrowsers`）。 */
fun interface WebLinkGateway {

    /** 能打开任意 `http` 链接的、能打开任意 `https` 链接的应用，各一份。只声明了自己那几个网站的应用不在里面。 */
    fun handlers(): Reading<WebLinkHandlers>
}

/** S1: 已装的 App、版本、签名、权限的申请和授予。 */
interface PackageGateway {

    /**
     * 当前用户空间里全部已装的 App。
     *
     * 返回的 [AppState.specialAccess] 是空的，特殊权限由 [SpecialAccessGateway] 读。
     * 某个 App 的签名没读到时，它的签名集合是空的；调用方要沿用上一次的值，不能把空的存下来。
     * 签名摘要只有一种写法: 小写十六进制，没有冒号和空格。
     *
     * [known]: 上一次读到的记录，键是包名。读名称和安装来源比较慢，
     * 一个 App 的版本号和更新时间都没变时，这两项直接沿用 [known] 里的，不再问系统。
     */
    fun installedApps(known: Map<String, AppRecord> = emptyMap()): Reading<List<AppState>>
}

/** S2: 特殊权限和默认应用。 */
interface SpecialAccessGateway {

    /**
     * 每种特殊权限各读各的，一种读不到不影响其他的。
     *
     * 返回值里每一种 [SpecialAccessType] 都有一项，值是持有它的包名。
     *
     * [apps]: 刚从 [PackageGateway] 读到的 App。悬浮窗、所有文件访问这几种要逐个 App 问系统，
     * 只问申请了对应权限的 App，所以需要这份列表。
     */
    fun read(apps: List<AppState>): Map<SpecialAccessType, Reading<Set<String>>>
}

/** S3: 敏感操作的最近访问情况（方案 A）。 */
interface AppOpsGateway {

    /**
     * 包名 → 操作名 → 最近访问情况。只含 `OpCatalog` 关心的操作。
     *
     * 没有 `GET_APP_OPS_STATS` 授权时返回 [Reading.Reason.NOT_GRANTED]:
     * 这时系统不报错，只悄悄返回本 App 自己的记录，不能当成"别的 App 没有访问"。
     */
    fun read(): Reading<Map<String, Map<String, OpAccess>>>
}

/** S5: 每个 UID 的流量。 */
interface NetStatsGateway {

    /**
     * [startTime, endTime) 这段时间里每个 UID 的流量合计: 每个（UID、网络类型）一条，起止时间就是问的这一段。
     * 要按天的数字，就一天问一次。
     */
    fun query(startTime: Long, endTime: Long): Reading<List<NetUsage>>
}

/** S6: 每个 App 按天的使用情况。 */
interface UsageGateway {

    /** [startTime, endTime) 这段时间里每个 App 每天的使用情况。从没打开过的 App，最后使用时间是 null。 */
    fun daily(startTime: Long, endTime: Long): Reading<List<UsageDay>>
}

/** 本 App 自己的各项授权当前是否有效。 */
data class Grants(
    /** `GET_APP_OPS_STATS`（用 ADB 授予一次）。访问记录要用。 */
    val appOpsStats: Boolean,

    /** "使用情况访问"（用户在系统设置里打开）。流量和使用情况要用。看的是 AppOps 模式，不是 `checkSelfPermission`。 */
    val usageAccess: Boolean,

    /** 发通知的权限。 */
    val notifications: Boolean,
)

interface GrantGateway {
    fun current(): Grants
}
