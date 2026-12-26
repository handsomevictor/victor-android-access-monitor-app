package io.github.handsomevictor.accessmonitor.data.gateway

import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class FakeGatewaysTest {

    private val app = AppState(
        AppRecord(
            packageName = "com.example.one",
            uid = 10_001,
            label = "One",
            versionCode = 1,
            versionName = "1.0",
            isSystem = false,
            hasLauncher = true,
            installer = null,
            signingSha256 = setOf("aa"),
            targetSdk = 37,
            firstInstall = 1_000,
            lastUpdate = 1_000,
        ),
    )

    @Test
    fun `默认值 - 不用授权的读到空的，要授权的读不到`() {
        assertEquals(Reading.Ok(emptyList<AppState>()), FakePackageGateway().installedApps())
        assertEquals(
            SpecialAccessType.entries.associateWith { Reading.Ok(emptySet<String>()) },
            FakeSpecialAccessGateway().read(emptyList()),
        )
        val notGranted = Reading.Unavailable(Reading.Reason.NOT_GRANTED)
        assertEquals(notGranted, FakeAppOpsGateway().read())
        assertEquals(notGranted, FakeNetStatsGateway().query(0, 10))
        assertEquals(notGranted, FakeUsageGateway().daily(0, 10))
        assertEquals(Grants(appOpsStats = false, usageAccess = false, notifications = false), FakeGrantGateway().current())
    }

    @Test
    fun `返回设好的结果，结果可以随时改，并记下调用次数`() {
        val packages = FakePackageGateway(Reading.Ok(listOf(app)))
        assertEquals(Reading.Ok(listOf(app)), packages.installedApps())
        packages.result = Reading.Unavailable(Reading.Reason.FAILED, "DeadObjectException")
        assertEquals(Reading.Unavailable(Reading.Reason.FAILED, "DeadObjectException"), packages.installedApps())
        assertEquals(2, packages.calls)

        val ops = mapOf("com.example.one" to mapOf("android:camera" to OpAccess(OpMode.ALLOWED, lastAccessBackground = 5)))
        val appOps = FakeAppOpsGateway(Reading.Ok(ops))
        assertEquals(Reading.Ok(ops), appOps.read())
        assertEquals(1, appOps.calls)

        val grants = FakeGrantGateway()
        grants.grants = Grants(appOpsStats = true, usageAccess = false, notifications = true)
        assertEquals(Grants(appOpsStats = true, usageAccess = false, notifications = true), grants.current())
    }

    @Test
    fun `特殊权限 - 每种都有一项，一种读不到不影响其他的`() {
        val gateway = FakeSpecialAccessGateway(
            mapOf(
                SpecialAccessType.DEFAULT_SMS to Reading.Ok(setOf("com.example.one")),
                SpecialAccessType.OVERLAY to Reading.Unavailable(Reading.Reason.FAILED),
            ),
        )
        val read = gateway.read(listOf(app))
        assertEquals(listOf("com.example.one"), gateway.lastApps)
        assertEquals(SpecialAccessType.entries.toSet(), read.keys)
        assertEquals(Reading.Ok(setOf("com.example.one")), read[SpecialAccessType.DEFAULT_SMS])
        assertEquals(Reading.Unavailable(Reading.Reason.FAILED), read[SpecialAccessType.OVERLAY])
        assertEquals(Reading.Ok(emptySet<String>()), read[SpecialAccessType.ACCESSIBILITY])
    }

    @Test
    fun `流量和使用情况 - 只返回和时间段有重叠的记录，并记下被问的时间段`() {
        fun bucket(start: Long) = NetUsage(uid = 10_001, startTime = start, endTime = start + 10, network = NetworkType.WIFI, txBackground = 1)
        val net = FakeNetStatsGateway(Reading.Ok(listOf(bucket(0), bucket(10), bucket(20), bucket(30))))
        assertEquals(Reading.Ok(listOf(bucket(10), bucket(20))), net.query(10, 30))
        assertEquals(Reading.Ok(listOf(bucket(0), bucket(10))), net.query(9, 11))
        assertEquals(Reading.Ok(emptyList<NetUsage>()), net.query(40, 50))
        assertEquals(listOf(10L until 30L, 9L until 11L, 40L until 50L), net.queries)

        fun day(start: Long) = UsageDay("com.example.one", startTime = start, endTime = start + 10, foregroundMs = 1)
        val usage = FakeUsageGateway(Reading.Ok(listOf(day(0), day(10), day(20))))
        assertEquals(Reading.Ok(listOf(day(10))), usage.daily(10, 20))
        assertEquals(Reading.Ok(listOf(day(0), day(10), day(20))), usage.daily(5, 21))
        assertEquals(listOf(10L until 20L, 5L until 21L), usage.queries)
    }

    @Test
    fun `设了 failure 就每次都抛出它，调用次数照记`() {
        val boom = IllegalStateException("example")
        val gateways: List<Pair<FakeGateway, () -> Unit>> = listOf(
            FakePackageGateway().let { it to { check(it.installedApps() is Reading.Ok) } },
            FakeSpecialAccessGateway().let { it to { check(it.read(emptyList()).isNotEmpty()) } },
            FakeAppOpsGateway().let { it to { check(it.read() is Reading.Unavailable) } },
            FakeNetStatsGateway().let { it to { check(it.query(0, 1) is Reading.Unavailable) } },
            FakeUsageGateway().let { it to { check(it.daily(0, 1) is Reading.Unavailable) } },
            FakeGrantGateway().let { it to { check(!it.current().usageAccess) } },
        )
        for ((gateway, call) in gateways) {
            gateway.failure = boom
            assertSame(boom, assertThrows(IllegalStateException::class.java) { call() })
            assertSame(boom, assertThrows(IllegalStateException::class.java) { call() })
            assertEquals(2, gateway.calls)
            gateway.failure = null
            call()
            assertEquals(3, gateway.calls)
        }
    }
}
