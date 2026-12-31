package io.github.handsomevictor.accessmonitor.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 这个模块自己的文字（抓包的通知）也守 `docs/DESIGN.md` 的文案规矩。
 *
 * `:app` 的文字由它自己的 `StringResourcesTest` 管，那边读不到这里的资源，所以这里照同样的规矩再查一遍。
 * 直接读两份文字资源，不启动 Android。
 */
class CaptureStringsTest {

    private val english = load("src/main/res/values/strings.xml")
    private val chinese = load("src/main/res/values-zh-rCN/strings.xml")

    private fun load(path: String): Map<String, String> {
        val file = File(path)
        assertTrue("找不到 ${file.absolutePath}", file.isFile)
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        val entries = LinkedHashMap<String, String>()
        val nodes = root.childNodes
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as? Element ?: continue
            assertEquals("只该有普通的文字: ${element.getAttribute("name")}", "string", element.tagName)
            assertTrue("重复的名字", entries.put(element.getAttribute("name"), element.textContent) == null)
        }
        return entries
    }

    private fun placeholders(text: String): List<String> = Regex("""%(?:\d+\$)?[sdf]""").findAll(text).map { it.value }.sorted().toList()

    private fun offenders(texts: Map<String, String>, pattern: Regex): List<String> =
        texts.filterValues { pattern.containsMatchIn(it) }.map { "${it.key}: ${it.value}" }

    @Test
    fun `两份文字一一对应，占位符一样`() {
        assertEquals(english.keys, chinese.keys)
        assertEquals(
            setOf(
                "capture_channel_name", "capture_channel_description", "capture_notification_title",
                "capture_notification_until", "capture_notification_unlimited", "capture_notification_stop",
            ),
            english.keys,
        )
        for ((name, text) in english) assertEquals(name, placeholders(text), placeholders(chinese.getValue(name)))
    }

    @Test
    fun `名字都以 capture_ 开头，和别的模块的文字不会重名`() {
        // 同名的资源打包时后一个会悄悄盖掉前一个。`:app` 里抓包页的文字也以 capture_ 开头，
        // 所以这里的名字再限定成"通知类别"和"通知"两组。
        assertTrue(english.keys.all { it.startsWith("capture_channel_") || it.startsWith("capture_notification_") })
        val appStrings = File("../app/src/main/res/values/strings.xml")
        assertTrue(appStrings.isFile)
        val appNames = Regex("""name="([^"]+)"""").findAll(appStrings.readText()).map { it.groupValues[1] }.toSet()
        assertEquals(emptySet<String>(), english.keys intersect appNames)
    }

    @Test
    fun `英文里没有汉字，中文里每一条都有汉字`() {
        val cjk = Regex("""[\u4e00-\u9fff]""")
        assertEquals(emptyList<String>(), offenders(english, cjk))
        assertEquals(emptyList<String>(), chinese.filterValues { !cjk.containsMatchIn(it) }.keys.toList())
    }

    @Test
    fun `中文用全角标点，说应用不说 App`() {
        val halfWidth = Regex("""[\u4e00-\u9fff）”][,;:?!()]|[,;:?!()][\u4e00-\u9fff（“]""")
        assertEquals(emptyList<String>(), offenders(chinese, halfWidth))
        assertEquals(emptyList<String>(), offenders(chinese, Regex("""\bApps?\b""")))
    }

    @Test
    fun `不用感叹号，不用吓人的词，不出现技术原名`() {
        val alarming = Regex("""[!！]|可疑|危险|恶意|警告|警报|suspicious|dangerous|malicious|threat|warning""", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), offenders(english + chinese.mapKeys { it.key + "（中文）" }, alarming))
        val technical = Regex("""VPN|VpnService|UID|TLS|SNI|DNS|TCP|UDP""")
        assertEquals(emptyList<String>(), offenders(english + chinese.mapKeys { it.key + "（中文）" }, technical))
    }

    @Test
    fun `中文里写着时刻的句子 - 时刻在一句的开头`() {
        // 时刻写出来可能以"下午"开头，也可能以数字开头。放在句子中间时，前面留不留空格总有一种不对。
        assertTrue(chinese.getValue("capture_notification_until").startsWith("%1\$s"))
    }
}
