package io.github.handsomevictor.accessmonitor.data.notify

import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.notify.Notice
import io.github.handsomevictor.accessmonitor.core.notify.NoticeInput
import io.github.handsomevictor.accessmonitor.core.notify.SnapshotNotice
import io.github.handsomevictor.accessmonitor.core.rules.Trust
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.job.SnapshotReport
import io.github.handsomevictor.accessmonitor.data.job.SnapshotWork
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshResult
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * 定时快照跑完以后顺带发的那一条汇总通知。
 *
 * 通知没有自己的后台工作: 没有另外的任务、闹钟、服务或轮询。它只在定时快照这一次运行的末尾发，
 * 所以最晚要等到下一次快照（大约每 6 小时、手机空闲时）才会知道。用户打开 App 时的刷新和手动刷新不发通知:
 * 那时用户正在看界面。
 */

/** 要发的一条通知: 内容，加上界面要用的应用名字。 */
data class PlannedNotice(
    val notice: Notice,

    /** 包名 → 应用的名字。查不到名字的不在里面，界面用包名代替。 */
    val labels: Map<String, String>,

    /** 是哪一次快照发现的。 */
    val time: Long,
)

/** 把通知发出去的那一头。`:app` 用系统的通知接口实现它。 */
interface NoticePoster {

    /**
     * 现在发得出去吗: 系统里允许了通知，通知的类别也没被关掉。
     * 发不出去就什么都不做: 不报错，不重试，也不在后台请求权限。
     */
    fun ready(): Boolean

    /** 发出去（盖掉上一条还没被划掉的）。返回有没有真的交给系统。 */
    fun post(planned: PlannedNotice): Boolean
}

/**
 * 一次定时快照之后要不要发通知、发什么。要读数据库，全部在 [dispatcher] 上跑。
 *
 * 判断本身是 `:core` 的 [SnapshotNotice]；这里只负责把它要的事实凑齐。
 */
class SnapshotNoticePlanner(
    private val db: MonitorDatabase,
    private val store: NoticeStore,
    private val settings: suspend () -> UserSettings,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** 没有要通知的事时返回 null。 */
    suspend fun plan(result: RefreshResult): PlannedNotice? {
        // 绝大多数快照什么都没发现: 这时连设置和数据库都不用读。
        if (result.events.isEmpty() && result.newFindings.isEmpty()) return null
        val current = settings()
        if (!current.notificationsEnabled || current.noticeKinds.isEmpty()) return null
        val notified = store.notified()
        return withContext(dispatcher) {
            val involved = result.events.mapTo(HashSet()) { it.packageName } + result.newFindings.map { it.packageName }
            val apps = involved.mapNotNull { db.stateDao().app(it) }
            val trusted = db.feedDao().trusts().mapNotNullTo(HashSet()) { row ->
                RuleId.entries.firstOrNull { it.name == row.ruleId }?.let { Trust(row.packageName, it) }
            }
            val notice = SnapshotNotice.decide(
                NoticeInput(
                    changes = result.events,
                    newFindings = result.newFindings,
                    trusted = trusted,
                    enabled = current.noticeKinds,
                    corePackages = apps.filter { PackageCatalog.isCoreComponent(it.packageName, it.isSystem) }.mapTo(HashSet()) { it.packageName },
                    notified = notified,
                ),
            ) ?: return@withContext null
            PlannedNotice(notice, apps.associate { it.packageName to it.label }, result.time)
        }
    }

    /** 通知发出去了: 记下来，同一件事以后不再通知。 */
    suspend fun sent(planned: PlannedNotice) {
        if (planned.notice.keys.isEmpty()) return
        store.setNotified(SnapshotNotice.remembered(store.notified(), planned.notice.keys, planned.time))
    }
}

/**
 * 定时快照，跑完以后顺带发通知。
 *
 * 只有这次快照真的刷新了（不是"已经有一次刷新在跑"）才看要不要发。
 * 发不出去（没有权限、类别被关了）时不去读数据库，也不记"通知过": 这件事就只在动态页里。
 */
class NotifyingSnapshot(
    private val work: SnapshotWork,
    private val planner: SnapshotNoticePlanner,
    private val poster: NoticePoster,
) : SnapshotWork {
    override suspend fun run(): SnapshotReport {
        val report = work.run()
        val result = (report.outcome as? RefreshOutcome.Done)?.result ?: return report
        if (result.events.isEmpty() && result.newFindings.isEmpty()) return report
        if (!poster.ready()) return report
        val planned = planner.plan(result) ?: return report
        if (poster.post(planned)) planner.sent(planned)
        return report
    }
}
