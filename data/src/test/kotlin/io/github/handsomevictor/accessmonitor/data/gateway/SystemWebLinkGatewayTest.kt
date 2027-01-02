package io.github.handsomevictor.accessmonitor.data.gateway

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.capture.WebBrowsers
import io.github.handsomevictor.accessmonitor.core.capture.WebLinkHandlers
import io.github.handsomevictor.accessmonitor.core.model.Reading
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 谁能打开任意网页链接，用 Robolectric 模拟的系统来测。包名和网站名都是编的。 */
@RunWith(AndroidJUnit4::class)
class SystemWebLinkGatewayTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val pm = shadowOf(context.packageManager)

    /** 给 [pkg] 加一个能从别的应用叫起来的入口。[entry] 让一个应用可以有几个入口。 */
    private fun activity(pkg: String, entry: String = "Main", launchable: Boolean = true, filter: IntentFilter.() -> Unit) {
        val component = ComponentName(pkg, "$pkg.$entry")
        check(pm.addActivityIfNotPresent(component).packageName == pkg)
        pm.addIntentFilterForActivity(
            component,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (launchable) addCategory(Intent.CATEGORY_DEFAULT)
                filter()
            },
        )
    }

    private fun read(): WebLinkHandlers = (SystemWebLinkGateway(context).handlers() as Reading.Ok).value

    @Test
    fun `什么应用都接不了网页链接 - 两份都是空的，不是读不到`() {
        assertEquals(Reading.Ok(WebLinkHandlers(emptySet(), emptySet())), SystemWebLinkGateway(context).handlers())
    }

    @Test
    fun `能接任意链接的都列出来，不只是默认的那一个；两种链接各列各的`() {
        activity("com.example.browser") { addDataScheme("http"); addDataScheme("https") }
        activity("com.example.otherbrowser") { addDataScheme("http"); addDataScheme("https") }
        activity("com.example.plainonly") { addDataScheme("http") }
        activity("com.example.secureonly") { addDataScheme("https") }
        // 两种链接分在两个入口里接的，也是两种都能接。
        activity("com.example.split", entry = "Plain") { addDataScheme("http") }
        activity("com.example.split", entry = "Secure") { addDataScheme("https") }

        val handlers = read()
        assertEquals(setOf("com.example.browser", "com.example.otherbrowser", "com.example.plainonly", "com.example.split"), handlers.http)
        assertEquals(setOf("com.example.browser", "com.example.otherbrowser", "com.example.secureonly", "com.example.split"), handlers.https)
        assertEquals(setOf("com.example.browser", "com.example.otherbrowser", "com.example.split"), WebBrowsers.of(handlers))
    }

    @Test
    fun `只声明了自己那几个网站的应用不算`() {
        activity("com.example.shop") {
            addDataScheme("http")
            addDataScheme("https")
            addDataAuthority("shop.example.com", null)
        }
        activity("com.example.browser") { addDataScheme("http"); addDataScheme("https") }

        val handlers = read()
        assertEquals(setOf("com.example.browser"), handlers.http)
        assertEquals(setOf("com.example.browser"), handlers.https)
    }

    @Test
    fun `接别的东西的应用不算 - 别的协议、不能从网页打开的、别的应用叫不起来的`() {
        activity("com.example.mail") { addDataScheme("mailto") }
        activity("com.example.hidden", launchable = false) { addDataScheme("http"); addDataScheme("https") }
        val notBrowsable = ComponentName("com.example.viewer", "com.example.viewer.Main")
        check(pm.addActivityIfNotPresent(notBrowsable).packageName == "com.example.viewer")
        pm.addIntentFilterForActivity(
            notBrowsable,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("http")
                addDataScheme("https")
            },
        )

        assertEquals(WebLinkHandlers(emptySet(), emptySet()), read())
    }
}
