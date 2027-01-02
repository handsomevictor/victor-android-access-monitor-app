package io.github.handsomevictor.accessmonitor.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * 数据库的读写接口。
 *
 * - 普通函数是阻塞的，只能在后台线程调（Room 会拦住主线程上的调用）。
 * - 返回 Flow 的函数给界面用: 表一变，新的结果自动发出来。
 * - 一次传进来的列表可能很长，所以这里不用 "IN (很长的列表)" 这种写法。
 */

/** 查询结果: 一个 App 已授予的一项权限。 */
data class GrantedPermissionRow(val packageName: String, val permission: String)

/** 查询结果: 一个 UID 的流量合计。 */
data class UidBytesRow(val uid: Int, val bytes: Long)

/** 查询结果: 一个 UID 的后台流量和全部流量的合计。 */
data class UidTrafficRow(val uid: Int, val background: Long, val total: Long)

/** App 的当前状态: 基本信息、权限、特殊权限，以及各数据源的读取情况。 */
@Dao
interface StateDao {

    @Query("SELECT * FROM app ORDER BY packageName")
    fun apps(): List<AppEntity>

    @Query("SELECT * FROM app ORDER BY packageName")
    fun observeApps(): Flow<List<AppEntity>>

    @Query("SELECT * FROM app WHERE packageName = :packageName")
    fun app(packageName: String): AppEntity?

    @Query("SELECT * FROM app WHERE packageName = :packageName")
    fun observeApp(packageName: String): Flow<AppEntity?>

    @Upsert
    fun upsertApps(apps: List<AppEntity>)

    /** 标记成已卸载。已经标记过的不改（保留最早发现的时间）。返回改了几行。 */
    @Query("UPDATE app SET removedAt = :time WHERE packageName = :packageName AND removedAt IS NULL")
    fun markRemoved(packageName: String, time: Long): Int

    /** 保留期清理: 卸载时间早于 [cutoff] 的 App，连基本信息也删掉。 */
    @Query("DELETE FROM app WHERE removedAt IS NOT NULL AND removedAt < :cutoff")
    fun deleteAppsRemovedBefore(cutoff: Long): Int

    @Query("SELECT * FROM permission_state ORDER BY packageName, permission")
    fun permissions(): List<PermissionStateEntity>

    @Query("SELECT * FROM permission_state WHERE packageName = :packageName ORDER BY permission")
    fun permissionsOf(packageName: String): List<PermissionStateEntity>

    @Query("SELECT * FROM permission_state WHERE packageName = :packageName ORDER BY permission")
    fun observePermissionsOf(packageName: String): Flow<List<PermissionStateEntity>>

    /**
     * 全部 App 已授予的权限里，名字在 [names] 里的那些。应用列表用: 只查它关心的权限，不把几万行都读出来。
     * [names] 是固定的一张短表（几十个权限名），不是随数据变长的列表。
     */
    @Query("SELECT packageName, permission FROM permission_state WHERE granted = 1 AND permission IN (:names) ORDER BY packageName, permission")
    fun observeGranted(names: List<String>): Flow<List<GrantedPermissionRow>>

    @Upsert
    fun upsertPermissions(permissions: List<PermissionStateEntity>)

    @Query("DELETE FROM permission_state WHERE packageName = :packageName AND permission = :permission")
    fun deletePermission(packageName: String, permission: String): Int

    /** App 被卸载时，清掉它的全部权限状态。 */
    @Query("DELETE FROM permission_state WHERE packageName = :packageName")
    fun deletePermissionsOf(packageName: String): Int

    @Query("SELECT * FROM special_access ORDER BY packageName, type")
    fun specialAccess(): List<SpecialAccessEntity>

    @Query("DELETE FROM special_access WHERE packageName = :packageName")
    fun deleteSpecialAccessOf(packageName: String): Int

    @Query("SELECT * FROM special_access ORDER BY packageName, type")
    fun observeSpecialAccess(): Flow<List<SpecialAccessEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertSpecialAccess(rows: List<SpecialAccessEntity>)

    @Query("DELETE FROM special_access WHERE packageName = :packageName AND type = :type")
    fun deleteSpecialAccess(packageName: String, type: String): Int

    @Query("SELECT * FROM permission_seen ORDER BY packageName, permission")
    fun permissionSeen(): List<PermissionSeenEntity>

    @Query("SELECT * FROM permission_seen WHERE packageName = :packageName ORDER BY permission")
    fun observePermissionSeenOf(packageName: String): Flow<List<PermissionSeenEntity>>

    /** 已经有记录的不改: 要保留最早看到"未授予"的时间。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertPermissionSeen(rows: List<PermissionSeenEntity>)

    @Query("DELETE FROM permission_seen WHERE packageName = :packageName AND permission = :permission")
    fun deletePermissionSeen(packageName: String, permission: String): Int

    @Query("DELETE FROM permission_seen WHERE packageName = :packageName")
    fun deletePermissionSeenOf(packageName: String): Int

    @Query("SELECT * FROM read_state ORDER BY source")
    fun readStates(): List<ReadStateEntity>

    @Query("SELECT * FROM read_state ORDER BY source")
    fun observeReadStates(): Flow<List<ReadStateEntity>>

    @Upsert
    fun upsertReadStates(states: List<ReadStateEntity>)
}

/** 敏感操作的最近访问情况和时间线。 */
@Dao
interface OpsDao {

    @Query("SELECT * FROM op_last ORDER BY packageName, op")
    fun opLast(): List<OpLastEntity>

    @Query("SELECT * FROM op_last ORDER BY packageName, op")
    fun observeOpLast(): Flow<List<OpLastEntity>>

    @Query("SELECT * FROM op_last WHERE packageName = :packageName ORDER BY op")
    fun observeOpLastOf(packageName: String): Flow<List<OpLastEntity>>

    @Upsert
    fun upsertOpLast(rows: List<OpLastEntity>)

    /** App 被卸载时，清掉它的"最近访问情况"。时间线（op_event）是历史，不清。 */
    @Query("DELETE FROM op_last WHERE packageName = :packageName")
    fun deleteOpLastOf(packageName: String): Int

    /** 同一个 App、同一个操作、同一时刻、同样前后台的点只存一次。返回每一行的编号，没存进去的是 -1。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertEvents(events: List<OpEventEntity>): List<Long>

    @Query("SELECT * FROM op_event WHERE time >= :since ORDER BY time, id")
    fun eventsSince(since: Long): List<OpEventEntity>

    @Query("SELECT * FROM op_event WHERE packageName = :packageName AND time >= :since ORDER BY time DESC, id DESC")
    fun observeEventsOf(packageName: String, since: Long): Flow<List<OpEventEntity>>

    /** 这个 App 以前在后台访问过哪些操作（不限时间）。"首次后台访问"要用。 */
    @Query("SELECT DISTINCT op FROM op_event WHERE packageName = :packageName AND background = 1 ORDER BY op")
    fun backgroundOpsOf(packageName: String): List<String>

    @Query("DELETE FROM op_event WHERE time < :cutoff")
    fun deleteEventsBefore(cutoff: Long): Int
}

/** 流量和使用情况的按天存档。 */
@Dao
interface UsageDao {

    @Upsert
    fun upsertNet(rows: List<NetDailyEntity>)

    @Query("SELECT * FROM net_daily WHERE day >= :since ORDER BY day, uid, network")
    fun netSince(since: Long): List<NetDailyEntity>

    @Query("SELECT * FROM net_daily WHERE uid = :uid AND day >= :since ORDER BY day, network")
    fun observeNetOf(uid: Int, since: Long): Flow<List<NetDailyEntity>>

    /** 每个 UID 从 [since] 那天起的后台流量合计（收加发）。 */
    @Query("SELECT uid, SUM(rxBg + txBg) AS bytes FROM net_daily WHERE day >= :since GROUP BY uid ORDER BY uid")
    fun observeBackgroundBytes(since: Long): Flow<List<UidBytesRow>>

    /** 每个 UID 从 [since] 那天起的后台流量和全部流量（前台加后台，收加发）的合计。 */
    @Query(
        "SELECT uid, SUM(rxBg + txBg) AS background, SUM(rxFg + txFg + rxBg + txBg) AS total " +
            "FROM net_daily WHERE day >= :since GROUP BY uid ORDER BY uid",
    )
    fun observeTraffic(since: Long): Flow<List<UidTrafficRow>>

    /** 存档里最早的一天。一行都没有时是 null。 */
    @Query("SELECT MIN(day) FROM net_daily")
    fun observeEarliestNetDay(): Flow<Long?>

    @Query("DELETE FROM net_daily WHERE day < :cutoff")
    fun deleteNetBefore(cutoff: Long): Int

    @Upsert
    fun upsertUsage(rows: List<UsageDailyEntity>)

    @Query("SELECT * FROM usage_daily WHERE endTime > :since ORDER BY startTime, packageName")
    fun usageSince(since: Long): List<UsageDailyEntity>

    @Query("SELECT * FROM usage_daily WHERE packageName = :packageName AND endTime > :since ORDER BY startTime")
    fun observeUsageOf(packageName: String, since: Long): Flow<List<UsageDailyEntity>>

    /** 使用情况的存档里最早的一段从什么时候开始。一行都没有时是 null。 */
    @Query("SELECT MIN(startTime) FROM usage_daily")
    fun observeEarliestUsage(): Flow<Long?>

    @Query("DELETE FROM usage_daily WHERE endTime <= :cutoff")
    fun deleteUsageBefore(cutoff: Long): Int
}

/** 快照、变化记录、提示和信任标记。 */
@Dao
interface FeedDao {

    @Insert
    fun insertSnapshot(snapshot: SnapshotEntity): Long

    @Query("SELECT * FROM snapshot ORDER BY time DESC, id DESC LIMIT 1")
    fun latestSnapshot(): SnapshotEntity?

    @Query("SELECT * FROM snapshot ORDER BY time DESC, id DESC LIMIT 1")
    fun observeLatestSnapshot(): Flow<SnapshotEntity?>

    @Query("SELECT COUNT(*) FROM snapshot")
    fun snapshotCount(): Int

    @Query("DELETE FROM snapshot WHERE time < :cutoff")
    fun deleteSnapshotsBefore(cutoff: Long): Int

    @Insert
    fun insertChanges(changes: List<ChangeEventEntity>)

    @Query("SELECT * FROM change_event WHERE time >= :since ORDER BY time, id")
    fun changesSince(since: Long): List<ChangeEventEntity>

    @Query("SELECT * FROM change_event ORDER BY time DESC, id DESC LIMIT :limit")
    fun observeChanges(limit: Int): Flow<List<ChangeEventEntity>>

    @Query("SELECT * FROM change_event WHERE packageName = :packageName ORDER BY time DESC, id DESC LIMIT :limit")
    fun observeChangesOf(packageName: String, limit: Int): Flow<List<ChangeEventEntity>>

    @Query("DELETE FROM change_event WHERE time < :cutoff")
    fun deleteChangesBefore(cutoff: Long): Int

    @Query("SELECT * FROM finding ORDER BY packageName, ruleId")
    fun findings(): List<FindingEntity>

    @Query("SELECT * FROM finding ORDER BY packageName, ruleId")
    fun observeFindings(): Flow<List<FindingEntity>>

    @Upsert
    fun upsertFindings(findings: List<FindingEntity>)

    @Query("DELETE FROM finding WHERE packageName = :packageName AND ruleId = :ruleId")
    fun deleteFinding(packageName: String, ruleId: String): Int

    @Query("SELECT * FROM trust ORDER BY packageName, ruleId")
    fun trusts(): List<TrustEntity>

    @Query("SELECT * FROM trust ORDER BY packageName, ruleId")
    fun observeTrusts(): Flow<List<TrustEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertTrust(trust: TrustEntity)

    @Query("DELETE FROM trust WHERE packageName = :packageName AND ruleId = :ruleId")
    fun deleteTrust(packageName: String, ruleId: String): Int

    /** App 被卸载时清掉它的信任标记: 以后同名的包再装上，不该自动被信任。 */
    @Query("DELETE FROM trust WHERE packageName = :packageName")
    fun deleteTrustsOf(packageName: String): Int
}

/** 抓包的会话和连接记录。 */
@Dao
interface CaptureDao {

    @Insert
    fun insertSession(session: CaptureSessionEntity): Long

    @Query("SELECT * FROM capture_session WHERE id = :id")
    fun session(id: Long): CaptureSessionEntity?

    @Query("SELECT * FROM capture_session WHERE id = :id")
    fun observeSession(id: Long): Flow<CaptureSessionEntity?>

    /** 全部会话，新的在前。 */
    @Query("SELECT * FROM capture_session ORDER BY startedAt DESC, id DESC")
    fun observeSessions(): Flow<List<CaptureSessionEntity>>

    /** 没有结束时间的会话。 */
    @Query("SELECT * FROM capture_session WHERE endedAt IS NULL ORDER BY id")
    fun unfinishedSessions(): List<CaptureSessionEntity>

    /** 写上结束时间。已经结束的不改（保留原来的结束时间）。返回改了几行。 */
    @Query("UPDATE capture_session SET endedAt = :time WHERE id = :id AND endedAt IS NULL")
    fun endSession(id: Long, time: Long): Int

    @Query("DELETE FROM capture_session WHERE id = :id")
    fun deleteSession(id: Long): Int

    /** 按合并条件找一行。走唯一索引，最多一行。 */
    @Query(
        "SELECT * FROM capture_flow WHERE sessionId = :sessionId AND uid = :uid AND packageName = :packageName " +
            "AND proto = :proto AND dstIp = :dstIp AND dstPort = :dstPort AND host = :host",
    )
    fun flow(sessionId: Long, uid: Int, packageName: String, proto: String, dstIp: String, dstPort: Int, host: String): CaptureFlowEntity?

    @Insert
    fun insertFlows(rows: List<CaptureFlowEntity>)

    @Update
    fun updateFlows(rows: List<CaptureFlowEntity>)

    /** 一次会话的连接记录，先出现的在前。 */
    @Query("SELECT * FROM capture_flow WHERE sessionId = :sessionId ORDER BY firstSeen, id")
    fun observeFlowsOf(sessionId: Long): Flow<List<CaptureFlowEntity>>

    /** 一个 App 在所有会话里的连接记录，最近连过的在前。 */
    @Query("SELECT * FROM capture_flow WHERE packageName = :packageName ORDER BY lastSeen DESC, id DESC")
    fun observeFlowsOfPackage(packageName: String): Flow<List<CaptureFlowEntity>>

    /** 全部会话的连接记录，按会话排在一起，会话里先出现的在前。 */
    @Query("SELECT * FROM capture_flow ORDER BY sessionId, firstSeen, id")
    fun observeAllFlows(): Flow<List<CaptureFlowEntity>>

    /** 一次会话里最晚的一条记录的时间。一行都没有时是 null。 */
    @Query("SELECT MAX(lastSeen) FROM capture_flow WHERE sessionId = :sessionId")
    fun lastFlowTime(sessionId: Long): Long?

    @Query("DELETE FROM capture_flow WHERE sessionId = :sessionId")
    fun deleteFlowsOf(sessionId: Long): Int

    /**
     * 还没结束的会话里，最近一次出现早于这个时间的连接记录删掉。会话那一行和已经结束的会话的记录不动。返回删了几行。
     *
     * 同一时间最多一个没结束的会话，所以里面的子查询最多一行；它的记录走唯一索引的前缀（`sessionId`）找。
     */
    @Query("DELETE FROM capture_flow WHERE lastSeen < :cutoff AND sessionId IN (SELECT id FROM capture_session WHERE endedAt IS NULL)")
    fun deleteStaleFlowsOfUnfinishedSessions(cutoff: Long): Int

    /** 删掉在这个时间之前结束的会话的连接记录。还没结束的会话不动。返回删了几行。 */
    @Query("DELETE FROM capture_flow WHERE sessionId IN (SELECT id FROM capture_session WHERE endedAt IS NOT NULL AND endedAt < :cutoff)")
    fun deleteFlowsOfSessionsEndedBefore(cutoff: Long): Int

    /** 删掉在这个时间之前结束的会话。先删它们的连接记录（表之间没有外键）。返回删了几行。 */
    @Query("DELETE FROM capture_session WHERE endedAt IS NOT NULL AND endedAt < :cutoff")
    fun deleteSessionsEndedBefore(cutoff: Long): Int
}
