package io.github.handsomevictor.accessmonitor.core.overview

import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.PermissionShift
import io.github.handsomevictor.accessmonitor.core.feed.RecordedChange
import io.github.handsomevictor.accessmonitor.core.list.AppFilter
import io.github.handsomevictor.accessmonitor.core.list.AppList
import io.github.handsomevictor.accessmonitor.core.list.AppListItem
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.rules.FindingSummary
import io.github.handsomevictor.accessmonitor.core.rules.Trust
import io.github.handsomevictor.accessmonitor.core.testing.Generators.DAY
import io.github.handsomevictor.accessmonitor.core.testing.Generators.HOUR
import io.github.handsomevictor.accessmonitor.core.testing.Generators.NOW
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OverviewTest {

    private val since = NOW - DAY

    private fun app(
        name: String,
        label: String = name,
        uid: Int = 10_000,
        lastAccess: Map<DataCategory, Long> = emptyMap(),
    ) = AppListItem(
        packageName = name,
        uid = uid,
        label = label,
        versionCode = 1,
        isSystem = false,
        hasLauncher = true,
        firstInstall = NOW - 30 * DAY,
        findings = FindingSummary(null, 0),
        granted = emptySet(),
        lastAccess = lastAccess,
        backgroundBytes = null,
        sharedUid = false,
    )

    private fun record(name: String) = AppRecord(
        packageName = name,
        uid = 10_000,
        label = name,
        versionCode = 1,
        versionName = "1",
        isSystem = false,
        hasLauncher = true,
        installer = null,
        signingSha256 = setOf("aa11"),
        targetSdk = 35,
        firstInstall = 1,
        lastUpdate = 1,
    )

    private fun finding(name: String, rule: RuleId, severity: Severity = rule.severity) =
        Finding(name, rule, severity, listOf(Evidence.KnownCollector("x", "basis")))

    private fun shown(alerts: List<AlertEntry>) = alerts.map { it.app.packageName to it.finding.rule }

    // ---- 需要关注 ----

    @Test
    fun `提示 - 没有提示时是空的`() {
        assertEquals(emptyList<AlertEntry>(), Overview.alerts(emptyList(), emptySet(), listOf(app("com.example.a"))))
        assertEquals(emptyList<AlertEntry>(), Overview.alerts(emptyList(), emptySet(), emptyList()))
    }

    @Test
    fun `提示 - 严重的在前，再按应用名称，再按规则`() {
        val apps = listOf(app("com.example.a", label = "Zebra"), app("com.example.b", label = "apple"), app("com.example.c", label = "Mango"))
        val findings = listOf(
            finding("com.example.a", RuleId.R15, Severity.LOW),
            finding("com.example.a", RuleId.R01, Severity.HIGH),
            finding("com.example.b", RuleId.R06, Severity.MEDIUM),
            finding("com.example.b", RuleId.R05, Severity.MEDIUM),
            finding("com.example.c", RuleId.R04, Severity.HIGH),
            finding("com.example.c", RuleId.R14, Severity.INFO),
        )
        assertEquals(
            listOf(
                "com.example.c" to RuleId.R04,
                "com.example.a" to RuleId.R01,
                "com.example.b" to RuleId.R05,
                "com.example.b" to RuleId.R06,
                "com.example.a" to RuleId.R15,
                "com.example.c" to RuleId.R14,
            ),
            shown(Overview.alerts(findings, emptySet(), apps)),
        )
    }

    @Test
    fun `提示 - 用户信任的不算；别的应用的同一条规则照常算`() {
        val apps = listOf(app("com.example.a"), app("com.example.b"))
        val findings = listOf(
            finding("com.example.a", RuleId.R01),
            finding("com.example.a", RuleId.R05),
            finding("com.example.b", RuleId.R01),
        )
        val trusted = setOf(Trust("com.example.a", RuleId.R01))
        assertEquals(
            listOf("com.example.b" to RuleId.R01, "com.example.a" to RuleId.R05),
            shown(Overview.alerts(findings, trusted, apps)),
        )
        val all = findings.mapTo(HashSet()) { Trust(it.packageName, it.rule) }
        assertEquals(emptyList<AlertEntry>(), Overview.alerts(findings, all, apps))
    }

    @Test
    fun `提示 - 已经不在已装列表里的应用不算`() {
        val findings = listOf(finding("com.example.gone", RuleId.R01), finding("com.example.a", RuleId.R05))
        assertEquals(listOf("com.example.a" to RuleId.R05), shown(Overview.alerts(findings, emptySet(), listOf(app("com.example.a")))))
    }

    @Test
    fun `提示 - 名称的比较方法可以换`() {
        val apps = listOf(app("com.example.a", label = "A"), app("com.example.b", label = "B"))
        val findings = listOf(finding("com.example.a", RuleId.R01), finding("com.example.b", RuleId.R01))
        assertEquals(
            listOf("com.example.b" to RuleId.R01, "com.example.a" to RuleId.R01),
            shown(Overview.alerts(findings, emptySet(), apps, names = Comparator.reverseOrder())),
        )
    }

    @Test
    fun `先显示几条 - 正好 5 条全显示；多于 5 条只显示前 5 条；展开以后全显示`() {
        val five = (1..5).toList()
        val six = (1..6).toList()
        assertEquals(emptyList<Int>(), Overview.visible(emptyList<Int>(), expanded = false))
        assertEquals(five, Overview.visible(five, expanded = false))
        assertEquals(five, Overview.visible(six, expanded = false))
        assertEquals(six, Overview.visible(six, expanded = true))
        assertEquals(five, Overview.visible(five, expanded = true))
        assertEquals(5, Overview.ALERT_LIMIT)
    }

    @Test
    fun `两组 - 高和中在需要关注里，低和信息在另一组，各自保持原来的顺序`() {
        val apps = listOf(app("com.example.a"), app("com.example.b"))
        val findings = listOf(
            finding("com.example.a", RuleId.R01, Severity.HIGH),
            finding("com.example.a", RuleId.R15, Severity.LOW),
            finding("com.example.b", RuleId.R05, Severity.MEDIUM),
            finding("com.example.b", RuleId.R17, Severity.INFO),
        )
        val groups = Overview.groups(Overview.alerts(findings, emptySet(), apps)) { it.finding.severity }
        assertEquals(listOf("com.example.a" to RuleId.R01, "com.example.b" to RuleId.R05), shown(groups.attention))
        assertEquals(listOf("com.example.a" to RuleId.R15, "com.example.b" to RuleId.R17), shown(groups.noted))
    }

    @Test
    fun `两组 - 只有低和信息时需要关注是空的；什么都没有时两组都是空的`() {
        val apps = listOf(app("com.example.a"))
        val findings = listOf(finding("com.example.a", RuleId.R14, Severity.LOW), finding("com.example.a", RuleId.R17, Severity.INFO))
        val groups = Overview.groups(Overview.alerts(findings, emptySet(), apps)) { it.finding.severity }
        assertEquals(emptyList<AlertEntry>(), groups.attention)
        assertEquals(listOf(RuleId.R14, RuleId.R17), groups.noted.map { it.finding.rule })
        assertEquals(AlertGroups<AlertEntry>(emptyList(), emptyList()), Overview.groups(emptyList<AlertEntry>()) { it.finding.severity })
    }

    @Test
    fun `两组 - 按实际显示的级别分，降成信息的高级别规则不算需要关注`() {
        val apps = listOf(app("com.example.a"))
        // 系统核心组件命中 R03 时显示成"信息"。
        val findings = listOf(finding("com.example.a", RuleId.R03, Severity.INFO), finding("com.example.a", RuleId.R02, Severity.MEDIUM))
        val groups = Overview.groups(Overview.alerts(findings, emptySet(), apps)) { it.finding.severity }
        assertEquals(listOf(RuleId.R02), groups.attention.map { it.finding.rule })
        assertEquals(listOf(RuleId.R03), groups.noted.map { it.finding.rule })
    }

    @Test
    fun `两组合起来就是全部提示，哪一组都没有放错级别的`() {
        assertEquals(setOf(Severity.HIGH, Severity.MEDIUM), Severity.entries.filter(Overview::needsAttention).toSet())
        PropTest.forAll(Arb.list(Arb.enum<Severity>(), 0..40)) { severities ->
            val indexed = severities.withIndex().toList()
            val groups = Overview.groups(indexed) { it.value }
            assertEquals(indexed.filter { it.value >= Severity.MEDIUM }, groups.attention)
            assertEquals(indexed.filter { it.value < Severity.MEDIUM }, groups.noted)
            assertEquals(indexed.size, groups.attention.size + groups.noted.size)
        }
    }

    @Test
    fun `提示的顺序和输入的顺序无关，一条不多一条不少`() {
        val names = (0 until 6).map { "com.example.app$it" }
        val apps = names.mapIndexed { index, name -> app(name, label = listOf("b", "A", "", "b", "c", "a")[index]) }
        val findings = arbitrary {
            Arb.set(Arb.element(names + "com.example.gone"), 0..7).bind().flatMap { name ->
                Arb.set(Arb.enum<RuleId>(), 0..4).bind().map { rule -> finding(name, rule, Arb.enum<Severity>().bind()) }
            }
        }
        PropTest.forAll(findings, Arb.long()) { all, seed ->
            val trusted = all.filterIndexed { index, _ -> index % 3 == 0 }.mapTo(HashSet()) { Trust(it.packageName, it.rule) }
            val result = Overview.alerts(all, trusted, apps)
            assertEquals(result, Overview.alerts(all.shuffled(java.util.Random(seed)), trusted, apps.reversed()))
            val expected = all.filter { it.packageName != "com.example.gone" && Trust(it.packageName, it.rule) !in trusted }
            assertEquals(expected.toSet(), result.mapTo(HashSet()) { it.finding })
            assertEquals(expected.size, result.size)
            assertTrue(result.zipWithNext().all { (a, b) -> a.finding.severity >= b.finding.severity })
        }
    }

    // ---- 最近 24 小时的敏感访问 ----

    @Test
    fun `敏感访问 - 没有应用、没有访问过，都是空的`() {
        assertEquals(emptyList<AccessCount>(), Overview.accessCounts(emptyList(), since))
        assertEquals(emptyList<AccessCount>(), Overview.accessCounts(listOf(app("com.example.a")), since))
    }

    @Test
    fun `敏感访问 - 每类数据数的是应用的个数，刚好在窗口边上的算，更早的不算，按类别的固定顺序`() {
        val apps = listOf(
            app("com.example.a", lastAccess = mapOf(DataCategory.CLIPBOARD to NOW - HOUR, DataCategory.LOCATION to NOW - 2 * HOUR)),
            app("com.example.b", lastAccess = mapOf(DataCategory.LOCATION to since, DataCategory.CAMERA to since - 1)),
            app("com.example.c", lastAccess = mapOf(DataCategory.MICROPHONE to NOW - 3 * DAY)),
        )
        assertEquals(
            listOf(AccessCount(DataCategory.LOCATION, 2), AccessCount(DataCategory.CLIPBOARD, 1)),
            Overview.accessCounts(apps, since),
        )
    }

    @Test
    fun `敏感访问的个数和应用列表按这一类筛出来的行数一样`() {
        val categories = listOf(DataCategory.LOCATION, DataCategory.CAMERA, DataCategory.MICROPHONE, DataCategory.CLIPBOARD)
        val times = Arb.element(NOW, NOW - HOUR, since, since - 1, NOW - 9 * DAY)
        val apps = Arb.list(Arb.map(Arb.element(categories), times, 0, 4), 0..12).map { accesses ->
            accesses.mapIndexed { index, lastAccess -> app("com.example.app$index", lastAccess = lastAccess) }
        }
        PropTest.forAll(apps) { items ->
            val counts = Overview.accessCounts(items, since)
            assertEquals(counts.map { it.category }.sorted(), counts.map { it.category })
            for (category in DataCategory.entries) {
                val listed = items.count { AppList.matches(it, AppFilter(accessed = setOf(category)), since) }
                assertEquals(listed, counts.firstOrNull { it.category == category }?.apps ?: 0)
            }
            assertTrue(counts.all { it.apps > 0 })
        }
    }

    // ---- 后台流量前 5 名 ----

    @Test
    fun `流量的时间范围 - 7 天和应用列表的一样，24 小时是昨天和今天两天，都从 UTC 的零点开始`() {
        val now = 20_000 * DAY + 10 * HOUR
        assertEquals(AppList.TRAFFIC_WINDOW_DAYS, TrafficRange.WEEK.days)
        assertEquals(19_999 * DAY, Overview.trafficSince(now, TrafficRange.DAY))
        assertEquals(19_994 * DAY, Overview.trafficSince(now, TrafficRange.WEEK))
        assertEquals(19_971 * DAY, Overview.trafficSince(now, TrafficRange.MONTH))
        // 一天刚开始的那一刻，和这一天的最后一毫秒，算的是同一天。
        assertEquals(19_999 * DAY, Overview.trafficSince(20_000 * DAY, TrafficRange.DAY))
        assertEquals(19_999 * DAY, Overview.trafficSince(20_001 * DAY - 1, TrafficRange.DAY))
    }

    @Test
    fun `流量的时间范围 - 任何时刻，24 小时那一档都盖住最近 24 小时，又不超过 48 小时`() {
        PropTest.forAll(Arb.long(0L..(40_000 * DAY))) { now ->
            val start = Overview.trafficSince(now, TrafficRange.DAY)
            assertEquals(0L, start % DAY)
            assertTrue(now - start >= DAY)
            assertTrue(now - start < 2 * DAY)
            assertTrue(Overview.trafficSince(now, TrafficRange.MONTH) < Overview.trafficSince(now, TrafficRange.WEEK))
            assertTrue(Overview.trafficSince(now, TrafficRange.WEEK) < start)
        }
    }

    @Test
    fun `流量 - 没有流量记录、没有应用，都是空的`() {
        assertEquals(emptyList<TrafficEntry>(), Overview.topTraffic(emptyList(), listOf(app("com.example.a"))))
        assertEquals(emptyList<TrafficEntry>(), Overview.topTraffic(listOf(UidTraffic(10_000, 5, 9)), emptyList()))
    }

    @Test
    fun `流量 - 后台流量多的在前，没有后台流量的不列，查不到是哪个应用的不列`() {
        val apps = listOf(app("com.example.a", uid = 10_001), app("com.example.b", uid = 10_002), app("com.example.c", uid = 10_003))
        val traffic = listOf(
            UidTraffic(10_001, background = 200, total = 1_000),
            UidTraffic(10_002, background = 900, total = 900),
            UidTraffic(10_003, background = 0, total = 5_000),
            UidTraffic(10_099, background = 7_000, total = 7_000),
        )
        val top = Overview.topTraffic(traffic, apps)
        assertEquals(listOf("com.example.b", "com.example.a"), top.map { it.app.packageName })
        assertEquals(listOf(900L, 200L), top.map { it.background })
        assertEquals(listOf(100, 20), top.map { it.percent })
        assertEquals(listOf(0, 0), top.map { it.others })
    }

    @Test
    fun `流量 - 正好 5 个全列出来，多于 5 个只列前 5 个，后台流量一样时按名称`() {
        val apps = (1..7).map { app("com.example.app$it", label = "App ${8 - it}", uid = 10_000 + it) }
        val five = (1..5).map { UidTraffic(10_000 + it, background = 100L * it, total = 1_000) }
        assertEquals((5 downTo 1).map { "com.example.app$it" }, Overview.topTraffic(five, apps).map { it.app.packageName })
        val seven = five + UidTraffic(10_006, 100, 1_000) + UidTraffic(10_007, 100, 1_000)
        assertEquals(
            listOf("com.example.app5", "com.example.app4", "com.example.app3", "com.example.app2", "com.example.app7"),
            Overview.topTraffic(seven, apps).map { it.app.packageName },
        )
        assertEquals(5, Overview.TRAFFIC_LIMIT)
    }

    @Test
    fun `流量 - 共用一个编号的几个应用合成一行，写名称排在最前的那个，记下另外还有几个`() {
        val apps = listOf(
            app("com.example.zeta", label = "Zeta", uid = 10_001),
            app("com.example.alpha", label = "alpha", uid = 10_001),
            app("com.example.mid", label = "Mid", uid = 10_001),
            app("com.example.solo", label = "Solo", uid = 10_002),
        )
        val top = Overview.topTraffic(listOf(UidTraffic(10_001, 600, 800), UidTraffic(10_002, 50, 100)), apps)
        assertEquals(listOf("com.example.alpha" to 2, "com.example.solo" to 0), top.map { it.app.packageName to it.others })
        assertEquals(listOf(10_001, 10_002), top.map { it.uid })
    }

    @Test
    fun `流量的占比 - 有一点不写成 0，差一点不写成 100，合计比后台还小时按后台算`() {
        fun percent(background: Long, total: Long) = TrafficEntry(app("com.example.a"), 0, background, total, bar = 1f).percent
        assertEquals(50, percent(500, 1_000))
        assertEquals(1, percent(1, 1_000_000))
        assertEquals(99, percent(999_999, 1_000_000))
        assertEquals(100, percent(1_000, 1_000))
        assertEquals(0, percent(0, 1_000))
        assertEquals(0, percent(0, 0))
        assertEquals(33, percent(1, 3))
        assertEquals(100, percent(Long.MAX_VALUE, Long.MAX_VALUE))
        // 存档里的合计不可能比后台小；真遇到了也不算出超过 100% 的数。
        val odd = Overview.topTraffic(listOf(UidTraffic(10_000, background = 900, total = 100)), listOf(app("com.example.a"))).single()
        assertEquals(900L to 900L, odd.background to odd.total)
        assertEquals(100, odd.percent)
    }

    @Test
    fun `流量的横条 - 长度是和第一名比，第一名是满的，和后台占它自己流量的多少无关`() {
        val apps = listOf(app("com.example.a", uid = 10_001), app("com.example.b", uid = 10_002), app("com.example.c", uid = 10_003))
        val traffic = listOf(
            // 用得最多，但后台只占它自己的 40%。
            UidTraffic(10_001, background = 400, total = 1_000),
            // 全在后台，但只有第一名的四分之一。
            UidTraffic(10_002, background = 100, total = 100),
            UidTraffic(10_003, background = 1, total = 50),
        )
        val top = Overview.topTraffic(traffic, apps)
        assertEquals(listOf("com.example.a", "com.example.b", "com.example.c"), top.map { it.app.packageName })
        assertEquals(listOf(1f, 0.25f, 0.0025f), top.map { it.bar })
        // 写成字的百分比还是"后台占它自己全部流量的多少"，和横条不是一回事。
        assertEquals(listOf(40, 100, 2), top.map { it.percent })
        // 只有一行时它就是第一名。
        assertEquals(listOf(1f), Overview.topTraffic(traffic.takeLast(1), apps).map { it.bar })
        // 并列第一的都是满的。
        val tied = Overview.topTraffic(listOf(UidTraffic(10_001, 300, 300), UidTraffic(10_002, 300, 900)), apps)
        assertEquals(listOf(1f, 1f), tied.map { it.bar })
    }

    @Test
    fun `流量的横条 - 第一名总是满的，后面的不比前面的长，每一条都等于它的后台流量除以第一名的`() {
        val apps = (0 until 12).map { app("com.example.app$it", label = "App ${it % 4}", uid = 10_000 + it / 2) }
        val traffic = Arb.map(Arb.int(10_000..10_008), Arb.long(0L..5_000_000_000L), 0, 9).map { byUid ->
            byUid.map { (uid, background) -> UidTraffic(uid, background, background * 2) }
        }
        PropTest.forAll(traffic) { rows ->
            val top = Overview.topTraffic(rows, apps)
            if (top.isNotEmpty()) assertEquals(1f, top.first().bar)
            assertTrue(top.zipWithNext().all { (a, b) -> a.bar >= b.bar })
            val most = top.firstOrNull()?.background ?: 0
            for (entry in top) {
                assertEquals((entry.background.toDouble() / most).toFloat(), entry.bar)
                assertTrue(entry.bar > 0f || entry.background.toDouble() / most < Float.MIN_VALUE)
                assertTrue(entry.bar <= 1f)
            }
        }
    }

    @Test
    fun `流量前几名 - 结果和输入的顺序无关，不超过上限，排在后面的不比前面的多，没列出来的不比列出来的多`() {
        val apps = (0 until 12).map { app("com.example.app$it", label = "App ${it % 4}", uid = 10_000 + it / 2) }
        val traffic = Arb.map(Arb.int(10_000..10_008), Arb.long(0L..5_000L), 0, 9).map { byUid ->
            byUid.map { (uid, background) -> UidTraffic(uid, background, background * 2) }
        }
        PropTest.forAll(traffic, Arb.long()) { rows, seed ->
            val top = Overview.topTraffic(rows, apps)
            assertEquals(top, Overview.topTraffic(rows.shuffled(java.util.Random(seed)), apps.reversed()))
            assertTrue(top.size <= Overview.TRAFFIC_LIMIT)
            assertTrue(top.zipWithNext().all { (a, b) -> a.background >= b.background })
            assertTrue(top.all { it.background > 0 && it.percent in 1..100 })
            val known = rows.filter { it.background > 0 && it.uid < 10_006 }
            assertEquals(minOf(known.size, Overview.TRAFFIC_LIMIT), top.size)
            val least = top.minOfOrNull { it.background } ?: 0
            assertTrue(known.filter { row -> top.none { it.uid == row.uid } }.all { it.background <= least })
        }
    }

    // ---- 最近变化 ----

    @Test
    fun `最近变化 - 新的在前，最多 5 条，一批权限算一条`() {
        val granted = PermissionState(true, Protection.DANGEROUS)
        fun added(id: Long, time: Long, name: String, permission: String) =
            RecordedChange(id, time, ChangeEvent.PermissionChanged(name, permission, old = null, new = granted))
        fun removed(id: Long, time: Long, name: String) = RecordedChange(id, time, ChangeEvent.Removed(record(name)))
        val changes = listOf(
            added(1, 1_000, "com.example.a", "android.permission.CAMERA"),
            added(2, 1_000, "com.example.a", "android.permission.RECORD_AUDIO"),
            removed(3, 2_000, "com.example.b"),
        ) + (4L..9L).map { removed(it, 3_000 + it, "com.example.app$it") }
        val recent = Overview.recentChanges(changes)
        assertEquals(listOf(9L, 8L, 7L, 6L, 5L), recent.map { it.id })
        val few = Overview.recentChanges(changes.take(3))
        assertEquals(listOf(3L, 2L), few.map { it.id })
        assertEquals(
            FeedChange.Permissions(PermissionShift.REQUESTED_GRANTED, listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO")),
            few[1].change,
        )
        assertEquals(emptyList<Any>(), Overview.recentChanges(emptyList()))
        assertEquals(5, Overview.CHANGE_LIMIT)
    }
}
