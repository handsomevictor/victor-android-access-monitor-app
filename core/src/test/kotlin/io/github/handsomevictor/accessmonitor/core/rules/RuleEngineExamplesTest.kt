package io.github.handsomevictor.accessmonitor.core.rules

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpEventSource
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.BACKGROUND_LOCATION
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.CAMERA
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.COARSE
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.DAY
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.DENIED
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.FINE
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.GRANTED
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.HOUR
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.INTERNET
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.NORMAL
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.NOW
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.PACKAGE
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.QUERY_ALL
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.accessWhileDenied
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.activeUsage
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.background
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.base
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.dailyNet
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.engine
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.facts
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.foreground
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.hits
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.idleUsage
import io.github.handsomevictor.accessmonitor.core.rules.RuleFixtures.record
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 每条规则的例子: 命中的和不命中的。 */
class RuleEngineExamplesTest {

    private fun rules(facts: AppFacts): List<RuleId> = engine.evaluate(facts).map { it.rule }

    private fun evidence(facts: AppFacts, rule: RuleId): List<Evidence> =
        engine.evaluate(facts).single { it.rule == rule }.evidence

    private fun assertHit(rule: RuleId, facts: AppFacts, why: String = "") =
        assertTrue(rule in rules(facts), "$rule 应该命中 $why")

    private fun assertMiss(rule: RuleId, facts: AppFacts, why: String) =
        assertFalse(rule in rules(facts), "$rule 不应该命中: $why")

    private fun AppFacts.withRecord(change: (AppRecord) -> AppRecord) =
        copy(state = state.copy(app = change(state.app)))

    private fun AppFacts.withPermissions(permissions: Map<String, PermissionState>) =
        copy(state = state.copy(permissions = permissions))

    private fun AppFacts.withSpecial(vararg types: SpecialAccessType) =
        copy(state = state.copy(specialAccess = types.toSet()))

    // ---------------------------------------------------------------- 总体

    @Test
    fun `普通 App 什么都不命中`() {
        assertEquals(emptyList<RuleId>(), rules(base))
    }

    @Test
    fun `每条规则都有一个命中的例子，并且只命中它自己`() {
        assertEquals(RuleId.entries.toSet(), hits.keys)
        for ((rule, facts) in hits) {
            assertEquals(listOf(rule), rules(facts), "$rule")
            val finding = engine.evaluate(facts).single()
            assertEquals(rule.severity, finding.severity, "$rule")
            assertFalse(finding.downgraded)
            assertTrue(finding.evidence.isNotEmpty(), "$rule 没有依据")
            assertEquals(facts.state.packageName, finding.packageName)
        }
    }

    @Test
    fun `规则表里的严重程度`() {
        val expected = mapOf(
            Severity.HIGH to listOf("R01", "R02", "R03", "R04", "R19", "R20"),
            Severity.MEDIUM to listOf("R05", "R06", "R07", "R08", "R09", "R10", "R11", "R12", "R13", "R21"),
            Severity.LOW to listOf("R14", "R15", "R16"),
            Severity.INFO to listOf("R17", "R18"),
        )
        for ((severity, names) in expected) {
            assertEquals(names, RuleId.entries.filter { it.severity == severity }.map { it.name })
        }
        assertEquals(21, RuleId.entries.size)
    }

    @Test
    fun `系统核心组件命中时降为信息，用户装的同名 App 不降`() {
        val special = setOf(SpecialAccessType.ACCESSIBILITY)
        val core = facts(record = record(name = RuleFixtures.CORE, isSystem = true), special = special)
        val finding = engine.evaluate(core).single { it.rule == RuleId.R05 }
        assertEquals(Severity.INFO, finding.severity)
        assertTrue(finding.downgraded)

        val impostor = facts(record = record(name = RuleFixtures.CORE, isSystem = false), special = special)
        assertEquals(Severity.MEDIUM, engine.evaluate(impostor).single { it.rule == RuleId.R05 }.severity)
    }

    @Test
    fun `R02 预装的系统 App 命中时是中，用户装的是高，核心组件仍然是信息`() {
        val hit = hits.getValue(RuleId.R02)
        assertEquals(Severity.HIGH, engine.evaluate(hit).single { it.rule == RuleId.R02 }.severity)
        val preinstalled = engine.evaluate(hit.withRecord { it.copy(isSystem = true) }).single { it.rule == RuleId.R02 }
        assertEquals(Severity.MEDIUM, preinstalled.severity)
        assertTrue(preinstalled.downgraded)
        val core = hit.withRecord { it.copy(packageName = RuleFixtures.CORE, isSystem = true) }
        assertEquals(Severity.INFO, engine.evaluate(core).single { it.rule == RuleId.R02 }.severity)
        // 只有 R02 这样处理: 预装 App 命中别的"高"规则时仍然是高。
        val r19 = accessWhileDenied.withRecord { it.copy(isSystem = true) }
        assertEquals(Severity.HIGH, engine.evaluate(r19).single { it.rule == RuleId.R19 }.severity)
        val r03 = hits.getValue(RuleId.R03).withRecord { it.copy(isSystem = true) }
        assertEquals(Severity.HIGH, engine.evaluate(r03).single { it.rule == RuleId.R03 }.severity)
    }

    @Test
    fun `默认的清单 - 核心组件降级，数据收集组件清单是空的`() {
        val real = RuleEngine()
        val systemUi = facts(record = record(name = "com.android.systemui", isSystem = true), special = setOf(SpecialAccessType.OVERLAY))
        assertEquals(Severity.INFO, real.evaluate(systemUi).single().severity)
        assertEquals(emptyList<RuleId>(), real.evaluate(hits.getValue(RuleId.R01)).map { it.rule })
    }

    // ---------------------------------------------------------------- R01 到 R18

    @Test
    fun `R01 只认清单里的包名`() {
        val hit = hits.getValue(RuleId.R01)
        assertEquals(listOf(Evidence.KnownCollector("示例组件", "示例依据")), evidence(hit, RuleId.R01))
        assertMiss(RuleId.R01, hit.withRecord { it.copy(packageName = "com.example.collector2") }, "包名不同")
    }

    @Test
    fun `R02 三个条件缺一个都不命中`() {
        val hit = hits.getValue(RuleId.R02)
        assertEquals(
            listOf(Evidence.NoLauncherIcon, Evidence.GrantedPermission(CAMERA), Evidence.Traffic(1, 7, backgroundOnly = false)),
            evidence(hit, RuleId.R02),
        )
        assertMiss(RuleId.R02, hit.withRecord { it.copy(hasLauncher = true) }, "有桌面图标")
        assertMiss(RuleId.R02, hit.withPermissions(mapOf(CAMERA to DENIED)), "危险权限没授予")
        assertMiss(RuleId.R02, hit.withPermissions(mapOf(INTERNET to NORMAL)), "只有普通权限")
        assertMiss(RuleId.R02, hit.copy(usage = activeUsage), "没有流量")
        assertMiss(RuleId.R02, hit.copy(usage = null), "没有使用情况授权")
        assertMiss(RuleId.R02, hit.copy(usage = hit.usage!!.copy(uidShared = true)), "UID 是共用的")
        val old = dailyNet(days = 1, txBackground = 1).map { it.copy(startTime = NOW - 8 * DAY, endTime = NOW - 7 * DAY) }
        assertMiss(RuleId.R02, hit.copy(usage = activeUsage.copy(net = old)), "流量是 8 天前的")
    }

    @Test
    fun `R03 只看近 24 小时的后台访问，只看位置、相机、麦克风`() {
        for (op in listOf(OpCatalog.FINE_LOCATION, OpCatalog.CAMERA, OpCatalog.RECORD_AUDIO, "android:monitor_location")) {
            assertHit(RuleId.R03, facts(ops = mapOf(op to background(NOW - HOUR))), op)
        }
        val hit = facts(ops = mapOf(OpCatalog.CAMERA to background(NOW - HOUR), OpCatalog.FINE_LOCATION to background(NOW)))
        assertEquals(
            listOf(
                Evidence.Access(OpCatalog.CAMERA, NOW - HOUR, background = true),
                Evidence.Access(OpCatalog.FINE_LOCATION, NOW, background = true),
            ),
            evidence(hit, RuleId.R03),
        )
        assertMiss(RuleId.R03, facts(ops = mapOf(OpCatalog.CAMERA to foreground(NOW - HOUR))), "前台访问")
        assertMiss(RuleId.R03, facts(ops = mapOf(OpCatalog.CAMERA to background(NOW - 24 * HOUR))), "刚好 24 小时前")
        assertHit(RuleId.R03, facts(ops = mapOf(OpCatalog.CAMERA to background(NOW - 24 * HOUR + 1))), "差 1 毫秒到 24 小时")
        assertMiss(RuleId.R03, facts(ops = mapOf(OpCatalog.CAMERA to background(NOW + 1))), "时间在未来")
        assertMiss(RuleId.R03, facts(ops = mapOf(OpCatalog.READ_CONTACTS to background(NOW - HOUR))), "通讯录不在这条规则里")
        assertMiss(RuleId.R03, facts(ops = mapOf("android:some_future_op" to background(NOW - HOUR))), "不认识的操作")
        assertMiss(RuleId.R03, facts(ops = null), "没有访问记录授权")
        val rejected = OpAccess(mode = OpMode.IGNORED, lastReject = NOW - HOUR)
        assertMiss(RuleId.R03, facts(ops = mapOf(OpCatalog.CAMERA to rejected)), "只有被拒绝的尝试")
    }

    @Test
    fun `R04 签名变化 30 天内提示`() {
        fun changed(daysAgo: Int) = facts(
            changes = listOf(TimedChange(NOW - daysAgo * DAY, ChangeEvent.SignatureChanged(PACKAGE, setOf("aa"), setOf("bb")))),
        )
        assertEquals(
            listOf(Evidence.SignatureChange(setOf("aa"), setOf("bb"), NOW - 5 * DAY)),
            evidence(changed(5), RuleId.R04),
        )
        assertHit(RuleId.R04, changed(29))
        assertMiss(RuleId.R04, changed(30), "30 天前")
        val update = ChangeEvent.Updated(record(), record().copy(versionCode = 2))
        assertMiss(RuleId.R04, facts(changes = listOf(TimedChange(NOW - DAY, update))), "只是普通更新")
    }

    @Test
    fun `特殊权限的六条规则各认各的`() {
        val byType = mapOf(
            SpecialAccessType.ACCESSIBILITY to RuleId.R05,
            SpecialAccessType.NOTIFICATION_LISTENER to RuleId.R06,
            SpecialAccessType.DEVICE_ADMIN to RuleId.R07,
            SpecialAccessType.ALL_FILES to RuleId.R09,
            SpecialAccessType.OVERLAY to RuleId.R14,
            SpecialAccessType.USAGE_ACCESS to RuleId.R16,
        )
        for (type in SpecialAccessType.entries) {
            val expected = listOfNotNull(byType[type])
            assertEquals(expected, rules(base.withSpecial(type)), "$type")
            for (rule in expected) assertEquals(listOf(Evidence.Special(type)), evidence(base.withSpecial(type), rule))
        }
    }

    @Test
    fun `R08 后台定位要已授予`() {
        assertEquals(listOf(Evidence.GrantedPermission(BACKGROUND_LOCATION)), evidence(hits.getValue(RuleId.R08), RuleId.R08))
        assertMiss(RuleId.R08, base.withPermissions(mapOf(BACKGROUND_LOCATION to DENIED)), "申请了但没授予")
        assertMiss(RuleId.R08, base.withPermissions(mapOf(FINE to GRANTED)), "只有前台定位")
    }

    @Test
    fun `R10 第三方输入法加联网`() {
        val hit = hits.getValue(RuleId.R10)
        assertEquals(
            listOf(Evidence.Special(SpecialAccessType.INPUT_METHOD), Evidence.GrantedPermission(INTERNET)),
            evidence(hit, RuleId.R10),
        )
        assertMiss(RuleId.R10, hit.withPermissions(emptyMap()), "没有联网权限")
        assertMiss(RuleId.R10, hit.withSpecial(), "不是输入法")
        assertMiss(RuleId.R10, hit.withRecord { it.copy(isSystem = true) }, "系统自带的输入法")
    }

    @Test
    fun `R11 新授予的危险权限，7 天内，并且现在还授予着`() {
        fun granted(daysAgo: Int, old: PermissionState? = DENIED, new: PermissionState = GRANTED, now: PermissionState = GRANTED) = facts(
            permissions = mapOf(CAMERA to now),
            changes = listOf(TimedChange(NOW - daysAgo * DAY, ChangeEvent.PermissionChanged(PACKAGE, CAMERA, old, new))),
        )
        assertEquals(listOf(Evidence.GrantedPermission(CAMERA, NOW - DAY)), evidence(granted(1), RuleId.R11))
        assertHit(RuleId.R11, granted(1, old = null), "新申请时就已授予")
        assertMiss(RuleId.R11, granted(7), "7 天前")
        assertMiss(RuleId.R11, granted(1, now = DENIED), "后来又被撤销了")
        assertMiss(RuleId.R11, granted(1, new = NORMAL, now = NORMAL), "普通权限")
        assertMiss(RuleId.R11, base.withPermissions(mapOf(CAMERA to GRANTED)), "一直就是授予的，没有变化记录")
        val revoked = ChangeEvent.PermissionChanged(PACKAGE, CAMERA, GRANTED, DENIED)
        assertMiss(RuleId.R11, facts(permissions = mapOf(CAMERA to GRANTED), changes = listOf(TimedChange(NOW - DAY, revoked))), "是撤销不是授予")
        // 同一项权限几天内授予了两次: 只出一条依据，时间取最近的一次。
        val twice = facts(
            permissions = mapOf(CAMERA to GRANTED),
            changes = listOf(3, 1, 2).map { TimedChange(NOW - it * DAY, ChangeEvent.PermissionChanged(PACKAGE, CAMERA, DENIED, GRANTED)) },
        )
        assertEquals(listOf(Evidence.GrantedPermission(CAMERA, NOW - DAY)), evidence(twice, RuleId.R11))
    }

    @Test
    fun `R12 三十天没用过，后台流量超过 10 MB`() {
        val hit = hits.getValue(RuleId.R12)
        assertEquals(
            listOf(Evidence.NotUsed(30, NOW - 50 * DAY), Evidence.Traffic(12_000_000, 7, backgroundOnly = true)),
            evidence(hit, RuleId.R12),
        )
        val net = hit.usage!!.net
        assertMiss(RuleId.R12, hit.copy(usage = idleUsage.copy(net = dailyNet(2, txBackground = 5_000_000))), "刚好 10 MB，没超过")
        assertHit(RuleId.R12, hit.copy(usage = idleUsage.copy(net = dailyNet(2, txBackground = 5_000_001))), "超过 10 MB")
        assertMiss(RuleId.R12, hit.copy(usage = idleUsage.copy(lastUsed = NOW - 29 * DAY, net = net)), "29 天前用过")
        assertHit(RuleId.R12, hit.copy(usage = idleUsage.copy(lastUsed = null, net = net)), "从没用过")
        assertMiss(RuleId.R12, hit.copy(usage = idleUsage.copy(knownSince = NOW - 20 * DAY, net = net)), "记录只覆盖 20 天，不能确定")
        assertMiss(RuleId.R12, hit.copy(usage = idleUsage.copy(uidShared = true, net = net)), "UID 是共用的")
        assertMiss(RuleId.R12, hit.copy(usage = null), "没有使用情况授权")
        assertMiss(RuleId.R12, hit.copy(usage = idleUsage.copy(lastUsed = NOW + DAY, net = net)), "最后使用时间在未来，当成用过")
        val usedDay = UsageDay(PACKAGE, NOW - 10 * DAY, NOW - 9 * DAY, foregroundMs = 60_000)
        assertMiss(RuleId.R12, hit.copy(usage = idleUsage.copy(days = listOf(usedDay), net = net)), "按天的记录显示 10 天前用过")
        val foregroundOnly = net.map { it.copy(rxBackground = 0, rxForeground = 50_000_000) }
        assertMiss(RuleId.R12, hit.copy(usage = idleUsage.copy(net = foregroundOnly)), "流量是前台的")
    }

    @Test
    fun `R13 后台读剪贴板，7 天内`() {
        assertEquals(
            listOf(Evidence.Access(OpCatalog.READ_CLIPBOARD, NOW - 2 * DAY, background = true)),
            evidence(hits.getValue(RuleId.R13), RuleId.R13),
        )
        assertMiss(RuleId.R13, facts(ops = mapOf(OpCatalog.READ_CLIPBOARD to foreground(NOW - HOUR))), "前台读取")
        assertMiss(RuleId.R13, facts(ops = mapOf(OpCatalog.READ_CLIPBOARD to background(NOW - 7 * DAY))), "7 天前")
        assertMiss(RuleId.R13, facts(ops = null), "没有访问记录授权")
    }

    @Test
    fun `R15 读取已装应用列表`() {
        assertEquals(listOf(Evidence.GrantedPermission(QUERY_ALL)), evidence(hits.getValue(RuleId.R15), RuleId.R15))
        assertMiss(RuleId.R15, base.withPermissions(mapOf(QUERY_ALL to PermissionState(false, Protection.NORMAL))), "没授予")
    }

    @Test
    fun `R17 安装来源`() {
        assertEquals(listOf(Evidence.Installer(null)), evidence(hits.getValue(RuleId.R17), RuleId.R17))
        assertHit(RuleId.R17, facts(record = record(installer = "com.example.files")), "文件管理器装的")
        for (store in listOf("com.android.vending", "org.fdroid.fdroid", "app.grapheneos.apps")) {
            assertMiss(RuleId.R17, facts(record = record(installer = store)), store)
        }
        assertMiss(RuleId.R17, facts(record = record(installer = null, isSystem = true)), "系统预装")
    }

    @Test
    fun `R18 系统共用 UID 并且常驻`() {
        val hit = hits.getValue(RuleId.R18)
        assertEquals(listOf(Evidence.PersistentSystemUid("android.uid.system")), evidence(hit, RuleId.R18))
        assertMiss(RuleId.R18, hit.withRecord { it.copy(persistent = false) }, "不常驻")
        assertMiss(RuleId.R18, hit.withRecord { it.copy(sharedUserId = "android.uid.phone") }, "别的共用 UID")
        assertMiss(RuleId.R18, hit.withRecord { it.copy(sharedUserId = null) }, "没有共用 UID")
        assertMiss(RuleId.R18, hit.withRecord { it.copy(isSystem = false) }, "不是系统 App")
    }

    // ---------------------------------------------------------------- R19

    @Test
    fun `R19 命中时列出权限、未授予的最早观察时间、访问时间、前台还是后台`() {
        assertEquals(
            listOf(
                Evidence.DeniedPermission(CAMERA, NOW - 3 * DAY),
                Evidence.Access(OpCatalog.CAMERA, NOW - DAY, background = true),
            ),
            evidence(accessWhileDenied, RuleId.R19),
        )
    }

    @Test
    fun `R19 不误报 - 权限刚被关掉`() {
        // 这次快照才第一次看到"未授予": 访问都发生在这之前。
        val justRevoked = accessWhileDenied.copy(deniedSince = mapOf(CAMERA to NOW))
        assertMiss(RuleId.R19, justRevoked, "权限刚被关掉")
    }

    @Test
    fun `R19 不误报 - 访问发生在关掉之前`() {
        val before = accessWhileDenied.copy(ops = mapOf(OpCatalog.CAMERA to background(NOW - 3 * DAY - 1)))
        assertMiss(RuleId.R19, before, "访问比最早看到未授予还早")
        val sameInstant = accessWhileDenied.copy(ops = mapOf(OpCatalog.CAMERA to background(NOW - 3 * DAY)))
        assertMiss(RuleId.R19, sameInstant, "访问和观察在同一毫秒")
    }

    @Test
    fun `R19 不误报 - 通过系统界面代办的访问`() {
        // App 调起系统相机拍照: 访问记在系统相机名下，这个 App 自己没有访问记录。
        val caller = accessWhileDenied.copy(ops = emptyMap())
        assertMiss(RuleId.R19, caller, "访问不在这个 App 名下")
        // 系统相机有权限，自然也不命中。
        val systemCamera = facts(
            record = record(name = "com.example.camera", isSystem = true),
            permissions = mapOf(CAMERA to GRANTED),
            ops = mapOf(OpCatalog.CAMERA to foreground(NOW - DAY)),
            usage = idleUsage,
        )
        assertMiss(RuleId.R19, systemCamera, "代办的系统组件有权限")
        // 时间线里别的 App 的访问不算到这个 App 头上。
        val othersEvent = OpEvent("com.example.camera", OpCatalog.CAMERA, NOW - DAY, background = true, source = OpEventSource.SNAPSHOT)
        assertMiss(RuleId.R19, caller.copy(opEvents = listOf(othersEvent)), "时间线里是别的 App 的访问")
    }

    @Test
    fun `R19 不误报 - 用户可能点了仅这一次`() {
        // 最早看到未授予之后、访问之前，用户打开过 App: 可能临时授权过。
        val oneTime = accessWhileDenied.copy(usage = idleUsage.copy(lastUsed = NOW - 2 * DAY))
        assertMiss(RuleId.R19, oneTime, "期间打开过 App")
        // 访问当天用过 App（哪怕最后一次打开是在访问之后）: 也不算。
        val day = UsageDay(PACKAGE, NOW - DAY - 6 * HOUR, NOW - 6 * HOUR + DAY, foregroundMs = 60_000, lastUsed = NOW - HOUR)
        val sameDay = accessWhileDenied.copy(usage = idleUsage.copy(lastUsed = NOW - HOUR, days = listOf(day)))
        assertMiss(RuleId.R19, sameDay, "访问当天用过 App")
        // 访问之后才打开 App（按天的记录和那段时间不沾边）: 仍然命中。
        val later = UsageDay(PACKAGE, NOW - 12 * HOUR, NOW + 12 * HOUR, foregroundMs = 60_000, lastUsed = NOW - HOUR)
        val usedLater = accessWhileDenied.copy(usage = idleUsage.copy(lastUsed = NOW - HOUR, days = listOf(later)))
        assertHit(RuleId.R19, usedLater, "访问之后才打开的")
    }

    @Test
    fun `R19 不误报 - 不知道期间有没有打开过`() {
        assertMiss(RuleId.R19, accessWhileDenied.copy(usage = null), "没有使用情况授权")
        val shortHistory = idleUsage.copy(knownSince = NOW - 2 * DAY, lastUsed = null)
        assertMiss(RuleId.R19, accessWhileDenied.copy(usage = shortHistory), "使用记录从未授予之后才开始")
    }

    @Test
    fun `R19 不误报 - 其他情况`() {
        assertMiss(RuleId.R19, accessWhileDenied.copy(ops = null), "没有访问记录授权")
        assertMiss(RuleId.R19, accessWhileDenied.withPermissions(mapOf(CAMERA to GRANTED)), "权限已授予")
        assertMiss(RuleId.R19, accessWhileDenied.withPermissions(emptyMap()), "没有申请这项权限")
        assertMiss(RuleId.R19, accessWhileDenied.copy(deniedSince = emptyMap()), "没有观察时间")
        assertMiss(RuleId.R19, accessWhileDenied.withRecord { it.copy(uid = 1000) }, "系统自己的 UID")
        assertMiss(RuleId.R19, accessWhileDenied.copy(ops = mapOf(OpCatalog.CAMERA to background(NOW + HOUR))), "访问时间在未来")
        val rejected = OpAccess(mode = OpMode.IGNORED, lastReject = NOW - DAY)
        assertMiss(RuleId.R19, accessWhileDenied.copy(ops = mapOf(OpCatalog.CAMERA to rejected)), "只有被拒绝的尝试")
        // 电话状态不在对应表里: 有运营商特权的 App 不需要权限也能读。
        val phone = "android.permission.READ_PHONE_STATE"
        val phoneState = facts(
            permissions = mapOf(phone to DENIED),
            deniedSince = mapOf(phone to NOW - 3 * DAY),
            ops = mapOf("android:read_phone_state" to background(NOW - DAY)),
            usage = idleUsage,
        )
        assertMiss(RuleId.R19, phoneState, "不在对应表里的操作")
    }

    @Test
    fun `R19 位置 - 两项位置权限都没授予才算`() {
        fun location(fine: PermissionState?, coarse: PermissionState?, fineSince: Long?, coarseSince: Long?, access: Long) = facts(
            permissions = listOfNotNull(fine?.let { FINE to it }, coarse?.let { COARSE to it }).toMap(),
            deniedSince = listOfNotNull(fineSince?.let { FINE to it }, coarseSince?.let { COARSE to it }).toMap(),
            ops = mapOf(OpCatalog.FINE_LOCATION to background(access)),
            usage = idleUsage,
        )
        assertMiss(RuleId.R19, location(DENIED, GRANTED, NOW - 3 * DAY, null, NOW - DAY), "大致位置是授予的")
        assertHit(RuleId.R19, location(DENIED, DENIED, NOW - 3 * DAY, NOW - 3 * DAY, NOW - DAY), "两项都没授予")
        assertHit(RuleId.R19, location(DENIED, null, NOW - 3 * DAY, null, NOW - DAY), "只申请了精确位置")
        // 两项的观察时间不同: 以较晚的为准。
        assertMiss(RuleId.R19, location(DENIED, DENIED, NOW - 3 * DAY, NOW - 12 * HOUR, NOW - DAY), "访问时大致位置可能还授予着")
        assertMiss(RuleId.R19, location(DENIED, DENIED, NOW - 3 * DAY, null, NOW - DAY), "一项缺少观察时间")
        assertEquals(
            listOf(
                Evidence.DeniedPermission(COARSE, NOW - 4 * DAY),
                Evidence.DeniedPermission(FINE, NOW - 3 * DAY),
                Evidence.Access(OpCatalog.FINE_LOCATION, NOW - DAY, background = true),
            ),
            evidence(location(DENIED, DENIED, NOW - 3 * DAY, NOW - 4 * DAY, NOW - DAY), RuleId.R19),
        )
    }

    @Test
    fun `R19 时间线里的旧访问也算，最近一次访问被新的盖掉也不影响`() {
        val event = OpEvent(PACKAGE, OpCatalog.CAMERA, NOW - 2 * DAY, background = false, source = OpEventSource.SNAPSHOT)
        val fromTimeline = accessWhileDenied.copy(ops = emptyMap(), opEvents = listOf(event, event))
        assertEquals(
            listOf(
                Evidence.DeniedPermission(CAMERA, NOW - 3 * DAY),
                Evidence.Access(OpCatalog.CAMERA, NOW - 2 * DAY, background = false),
            ),
            evidence(fromTimeline, RuleId.R19),
        )
        val both = accessWhileDenied.copy(opEvents = listOf(event))
        assertEquals(3, evidence(both, RuleId.R19).size)
    }

    // ---------------------------------------------------------------- R20、R21

    @Test
    fun `R20 非默认短信应用发短信`() {
        val hit = hits.getValue(RuleId.R20)
        assertEquals(listOf(Evidence.Access(OpCatalog.SEND_SMS, NOW - 3 * DAY, background = true)), evidence(hit, RuleId.R20))
        assertHit(RuleId.R20, facts(ops = mapOf(OpCatalog.SEND_SMS to foreground(NOW - HOUR))), "前台发的也算")
        assertMiss(RuleId.R20, hit.withSpecial(SpecialAccessType.DEFAULT_SMS), "是默认短信应用")
        assertMiss(RuleId.R20, hit.withSpecial(SpecialAccessType.DEFAULT_DIALER), "是默认电话应用")
        assertHit(RuleId.R20, hit.withSpecial(SpecialAccessType.DEFAULT_BROWSER), "别的默认应用身份不管用")
        assertMiss(RuleId.R20, hit.copy(specialAccessKnown = false), "这次没读到谁是默认短信应用")
        assertMiss(RuleId.R20, facts(ops = mapOf(OpCatalog.SEND_SMS to background(NOW - 7 * DAY))), "7 天前")
        assertMiss(RuleId.R20, facts(ops = mapOf(OpCatalog.READ_SMS to background(NOW - HOUR))), "只是读短信")
        assertMiss(RuleId.R20, facts(ops = null), "没有访问记录授权")
        val both = OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW - HOUR, lastAccessBackground = NOW - 2 * HOUR)
        assertEquals(2, evidence(facts(ops = mapOf(OpCatalog.SEND_SMS to both)), RuleId.R20).size)
    }

    @Test
    fun `R21 七天没用过，却有至少六天在后台上传`() {
        val hit = hits.getValue(RuleId.R21)
        assertEquals(
            listOf(Evidence.NotUsed(7, NOW - 50 * DAY), Evidence.RegularUpload(7, 7, 350_000)),
            evidence(hit, RuleId.R21),
        )
        assertHit(RuleId.R21, hit.copy(usage = idleUsage.copy(net = dailyNet(6, txBackground = 50_000))), "6 天")
        assertMiss(RuleId.R21, hit.copy(usage = idleUsage.copy(net = dailyNet(5, txBackground = 50_000))), "只有 5 天")
        assertMiss(RuleId.R21, hit.copy(usage = idleUsage.copy(net = dailyNet(7, txBackground = 9_999))), "每天上传太少")
        assertMiss(RuleId.R21, hit.copy(usage = idleUsage.copy(net = dailyNet(7, txBackground = 0, rxBackground = 50_000))), "只有下载")
        assertMiss(RuleId.R21, hit.copy(usage = idleUsage.copy(lastUsed = NOW - 3 * DAY, net = hit.usage!!.net)), "3 天前用过")
        assertMiss(RuleId.R21, hit.copy(usage = hit.usage.copy(uidShared = true)), "UID 是共用的")
        assertMiss(RuleId.R21, hit.copy(usage = hit.usage.copy(knownSince = NOW - 3 * DAY)), "记录只覆盖 3 天")
        assertMiss(RuleId.R21, hit.copy(usage = null), "没有使用情况授权")
        // 同一天里的很多小段加起来算一天。
        val oneBusyDay = (0 until 12).map { i ->
            hit.usage.net.first().copy(startTime = NOW - (i + 1) * HOUR, endTime = NOW - i * HOUR)
        }
        assertMiss(RuleId.R21, hit.copy(usage = idleUsage.copy(net = oneBusyDay)), "上传都集中在一天")
        // 前台上传不算。
        val foregroundUpload = hit.usage.net.map { it.copy(txBackground = 0, txForeground = 50_000) }
        assertMiss(RuleId.R21, hit.copy(usage = idleUsage.copy(net = foregroundUpload)), "上传是前台的")
    }

    // ---------------------------------------------------------------- 边界情况的例子（一）

    @Test
    fun `R19 其他用户空间 - 系统自己的 UID 不算，普通 App 照常算`() {
        // UID = 用户编号 * 100000 + 应用编号。10 号用户里的 system 是 1001000，它不靠权限。
        assertMiss(RuleId.R19, accessWhileDenied.withRecord { it.copy(uid = 1_001_000) }, "10 号用户里系统自己的 UID")
        assertMiss(RuleId.R19, accessWhileDenied.withRecord { it.copy(uid = 1_009_999) }, "10 号用户里最后一个系统 UID")
        assertHit(RuleId.R19, accessWhileDenied.withRecord { it.copy(uid = 1_010_050) }, "10 号用户里的普通 App")
    }

    @Test
    fun `R19 不误报 - 当天用过 App 的记录比观察时间开始得早`() {
        // 上午的快照看到"未授予"，下午用户打开 App 点了"仅这一次"并访问，过几天又打开过。
        // 这时最后一次打开晚于访问，只有"那天用过"的按天记录能说明问题，而那一天开始得比观察时间早。
        val since = NOW - 3 * DAY
        val day = UsageDay(PACKAGE, since - 10 * HOUR, since + 14 * HOUR, foregroundMs = 60_000, lastUsed = since + 4 * HOUR)
        val sameDay = facts(
            permissions = mapOf(CAMERA to DENIED),
            deniedSince = mapOf(CAMERA to since),
            ops = mapOf(OpCatalog.CAMERA to background(since + 5 * HOUR)),
            usage = idleUsage.copy(lastUsed = NOW - HOUR, days = listOf(day)),
        )
        assertMiss(RuleId.R19, sameDay, "观察到未授予的那一天用过 App")
        // 对照: 没有这条按天的记录时是命中的，说明上面不命中靠的就是它。
        assertHit(RuleId.R19, sameDay.copy(usage = idleUsage.copy(lastUsed = NOW - HOUR)), "没有按天记录时")
    }

    @Test
    fun `R19 不误报 - 按天记录里只有最后使用时间、没有前台时长`() {
        val day = UsageDay(PACKAGE, NOW - 2 * DAY, NOW - DAY, foregroundMs = 0, lastUsed = NOW - 2 * DAY + HOUR)
        val touched = accessWhileDenied.copy(usage = idleUsage.copy(lastUsed = NOW - HOUR, days = listOf(day)))
        assertMiss(RuleId.R19, touched, "那天有最后使用时间")
        val untouched = day.copy(lastUsed = null)
        assertHit(RuleId.R19, touched.copy(usage = idleUsage.copy(lastUsed = NOW - HOUR, days = listOf(untouched))), "那天既没有时长也没有使用时间")
    }

    @Test
    fun `R04 和 R11 只看这个 App 自己的变化记录`() {
        val otherSignature = ChangeEvent.SignatureChanged("com.example.other", setOf("aa"), setOf("bb"))
        assertMiss(RuleId.R04, facts(changes = listOf(TimedChange(NOW - DAY, otherSignature))), "别的包的签名变化")
        val otherGrant = ChangeEvent.PermissionChanged("com.example.other", CAMERA, DENIED, GRANTED)
        val granted = facts(permissions = mapOf(CAMERA to GRANTED), changes = listOf(TimedChange(NOW - DAY, otherGrant)))
        assertMiss(RuleId.R11, granted, "别的包新授予了相机")
    }

    @Test
    fun `R04 只在新旧签名都读到了、并且没有共同的签名者时命中`() {
        fun changed(old: Set<String>, new: Set<String>) =
            facts(changes = listOf(TimedChange(NOW - DAY, ChangeEvent.SignatureChanged(PACKAGE, old, new))))
        assertHit(RuleId.R04, changed(setOf("aa"), setOf("bb")), "完全换了签名")
        assertHit(RuleId.R04, changed(setOf("aa", "cc"), setOf("bb")), "两个旧签名者一个都不在了")
        assertMiss(RuleId.R04, changed(emptySet(), setOf("aa")), "上次没读到签名")
        assertMiss(RuleId.R04, changed(setOf("aa"), emptySet()), "这次没读到签名")
        assertMiss(RuleId.R04, changed(setOf("aa"), setOf("aa", "bb")), "多了一个签名者，原来的还在")
        assertMiss(RuleId.R04, changed(setOf("aa", "bb"), setOf("bb")), "少了一个签名者，剩下的是原来的")
    }

    @Test
    fun `R20 不误报 - 发短信的时候可能还是默认短信应用`() {
        // 3 天前发过短信，1 天前我们发现它不再是默认短信应用: 发的时候很可能还是默认的。
        val noLongerDefault = TimedChange(NOW - DAY, ChangeEvent.SpecialAccessChanged(PACKAGE, SpecialAccessType.DEFAULT_SMS, false))
        val sentBefore = facts(ops = mapOf(OpCatalog.SEND_SMS to background(NOW - 3 * DAY)), changes = listOf(noLongerDefault))
        assertMiss(RuleId.R20, sentBefore, "换掉默认短信应用之前发的")
        assertMiss(
            RuleId.R20,
            facts(ops = mapOf(OpCatalog.SEND_SMS to background(NOW - DAY)), changes = listOf(noLongerDefault)),
            "和发现变化是同一时刻",
        )
        // 发现它不是默认应用之后又发: 命中，并且只列之后的那一次。
        val both = OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW - 3 * DAY, lastAccessBackground = NOW - HOUR)
        val sentAfter = facts(ops = mapOf(OpCatalog.SEND_SMS to both), changes = listOf(noLongerDefault))
        assertEquals(listOf(Evidence.Access(OpCatalog.SEND_SMS, NOW - HOUR, background = true)), evidence(sentAfter, RuleId.R20))
        // 别的包换了默认短信应用，和这个 App 无关。
        val other = TimedChange(NOW - DAY, ChangeEvent.SpecialAccessChanged("com.example.other", SpecialAccessType.DEFAULT_SMS, false))
        assertHit(RuleId.R20, sentBefore.copy(recentChanges = listOf(other)), "别的包的变化")
        // 别的特殊权限变了，也无关。
        val overlay = TimedChange(NOW - DAY, ChangeEvent.SpecialAccessChanged(PACKAGE, SpecialAccessType.OVERLAY, false))
        assertHit(RuleId.R20, sentBefore.copy(recentChanges = listOf(overlay)), "变的是悬浮窗")
    }

    @Test
    fun `流量相加超出范围时封顶，不会绕成负数`() {
        // 两段极大值相加，普通加法会绕成负数，规则就漏掉了。
        val twoHuge = dailyNet(days = 2, txBackground = 0, rxBackground = Long.MAX_VALUE)
        assertHit(RuleId.R12, facts(usage = idleUsage.copy(net = twoHuge)), "两段极大的后台流量")
        // R21: 每天两段极大值（同一天里相加），7 天；合计也要封顶。
        val twicePerDay = dailyNet(days = 7, txBackground = Long.MAX_VALUE).flatMap { listOf(it, it.copy(network = NetworkType.MOBILE)) }
        val upload = facts(usage = idleUsage.copy(net = twicePerDay))
        assertEquals(
            listOf(Evidence.NotUsed(7, NOW - 50 * DAY), Evidence.RegularUpload(7, 7, Long.MAX_VALUE)),
            evidence(upload, RuleId.R21),
        )
    }

    @Test
    fun `R21 不算时间在未来的流量`() {
        val hit = hits.getValue(RuleId.R21)
        val fiveDays = dailyNet(5, txBackground = 50_000)
        val future = (1..3).map { i -> fiveDays.first().copy(startTime = NOW + i * HOUR, endTime = NOW + (i + 1) * HOUR) }
        val farFuture = (1..3).map { i -> fiveDays.first().copy(startTime = NOW + i * DAY, endTime = NOW + (i + 1) * DAY) }
        assertMiss(RuleId.R21, hit.copy(usage = idleUsage.copy(net = fiveDays + future)), "多出来的几段在未来几小时")
        assertMiss(RuleId.R21, hit.copy(usage = idleUsage.copy(net = fiveDays + farFuture)), "多出来的几段在未来几天")
    }

    // ---------------------------------------------------------------- 边界情况的例子（二）

    @Test
    fun `R20 不误报 - 短信是在我们开始观察之前发的`() {
        // 没有变化记录时，只知道"从开始观察起它一直不是默认短信应用"。在那之前发的，发的时候是不是默认应用不知道。
        val sent = mapOf(OpCatalog.SEND_SMS to background(NOW - 3 * DAY))
        assertHit(RuleId.R20, facts(ops = sent, specialAccessSince = NOW - 4 * DAY), "开始观察之后发的")
        assertMiss(RuleId.R20, facts(ops = sent, specialAccessSince = NOW - 2 * DAY), "开始观察之前发的")
        assertMiss(RuleId.R20, facts(ops = sent, specialAccessSince = NOW - 3 * DAY), "和开始观察是同一时刻")
        assertMiss(RuleId.R20, facts(ops = sent, specialAccessSince = null), "不知道从什么时候开始观察的")
        assertMiss(RuleId.R20, facts(ops = sent, specialAccessSince = NOW + DAY), "开始观察的时间在未来")
        // 有变化记录的那种身份以最近一次变化为准。另一种身份（默认电话应用）没有变化记录，仍然从开始观察算起；两个起点取较晚的。
        val replaced = TimedChange(NOW - 4 * DAY, ChangeEvent.SpecialAccessChanged(PACKAGE, SpecialAccessType.DEFAULT_SMS, false))
        assertHit(RuleId.R20, facts(ops = sent, changes = listOf(replaced), specialAccessSince = NOW - 10 * DAY), "变化之后发的")
        assertMiss(RuleId.R20, facts(ops = sent, changes = listOf(replaced), specialAccessSince = NOW - 2 * DAY), "发的时候还没开始观察它是不是默认电话应用")
        assertMiss(RuleId.R20, facts(ops = sent, changes = listOf(replaced), specialAccessSince = null), "不知道从什么时候开始观察它是不是默认电话应用")
    }

    @Test
    fun `R20 不误报 - 默认电话应用发短信，以及发的时候可能还是默认电话应用`() {
        val sent = mapOf(OpCatalog.SEND_SMS to background(NOW - 3 * DAY))
        assertHit(RuleId.R20, facts(ops = sent), "两种身份都不是")
        assertMiss(RuleId.R20, facts(ops = sent, special = setOf(SpecialAccessType.DEFAULT_DIALER)), "现在是默认电话应用")
        // 1 天前发现它不再是默认电话应用: 3 天前发的时候很可能还是。
        val dialerReplaced = TimedChange(NOW - DAY, ChangeEvent.SpecialAccessChanged(PACKAGE, SpecialAccessType.DEFAULT_DIALER, false))
        assertMiss(RuleId.R20, facts(ops = sent, changes = listOf(dialerReplaced)), "换掉默认电话应用之前发的")
        assertHit(
            RuleId.R20,
            facts(ops = mapOf(OpCatalog.SEND_SMS to background(NOW - HOUR)), changes = listOf(dialerReplaced)),
            "换掉默认电话应用之后发的",
        )
        // 两种身份都变过: 起点是较晚的那一次。
        val smsReplaced = TimedChange(NOW - 5 * DAY, ChangeEvent.SpecialAccessChanged(PACKAGE, SpecialAccessType.DEFAULT_SMS, false))
        assertMiss(RuleId.R20, facts(ops = sent, changes = listOf(smsReplaced, dialerReplaced)), "短信身份早就没了，电话身份是发了以后才没的")
        assertMiss(RuleId.R20, facts(ops = sent, changes = listOf(dialerReplaced, smsReplaced)), "记录的顺序反过来")
        assertHit(
            RuleId.R20,
            facts(ops = sent, changes = listOf(smsReplaced, dialerReplaced.copy(time = NOW - 4 * DAY))),
            "两种身份都是发之前没的",
        )
        // 最近一条记录说它成为默认电话应用，现状却不是: 少了一条"被换掉"的记录，不下结论。
        val dialerBecame = TimedChange(NOW - 5 * DAY, ChangeEvent.SpecialAccessChanged(PACKAGE, SpecialAccessType.DEFAULT_DIALER, true))
        assertMiss(RuleId.R20, facts(ops = sent, changes = listOf(dialerBecame)), "电话身份的记录和现状对不上")
        // 一种身份的记录对不上时，另一种身份的记录再清楚也不下结论。
        assertMiss(
            RuleId.R20,
            facts(ops = sent, changes = listOf(dialerBecame, smsReplaced.copy(time = NOW - 4 * DAY))),
            "电话身份对不上，短信身份的变化更晚",
        )
    }

    @Test
    fun `R20 默认短信应用的身份变过几次时，以最近一次变化为准`() {
        // 5 天前成为默认，1 天前被换掉，3 天前发过短信: 发的时候是默认应用。
        val became = TimedChange(NOW - 5 * DAY, ChangeEvent.SpecialAccessChanged(PACKAGE, SpecialAccessType.DEFAULT_SMS, true))
        val replaced = TimedChange(NOW - DAY, ChangeEvent.SpecialAccessChanged(PACKAGE, SpecialAccessType.DEFAULT_SMS, false))
        val sent = mapOf(OpCatalog.SEND_SMS to background(NOW - 3 * DAY))
        assertMiss(RuleId.R20, facts(ops = sent, changes = listOf(became, replaced)), "两次变化之间发的")
        assertMiss(RuleId.R20, facts(ops = sent, changes = listOf(replaced, became)), "变化记录的顺序反过来")
        // 6 天前被换掉，4 天前又成为默认，1 天前又被换掉，2 天前发过: 发的时候是默认应用。
        val history = listOf(replaced.copy(time = NOW - 6 * DAY), became.copy(time = NOW - 4 * DAY), replaced)
        assertMiss(RuleId.R20, facts(ops = mapOf(OpCatalog.SEND_SMS to background(NOW - 2 * DAY)), changes = history), "最后一次被换掉之前发的")
        // 5 天前成为默认，4 天前被换掉，3 天前发过: 发的时候已经不是默认应用了。
        val over = listOf(became, replaced.copy(time = NOW - 4 * DAY))
        assertHit(RuleId.R20, facts(ops = sent, changes = over), "被换掉之后发的")
        // 最近一条记录是"成为默认"，现在却不是默认: 少了一条"被换掉"的记录，不知道它什么时候不再是默认的。
        assertMiss(RuleId.R20, facts(ops = sent, changes = listOf(became)), "记录和现状对不上")
        assertMiss(
            RuleId.R20,
            facts(ops = sent, changes = listOf(became.copy(time = NOW - 6 * DAY), replaced.copy(time = NOW - 5 * DAY), became.copy(time = NOW - 4 * DAY))),
            "被换掉之后又成为默认，现状却不是默认",
        )
        // 变化记录的时间在未来（时钟被改过）: 不下结论。
        val future = TimedChange(NOW + DAY, ChangeEvent.SpecialAccessChanged(PACKAGE, SpecialAccessType.DEFAULT_SMS, false))
        assertMiss(RuleId.R20, facts(ops = mapOf(OpCatalog.SEND_SMS to background(NOW - HOUR)), changes = listOf(future)), "变化记录在未来")
    }

    @Test
    fun `R21 未来几小时的流量不会被算进最近一天`() {
        // 5 天有上传，但最近 24 小时没有。未来 1 小时的一段如果被算进来，就会凑成 6 天。
        val fiveOlderDays = dailyNet(6, txBackground = 50_000).drop(1)
        val future = fiveOlderDays.first().copy(startTime = NOW + HOUR, endTime = NOW + 2 * HOUR)
        val recent = fiveOlderDays.first().copy(startTime = NOW - HOUR, endTime = NOW)
        assertMiss(RuleId.R21, facts(usage = idleUsage.copy(net = fiveOlderDays)), "只有 5 天")
        assertMiss(RuleId.R21, facts(usage = idleUsage.copy(net = fiveOlderDays + future)), "多出来的一段在未来 1 小时")
        assertHit(RuleId.R21, facts(usage = idleUsage.copy(net = fiveOlderDays + recent)), "对照: 多出来的一段在 1 小时前")
    }

    @Test
    fun `R19 UID 的边界 - 第一个应用编号算，最后一个系统编号和无效的 UID 不算`() {
        assertHit(RuleId.R19, accessWhileDenied.withRecord { it.copy(uid = 10_000) }, "第一个应用编号")
        assertMiss(RuleId.R19, accessWhileDenied.withRecord { it.copy(uid = 9_999) }, "最后一个系统编号")
        assertMiss(RuleId.R19, accessWhileDenied.withRecord { it.copy(uid = 0) }, "root")
        // 真实的 UID 不会是负数。读到无效值时不下结论。
        assertMiss(RuleId.R19, accessWhileDenied.withRecord { it.copy(uid = -1) }, "无效的 UID")
        assertMiss(RuleId.R19, accessWhileDenied.withRecord { it.copy(uid = Int.MIN_VALUE) }, "无效的 UID")
    }

    @Test
    fun `R04 签名摘要只差大小写不算换了签名`() {
        fun changed(old: Set<String>, new: Set<String>) =
            facts(changes = listOf(TimedChange(NOW - DAY, ChangeEvent.SignatureChanged(PACKAGE, old, new))))
        assertMiss(RuleId.R04, changed(setOf("aa"), setOf("AA")), "只差大小写")
        assertMiss(RuleId.R04, changed(setOf("AA", "bb"), setOf("aa")), "只差大小写，另少了一个签名者")
        assertHit(RuleId.R04, changed(setOf("AA"), setOf("BB")), "大写的摘要，确实换了")
    }
}
