package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 计时: 到时间自动停止，和读网卡的线程每一圈该睡多久。 */
class CaptureDeadlineTest {

    @Test
    fun `有时限 - 正好到时间就算到了，之前不算`() {
        val deadline = CaptureDeadline(startedAtMs = 1_000, durationMs = 600_000)
        assertEquals(601_000L, deadline.endsAtMs)
        assertFalse(deadline.isDue(1_000))
        assertFalse(deadline.isDue(600_999))
        assertTrue(deadline.isDue(601_000))
        assertTrue(deadline.isDue(9_000_000))
        assertEquals(600_000L, deadline.remainingMs(1_000))
        assertEquals(1L, deadline.remainingMs(600_999))
        assertEquals(0L, deadline.remainingMs(601_000))
        // 手机睡了很久才醒: 早就过了，剩下的是 0，不是负数。
        assertEquals(0L, deadline.remainingMs(9_000_000))
    }

    @Test
    fun `不限时 - 永远不到，也没有剩余时间`() {
        val deadline = CaptureDeadline(startedAtMs = 1_000, durationMs = null)
        assertNull(deadline.endsAtMs)
        assertFalse(deadline.isDue(Long.MAX_VALUE))
        assertNull(deadline.remainingMs(5_000))
    }

    @Test
    fun `时长必须大于 0；加出来放不下时不会绕成负数`() {
        assertThrows(IllegalArgumentException::class.java) { CaptureDeadline(0, 0) }
        assertThrows(IllegalArgumentException::class.java) { CaptureDeadline(0, -5) }
        val huge = CaptureDeadline(startedAtMs = Long.MAX_VALUE - 10, durationMs = 100)
        assertEquals(Long.MAX_VALUE, huge.endsAtMs)
        assertFalse(huge.isDue(Long.MAX_VALUE - 1))
    }

    @Test
    fun `每个时长选项对应的毫秒数`() {
        assertEquals(600_000L, CaptureRequest(CaptureScope.All, 10).durationMs)
        assertEquals(1_800_000L, CaptureRequest(CaptureScope.All, 30).durationMs)
        assertEquals(3_600_000L, CaptureRequest(CaptureScope.All, 60).durationMs)
        assertNull(CaptureRequest(CaptureScope.All, CaptureDefaults.UNLIMITED).durationMs)
        assertEquals(CaptureDefaults.DEFAULT_DURATION_MINUTES, CaptureRequest(CaptureScope.All).durationMinutes)
        // 不在选项里的时长不接受。
        assertThrows(IllegalArgumentException::class.java) { CaptureRequest(CaptureScope.All, 5) }
        assertThrows(IllegalArgumentException::class.java) { CaptureRequest(CaptureScope.All, -1) }
    }

    // ---------------------------------------------------------------- 每一圈睡多久

    private var flushDueAt = LoopSchedule.NOTHING_DUE

    private fun schedule(durationMs: Long?, housekeepingEveryMs: Long = 10_000) =
        LoopSchedule(CaptureDeadline(0, durationMs), { flushDueAt }, housekeepingEveryMs)

    @Test
    fun `不限时、没有要写的 - 一直睡到有包来`() {
        val schedule = schedule(durationMs = null)
        assertEquals(LoopSchedule.WAIT_FOREVER, schedule.pollTimeoutMs(0))
        assertEquals(LoopSchedule.WAIT_FOREVER, schedule.pollTimeoutMs(999_999_999))
        assertFalse(schedule.deadlineDue(Long.MAX_VALUE))
        assertFalse(schedule.flushDue(Long.MAX_VALUE))
    }

    @Test
    fun `有时限、没有要写的 - 最多睡到该停的时候`() {
        val schedule = schedule(durationMs = 600_000)
        assertEquals(600_000, schedule.pollTimeoutMs(0))
        assertEquals(1_000, schedule.pollTimeoutMs(599_000))
        assertFalse(schedule.deadlineDue(599_999))
        assertTrue(schedule.deadlineDue(600_000))
        assertEquals(0, schedule.pollTimeoutMs(700_000))
    }

    @Test
    fun `有一批记录等着写 - 最多睡到该写的时候；到了就该写`() {
        val schedule = schedule(durationMs = null)
        flushDueAt = 5_000
        assertEquals(5_000, schedule.pollTimeoutMs(0))
        assertEquals(1, schedule.pollTimeoutMs(4_999))
        assertFalse(schedule.flushDue(4_999))
        assertTrue(schedule.flushDue(5_000))
        assertEquals(0, schedule.pollTimeoutMs(9_000))
        // 写完了: 又回到一直睡。
        flushDueAt = LoopSchedule.NOTHING_DUE
        assertFalse(schedule.flushDue(9_000))
        assertEquals(LoopSchedule.WAIT_FOREVER, schedule.pollTimeoutMs(9_000))
    }

    @Test
    fun `两件事都有 - 取早的那个`() {
        val schedule = schedule(durationMs = 3_000)
        flushDueAt = 5_000
        assertEquals(3_000, schedule.pollTimeoutMs(0))
        flushDueAt = 1_000
        assertEquals(1_000, schedule.pollTimeoutMs(0))
    }

    @Test
    fun `很长的等待不会溢出`() {
        val schedule = schedule(durationMs = Long.MAX_VALUE / 2)
        assertEquals(Int.MAX_VALUE, schedule.pollTimeoutMs(0))
    }

    @Test
    fun `清理 - 不占睡眠的时间，醒着的时候最多每隔一段做一次`() {
        val schedule = schedule(durationMs = null, housekeepingEveryMs = 10_000)
        // 清理到没到时间，都不会让线程定时醒来。
        assertEquals(LoopSchedule.WAIT_FOREVER, schedule.pollTimeoutMs(50_000))
        assertFalse(schedule.housekeepingDue(9_999))
        assertTrue(schedule.housekeepingDue(10_000))
        // 刚做过: 要再过一段才做。
        assertFalse(schedule.housekeepingDue(10_001))
        assertFalse(schedule.housekeepingDue(19_999))
        assertTrue(schedule.housekeepingDue(25_000))
        assertFalse(schedule.housekeepingDue(34_999))
        assertTrue(schedule.housekeepingDue(35_000))
    }
}
