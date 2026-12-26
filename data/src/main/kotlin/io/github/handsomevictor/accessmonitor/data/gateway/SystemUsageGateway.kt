package io.github.handsomevictor.accessmonitor.data.gateway

import android.app.usage.UsageStatsManager
import android.content.Context
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.UsageDay

/**
 * S6 的真实实现: 用 `UsageStatsManager` 读每个 App 每天的使用情况。只读。
 *
 * 需要用户打开"使用情况访问"。没打开时系统**不报错**，只返回空列表。
 * 所以必须先检查授权: 否则"读不到"会被当成"所有 App 都没被打开过"。
 */
class SystemUsageGateway(context: Context) : UsageGateway {

    private val context: Context = context.applicationContext

    override fun daily(startTime: Long, endTime: Long): Reading<List<UsageDay>> {
        if (endTime <= startTime) return Reading.Ok(emptyList())
        if (!usageAccessGranted(context)) return Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        return readSafely {
            val stats = context.service<UsageStatsManager>().queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startTime, endTime).orEmpty()
            Normalize.usage(
                stats.map {
                    RawUsage(
                        packageName = it.packageName,
                        firstTimeStamp = it.firstTimeStamp,
                        lastTimeStamp = it.lastTimeStamp,
                        totalTimeInForeground = it.totalTimeInForeground,
                        totalTimeForegroundService = it.totalTimeForegroundServiceUsed,
                        lastTimeUsed = it.lastTimeUsed,
                    )
                },
            )
        }
    }
}
