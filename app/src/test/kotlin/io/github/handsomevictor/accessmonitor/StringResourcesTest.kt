package io.github.handsomevictor.accessmonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 中英文文案的规矩（`docs/DESIGN.md` 的"文案"）。
 *
 * 直接读两份文字资源，不启动 Android。Lint 已经管"少翻了一条"和"占位符个数不对"，
 * 这里管 Lint 不管的: 用词、标点、语气，以及复数形式齐不齐。
 */
class StringResourcesTest {
    /** 一条文案: 普通的只有一段文字，复数的每种数量一段。 */
    private data class Entry(val name: String, val plural: Boolean, val translatable: Boolean, val texts: Map<String, String>)

    private val english = load("src/main/res/values/strings.xml")
    private val chinese = load("src/main/res/values-zh-rCN/strings.xml")

    private fun load(path: String): Map<String, Entry> {
        val file = File(path)
        assertTrue("找不到 ${file.absolutePath}", file.isFile)
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        val entries = mutableMapOf<String, Entry>()
        val nodes = root.childNodes
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as? Element ?: continue
            val name = element.getAttribute("name")
            val translatable = element.getAttribute("translatable") != "false"
            val entry = when (element.tagName) {
                "string" -> Entry(name, plural = false, translatable, mapOf("" to element.textContent))
                "plurals" -> {
                    val items = element.getElementsByTagName("item")
                    val texts = (0 until items.length).associate {
                        val item = items.item(it) as Element
                        item.getAttribute("quantity") to item.textContent
                    }
                    Entry(name, plural = true, translatable, texts)
                }
                else -> error("没见过的资源类型: ${element.tagName}（$name）")
            }
            assertTrue("重复的名字: $name（$path）", entries.put(name, entry) == null)
        }
        return entries
    }

    private fun Map<String, Entry>.allTexts(): List<Pair<String, String>> =
        values.flatMap { entry -> entry.texts.values.map { entry.name to it } }

    private fun placeholders(text: String): List<String> =
        Regex("""%(?:\d+\$)?[sdf]""").findAll(text).map { it.value }.sorted().toList()

    private fun assertNone(what: String, offenders: List<String>) =
        assertEquals(what, emptyList<String>(), offenders)

    @Test
    fun `两份文案一一对应，标了不翻译的只在英文里`() {
        val toTranslate = english.values.filter { it.translatable }.map { it.name }.toSet()
        assertEquals("中文少了或多了", toTranslate, chinese.keys)
        // 确实读到了东西，不是两个空文件相等。
        assertTrue(toTranslate.size > 300)
        assertTrue(english.values.any { !it.translatable })
    }

    @Test
    fun `每一条的占位符在两种语言里一样`() {
        val offenders = chinese.values.mapNotNull { zh ->
            val en = english.getValue(zh.name)
            val expected = en.texts.values.map(::placeholders).toSet()
            val actual = zh.texts.values.map(::placeholders).toSet()
            // 英文的单数可以不带数字（"1 day" 写成 "a day"），所以只要求中文的每一段都和英文的某一段一样。
            "${zh.name}: 英文 $expected，中文 $actual".takeUnless { expected.containsAll(actual) }
        }
        assertNone("占位符不一样", offenders)
    }

    @Test
    fun `复数的形式齐全`() {
        val offenders = english.values.filter { it.plural }.mapNotNull { en ->
            val zh = chinese.getValue(en.name)
            when {
                !zh.plural -> "${en.name}: 英文是复数，中文不是"
                en.texts.keys != setOf("one", "other") -> "${en.name}: 英文要有 one 和 other，现在是 ${en.texts.keys}"
                // 中文不分单复数，系统只会用 other。
                zh.texts.keys != setOf("other") -> "${en.name}: 中文只要 other，现在是 ${zh.texts.keys}"
                else -> null
            }
        }
        assertNone("复数形式不对", offenders)
        assertTrue(english.values.any { it.plural })
    }

    @Test
    fun `英文里没有汉字，中文里的每一条都有汉字`() {
        val cjk = Regex("""[\u4e00-\u9fff]""")
        // 标了不翻译的不算: 语言的名字用它自己的语言写（"简体中文"）。
        assertNone("英文里混进了汉字", english.filterValues { it.translatable }.allTexts().filter { cjk.containsMatchIn(it.second) }.map { it.first })
        // 只有格式或者技术名词、本来就没有字可翻的。
        val formatOnly = setOf(
            "filter_one", "filter_many", "apps_summary_more", "list_join", "detail_version_value",
            "detail_target_sdk", "about_libraries_license", "when_day_clock", "chart_reading_bar_one", "chart_reading_bar_two",
        )
        val untranslated = chinese.allTexts().filter { !cjk.containsMatchIn(it.second) }.map { it.first }
        assertEquals("中文里没翻译的", formatOnly, untranslated.toSet())
    }

    @Test
    fun `中文用全角标点，说应用不说 App`() {
        val halfWidth = Regex("""[\u4e00-\u9fff）”][,;:?!()]|[,;:?!()][\u4e00-\u9fff（“]""")
        assertNone(
            "汉字旁边用了半角标点",
            chinese.allTexts().filter { halfWidth.containsMatchIn(it.second) }.map { "${it.first}: ${it.second}" },
        )
        // 系统界面的中文说"应用"。指本应用时写名字（访问监控），不写"App"也不写"应用"（会和别的应用分不清）。
        assertNone(
            "中文里写了 App",
            chinese.allTexts().filter { Regex("""\bApps?\b""").containsMatchIn(it.second) }.map { "${it.first}: ${it.second}" },
        )
    }

    @Test
    fun `不用感叹号，不用吓人的词`() {
        // 先说事实，再说为什么值得注意。"检测到可疑行为！"这种写法不要。
        val alarming = Regex("""[!！]|可疑|危险|恶意|警告|警报|suspicious|dangerous|malicious|threat|warning""", RegexOption.IGNORE_CASE)
        val offenders = (english.allTexts() + chinese.allTexts())
            .filter { alarming.containsMatchIn(it.second) }
            .map { "${it.first}: ${it.second}" }
        assertNone("语气不对", offenders)
    }

    @Test
    fun `英文用同一个词指提示`() {
        // 界面上叫 alert。finding 是代码里的叫法，不出现在界面上。
        // （多余的空格不用查: 打包时系统会把连续的空格并成一个，头尾的去掉。）
        assertNone(
            "英文里写了 finding",
            english.allTexts().filter { "finding" in it.second.lowercase() }.map { "${it.first}: ${it.second}" },
        )
    }
}
