package io.github.handsomevictor.accessmonitor.data.gateway

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.os.Process
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.Reading

/** 向系统要一段时间里一种网络的流量，原样的数字。单独拆出来，是为了让网关的判断逻辑能在电脑上测。 */
internal fun interface NetStatsSource {
    fun summary(network: NetworkType, startTime: Long, endTime: Long): List<RawNet>
}

/**
 * S5 的真实实现: 用 `NetworkStatsManager` 读每个 UID 的流量。只读。
 *
 * 需要用户打开"使用情况访问"。没打开时不问系统，直接返回"读不到"。
 */
class SystemNetStatsGateway internal constructor(
    private val granted: () -> Boolean,
    private val userId: Int,
    private val source: NetStatsSource,
) : NetStatsGateway {

    constructor(context: Context) : this(
        granted = { usageAccessGranted(context.applicationContext) },
        userId = Normalize.userOf(Process.myUid()),
        source = SystemNetStatsSource(context.applicationContext),
    )

    override fun query(startTime: Long, endTime: Long): Reading<List<NetUsage>> {
        if (endTime <= startTime) return Reading.Ok(emptyList())
        if (!granted()) return Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        return readSafely {
            val raw = NetworkType.entries.flatMap { source.summary(it, startTime, endTime) }
            Normalize.net(raw, userId, startTime, endTime)
        }
    }
}

internal class SystemNetStatsSource(private val context: Context) : NetStatsSource {

    override fun summary(network: NetworkType, startTime: Long, endTime: Long): List<RawNet> {
        val manager = context.service<NetworkStatsManager>()
        val type = when (network) {
            NetworkType.WIFI -> NETWORK_TYPE_WIFI
            NetworkType.MOBILE -> NETWORK_TYPE_MOBILE
        }
        val rows = ArrayList<RawNet>()
        // 第二个参数是 SIM 卡的标识。传 null 表示所有 SIM 卡合在一起，不需要读手机标识的权限。
        manager.querySummary(type, null, startTime, endTime).use { stats ->
            val bucket = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                if (!stats.getNextBucket(bucket)) break
                rows.add(RawNet(bucket.uid, network, bucket.state == NetworkStats.Bucket.STATE_FOREGROUND, bucket.rxBytes, bucket.txBytes))
            }
        }
        return rows
    }

    private companion object {
        /** `ConnectivityManager.TYPE_MOBILE` 和 `TYPE_WIFI` 的值。`querySummary` 只认这两个旧常量（探针在真实手机上用过）。 */
        const val NETWORK_TYPE_MOBILE = 0
        const val NETWORK_TYPE_WIFI = 1
    }
}
