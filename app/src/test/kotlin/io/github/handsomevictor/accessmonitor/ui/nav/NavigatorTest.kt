package io.github.handsomevictor.accessmonitor.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 导航的规则: 现在在哪、按返回去哪。不需要界面就能测。 */
class NavigatorTest {

    private val everyRoute = Route.tabs +
        listOf(Route.Settings, Route.Diagnostics, Route.TrustList, Route.About, Route.HowItWorks, Route.Update, Route.CapturePicker, Route.AppDetail("com.example.app"), Route.CaptureSession(7), Route.CaptureSession(7, "com.example.app"), Route.CaptureSession(8, "com.example.app"), Route.Onboarding(), Route.Onboarding(2))

    @Test
    fun `每个页面存下来再读回来还是它`() {
        for (route in everyRoute) assertEquals(route, Route.decode(route.encode()))
        assertEquals("每个页面的写法都不一样", everyRoute.size, everyRoute.map { it.encode() }.toSet().size)
    }

    @Test
    fun `读不懂的写法返回 null`() {
        for (text in listOf("", "nope", "app:", "Overview", "apps ", "onboarding:", "onboarding:x", "onboarding:-1", "onboarding", "session:", "session:x", "session", "session:7:", "session::com.example.app", "session:x:com.example.app")) {
            assertNull(text, Route.decode(text))
        }
    }

    @Test
    fun `一开始在总览，显示底部导航，没有可退的`() {
        val navigator = Navigator()
        assertEquals(listOf<Route>(Route.Overview), navigator.backStack)
        assertEquals(Route.Overview, navigator.currentTab)
        assertTrue(navigator.showsTabs)
        assertFalse(navigator.back())
        assertEquals(listOf<Route>(Route.Overview), navigator.backStack)
    }

    @Test
    fun `在别的标签上按返回先回总览，再按才没有可退的`() {
        val navigator = Navigator()
        navigator.selectTab(Route.Apps)
        assertEquals(Route.Apps, navigator.currentTab)
        assertEquals(listOf(Route.Overview, Route.Apps), navigator.backStack)

        assertTrue(navigator.back())
        assertEquals(Route.Overview, navigator.currentTab)
        assertFalse(navigator.back())
    }

    @Test
    fun `来回切标签不会越积越多`() {
        val navigator = Navigator()
        for (tab in listOf(Route.Apps, Route.Feed, Route.Capture, Route.Apps, Route.Apps)) navigator.selectTab(tab)
        assertEquals(listOf(Route.Overview, Route.Apps), navigator.backStack)

        navigator.selectTab(Route.Overview)
        assertEquals(listOf<Route>(Route.Overview), navigator.backStack)
    }

    @Test
    fun `进了详情底部导航收起，亮着的标签不变，返回回到列表`() {
        val navigator = Navigator()
        navigator.selectTab(Route.Apps)
        navigator.open(Route.AppDetail("com.example.app"))

        assertFalse(navigator.showsTabs)
        assertEquals(Route.Apps, navigator.currentTab)
        assertEquals(Route.AppDetail("com.example.app"), navigator.current)

        assertTrue(navigator.back())
        assertEquals(Route.Apps, navigator.current)
        assertTrue(navigator.showsTabs)
    }

    @Test
    fun `连点两次只打开一次，不同的页面各算各的`() {
        val navigator = Navigator()
        navigator.open(Route.Settings)
        navigator.open(Route.Settings)
        assertEquals(listOf(Route.Overview, Route.Settings), navigator.backStack)

        navigator.open(Route.AppDetail("com.example.one"))
        navigator.open(Route.AppDetail("com.example.two"))
        assertEquals(4, navigator.backStack.size)
    }

    @Test
    fun `标签页不能用 open 打开`() {
        assertThrows(IllegalArgumentException::class.java) { Navigator().open(Route.Apps) }
    }

    @Test
    fun `读回来的状态第一个不是总览时补上总览`() {
        assertEquals(listOf(Route.Overview, Route.Settings), Navigator(listOf(Route.Settings)).backStack)
        assertEquals(listOf<Route>(Route.Overview), Navigator(emptyList()).backStack)
        assertEquals(listOf(Route.Overview, Route.Apps), Navigator(listOf(Route.Overview, Route.Apps)).backStack)
    }

    @Test
    fun `引导 - 不是标签页，打开以后底部导航收起，返回回到原来的页面`() {
        val navigator = Navigator(listOf(Route.Overview, Route.Onboarding()))
        assertEquals(Route.Onboarding(0), navigator.current)
        assertFalse(navigator.showsTabs)
        assertTrue(navigator.back())
        assertEquals(Route.Overview, navigator.current)

        navigator.open(Route.Settings)
        navigator.open(Route.Onboarding(2))
        assertEquals(listOf(Route.Overview, Route.Settings, Route.Onboarding(2)), navigator.backStack)
        assertTrue(navigator.back())
        assertEquals(Route.Settings, navigator.current)
    }
}
