package io.github.handsomevictor.accessmonitor.data.refresh

import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpEventSource
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.data.db.AppEntity
import io.github.handsomevictor.accessmonitor.data.db.NetDailyEntity
import io.github.handsomevictor.accessmonitor.data.db.OpEventEntity
import io.github.handsomevictor.accessmonitor.data.db.OpLastEntity
import io.github.handsomevictor.accessmonitor.data.db.PermissionStateEntity
import io.github.handsomevictor.accessmonitor.data.db.UsageDailyEntity

/**
 * 数据库的行和 `:core` 的模型互相转换。纯函数。
 *
 * 枚举在数据库里存的是名字。读到不认识的名字时（比如数据库是更新的版本写的）不报错，换成"其他 / 未知"。
 */
internal object Rows {

    fun signers(text: String): Set<String> = if (text.isEmpty()) emptySet() else text.split(',').toSet()

    fun signersText(signers: Set<String>): String = signers.sorted().joinToString(",")

    fun record(row: AppEntity): AppRecord = AppRecord(
        packageName = row.packageName,
        uid = row.uid,
        label = row.label,
        versionCode = row.versionCode,
        versionName = row.versionName,
        isSystem = row.isSystem,
        hasLauncher = row.hasLauncher,
        installer = row.installer,
        signingSha256 = signers(row.signingSha256),
        targetSdk = row.targetSdk,
        firstInstall = row.firstInstall,
        lastUpdate = row.lastUpdate,
        sharedUserId = row.sharedUserId,
        persistent = row.persistent,
    )

    fun app(record: AppRecord, firstSeen: Long): AppEntity = AppEntity(
        packageName = record.packageName,
        uid = record.uid,
        label = record.label,
        versionCode = record.versionCode,
        versionName = record.versionName,
        isSystem = record.isSystem,
        hasLauncher = record.hasLauncher,
        installer = record.installer,
        signingSha256 = signersText(record.signingSha256),
        targetSdk = record.targetSdk,
        firstInstall = record.firstInstall,
        lastUpdate = record.lastUpdate,
        sharedUserId = record.sharedUserId,
        persistent = record.persistent,
        firstSeen = firstSeen,
        removedAt = null,
    )

    fun permission(row: PermissionStateEntity): PermissionState =
        PermissionState(row.granted, Protection.entries.firstOrNull { it.name == row.protection } ?: Protection.OTHER)

    fun permission(packageName: String, permission: String, state: PermissionState): PermissionStateEntity =
        PermissionStateEntity(packageName, permission, state.granted, state.protection.name)

    fun specialType(name: String): SpecialAccessType? = SpecialAccessType.entries.firstOrNull { it.name == name }

    fun opAccess(row: OpLastEntity): OpAccess = OpAccess(
        mode = OpMode.entries.firstOrNull { it.name == row.mode } ?: OpMode.UNKNOWN,
        lastAccessForeground = row.lastAccessFg,
        lastAccessBackground = row.lastAccessBg,
        lastReject = row.lastReject,
        lastDurationMs = row.lastDurationMs,
        running = row.running,
    )

    fun opLast(packageName: String, op: String, access: OpAccess): OpLastEntity = OpLastEntity(
        packageName = packageName,
        op = op,
        mode = access.mode.name,
        lastAccessFg = access.lastAccessForeground,
        lastAccessBg = access.lastAccessBackground,
        lastReject = access.lastReject,
        lastDurationMs = access.lastDurationMs,
        running = access.running,
    )

    fun opEvent(row: OpEventEntity): OpEvent = OpEvent(
        packageName = row.packageName,
        op = row.op,
        time = row.time,
        background = row.background,
        source = OpEventSource.entries.firstOrNull { it.name == row.source } ?: OpEventSource.SNAPSHOT,
        durationMs = row.durationMs,
    )

    fun opEvent(event: OpEvent): OpEventEntity = OpEventEntity(
        packageName = event.packageName,
        op = event.op,
        time = event.time,
        durationMs = event.durationMs,
        background = event.background,
        source = event.source.name,
    )

    /** 一行是一个 UID 一天（UTC）一种网络的流量。不认识的网络类型返回 null。 */
    fun net(row: NetDailyEntity): NetUsage? {
        val network = NetworkType.entries.firstOrNull { it.name == row.network } ?: return null
        return NetUsage(row.uid, row.day, row.day + TimeBuckets.DAY, network, row.rxFg, row.txFg, row.rxBg, row.txBg)
    }

    fun usage(row: UsageDailyEntity): UsageDay =
        UsageDay(row.packageName, row.startTime, row.endTime, row.foregroundMs, row.fgServiceMs, row.lastUsed)

    fun usage(day: UsageDay): UsageDailyEntity =
        UsageDailyEntity(day.packageName, day.startTime, day.endTime, day.foregroundMs, day.foregroundServiceMs, day.lastUsed)
}

/**
 * 使用情况的记录从什么时候起是连续的。纯函数。
 *
 * 系统按天给使用情况。本 App 如果有一阵子没刷新（比如被强行停止了几周），系统那边更早的天已经被清掉，
 * 存档里就会缺一段。缺的那一段里 App 有没有被打开过我们不知道，所以"已知"只能从缺口之后算起。
 */
internal object UsageCoverage {

    /** 相邻两段记录的起点最多差这么久，还算连续。一天加上夏令时和系统换天的出入。 */
    const val MAX_GAP: Long = 26 * TimeBuckets.HOUR

    /**
     * [starts]: 存档里每一段记录的开始时间。返回最近这一段连续记录的开头。
     * 没有记录，或者最近的一段离 [now] 也超过 [MAX_GAP] 时返回 null（不知道）。
     */
    fun knownSince(starts: Collection<Long>, now: Long): Long? {
        val sorted = starts.filter { it <= now }.distinct().sortedDescending()
        var since = sorted.firstOrNull() ?: return null
        if (now - since > MAX_GAP) return null
        for (start in sorted) {
            if (since - start > MAX_GAP) break
            since = start
        }
        return since
    }
}
