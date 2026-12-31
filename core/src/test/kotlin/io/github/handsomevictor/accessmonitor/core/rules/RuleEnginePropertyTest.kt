package io.github.handsomevictor.accessmonitor.core.rules

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpEventSource
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.engine
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 规则引擎必须满足的性质（docs/SPEC.md 的"提示规则"，PT-04 到 PT-07）。 */
class RuleEnginePropertyTest {

    /**
     * 一半是随机生成的输入，一半是"刚好命中某条规则"的例子。
     * 这样每条规则都经常处在命中的状态，性质不会因为规则没触发而白白通过。
     */
    private val facts: Arb<AppFacts> = Arb.choice(Generators.appFacts(), Arb.element(RuleFixtures.hits.values.toList()))

    private fun rules(findings: List<Finding>): Map<RuleId, Severity> = findings.associate { it.rule to it.severity }

    // ---------------------------------------------------------------- PT-04

    @Test
    fun `PT-04 同样的输入得到同样的输出`() {
        PropTest.forAll(facts) { input ->
            assertEquals(engine.evaluate(input), engine.evaluate(input.copy()))
        }
    }

    @Test
    fun `PT-04 输入里各个列表和表的顺序不影响结果`() {
        PropTest.forAll(facts) { input ->
            val random = randomSource().random
            val shuffled = input.copy(
                state = input.state.copy(
                    permissions = input.state.permissions.entries.shuffled(random).associate { it.key to it.value },
                    specialAccess = input.state.specialAccess.shuffled(random).toSet(),
                ),
                recentChanges = input.recentChanges.shuffled(random),
                ops = input.ops?.entries?.shuffled(random)?.associate { it.key to it.value },
                opEvents = input.opEvents.shuffled(random),
                deniedSince = input.deniedSince.entries.shuffled(random).associate { it.key to it.value },
                usage = input.usage?.let { it.copy(days = it.days.shuffled(random), net = it.net.shuffled(random)) },
            )
            assertEquals(engine.evaluate(input), engine.evaluate(shuffled))
        }
    }

    // ---------------------------------------------------------------- PT-05

    /** 增加一次访问: 时间不晚于"现在"。和真实的刷新流程一样，原来的最近访问时间留在时间线里。 */
    private fun addAccess(input: AppFacts, op: String, time: Long, background: Boolean): AppFacts {
        val name = input.state.packageName
        val before = input.ops?.get(op)
        val kept = listOfNotNull(
            before?.lastAccessForeground?.let { OpEvent(name, op, it, background = false, source = OpEventSource.SNAPSHOT) },
            before?.lastAccessBackground?.let { OpEvent(name, op, it, background = true, source = OpEventSource.SNAPSHOT) },
        )
        val base = before ?: OpAccess(OpMode.ALLOWED)
        val after = if (background) {
            base.copy(lastAccessBackground = maxOf(base.lastAccessBackground ?: Long.MIN_VALUE, time))
        } else {
            base.copy(lastAccessForeground = maxOf(base.lastAccessForeground ?: Long.MIN_VALUE, time))
        }
        return input.copy(
            ops = (input.ops ?: emptyMap()) + (op to after),
            opEvents = input.opEvents + kept + OpEvent(name, op, time, background, OpEventSource.SNAPSHOT),
        )
    }

    /** 增加一项已授予权限: 原来申请了但没授予的改成授予，原来没有的加上。 */
    private fun addGranted(input: AppFacts, permission: String, protection: Protection): AppFacts {
        val existing = input.state.permissions[permission]
        val granted = PermissionState(granted = true, protection = existing?.protection ?: protection)
        return input.copy(state = input.state.copy(permissions = input.state.permissions + (permission to granted)))
    }

    private fun assertNotWeaker(before: List<Finding>, after: List<Finding>, except: Set<RuleId> = emptySet()) {
        val then = rules(after)
        for ((rule, severity) in rules(before)) {
            if (rule in except) continue
            val now = then[rule]
            assertTrue(now != null, "$rule 原来命中，现在不命中了")
            assertTrue(now!! >= severity, "$rule 的严重程度从 $severity 降到了 $now")
        }
    }

    @Test
    fun `PT-05 增加一次访问，提示不会变少，严重程度不会降低`() {
        val accesses = Arb.list(
            arbitrary {
                Triple(
                    Arb.element(Generators.OPS).bind(),
                    Arb.long(0L..10 * Generators.DAY).bind(),
                    Arb.boolean().bind(),
                )
            },
            1..3,
        )
        PropTest.forAll(facts, accesses) { input, added ->
            var current = input
            for ((op, age, background) in added) current = addAccess(current, op, input.now - age, background)
            val before = engine.evaluate(input)
            val after = engine.evaluate(current)
            assertNotWeaker(before, after)
            assertTrue(after.size >= before.size)
        }
    }

    @Test
    fun `PT-05 增加一项已授予权限，提示不会变少，严重程度不会降低（R19 除外）`() {
        val grants = Arb.list(
            arbitrary { Arb.element(Generators.PERMISSIONS).bind() to Arb.enum<Protection>().bind() },
            1..3,
        )
        PropTest.forAll(facts, grants) { input, added ->
            var current = input
            for ((permission, protection) in added) current = addGranted(current, permission, protection)
            // R19 的条件就是"权限未授予"，授予后自然消失，不在这条性质里。
            assertNotWeaker(engine.evaluate(input), engine.evaluate(current), except = setOf(RuleId.R19))
        }
    }

    @Test
    fun `PT-05 这条性质确实检查到了每一条规则`() {
        // 命中的例子本身在增加访问、增加权限后仍然命中自己的那条规则。
        for ((rule, input) in RuleFixtures.hits) {
            val more = addAccess(input, "android:camera", input.now - 1, background = false)
            assertTrue(rule in rules(engine.evaluate(more)), "$rule 加访问后")
            if (rule != RuleId.R19) {
                val granted = addGranted(input, "android.permission.CAMERA", Protection.DANGEROUS)
                assertTrue(rule in rules(engine.evaluate(granted)), "$rule 加权限后")
            }
        }
    }

    // ---------------------------------------------------------------- PT-06

    @Test
    fun `PT-06 信任标记不改变规则的计算结果，只去掉要提示的那几条`() {
        val trusts = Arb.list(
            arbitrary { Trust(Arb.element(Generators.PACKAGES.take(4)).bind(), Arb.enum<RuleId>().bind()) },
            0..8,
        )
        PropTest.forAll(facts, trusts) { input, trustList ->
            val trusted = trustList.toSet()
            val findings = engine.evaluate(input)
            val copy = findings.toList()
            val alerts = Findings.toAlert(findings, trusted)
            // 规则的结果没有被改动，再算一次也一样。
            assertEquals(copy, findings)
            assertEquals(findings, engine.evaluate(input))
            // 要提示的是结果的一部分；被去掉的正好是标了信任的。
            assertTrue(findings.containsAll(alerts))
            assertEquals(findings.filter { Trust(it.packageName, it.rule) in trusted }, findings - alerts.toSet())
            assertEquals(findings, Findings.toAlert(findings, emptySet()))
            // 别的 App 的信任标记不起作用。
            val others = trusted.map { it.copy(packageName = "com.example.other") }.toSet()
            assertEquals(findings, Findings.toAlert(findings, others))
        }
    }

    // ---------------------------------------------------------------- PT-07

    @Test
    fun `PT-07 任意输入都不抛异常 - 包括空的和极端的时间`() {
        val extreme = Generators.appFacts(times = Generators.anyTime, now = Generators.anyTime)
        PropTest.forAll(extreme) { input ->
            engine.evaluate(input)
            engine.evaluate(input.copy(ops = null, usage = null))
            engine.evaluate(input.copy(ops = emptyMap(), opEvents = emptyList(), recentChanges = emptyList(), deniedSince = emptyMap()))
        }
    }

    @Test
    fun `PT-07 流量是极大值时求和不溢出`() {
        val huge = RuleFixtures.dailyNet(days = 7, txBackground = Long.MAX_VALUE, rxBackground = Long.MAX_VALUE)
        val input = RuleFixtures.facts(
            record = RuleFixtures.record(hasLauncher = false),
            permissions = mapOf(RuleFixtures.CAMERA to RuleFixtures.GRANTED),
            usage = RuleFixtures.idleUsage.copy(net = huge),
        )
        val findings = engine.evaluate(input)
        assertEquals(listOf(RuleId.R02, RuleId.R12, RuleId.R21), findings.map { it.rule })
        val negative = huge.map { it.copy(txBackground = -5, rxBackground = Long.MIN_VALUE, txForeground = -1, rxForeground = -1) }
        assertEquals(emptyList<Finding>(), engine.evaluate(input.copy(usage = RuleFixtures.idleUsage.copy(net = negative))))
    }

    // ---------------------------------------------------------------- 结果的形状

    @Test
    fun `结果的形状 - 按编号排序、不重复、都有依据、严重程度只可能被核心组件降级`() {
        val asCore = arbitrary {
            val input = Generators.appFacts().bind()
            input.copy(state = input.state.copy(app = input.state.app.copy(packageName = RuleFixtures.CORE)))
        }
        val withCore = Arb.choice(facts, asCore)
        PropTest.forAll(withCore) { input ->
            val findings = engine.evaluate(input)
            assertEquals(findings.map { it.rule }.sorted().distinct(), findings.map { it.rule })
            val core = input.state.app.isSystem && input.state.packageName == RuleFixtures.CORE
            for (finding in findings) {
                assertEquals(input.state.packageName, finding.packageName)
                assertTrue(finding.evidence.isNotEmpty(), "${finding.rule} 没有依据")
                assertEquals(finding.evidence.distinct(), finding.evidence, "${finding.rule} 的依据有重复")
                val expected = when {
                    core -> Severity.INFO
                    finding.rule == RuleId.R02 && input.state.app.isSystem -> Severity.MEDIUM
                    else -> finding.rule.severity
                }
                assertEquals(expected, finding.severity)
            }
        }
    }

    @Test
    fun `读不到的数据不下结论`() {
        val needsOps = setOf(RuleId.R03, RuleId.R13, RuleId.R19, RuleId.R20)
        val needsUsage = setOf(RuleId.R02, RuleId.R12, RuleId.R19, RuleId.R21)
        val needsOwnUid = setOf(RuleId.R02, RuleId.R12, RuleId.R21)
        PropTest.forAll(facts) { input ->
            val noOps = engine.evaluate(input.copy(ops = null)).map { it.rule }
            assertTrue(noOps.none { it in needsOps }, "$noOps")
            val noUsage = engine.evaluate(input.copy(usage = null)).map { it.rule }
            assertTrue(noUsage.none { it in needsUsage }, "$noUsage")
            val shared = engine.evaluate(input.copy(usage = input.usage?.copy(uidShared = true))).map { it.rule }
            assertTrue(shared.none { it in needsOwnUid }, "$shared")
            val noSpecial = engine.evaluate(input.copy(specialAccessKnown = false)).map { it.rule }
            assertTrue(RuleId.R20 !in noSpecial, "$noSpecial")
            val noSince = engine.evaluate(input.copy(specialAccessSince = null, recentChanges = emptyList())).map { it.rule }
            assertTrue(RuleId.R20 !in noSince, "$noSince")
        }
    }

    @Test
    fun `R20 不报默认短信应用和默认电话应用`() {
        PropTest.forAll(facts) { input ->
            for (type in RuleThresholds.SMS_SENDING_DEFAULTS) {
                val holder = input.copy(state = input.state.copy(specialAccess = input.state.specialAccess + type))
                val rules = engine.evaluate(holder).map { it.rule }
                assertTrue(RuleId.R20 !in rules, "$type: $rules")
            }
        }
    }

    @Test
    fun `R19 命中时，每一次访问都确实晚于未授予的观察时间，并且之后没有打开过 App 的记录`() {
        PropTest.forAll(facts) { input ->
            val finding = engine.evaluate(input).firstOrNull { it.rule == RuleId.R19 } ?: return@forAll
            val accesses = finding.evidence.filterIsInstance<Evidence.Access>()
            val denied = finding.evidence.filterIsInstance<Evidence.DeniedPermission>()
            assertTrue(accesses.isNotEmpty() && denied.isNotEmpty())
            val usage = input.usage!!
            for (access in accesses) {
                assertTrue(access.time <= input.now)
                val gating = OpCatalog.GATING_PERMISSIONS.getValue(access.op)
                val requested = gating.filter { it in input.state.permissions }
                assertTrue(requested.isNotEmpty())
                assertTrue(requested.none { input.state.permissions.getValue(it).granted })
                val since = requested.maxOf { input.deniedSince.getValue(it) }
                assertTrue(access.time > since)
                assertTrue(usage.knownSince <= since)
                assertFalse(usage.lastUsed != null && usage.lastUsed in since..access.time)
            }
            for (item in denied) {
                assertEquals(input.deniedSince[item.permission], item.deniedSince)
                assertFalse(input.state.permissions.getValue(item.permission).granted)
            }
        }
    }

    @Test
    fun `列表排序 - 先比最高严重程度，再比条数`() {
        fun summary(vararg rules: RuleId) = Findings.summary(
            rules.map { Finding("com.example.app0", it, it.severity, listOf(Evidence.NoLauncherIcon)) },
        )
        val none = summary()
        val oneInfo = summary(RuleId.R17)
        val twoLow = summary(RuleId.R14, RuleId.R15)
        val oneMedium = summary(RuleId.R05)
        val twoMedium = summary(RuleId.R05, RuleId.R06)
        val oneHigh = summary(RuleId.R03)
        val ordered = listOf(none, oneInfo, twoLow, oneMedium, twoMedium, oneHigh)
        assertEquals(ordered, ordered.shuffled().sorted())
        assertEquals(FindingSummary(null, 0), none)
        assertEquals(FindingSummary(Severity.MEDIUM, 2), twoMedium)
    }
}
