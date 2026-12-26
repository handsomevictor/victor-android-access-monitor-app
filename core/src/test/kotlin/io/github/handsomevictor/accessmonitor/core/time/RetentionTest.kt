package io.github.handsomevictor.accessmonitor.core.time

import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RetentionTest {

    @Test
    fun `PT-21 清理后没有早于保留期的记录，保留期内的一条不少`() {
        val records = Arb.list(Generators.anyTime, 0..60)
        PropTest.forAll(records, Generators.anyTime, Arb.enum<RetentionPeriod>()) { times, now, period ->
            val kept = Retention.keep(times, now, period) { it }
            val cutoff = Retention.cutoff(now, period)
            assertTrue(kept.all { it >= cutoff })
            assertEquals(times.filter { it >= cutoff }, kept)
            // 清理两次和清理一次一样。
            assertEquals(kept, Retention.keep(kept, now, period) { it })
            // 保留期的起点不晚于"现在"。
            assertTrue(cutoff <= now)
        }
    }

    @Test
    fun `PT-21 保留期越长留下的越多`() {
        PropTest.forAll(Arb.list(Generators.time, 0..60), Generators.time) { times, now ->
            val kept = RetentionPeriod.entries.map { Retention.keep(times, now, it) { time -> time }.size }
            assertEquals(kept.sorted(), kept)
        }
    }

    @Test
    fun `刚好在起点上的记录保留，早一毫秒的清掉`() {
        val now = Generators.NOW
        val cutoff = now - 90 * TimeBuckets.DAY
        assertEquals(cutoff, Retention.cutoff(now, RetentionPeriod.DAYS_90))
        assertEquals(listOf(cutoff, now), Retention.keep(listOf(cutoff - 1, cutoff, now), now, RetentionPeriod.DAYS_90) { it })
    }

    @Test
    fun `默认保留 90 天，可选 30、90、365 天`() {
        assertEquals(RetentionPeriod.DAYS_90, RetentionPeriod.DEFAULT)
        assertEquals(listOf(30, 90, 365), RetentionPeriod.entries.map { it.days })
    }

    @Test
    fun `时间极小时不溢出`() {
        assertEquals(Long.MIN_VALUE, Retention.cutoff(Long.MIN_VALUE, RetentionPeriod.DAYS_365))
        assertEquals(Long.MIN_VALUE, Retention.cutoff(Long.MIN_VALUE + 5, RetentionPeriod.DAYS_30))
    }
}
