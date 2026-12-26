package io.github.handsomevictor.accessmonitor.core.detail

import io.github.handsomevictor.accessmonitor.core.detail.DetailSummary.Alert
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DetailSummaryTest {

    private val p = "android.permission."
    private val none = PermissionSections(emptyList(), emptyList(), emptyList())

    private fun sections(vararg permissions: Pair<String, Boolean>) = PermissionSections.build(
        permissions = permissions.associate { (name, granted) -> p + name to PermissionState(granted, Protection.DANGEROUS) },
        ops = emptyMap(),
        deniedSince = emptyMap(),
    )

    @Test
    fun `什么都没有 - 零条提示，没有最严重的，没有类别`() {
        assertEquals(DetailSummary.EMPTY, DetailSummary.build(emptyList(), none, emptyList()))
    }

    @Test
    fun `信任的提示单独数，不算进没处理的，也不会是最严重的那一条`() {
        val summary = DetailSummary.build(
            alerts = listOf(
                Alert(RuleId.R05, Severity.HIGH, trusted = true),
                Alert(RuleId.R14, Severity.LOW, trusted = false),
                Alert(RuleId.R08, Severity.MEDIUM, trusted = false),
            ),
            sections = none,
            special = emptyList(),
        )
        assertEquals(2, summary.open)
        assertEquals(1, summary.trusted)
        assertEquals(Alert(RuleId.R08, Severity.MEDIUM, trusted = false), summary.top)
    }

    @Test
    fun `全都信任了 - 没有最严重的那一条`() {
        val summary = DetailSummary.build(listOf(Alert(RuleId.R05, Severity.HIGH, trusted = true)), none, emptyList())
        assertEquals(0, summary.open)
        assertEquals(1, summary.trusted)
        assertNull(summary.top)
    }

    @Test
    fun `一样严重时取规则编号小的`() {
        val summary = DetailSummary.build(
            alerts = listOf(Alert(RuleId.R09, Severity.MEDIUM, false), Alert(RuleId.R06, Severity.MEDIUM, false)),
            sections = none,
            special = emptyList(),
        )
        assertEquals(RuleId.R06, summary.top?.rule)
    }

    @Test
    fun `类别只算已经授予的权限，按固定的顺序，不重复`() {
        val summary = DetailSummary.build(
            alerts = emptyList(),
            sections = sections(
                "RECORD_AUDIO" to true,
                "ACCESS_FINE_LOCATION" to true,
                "ACCESS_COARSE_LOCATION" to true,
                "CAMERA" to false,
                // 归不了类的权限不出现在摘要里。
                "POST_NOTIFICATIONS" to true,
            ),
            special = emptyList(),
        )
        assertEquals(listOf(DataCategory.LOCATION, DataCategory.MICROPHONE), summary.granted)
    }

    @Test
    fun `开着的特殊权限也算类别，没有对应类别的不算`() {
        val summary = DetailSummary.build(
            alerts = emptyList(),
            sections = sections("CAMERA" to true, "READ_MEDIA_IMAGES" to false),
            special = listOf(SpecialAccessType.ALL_FILES, SpecialAccessType.ACCESSIBILITY, SpecialAccessType.USAGE_ACCESS),
        )
        assertEquals(listOf(DataCategory.CAMERA, DataCategory.STORAGE, DataCategory.USAGE_STATS), summary.granted)
    }

    @Test
    fun `PT-35 任意的提示 - 两个数加起来是总数，最严重的那一条不比任何没信任的轻`() {
        val alert = Arb.bind(Arb.enum<RuleId>(), Arb.enum<Severity>(), Arb.boolean()) { rule, severity, trusted -> Alert(rule, severity, trusted) }
        // 一条规则对一个 App 最多一条提示。
        val alerts = Arb.list(alert, 0..12).map { list -> list.distinctBy { it.rule } }
        PropTest.forAll(alerts, Arb.set(Arb.enum<SpecialAccessType>(), 0..5)) { input, special ->
            val summary = DetailSummary.build(input, none, special)
            assertEquals(input.size, summary.open + summary.trusted)
            val open = input.filterNot { it.trusted }
            assertEquals(open.isEmpty(), summary.top == null)
            summary.top?.let { top ->
                assertTrue(top in open)
                assertTrue(open.all { it.severity <= top.severity })
            }
            // 类别不重复，并且是按固定顺序排的。
            assertEquals(summary.granted.distinct().sorted(), summary.granted)
        }
    }
}
