package io.github.handsomevictor.accessmonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 基准图够不够（每个页面都有浅色 / 深色、100% / 200% 字体、中文 / 英文）。
 *
 * 只看基准图的文件名。名字的规矩: `<页面>_<状态>_<light|dark>_<en|zh>[_font200]`。
 * 每张图和基准比不比得上，由截图比对（`verifyRoborazziDebug`）管，不在这里。
 */
class ScreenshotCoverageTest {
    private data class Shot(val name: String, val page: String, val dark: Boolean, val chinese: Boolean, val large: Boolean)

    /** 每个页面的图名开头。新页面加在这里；没加的话下面的测试会报"不认识的图"。 */
    private val pages = listOf(
        "onboarding", "overview", "apps", "feed", "detail", "settings", "trust", "about", "how", "diagnostics", "components", "update",
        // 三种图表单独摆出来拍的。
        "charts",
        // 带着外壳（顶栏和底部导航）拍的两个标签页各算一个页面: 总览，和抓包。
        "shell_overview", "shell_capture",
        // 抓包页（开始之前、正在抓、停了以后、以前的抓包），挑应用的页面，和一次抓包的结果页。
        "capture", "picker", "session",
    )

    private val pattern = Regex("""^(.+)_(light|dark)_(en|zh)(_font200)?$""")

    private val files: List<String> = run {
        val directory = File("src/test/screenshots")
        assertTrue("找不到 ${directory.absolutePath}", directory.isDirectory)
        directory.listFiles().orEmpty().map { it.name }.sorted()
    }

    private val shots: List<Shot> = files.filter { it.endsWith(".png") }.mapNotNull { file ->
        val name = file.removeSuffix(".png")
        val match = pattern.matchEntire(name) ?: return@mapNotNull null
        val page = pages.firstOrNull { name.startsWith(it + "_") } ?: return@mapNotNull null
        Shot(name, page, dark = match.groupValues[2] == "dark", chinese = match.groupValues[3] == "zh", large = match.groupValues[4].isNotEmpty())
    }

    @Test
    fun `每张基准图的名字都合规矩，属于一个认识的页面`() {
        val unknown = files - shots.map { it.name + ".png" }.toSet()
        assertEquals("名字不合规矩，或者不属于任何一个页面", emptyList<String>(), unknown)
        assertTrue(shots.size >= 60)
    }

    @Test
    fun `每个页面都有浅色和深色`() {
        val missing = pages.flatMap { page ->
            val own = shots.filter { it.page == page }
            listOfNotNull(
                "$page: 没有浅色".takeUnless { own.any { !it.dark } },
                "$page: 没有深色".takeUnless { own.any { it.dark } },
            )
        }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun `每个页面的中文和英文都有正常字体和 200 字体`() {
        // 两种语言在大字体下的毛病不一样: 英文是长单词放不下，中文是行数变多。所以两种都要有 200% 的图。
        val missing = pages.flatMap { page ->
            val own = shots.filter { it.page == page }
            listOfNotNull(
                "$page: 没有英文 100%".takeUnless { own.any { !it.chinese && !it.large } },
                "$page: 没有英文 200%".takeUnless { own.any { !it.chinese && it.large } },
                "$page: 没有中文 100%".takeUnless { own.any { it.chinese && !it.large } },
                "$page: 没有中文 200%".takeUnless { own.any { it.chinese && it.large } },
            )
        }
        assertEquals(emptyList<String>(), missing)
    }
}
