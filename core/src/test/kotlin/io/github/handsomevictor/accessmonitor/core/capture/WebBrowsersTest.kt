package io.github.handsomevictor.accessmonitor.core.capture

import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 哪些应用算浏览器。包名都是编的。 */
class WebBrowsersTest {

    private val browser = "com.example.browser"
    private val other = "com.example.otherbrowser"
    private val plain = "com.example.plainonly"
    private val secure = "com.example.secureonly"

    @Test
    fun `两种链接都能打开的才算浏览器`() {
        assertEquals(setOf(browser), WebBrowsers.of(WebLinkHandlers(http = setOf(browser), https = setOf(browser))))
        assertEquals(
            setOf(browser, other),
            WebBrowsers.of(WebLinkHandlers(http = setOf(browser, other, plain), https = setOf(secure, other, browser))),
        )
    }

    @Test
    fun `只接一种链接的不算`() {
        assertEquals(emptySet<String>(), WebBrowsers.of(WebLinkHandlers(http = setOf(plain), https = setOf(secure))))
        assertEquals(emptySet<String>(), WebBrowsers.of(WebLinkHandlers(http = setOf(plain), https = emptySet())))
        assertEquals(emptySet<String>(), WebBrowsers.of(WebLinkHandlers(http = emptySet(), https = setOf(secure))))
    }

    @Test
    fun `谁都不接，或者有一样没问到 - 一个都不算`() {
        assertEquals(emptySet<String>(), WebBrowsers.of(WebLinkHandlers(emptySet(), emptySet())))
        assertEquals(emptySet<String>(), WebBrowsers.of(WebLinkHandlers.UNKNOWN))
        assertEquals(emptySet<String>(), WebBrowsers.of(WebLinkHandlers(http = null, https = setOf(browser))))
        assertEquals(emptySet<String>(), WebBrowsers.of(WebLinkHandlers(http = setOf(browser), https = null)))
    }

    @Test
    fun `PT-66 浏览器 - 算出来的每一个都在两份名单里；两份名单对调结果不变；有一样没问到就是空的`() {
        val names = Arb.set(Arb.element(browser, other, plain, secure, "com.example.e"), 0..5).orNull(0.2)
        PropTest.forAll(names, names) { http, https ->
            val browsers = WebBrowsers.of(WebLinkHandlers(http, https))
            assertEquals(browsers, WebBrowsers.of(WebLinkHandlers(https, http)))
            if (http == null || https == null) {
                assertTrue(browsers.isEmpty())
            } else {
                assertTrue(browsers.all { it in http && it in https })
                assertEquals((http + https).filter { it in http && it in https }.toSet(), browsers)
            }
        }
    }
}
