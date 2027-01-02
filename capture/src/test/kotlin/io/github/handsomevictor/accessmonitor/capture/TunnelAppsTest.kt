package io.github.handsomevictor.accessmonitor.capture

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 抓包的范围怎么写进 VPN 的配置。
 *
 * 真的 VPN 配置在这里建不出来，所以测的是"对配置调了哪些、按什么顺序"。包名都是编的。
 */
@RunWith(AndroidJUnit4::class)
class TunnelAppsTest {

    private val own = "com.example.watcher"

    /** 记下每一次调用。[missing] 里的应用没装在手机上。 */
    private class RecordingSink(private val missing: Set<String> = emptySet()) : TunnelApps.Sink {
        val calls = mutableListOf<String>()

        override fun allow(packageName: String) {
            calls += "allow $packageName"
            if (packageName in missing) throw PackageManager.NameNotFoundException(packageName)
        }

        override fun disallow(packageName: String) {
            calls += "disallow $packageName"
            if (packageName in missing) throw PackageManager.NameNotFoundException(packageName)
        }

        /** 真的加进了配置的（没有抛异常的）。 */
        val added: List<String> get() = calls.filter { it.substringAfter(' ') !in missing }
    }

    @Test
    fun `全部应用 - 两份名单都不填`() {
        val sink = RecordingSink()
        assertNull(TunnelApps.apply(CaptureScope.All, own, sink))
        assertTrue(sink.calls.isEmpty())
    }

    @Test
    fun `只抓选中的 - 只填允许名单，本应用自己也加进去`() {
        val sink = RecordingSink()
        assertNull(TunnelApps.apply(CaptureScope.Selected(linkedSetOf("com.example.a", "com.example.b")), own, sink))
        assertEquals(listOf("allow com.example.a", "allow com.example.b", "allow $own"), sink.calls)
    }

    @Test
    fun `只抓选中的 - 选中的里已经有本应用时不重复加；卸载了的跳过；一个都没装就不该开始`() {
        val withOwn = RecordingSink()
        assertNull(TunnelApps.apply(CaptureScope.Selected(linkedSetOf("com.example.a", own)), own, withOwn))
        assertEquals(listOf("allow com.example.a", "allow $own"), withOwn.calls)

        val oneGone = RecordingSink(missing = setOf("com.example.gone"))
        assertNull(TunnelApps.apply(CaptureScope.Selected(linkedSetOf("com.example.gone", "com.example.a")), own, oneGone))
        assertEquals(listOf("allow com.example.a", "allow $own"), oneGone.added)

        val allGone = RecordingSink(missing = setOf("com.example.gone", "com.example.gone2"))
        assertEquals(
            StartRefusal.NO_APP_TO_CAPTURE,
            TunnelApps.apply(CaptureScope.Selected(setOf("com.example.gone", "com.example.gone2")), own, allGone),
        )
        assertTrue(allGone.added.isEmpty())
    }

    @Test
    fun `除了指定的 - 只填排除名单，一次允许都不调`() {
        val sink = RecordingSink()
        assertNull(TunnelApps.apply(CaptureScope.AllExcept(linkedSetOf("com.example.a", "com.example.b")), own, sink))
        assertEquals(listOf("disallow com.example.a", "disallow com.example.b"), sink.calls)
    }

    @Test
    fun `除了指定的 - 本应用自己就算在名单里也不排除`() {
        val sink = RecordingSink()
        assertNull(TunnelApps.apply(CaptureScope.AllExcept(linkedSetOf(own, "com.example.a")), own, sink))
        assertEquals(listOf("disallow com.example.a"), sink.calls)

        val onlyOwn = RecordingSink()
        assertNull(TunnelApps.apply(CaptureScope.AllExcept(setOf(own)), own, onlyOwn))
        assertTrue(onlyOwn.calls.isEmpty())
    }

    @Test
    fun `除了指定的 - 卸载了的跳过；要排除的一个都没装时照常开始，就是抓全部应用`() {
        val oneGone = RecordingSink(missing = setOf("com.example.gone"))
        assertNull(TunnelApps.apply(CaptureScope.AllExcept(linkedSetOf("com.example.gone", "com.example.a")), own, oneGone))
        assertEquals(listOf("disallow com.example.a"), oneGone.added)

        val allGone = RecordingSink(missing = setOf("com.example.gone", "com.example.gone2"))
        assertNull(TunnelApps.apply(CaptureScope.AllExcept(setOf("com.example.gone", "com.example.gone2")), own, allGone))
        assertTrue(allGone.added.isEmpty())
    }

    @Test
    fun `哪一种范围都不会两份名单一起填`() {
        val names = linkedSetOf("com.example.a", "com.example.gone", own)
        for (scope in listOf(CaptureScope.All, CaptureScope.Selected(names), CaptureScope.AllExcept(names))) {
            val sink = RecordingSink(missing = setOf("com.example.gone"))
            TunnelApps.apply(scope, own, sink)
            val kinds = sink.calls.map { it.substringBefore(' ') }.toSet()
            assertTrue("$scope: $kinds", kinds.size <= 1)
        }
    }
}
