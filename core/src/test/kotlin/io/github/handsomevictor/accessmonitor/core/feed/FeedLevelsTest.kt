package io.github.handsomevictor.accessmonitor.core.feed

import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.rules.RuleEngine
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures
import io.github.handsomevictor.accessmonitor.core.rules.TimedChange
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FeedLevelsTest {

    private val app = "com.example.chat"
    private val old = setOf("aa11")
    private val new = setOf("bb22")

    private fun level(change: FeedChange, packageName: String = app, isSystem: Boolean = false) =
        FeedLevels.severityOf(change, packageName, isSystem)

    @Test
    fun `签名整个换了标高；只是多了少了签名者、有一次没读到的不标`() {
        assertEquals(RuleId.R04, FeedLevels.ruleOf(FeedChange.Signature(SignatureShift.REPLACED, old, new)))
        assertEquals(Severity.HIGH, level(FeedChange.Signature(SignatureShift.REPLACED, old, new)))
        for (shift in SignatureShift.entries - SignatureShift.REPLACED) {
            assertNull(level(FeedChange.Signature(shift, old, old + new)), shift.name)
        }
    }

    @Test
    fun `新开启无障碍、通知读取、设备管理员、所有文件标中；悬浮窗、使用情况访问标低`() {
        val expected = mapOf(
            SpecialAccessType.ACCESSIBILITY to (RuleId.R05 to Severity.MEDIUM),
            SpecialAccessType.NOTIFICATION_LISTENER to (RuleId.R06 to Severity.MEDIUM),
            SpecialAccessType.DEVICE_ADMIN to (RuleId.R07 to Severity.MEDIUM),
            SpecialAccessType.ALL_FILES to (RuleId.R09 to Severity.MEDIUM),
            SpecialAccessType.OVERLAY to (RuleId.R14 to Severity.LOW),
            SpecialAccessType.USAGE_ACCESS to (RuleId.R16 to Severity.LOW),
        )
        for ((type, pair) in expected) {
            val change = FeedChange.Special(type, enabled = true)
            assertEquals(pair.first, FeedLevels.ruleOf(change), type.name)
            assertEquals(pair.second, level(change), type.name)
        }
        assertEquals(expected.keys, FeedLevels.SPECIAL_RULES.keys)
    }

    @Test
    fun `关掉特殊权限不标；没有对应规则的特殊权限不标`() {
        for (type in SpecialAccessType.entries) {
            assertNull(level(FeedChange.Special(type, enabled = false)), type.name)
        }
        // 输入法那条规则还要看是不是第三方、能不能联网，光凭"开启了"定不了。
        for (type in SpecialAccessType.entries - FeedLevels.SPECIAL_RULES.keys) {
            assertNull(level(FeedChange.Special(type, enabled = true)), type.name)
        }
    }

    @Test
    fun `安装、卸载、更新、权限、后台访问、应用信息都不标`() {
        val version = FeedVersion("1.0", 1)
        val plain = listOf(
            FeedChange.Installed(version),
            FeedChange.Removed,
            FeedChange.Updated(version, FeedVersion("1.1", 2)),
            FeedChange.Info(listOf(InfoDetail.Launcher(false))),
            FeedChange.Permissions(PermissionShift.GRANTED, listOf("android.permission.CAMERA")),
            FeedChange.Permissions(PermissionShift.REQUESTED_GRANTED, listOf("android.permission.ACCESS_BACKGROUND_LOCATION")),
            FeedChange.BackgroundAccess(DataCategory.LOCATION, "android:fine_location", 1),
        )
        for (change in plain) {
            assertNull(FeedLevels.ruleOf(change), change.toString())
            assertNull(level(change), change.toString())
        }
    }

    @Test
    fun `系统核心组件的标成信息；同名但不是系统预装的照常标`() {
        val core = PackageCatalog.CORE_COMPONENTS.first()
        val replaced = FeedChange.Signature(SignatureShift.REPLACED, old, new)
        val accessibility = FeedChange.Special(SpecialAccessType.ACCESSIBILITY, enabled = true)
        assertEquals(Severity.INFO, level(replaced, core, isSystem = true))
        assertEquals(Severity.INFO, level(accessibility, core, isSystem = true))
        assertEquals(Severity.HIGH, level(replaced, core, isSystem = false))
        assertEquals(Severity.MEDIUM, level(accessibility, core, isSystem = false))
        // 没有对应规则的，是不是核心组件都不标。
        assertNull(level(FeedChange.Removed, core, isSystem = true))
    }

    @Test
    fun `行上标的级别和规则引擎对同一件事给的级别一样`() {
        // 用真的核心组件名单: 行上标的和规则引擎标的是同一份名单。
        val engine = RuleEngine()
        val names = Arb.element(listOf(app, PackageCatalog.CORE_COMPONENTS.first()))
        PropTest.forAll(Arb.enum<SpecialAccessType>(), names, Arb.boolean()) { type, name, isSystem ->
            val change = FeedChange.Special(type, enabled = true)
            val rule = FeedLevels.ruleOf(change)
            val facts = RuleFixtures.facts(record = RuleFixtures.record(name = name, isSystem = isSystem), special = setOf(type))
            if (rule == null) {
                assertNull(FeedLevels.severityOf(change, name, isSystem))
            } else {
                // 对应的那条规则一定命中，级别也一样。
                val finding = engine.evaluate(facts).firstOrNull { it.rule == rule }
                assertTrue(finding != null, "$type 开着时 $rule 没命中")
                assertEquals(finding!!.severity, FeedLevels.severityOf(change, name, isSystem))
            }
        }
    }

    @Test
    fun `签名整个换了时，行上标的级别和规则引擎给的一样`() {
        val engine = RuleEngine()
        for (name in listOf(app, PackageCatalog.CORE_COMPONENTS.first())) {
            for (isSystem in listOf(false, true)) {
                val facts = RuleFixtures.facts(
                    record = RuleFixtures.record(name = name, isSystem = isSystem),
                    changes = listOf(TimedChange(RuleFixtures.NOW - RuleFixtures.DAY, ChangeEvent.SignatureChanged(name, old, new))),
                )
                val finding = engine.evaluate(facts).first { it.rule == RuleId.R04 }
                assertEquals(finding.severity, level(FeedChange.Signature(FeedEntries.shiftOf(old, new), old, new), name, isSystem))
            }
        }
    }
}
