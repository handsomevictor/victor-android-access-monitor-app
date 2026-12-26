package io.github.handsomevictor.accessmonitor.data.gateway

import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay

/*
 * 网关的假实现，给测试用。不碰任何系统接口。
 *
 * 每个假实现都:
 * - 返回事先设好的结果（可以随时改）。
 * - 记下被调了几次。
 * - 设了 [FakeGateway.failure] 时抛出它: 真实的网关不该抛异常，但调用方必须扛得住。
 */

abstract class FakeGateway {

    /** 被调用的次数。 */
    var calls: Int = 0
        private set

    /** 不是 null 时，每次调用都抛出它。 */
    var failure: RuntimeException? = null

    protected fun <T> answer(result: () -> T): T {
        calls++
        failure?.let { throw it }
        return result()
    }
}

class FakeComponentGateway(
    var result: Reading<AppComponents> = Reading.Ok(AppComponents(emptyList(), emptyList())),
) : FakeGateway(), ComponentGateway {

    /** 被问过的包名，按调用顺序。 */
    val asked: MutableList<String> = ArrayList()

    override fun components(packageName: String): Reading<AppComponents> = answer {
        asked += packageName
        result
    }
}

class FakePackageGateway(
    var result: Reading<List<AppState>> = Reading.Ok(emptyList()),
) : FakeGateway(), PackageGateway {

    /** 最近一次调用时传进来的"已知记录"。 */
    var lastKnown: Map<String, AppRecord> = emptyMap()
        private set

    override fun installedApps(known: Map<String, AppRecord>): Reading<List<AppState>> = answer {
        lastKnown = known
        result
    }
}

class FakeSpecialAccessGateway(
    /** 没有列出的类型按"读到了，没有 App 持有"返回。 */
    var result: Map<SpecialAccessType, Reading<Set<String>>> = emptyMap(),
) : FakeGateway(), SpecialAccessGateway {

    /** 最近一次调用时传进来的 App 的包名。 */
    var lastApps: List<String> = emptyList()
        private set

    override fun read(apps: List<AppState>): Map<SpecialAccessType, Reading<Set<String>>> = answer {
        lastApps = apps.map { it.packageName }
        SpecialAccessType.entries.associateWith { result[it] ?: Reading.Ok(emptySet()) }
    }
}

class FakeAppOpsGateway(
    var result: Reading<Map<String, Map<String, OpAccess>>> = Reading.Unavailable(Reading.Reason.NOT_GRANTED),
) : FakeGateway(), AppOpsGateway {
    override fun read(): Reading<Map<String, Map<String, OpAccess>>> = answer { result }
}

class FakeNetStatsGateway(
    var result: Reading<List<NetUsage>> = Reading.Unavailable(Reading.Reason.NOT_GRANTED),
) : FakeGateway(), NetStatsGateway {

    /** 每次被问的时间段，按调用顺序。 */
    val queries: MutableList<LongRange> = ArrayList()

    /** 只返回和被问的时间段有重叠的桶，和真实接口一样。 */
    override fun query(startTime: Long, endTime: Long): Reading<List<NetUsage>> = answer {
        queries += startTime until endTime
        result.map { buckets -> buckets.filter { it.startTime < endTime && it.endTime > startTime } }
    }
}

class FakeUsageGateway(
    var result: Reading<List<UsageDay>> = Reading.Unavailable(Reading.Reason.NOT_GRANTED),
) : FakeGateway(), UsageGateway {

    /** 每次被问的时间段，按调用顺序。 */
    val queries: MutableList<LongRange> = ArrayList()

    /** 只返回和被问的时间段有重叠的那些天，和真实接口一样。 */
    override fun daily(startTime: Long, endTime: Long): Reading<List<UsageDay>> = answer {
        queries += startTime until endTime
        result.map { days -> days.filter { it.startTime < endTime && it.endTime > startTime } }
    }
}

class FakeGrantGateway(
    var grants: Grants = Grants(appOpsStats = false, usageAccess = false, notifications = false),
) : FakeGateway(), GrantGateway {
    override fun current(): Grants = answer { grants }
}
