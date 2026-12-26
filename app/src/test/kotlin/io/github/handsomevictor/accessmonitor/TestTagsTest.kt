package io.github.handsomevictor.accessmonitor

import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.nav.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 界面元素的固定名字在两个地方各写了一遍: `:app` 的 [TestTags] 和 `:benchmark` 的 `Journeys.kt`
 * （基准是另一个 App，不能共用代码）。这里核对两边一样: 不一样的话基准在设备上才会发现找不到元素。
 */
class TestTagsTest {
    private val benchmarkTags: Map<String, String> = run {
        val file = File("../benchmark/src/main/kotlin/io/github/handsomevictor/accessmonitor/macrobenchmark/Journeys.kt")
        assertTrue("找不到 ${file.absolutePath}", file.isFile)
        val block = file.readText().substringAfter("internal object Tags {").substringBefore("}")
        Regex("""const val (\w+) = "([^"]+)"""").findAll(block).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun `基准里用的名字和界面上的一样`() {
        val expected = mapOf(
            "TAB_APPS" to TestTags.TAB_PREFIX + Route.Apps.encode(),
            "APPS_LIST" to TestTags.APPS_LIST,
            "APP_ROW" to TestTags.APP_ROW,
            "DETAIL_LIST" to TestTags.DETAIL_LIST,
            "ONBOARDING" to TestTags.ONBOARDING,
        )
        assertEquals(expected, benchmarkTags)
    }
}
