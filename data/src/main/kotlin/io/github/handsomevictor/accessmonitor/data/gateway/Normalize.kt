package io.github.handsomevictor.accessmonitor.data.gateway

import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.UsageDay

/*
 * 把系统接口返回的原始数字整理成本 App 的模型。
 *
 * 这些都是纯函数，不碰系统接口，所以能在电脑上直接测。
 * 真实网关只负责"调系统、取出原始数字"，整理都在这里做。
 */

/** 系统记录的一条访问情况，原样的数字。时间和时长是 -1 或 0 时表示"没有记录"。 */
internal data class RawOp(
    val uid: Int,
    val packageName: String,
    val op: String,
    val mode: Int,
    val lastAccessForeground: Long,
    val lastAccessBackground: Long,
    val lastReject: Long,
    val lastDuration: Long,
    val running: Boolean,
)

/** 一段流量的原始数字。[foreground]: 这段流量发生时 App 在前台。 */
internal data class RawNet(val uid: Int, val network: NetworkType, val foreground: Boolean, val rxBytes: Long, val txBytes: Long)

/** 系统给的一个 App 一天的使用情况，原样的数字。 */
internal data class RawUsage(
    val packageName: String,
    val firstTimeStamp: Long,
    val lastTimeStamp: Long,
    val totalTimeInForeground: Long,
    val totalTimeForegroundService: Long,
    val lastTimeUsed: Long,
)

internal object Normalize {

    // AppOpsManager.MODE_* 的值。写在这里是为了让这个文件不依赖 Android。
    private const val MODE_ALLOWED = 0
    private const val MODE_IGNORED = 1
    private const val MODE_ERRORED = 2
    private const val MODE_DEFAULT = 3
    private const val MODE_FOREGROUND = 4

    /** 这个 UID 属于哪个用户空间。 */
    fun userOf(uid: Int): Int = Math.floorDiv(uid, PackageCatalog.PER_USER_RANGE)

    fun mode(mode: Int): OpMode = when (mode) {
        MODE_ALLOWED -> OpMode.ALLOWED
        MODE_IGNORED -> OpMode.IGNORED
        MODE_ERRORED -> OpMode.ERRORED
        MODE_DEFAULT -> OpMode.DEFAULT
        MODE_FOREGROUND -> OpMode.FOREGROUND
        else -> OpMode.UNKNOWN
    }

    /** 时间戳: 系统用 -1 或 0 表示"没有记录"。 */
    fun time(value: Long): Long? = value.takeIf { it > 0 }

    /** 时长: 系统用 -1 表示"没有记录"。0 是真的 0 毫秒。 */
    fun duration(value: Long): Long? = value.takeIf { it >= 0 }

    /**
     * 整理访问记录: 包名 → 操作名 → 最近访问情况。
     *
     * - 只保留 [userId] 这个用户空间的记录（系统会把工作资料、Private Space 的也返回）。
     * - 只保留 [watched] 里的操作。
     * - 同一个 App 的同一个操作出现多次时取第一条。
     */
    fun ops(raw: List<RawOp>, userId: Int, watched: Set<String>): Map<String, Map<String, OpAccess>> {
        val result = LinkedHashMap<String, LinkedHashMap<String, OpAccess>>()
        for (entry in raw) {
            if (entry.uid < 0 || userOf(entry.uid) != userId || entry.op !in watched) continue
            result.getOrPut(entry.packageName) { LinkedHashMap() }.putIfAbsent(
                entry.op,
                OpAccess(
                    mode = mode(entry.mode),
                    lastAccessForeground = time(entry.lastAccessForeground),
                    lastAccessBackground = time(entry.lastAccessBackground),
                    lastReject = time(entry.lastReject),
                    lastDurationMs = duration(entry.lastDuration),
                    running = entry.running,
                ),
            )
        }
        return result
    }

    /**
     * 把一段时间里的流量按（UID、网络类型）合计。
     *
     * 只保留 [userId] 这个用户空间的普通 UID 和系统 UID。系统用负数的 UID 表示"已卸载的 App""热点"这类汇总，这里不要。
     * 相加超出范围时封顶，不会绕成负数。
     */
    fun net(raw: List<RawNet>, userId: Int, startTime: Long, endTime: Long): List<NetUsage> {
        val totals = LinkedHashMap<Pair<Int, NetworkType>, LongArray>()
        for (row in raw) {
            if (row.uid < 0 || userOf(row.uid) != userId) continue
            val sums = totals.getOrPut(row.uid to row.network) { LongArray(4) }
            val offset = if (row.foreground) 0 else 2
            sums[offset] = saturatingAdd(sums[offset], row.rxBytes)
            sums[offset + 1] = saturatingAdd(sums[offset + 1], row.txBytes)
        }
        return totals.map { (key, sums) ->
            NetUsage(
                uid = key.first,
                startTime = startTime,
                endTime = endTime,
                network = key.second,
                rxForeground = sums[0],
                txForeground = sums[1],
                rxBackground = sums[2],
                txBackground = sums[3],
            )
        }.filter { it.total > 0 }
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        val sum = a + b.coerceAtLeast(0)
        return if (sum < 0) Long.MAX_VALUE else sum
    }

    /**
     * 整理使用情况。
     *
     * - 从没打开过的 App，系统给的最后使用时间是 0（1970 年），换成 null。
     * - 起止时间不成立的记录（结束不晚于开始）丢掉。
     * - 系统偶尔给出负的时长，按 0 算。
     */
    fun usage(raw: List<RawUsage>): List<UsageDay> = raw
        .filter { it.lastTimeStamp > it.firstTimeStamp && it.firstTimeStamp > 0 }
        .map {
            UsageDay(
                packageName = it.packageName,
                startTime = it.firstTimeStamp,
                endTime = it.lastTimeStamp,
                foregroundMs = it.totalTimeInForeground.coerceAtLeast(0),
                foregroundServiceMs = it.totalTimeForegroundService.coerceAtLeast(0),
                lastUsed = time(it.lastTimeUsed),
            )
        }

    /**
     * 悬浮窗、所有文件访问这类"用 AppOps 模式表示"的特殊权限，现在算不算开着。
     *
     * 模式是"允许"就是开着。模式是"默认"时系统退回去看权限本身有没有授予（预装的系统 App 常见）。其他都算没开。
     */
    fun modeEnabled(mode: Int, permissionGranted: Boolean): Boolean = when (mode) {
        MODE_ALLOWED -> true
        MODE_DEFAULT -> permissionGranted
        else -> false
    }

    /**
     * 系统对一个意图解析出来的组件，是不是一个真的默认应用。
     *
     * 没有设默认时，系统返回的是它自己的"选择应用"窗口。它不在候选名单里，所以不算。
     * [resolved] 和 [candidates] 都是（包名，类名）。
     */
    fun defaultHandler(resolved: Pair<String, String>?, candidates: List<Pair<String, String>>): Set<String> =
        if (resolved != null && resolved in candidates) setOf(resolved.first) else emptySet()

    /** 系统设置里"已启用的通知读取服务"是用冒号隔开的组件名（`包名/类名`）。取出包名。 */
    fun packagesOfComponents(flattened: String?): Set<String> = flattened.orEmpty()
        .split(':')
        .map { it.substringBefore('/').trim() }
        .filterTo(LinkedHashSet()) { it.isNotEmpty() }
}
