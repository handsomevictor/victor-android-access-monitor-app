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
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.HOUR
import io.github.handsomevictor.accessmonitor.data.db.NetDailyEntity
import io.github.handsomevictor.accessmonitor.data.db.OpLastEntity
import io.github.handsomevictor.accessmonitor.data.db.PermissionStateEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/** 行和模型的互转、使用记录的覆盖范围。纯函数的测试。 */
class RowsTest {

    @Test
    fun `App - 转成行再转回来完全一样；签名排好序存，没有签名存空字符串`() {
        val record = AppRecord(
            packageName = "com.example.one",
            uid = 10_001,
            label = "One",
            versionCode = 7,
            versionName = null,
            isSystem = true,
            hasLauncher = false,
            installer = null,
            signingSha256 = setOf("bb22", "aa11"),
            targetSdk = 35,
            firstInstall = 1,
            lastUpdate = 2,
            sharedUserId = "android.uid.system",
            persistent = true,
        )
        val row = Rows.app(record, firstSeen = 99)
        assertEquals("aa11,bb22", row.signingSha256)
        assertEquals(99L to null, row.firstSeen to row.removedAt)
        assertEquals(record, Rows.record(row))
        val unsigned = record.copy(signingSha256 = emptySet())
        assertEquals("", Rows.app(unsigned, 1).signingSha256)
        assertEquals(unsigned, Rows.record(Rows.app(unsigned, 1)))
    }

    @Test
    fun `访问记录、时间线、使用情况 - 转成行再转回来完全一样`() {
        val access = OpAccess(OpMode.FOREGROUND, lastAccessForeground = 5, lastAccessBackground = null, lastReject = 7, lastDurationMs = 0, running = true)
        assertEquals(access, Rows.opAccess(Rows.opLast("com.example.one", "android:camera", access)))
        val event = OpEvent("com.example.one", "android:camera", 5, background = true, source = OpEventSource.SNAPSHOT, durationMs = 30)
        assertEquals(event, Rows.opEvent(Rows.opEvent(event)))
        val day = UsageDay("com.example.one", 10, 20, foregroundMs = 3, foregroundServiceMs = 4, lastUsed = null)
        assertEquals(day, Rows.usage(Rows.usage(day)))
        val state = PermissionState(true, Protection.SIGNATURE)
        assertEquals(state, Rows.permission(Rows.permission("com.example.one", "p", state)))
    }

    @Test
    fun `流量 - 一行是 UTC 的一天`() {
        assertEquals(
            NetUsage(10_001, 3 * DAY, 4 * DAY, NetworkType.MOBILE, rxForeground = 1, txForeground = 2, rxBackground = 3, txBackground = 4),
            Rows.net(NetDailyEntity(10_001, 3 * DAY, "MOBILE", 1, 2, 3, 4)),
        )
    }

    @Test
    fun `不认识的枚举名字不报错`() {
        assertEquals(Protection.OTHER, Rows.permission(PermissionStateEntity("p", "x", true, "FUTURE")).protection)
        assertEquals(OpMode.UNKNOWN, Rows.opAccess(OpLastEntity("p", "op", "FUTURE", null, null, null, null, false)).mode)
        assertEquals(null, Rows.specialType("FUTURE"))
        assertEquals(SpecialAccessType.OVERLAY, Rows.specialType("OVERLAY"))
        assertEquals(null, Rows.net(NetDailyEntity(1, 0, "FUTURE", 0, 0, 0, 0)))
    }

    @Test
    fun `使用记录的覆盖范围 - 连续的一段从最早的那天算起`() {
        val now = 100 * DAY + 10 * HOUR
        val days = (0..6).map { 100 * DAY - it * DAY }
        assertEquals(94 * DAY, UsageCoverage.knownSince(days, now))
        assertEquals("顺序和重复不影响", 94 * DAY, UsageCoverage.knownSince(days.shuffled() + days, now))
        assertEquals("相差 26 小时以内算连续", 98 * DAY - 2 * HOUR, UsageCoverage.knownSince(listOf(100 * DAY, 99 * DAY, 98 * DAY - 2 * HOUR), now))
    }

    @Test
    fun `使用记录的覆盖范围 - 中间缺了一段就只从缺口之后算；最近没有记录就是不知道`() {
        val now = 100 * DAY + 10 * HOUR
        assertEquals(99 * DAY, UsageCoverage.knownSince(listOf(100 * DAY, 99 * DAY, 97 * DAY, 96 * DAY), now))
        assertEquals("超过 26 小时就断开", 100 * DAY, UsageCoverage.knownSince(listOf(100 * DAY, 99 * DAY - 2 * HOUR - 1), now))
        assertEquals(null, UsageCoverage.knownSince(emptyList(), now))
        assertEquals("最近的一段离现在太远", null, UsageCoverage.knownSince(listOf(98 * DAY, 97 * DAY), now))
        assertEquals("未来的记录不算", null, UsageCoverage.knownSince(listOf(101 * DAY), now))
        assertEquals(100 * DAY, UsageCoverage.knownSince(listOf(101 * DAY, 100 * DAY), now))
    }
}
