package io.github.handsomevictor.accessmonitor.data.gateway

import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import org.junit.Assert.assertEquals
import org.junit.Test

/** 纯函数的测试，不需要模拟系统。 */
class NormalizeTest {

    private fun op(
        uid: Int = 10_001,
        pkg: String = "com.example.one",
        op: String = "android:camera",
        mode: Int = 0,
        fg: Long = -1,
        bg: Long = -1,
        reject: Long = -1,
        duration: Long = -1,
        running: Boolean = false,
    ) = RawOp(uid, pkg, op, mode, fg, bg, reject, duration, running)

    private val watched = setOf("android:camera", "android:record_audio")

    @Test
    fun `访问记录 - 系统的 -1 和 0 换成没有，时长的 0 保留`() {
        val result = Normalize.ops(
            listOf(
                op(fg = 5_000, bg = -1, reject = 0, duration = 0, running = true),
                op(op = "android:record_audio", fg = -1, bg = 0, reject = 7_000, duration = -1),
            ),
            userId = 0,
            watched = watched,
        )
        assertEquals(
            mapOf(
                "com.example.one" to mapOf(
                    "android:camera" to OpAccess(OpMode.ALLOWED, lastAccessForeground = 5_000, lastDurationMs = 0, running = true),
                    "android:record_audio" to OpAccess(OpMode.ALLOWED, lastReject = 7_000),
                ),
            ),
            result,
        )
    }

    @Test
    fun `访问记录 - 只留当前用户空间的，只留关心的操作，重复的取第一条`() {
        val raw = listOf(
            op(uid = 10_001, fg = 1_000),
            op(uid = 1_010_001, pkg = "com.example.work", fg = 2_000),
            op(uid = 1_000, pkg = "com.example.system", fg = 3_000),
            op(uid = -1, pkg = "com.example.invalid", fg = 4_000),
            op(op = "android:vibrate", fg = 5_000),
            op(uid = 10_001, fg = 9_000),
        )
        assertEquals(setOf("com.example.one", "com.example.system"), Normalize.ops(raw, userId = 0, watched = watched).keys)
        assertEquals(1_000L, Normalize.ops(raw, 0, watched).getValue("com.example.one").getValue("android:camera").lastAccessForeground)
        assertEquals(setOf("android:camera"), Normalize.ops(raw, 0, watched).getValue("com.example.one").keys)
        assertEquals(setOf("com.example.work"), Normalize.ops(raw, userId = 10, watched = watched).keys)
        assertEquals(emptyMap<String, Map<String, OpAccess>>(), Normalize.ops(raw, userId = 5, watched = watched))
    }

    @Test
    fun `模式 - 五种都认，不认识的数字算未知`() {
        assertEquals(
            listOf(OpMode.ALLOWED, OpMode.IGNORED, OpMode.ERRORED, OpMode.DEFAULT, OpMode.FOREGROUND, OpMode.UNKNOWN, OpMode.UNKNOWN),
            listOf(0, 1, 2, 3, 4, 5, -1).map(Normalize::mode),
        )
        assertEquals(listOf(true, true, false, false, false, false), listOf(0 to false, 3 to true, 3 to false, 1 to true, 2 to true, 4 to true).map { Normalize.modeEnabled(it.first, it.second) })
    }

    @Test
    fun `用户空间 - UID 除以十万`() {
        assertEquals(listOf(0, 0, 0, 10, 10, -1), listOf(0, 10_001, 99_999, 1_000_000, 1_010_001, -1).map(Normalize::userOf))
    }

    @Test
    fun `流量 - 按 UID 和网络合计，前台后台分开，其他用户空间和负数 UID 不要，全是 0 的不要`() {
        val raw = listOf(
            RawNet(10_001, NetworkType.WIFI, foreground = true, rxBytes = 10, txBytes = 1),
            RawNet(10_001, NetworkType.WIFI, foreground = true, rxBytes = 20, txBytes = 2),
            RawNet(10_001, NetworkType.WIFI, foreground = false, rxBytes = 300, txBytes = 30),
            RawNet(10_001, NetworkType.MOBILE, foreground = false, rxBytes = 4_000, txBytes = 400),
            RawNet(10_002, NetworkType.WIFI, foreground = false, rxBytes = 0, txBytes = 0),
            RawNet(1_010_001, NetworkType.WIFI, foreground = true, rxBytes = 9, txBytes = 9),
            RawNet(-4, NetworkType.WIFI, foreground = true, rxBytes = 9, txBytes = 9),
            RawNet(1_000, NetworkType.WIFI, foreground = false, rxBytes = -5, txBytes = 7),
        )
        assertEquals(
            listOf(
                NetUsage(10_001, 100, 200, NetworkType.WIFI, rxForeground = 30, txForeground = 3, rxBackground = 300, txBackground = 30),
                NetUsage(10_001, 100, 200, NetworkType.MOBILE, rxBackground = 4_000, txBackground = 400),
                NetUsage(1_000, 100, 200, NetworkType.WIFI, txBackground = 7),
            ),
            Normalize.net(raw, userId = 0, startTime = 100, endTime = 200),
        )
    }

    @Test
    fun `流量 - 相加超出范围时封顶`() {
        val raw = listOf(
            RawNet(10_001, NetworkType.WIFI, foreground = false, rxBytes = Long.MAX_VALUE, txBytes = 1),
            RawNet(10_001, NetworkType.WIFI, foreground = false, rxBytes = Long.MAX_VALUE, txBytes = 1),
        )
        assertEquals(
            listOf(NetUsage(10_001, 0, 1, NetworkType.WIFI, rxBackground = Long.MAX_VALUE, txBackground = 2)),
            Normalize.net(raw, userId = 0, startTime = 0, endTime = 1),
        )
    }

    @Test
    fun `使用情况 - 最后使用时间是 0 换成没有，起止时间不成立的丢掉，负的时长按 0 算`() {
        val raw = listOf(
            RawUsage("com.example.one", 1_000, 2_000, totalTimeInForeground = 50, totalTimeForegroundService = 5, lastTimeUsed = 1_500),
            RawUsage("com.example.never", 1_000, 2_000, totalTimeInForeground = 0, totalTimeForegroundService = 0, lastTimeUsed = 0),
            RawUsage("com.example.negative", 1_000, 2_000, totalTimeInForeground = -3, totalTimeForegroundService = -1, lastTimeUsed = -1),
            RawUsage("com.example.empty", 2_000, 2_000, 1, 1, 1),
            RawUsage("com.example.backwards", 3_000, 2_000, 1, 1, 1),
            RawUsage("com.example.epoch", 0, 2_000, 1, 1, 1),
        )
        assertEquals(
            listOf(
                UsageDay("com.example.one", 1_000, 2_000, foregroundMs = 50, foregroundServiceMs = 5, lastUsed = 1_500),
                UsageDay("com.example.never", 1_000, 2_000, foregroundMs = 0, foregroundServiceMs = 0, lastUsed = null),
                UsageDay("com.example.negative", 1_000, 2_000, foregroundMs = 0, foregroundServiceMs = 0, lastUsed = null),
            ),
            Normalize.usage(raw),
        )
    }

    @Test
    fun `通知读取 - 从冒号隔开的组件名里取出包名`() {
        assertEquals(
            setOf("com.example.one", "com.example.two"),
            Normalize.packagesOfComponents("com.example.one/.Listener:com.example.two/com.example.two.Other:com.example.one/.Second"),
        )
        assertEquals(emptySet<String>(), Normalize.packagesOfComponents(null))
        assertEquals(emptySet<String>(), Normalize.packagesOfComponents(""))
        assertEquals(setOf("com.example.one"), Normalize.packagesOfComponents(":com.example.one/.A::"))
    }
}
