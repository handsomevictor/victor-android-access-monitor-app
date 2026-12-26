package io.github.handsomevictor.accessmonitor.core.model

import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModelTest {

    @Test
    fun `流量合计 - 任意数值都不会变成负数，也不小于任何一项`() {
        PropTest.forAll(Generators.netUsage(times = Generators.anyTime)) { usage ->
            assertTrue(usage.total >= 0 && usage.background >= 0)
            assertTrue(usage.total >= usage.background)
            for (part in listOf(usage.rxForeground, usage.txForeground, usage.rxBackground, usage.txBackground)) {
                assertTrue(usage.total >= part)
            }
        }
    }

    @Test
    fun `流量合计的例子`() {
        val usage = NetUsage(10_001, 0, 10, NetworkType.WIFI, rxForeground = 1, txForeground = 2, rxBackground = 3, txBackground = 4)
        assertEquals(10, usage.total)
        assertEquals(7, usage.background)
        val huge = usage.copy(rxBackground = Long.MAX_VALUE, txBackground = Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE, huge.background)
        assertEquals(Long.MAX_VALUE, huge.total)
        val negative = usage.copy(rxBackground = -100, txBackground = 4)
        assertEquals(4, negative.background)
        assertEquals(7, negative.total)
    }

    @Test
    fun `最近一次访问取前台和后台里较晚的`() {
        assertNull(OpAccess(OpMode.ALLOWED).lastAccess)
        assertEquals(5L, OpAccess(OpMode.ALLOWED, lastAccessForeground = 5).lastAccess)
        assertEquals(7L, OpAccess(OpMode.ALLOWED, lastAccessBackground = 7).lastAccess)
        assertEquals(7L, OpAccess(OpMode.ALLOWED, lastAccessForeground = 5, lastAccessBackground = 7).lastAccess)
        assertEquals(9L, OpAccess(OpMode.ALLOWED, lastAccessForeground = 9, lastAccessBackground = 7).lastAccess)
    }

    @Test
    fun `快照按包名查`() {
        PropTest.forAll(Generators.snapshot) { snapshot ->
            val byPackage = snapshot.byPackage()
            assertEquals(snapshot.apps.size, byPackage.size)
            for (app in snapshot.apps) assertEquals(app, byPackage[app.packageName])
        }
    }

    @Test
    fun `提示被降级时能看出来`() {
        val evidence = listOf(Evidence.NoLauncherIcon)
        assertTrue(Finding("com.example.app0", RuleId.R03, Severity.INFO, evidence).downgraded)
        assertTrue(!Finding("com.example.app0", RuleId.R03, Severity.HIGH, evidence).downgraded)
        assertTrue(!Finding("com.example.app0", RuleId.R17, Severity.INFO, evidence).downgraded)
    }
}
