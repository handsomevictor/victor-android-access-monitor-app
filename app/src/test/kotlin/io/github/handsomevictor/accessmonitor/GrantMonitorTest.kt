package io.github.handsomevictor.accessmonitor

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 授权状态: 什么时候去看、看到变化以后做什么。 */
@RunWith(AndroidJUnit4::class)
class GrantMonitorTest {

    private val scope = CoroutineScope(Job())
    private var current = Grants(appOpsStats = false, usageAccess = false, notifications = false)
    private var reads = 0
    private var refreshes = 0
    private var failure: RuntimeException? = null

    // 读也放在主线程上: 测试里一步一步走，不用等别的线程。
    private val monitor = GrantMonitor(
        scope = scope,
        read = {
            reads++
            failure?.let { throw it }
            current
        },
        onGained = { refreshes++ },
        dispatcher = Dispatchers.Main,
    )

    @After
    fun close() = scope.cancel()

    private fun check(): Grants? {
        monitor.check()
        shadowOf(Looper.getMainLooper()).idle()
        return monitor.state.value
    }

    @Test
    fun `还没看过是 null；看一次以后是系统现在的状态`() {
        assertNull(monitor.state.value)
        assertEquals(current, check())
        assertEquals(1, reads)
    }

    @Test
    fun `第一次看到已经有授权 - 不触发刷新`() {
        current = Grants(appOpsStats = true, usageAccess = true, notifications = true)
        val _ = check()
        assertEquals(0, refreshes)
    }

    @Test
    fun `读数据要用的授权从没有变成有 - 马上刷新一次`() {
        val _ = check()
        current = current.copy(usageAccess = true)
        assertEquals(current, check())
        assertEquals(1, refreshes)
        // 状态没再变: 不重复刷新。
        val _ = check()
        assertEquals(1, refreshes)
        current = current.copy(appOpsStats = true)
        val _ = check()
        assertEquals(2, refreshes)
    }

    @Test
    fun `只有通知的授权变了，或者授权被收回 - 不刷新`() {
        current = Grants(appOpsStats = true, usageAccess = true, notifications = false)
        val _ = check()
        current = current.copy(notifications = true)
        assertEquals(current, check())
        current = current.copy(usageAccess = false)
        assertEquals(current, check())
        assertEquals(0, refreshes)
    }

    @Test
    fun `上一次还没看完 - 不重复看`() {
        monitor.check()
        monitor.check()
        monitor.check()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, reads)
        val _ = check()
        assertEquals(2, reads)
    }

    @Test
    fun `系统读取时出错 - 保持原来的状态，下次还能再看`() {
        val first = check()
        failure = IllegalStateException("boom")
        current = current.copy(usageAccess = true)
        assertEquals(first, check())
        failure = null
        assertEquals(current, check())
        assertEquals(1, refreshes)
    }

    @Test
    fun `横幅关掉以后记着`() {
        assertEquals(false, monitor.bannerDismissed.value)
        monitor.dismissBanner()
        assertEquals(true, monitor.bannerDismissed.value)
    }
}
