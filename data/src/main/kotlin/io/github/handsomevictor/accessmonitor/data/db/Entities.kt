package io.github.handsomevictor.accessmonitor.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * 数据库的表。字段说明见 docs/ARCHITECTURE.md 的"数据库表"。
 *
 * - 时间都是毫秒时间戳。"没有"用 NULL，不用 0 或 -1。
 * - 枚举存成名字（文本），不存序号: 以后调整枚举的顺序不会弄错旧数据。
 * - 改任何一张表都要升数据库版本、写迁移、导出新的 schema。
 */

/** 一个 App 的当前状态。卸载后记录保留，填 [removedAt]。 */
@Entity(tableName = "app")
data class AppEntity(
    @PrimaryKey val packageName: String,
    val uid: Int,
    val label: String,
    val versionCode: Long,
    val versionName: String?,
    val isSystem: Boolean,
    val hasLauncher: Boolean,
    val installer: String?,
    /** 签名摘要，小写十六进制，排好序后用逗号连起来。空字符串: 从来没读到过。 */
    val signingSha256: String,
    val targetSdk: Int,
    val firstInstall: Long,
    val lastUpdate: Long,
    val sharedUserId: String?,
    val persistent: Boolean,
    /** 本 App 第一次看到它的时间。 */
    val firstSeen: Long,
    /** 发现它被卸载的时间。还装着时是 NULL。 */
    val removedAt: Long?,
)

@Entity(tableName = "permission_state", primaryKeys = ["packageName", "permission"])
data class PermissionStateEntity(
    val packageName: String,
    val permission: String,
    val granted: Boolean,
    /** `Protection` 的名字。 */
    val protection: String,
)

/** 一行表示这个 App 现在持有这项特殊权限。没有行就是没有。 */
@Entity(tableName = "special_access", primaryKeys = ["packageName", "type"])
data class SpecialAccessEntity(
    val packageName: String,
    /** `SpecialAccessType` 的名字。 */
    val type: String,
)

/** 某项权限从什么时候起每次看都是"未授予"。权限被授予时删掉这一行。规则 R19 用。 */
@Entity(tableName = "permission_seen", primaryKeys = ["packageName", "permission"])
data class PermissionSeenEntity(
    val packageName: String,
    val permission: String,
    val deniedSince: Long,
)

/** 一个敏感操作的最近访问情况（当前值）。 */
@Entity(tableName = "op_last", primaryKeys = ["packageName", "op"])
data class OpLastEntity(
    val packageName: String,
    val op: String,
    /** `OpMode` 的名字。 */
    val mode: String,
    val lastAccessFg: Long?,
    val lastAccessBg: Long?,
    val lastReject: Long?,
    val lastDurationMs: Long?,
    val running: Boolean,
)

/** 访问时间线上的一个点。 */
@Entity(
    tableName = "op_event",
    indices = [
        Index(value = ["packageName", "op", "time", "background"], unique = true),
        Index(value = ["time"]),
    ],
)
data class OpEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val op: String,
    val time: Long,
    val durationMs: Long?,
    val background: Boolean,
    /** `OpEventSource` 的名字。 */
    val source: String,
)

/** 一个 UID 一天的流量（长期存档）。[day] 是这一天开始的时间。 */
@Entity(tableName = "net_daily", primaryKeys = ["uid", "day", "network"], indices = [Index(value = ["day"])])
data class NetDailyEntity(
    val uid: Int,
    val day: Long,
    /** `NetworkType` 的名字。 */
    val network: String,
    val rxFg: Long,
    val txFg: Long,
    val rxBg: Long,
    val txBg: Long,
)

/** 一个 App 一天的使用情况。[startTime] 和 [endTime] 是系统划分的这一天的起止时间。 */
@Entity(tableName = "usage_daily", primaryKeys = ["packageName", "startTime"], indices = [Index(value = ["startTime"])])
data class UsageDailyEntity(
    val packageName: String,
    val startTime: Long,
    val endTime: Long,
    val foregroundMs: Long,
    val fgServiceMs: Long,
    val lastUsed: Long?,
)

/** 一次刷新（快照）。 */
@Entity(tableName = "snapshot", indices = [Index(value = ["time"])])
data class SnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val time: Long,
    /** `open`、`manual` 或 `scheduled`。 */
    val trigger: String,
)

/** 一条变化记录（动态页的数据）。 */
@Entity(
    tableName = "change_event",
    indices = [Index(value = ["packageName", "time"]), Index(value = ["time"]), Index(value = ["snapshotId"])],
)
data class ChangeEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val snapshotId: Long,
    val time: Long,
    val packageName: String,
    /** 变化的种类，筛选用。 */
    val type: String,
    /** 变化的全部内容，JSON。 */
    val detailJson: String,
)

/** 当前命中的一条提示。 */
@Entity(tableName = "finding", primaryKeys = ["packageName", "ruleId"])
data class FindingEntity(
    val packageName: String,
    val ruleId: String,
    /** `Severity` 的名字。 */
    val severity: String,
    val evidenceJson: String,
    val firstSeen: Long,
    val lastSeen: Long,
)

/** 用户的信任标记: 这个 App 的这条规则不再提醒。 */
@Entity(tableName = "trust", primaryKeys = ["packageName", "ruleId"])
data class TrustEntity(
    val packageName: String,
    val ruleId: String,
    val createdAt: Long,
)

/**
 * 每个数据源最近一次读取的情况。界面用它显示"哪一步读不到、为什么"。
 *
 * [okSince]: 最近这一段"每次都读到了"是从什么时候开始的。有一次没读到就清成 NULL，下一次读到时重新记。
 */
@Entity(tableName = "read_state")
data class ReadStateEntity(
    /** 数据源的名字，比如 `packages`、`appops`、`special:DEFAULT_SMS`。 */
    @PrimaryKey val source: String,
    val lastAttempt: Long,
    val lastOk: Long?,
    val okSince: Long?,
    /** 最近一次读不到的原因（`Reading.Reason` 的名字）。最近一次读到了时是 NULL。 */
    @ColumnInfo(name = "reason") val reason: String?,
    val detail: String?,
)

/** 一次抓包（会话）。 */
@Entity(tableName = "capture_session", indices = [Index(value = ["startedAt"])])
data class CaptureSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    /** 什么时候结束的。还没结束时是 NULL。 */
    val endedAt: Long?,
    /** 抓哪些 App: `CaptureScope.encode` 的写法（全部是 `*`，选中的是用逗号连起来的包名）。 */
    val scope: String,
)

/**
 * 一次抓包里的一行连接记录: 同一个 App、同一个目的、同一个域名的全部连接合成一行（规则见 `FlowMerge`）。
 * 只有"谁连了哪里、多少字节、什么时候"，没有任何负载内容。
 *
 * [packageName] 和 [host] 是合并条件的一部分，不知道时存空字符串，不存 NULL:
 * 唯一索引里 NULL 和 NULL 不算相等，存 NULL 的话"同一行只有一条"就守不住了。
 */
@Entity(
    tableName = "capture_flow",
    indices = [
        Index(value = ["sessionId", "uid", "packageName", "proto", "dstIp", "dstPort", "host"], unique = true),
        Index(value = ["packageName", "lastSeen"]),
    ],
)
data class CaptureFlowEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    /** 所属 App 的 UID。查不到是 -1。 */
    val uid: Int,
    /** 所属 App 的包名。不知道是空字符串。 */
    val packageName: String,
    /** `FlowProtocol` 的名字。 */
    val proto: String,
    /** 目的地址的文字写法（`IpAddress.toString`，同一个地址只有一种写法）。 */
    val dstIp: String,
    val dstPort: Int,
    /** 域名。只有 IP、不知道域名时是空字符串。 */
    val host: String,
    /** `HostSource` 的名字。没有域名时是 `NONE`。 */
    val hostSource: String,
    val bytesUp: Long,
    val bytesDown: Long,
    val firstSeen: Long,
    val lastSeen: Long,
    /** 一共几条连接。 */
    val count: Long,
)
