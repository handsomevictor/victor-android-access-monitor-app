package io.github.handsomevictor.accessmonitor.data.job

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.data.diag.JobStatus
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.refresh.RetentionCleaner
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * 定时快照: 本 App 在后台做的唯一一件事。
 *
 * 系统的 JobScheduler 大约每 6 小时、在"设备空闲并且电量不低"时叫醒本 App 一次，
 * 跑一次刷新，到时间了顺便做保留期清理，然后就结束。不满足条件就不跑，少跑几次没关系。
 * 没有常驻服务、没有闹钟、没有 wakelock、没有轮询: 这是省电的硬性要求。
 */

/** 一次定时快照做了什么。 */
data class SnapshotReport(
    val outcome: RefreshOutcome,

    /** 保留期清理删了几行。这次没到清理的时间时是 null。 */
    val cleanedRows: Int?,
)

/** 定时快照要做的事。 */
fun interface SnapshotWork {
    suspend fun run(): SnapshotReport
}

/** `Application` 实现它，把要做的事交给 [SnapshotJobService]。 */
interface SnapshotHost {
    val snapshotWork: SnapshotWork
}

/**
 * 一次定时快照: 刷新一次；到时间了做一次保留期清理。
 *
 * @param retention 现在的保留期。每次运行时现读: 系统叫醒本 App 跑任务时，设置还没有读进内存。
 */
class SnapshotRunner(
    private val pipeline: RefreshPipeline,
    private val cleaner: RetentionCleaner,
    private val retention: suspend () -> RetentionPeriod,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SnapshotWork {
    override suspend fun run(): SnapshotReport {
        // 已经有一次刷新在跑（用户正开着 App）时这次就不刷了，结果一样是新的。
        val outcome = pipeline.refresh(RefreshTrigger.SCHEDULED)
        val period = retention()
        return SnapshotReport(outcome, withContext(dispatcher) { cleaner.cleanIfDue(period) })
    }
}

/** 定时快照任务的周期和条件。集中写在这里；耗电实测超预算时只改这里。 */
object SnapshotSchedule {
    const val JOB_ID: Int = 1001

    /** 周期。硬性要求: 不能小于 6 小时。 */
    const val PERIOD_MS: Long = 6 * TimeBuckets.HOUR

    /**
     * 保证任务已经登记。返回这次有没有（重新）登记。
     *
     * 已经登记并且条件一样时不动它: 重新登记会让周期从头算。
     * 登记是"重启后仍然有效"的（需要清单里的 `RECEIVE_BOOT_COMPLETED`）。
     */
    fun ensureScheduled(context: Context): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        val wanted = jobInfo(context)
        val existing = scheduler.getPendingJob(JOB_ID)
        if (existing != null && same(existing, wanted)) return false
        return scheduler.schedule(wanted) == JobScheduler.RESULT_SUCCESS
    }

    /** 取消任务（用户在设置里关掉了定时快照）。返回原来有没有登记。 */
    fun cancel(context: Context): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        if (scheduler.getPendingJob(JOB_ID) == null) return false
        scheduler.cancel(JOB_ID)
        return true
    }

    /** 按设置办: 开着就保证已经登记，关了就取消。返回这次有没有改动。 */
    fun apply(context: Context, enabled: Boolean): Boolean = if (enabled) ensureScheduled(context) else cancel(context)

    /** 任务现在是怎么登记的。没有登记时返回 null。诊断页用。 */
    fun status(context: Context): JobStatus? {
        val job = context.getSystemService(JobScheduler::class.java)?.getPendingJob(JOB_ID) ?: return null
        return JobStatus(
            periodMs = if (job.isPeriodic) job.intervalMillis else 0,
            requiresIdle = job.isRequireDeviceIdle,
            requiresBatteryNotLow = job.isRequireBatteryNotLow,
            requiresCharging = job.isRequireCharging,
            persisted = job.isPersisted,
        )
    }

    internal fun jobInfo(context: Context): JobInfo =
        JobInfo.Builder(JOB_ID, ComponentName(context, SnapshotJobService::class.java))
            .setPeriodic(PERIOD_MS)
            .setRequiresDeviceIdle(true)
            .setRequiresBatteryNotLow(true)
            .setPersisted(true)
            .build()

    private fun same(a: JobInfo, b: JobInfo): Boolean =
        a.service == b.service &&
            a.isPeriodic == b.isPeriodic &&
            a.intervalMillis == b.intervalMillis &&
            a.isRequireDeviceIdle == b.isRequireDeviceIdle &&
            a.isRequireBatteryNotLow == b.isRequireBatteryNotLow &&
            a.isRequireCharging == b.isRequireCharging &&
            a.isPersisted == b.isPersisted
}

/** 系统叫醒本 App 时启动的服务。只在任务运行的那一小会儿存在，跑完就结束。 */
class SnapshotJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val work = (applicationContext as? SnapshotHost)?.snapshotWork ?: return false
        running = scope.launch {
            try {
                // 结果已经写进数据库，这里用不到返回值。
                work.run()
            } finally {
                // 第二个参数: 不要求系统重试。下一个周期自然会再跑。
                jobFinished(params, false)
            }
        }
        return true
    }

    /** 条件不再满足（比如用户拿起了手机）: 马上停。不要求重试。 */
    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
