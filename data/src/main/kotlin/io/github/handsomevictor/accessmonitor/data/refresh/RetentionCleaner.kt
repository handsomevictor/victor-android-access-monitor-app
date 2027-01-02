package io.github.handsomevictor.accessmonitor.data.refresh

import io.github.handsomevictor.accessmonitor.core.time.Retention
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.db.ReadStateEntity

/**
 * 保留期清理: 删掉早于保留期的历史记录。
 *
 * - 清的是历史: 访问时间线、按天的流量和使用情况、变化记录、刷新记录、卸载已久的 App。
 * - 已经结束的抓包按整次删: 一次抓包在保留期之前就结束了，它和它的连接记录一起删。
 *   不按连接记录各自的时间删，不然一次结束了的抓包会只剩半截，汇总的数字就不对了。
 * - 还没结束的抓包按记录删: 最近一次出现早于保留期的连接记录删掉，会话那一行留着。
 *   不限时的抓包可以一直不结束，只等它结束的话它的记录永远清不到，库会一直变大。
 *   这样的抓包开得比保留期还久以后，合计就不是从开始算起的全部了；结果页上会写明（`CaptureViews.outlastsRetention`）。
 *   正在写库的抓包不受影响: 它每一批都按合并条件现查那一行，查不到就插一行新的（`CaptureRepository.recordRows`），
 *   不会往已经删掉的行上写；清理和写入各在自己的事务里，一个做完才轮到另一个。
 * - 不清当前状态（还装着的 App、权限、最近访问情况）、提示和信任标记。
 * - 一天最多清一次。阻塞函数，只能在后台线程调。
 */
class RetentionCleaner(
    private val db: MonitorDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * 到时间了就清一次，返回删了几行。离上次清理不到一天时什么都不做，返回 null。
     *
     * @param period 保留多久（用户在设置里选的）。改短以后不会马上删: 等下一次到时间的清理。
     */
    fun cleanIfDue(period: RetentionPeriod): Int? {
        val now = clock()
        val state = db.stateDao()
        val last = state.readStates().firstOrNull { it.source == Sources.RETENTION }?.lastOk
        // 上次的时间在未来（用户把时钟往回调了）时也照常清，不然要等到那个时间才会再清。
        if (last != null && now - last in 0 until TimeBuckets.DAY) return null
        val cutoff = Retention.cutoff(now, period)
        var deleted = 0
        db.runInTransaction {
            deleted += db.opsDao().deleteEventsBefore(cutoff)
            // 流量一行是一整天。整天都在保留期之外才删。
            deleted += db.usageDao().deleteNetBefore(if (cutoff < Long.MIN_VALUE + TimeBuckets.DAY) Long.MIN_VALUE else cutoff - TimeBuckets.DAY + 1)
            deleted += db.usageDao().deleteUsageBefore(cutoff)
            deleted += db.feedDao().deleteChangesBefore(cutoff)
            deleted += db.feedDao().deleteSnapshotsBefore(cutoff)
            deleted += state.deleteAppsRemovedBefore(cutoff)
            deleted += db.captureDao().deleteStaleFlowsOfUnfinishedSessions(cutoff)
            deleted += db.captureDao().deleteFlowsOfSessionsEndedBefore(cutoff)
            deleted += db.captureDao().deleteSessionsEndedBefore(cutoff)
            state.upsertReadStates(listOf(ReadStateEntity(Sources.RETENTION, lastAttempt = now, lastOk = now, okSince = now, reason = null, detail = null)))
        }
        return deleted
    }
}
