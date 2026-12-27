package io.github.handsomevictor.accessmonitor.core.notify

import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.PermissionShift
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.rules.Trust
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets.DAY
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 一次定时快照之后该不该发通知、发什么。 */
class SnapshotNoticeTest {

    private val p = "android.permission."
    private val chat = "com.example.chat"
    private val maps = "com.example.maps"
    private val now = Generators.NOW

    private val granted = PermissionState(true, Protection.DANGEROUS)
    private val denied = PermissionState(false, Protection.DANGEROUS)

    private fun alert(rule: RuleId, name: String = chat, time: Long = now, severity: Severity = rule.severity) = Finding(
        name,
        rule,
        severity,
        when (rule) {
            RuleId.R04 -> listOf(Evidence.SignatureChange(setOf("aa"), setOf("bb"), time))
            RuleId.R19 -> listOf(Evidence.DeniedPermission(p + "CAMERA", time - DAY), Evidence.Access("CAMERA", time, background = true))
            RuleId.R20 -> listOf(Evidence.Access("SEND_SMS", time, background = false))
            else -> listOf(Evidence.NoLauncherIcon)
        },
    )

    private fun grant(permission: String, name: String = chat, old: PermissionState? = denied, new: PermissionState? = granted) =
        ChangeEvent.PermissionChanged(name, p + permission, old, new)

    private fun special(type: SpecialAccessType, name: String = chat, enabled: Boolean = true) =
        ChangeEvent.SpecialAccessChanged(name, type, enabled)

    private fun background(category: DataCategory, name: String = chat, op: String = category.name, time: Long = now) =
        ChangeEvent.FirstBackgroundAccess(name, category, op, time)

    private fun decide(
        changes: List<ChangeEvent> = emptyList(),
        findings: List<Finding> = emptyList(),
        trusted: Set<Trust> = emptySet(),
        enabled: Set<NoticeKind> = NoticeKind.entries.toSet(),
        core: Set<String> = emptySet(),
        notified: Set<String> = emptySet(),
    ) = SnapshotNotice.decide(NoticeInput(changes, findings, trusted, enabled, core, notified))

    private fun record(name: String) = AppRecord(
        name, 10_001, "Chat", 1, "1.0", isSystem = false, hasLauncher = true, installer = null,
        signingSha256 = setOf("aa"), targetSdk = 35, firstInstall = 1, lastUpdate = 1,
    )

    // ---------------------------------------------------------------- 不发

    @Test
    fun `什么都没有 - 不发`() {
        assertNull(decide())
    }

    @Test
    fun `不在清单里的变化 - 不发`() {
        val old = record(chat)
        val quiet = listOf(
            ChangeEvent.Installed(AppState(old, mapOf(p + "CAMERA" to granted), setOf(SpecialAccessType.ACCESSIBILITY))),
            ChangeEvent.Removed(old),
            ChangeEvent.Updated(old, old.copy(versionCode = 2)),
            ChangeEvent.InfoChanged(old, old.copy(label = "Talk")),
            // 签名有差异不等于"换了签名": 那要规则 R04 说了算。
            ChangeEvent.SignatureChanged(chat, setOf("aa"), setOf("bb")),
            // 被撤销、新申请但没授予、普通权限新授予。
            grant("CAMERA", old = granted, new = denied),
            grant("RECORD_AUDIO", old = null, new = denied),
            grant("INTERNET", old = null, new = PermissionState(true, Protection.NORMAL)),
            // 关掉了特殊权限；不在通知范围里的特殊权限。
            special(SpecialAccessType.ACCESSIBILITY, enabled = false),
            special(SpecialAccessType.OVERLAY),
            special(SpecialAccessType.DEFAULT_BROWSER),
        )
        assertNull(decide(changes = quiet))
    }

    @Test
    fun `别的规则新命中 - 不发，R21 也不发`() {
        val others = RuleId.entries.filter { it !in setOf(RuleId.R04, RuleId.R19, RuleId.R20) }
        assertTrue(RuleId.R21 in others)
        assertNull(decide(findings = others.map { alert(it) }))
    }

    @Test
    fun `被降级的提示（系统核心组件）- 不发`() {
        assertNull(decide(findings = listOf(alert(RuleId.R19, severity = Severity.INFO))))
    }

    @Test
    fun `系统核心组件的变化 - 不发，别的应用照发`() {
        val changes = listOf(grant("CAMERA", name = "android"), special(SpecialAccessType.DEVICE_ADMIN, name = "android"), background(DataCategory.LOCATION, name = "android"))
        assertNull(decide(changes = changes, core = setOf("android")))
        assertEquals(3, decide(changes = changes)!!.items.size)
    }

    // ---------------------------------------------------------------- 单条和汇总

    @Test
    fun `一条新提示 - 只有这一件事，带着认得出它的记号`() {
        val notice = decide(findings = listOf(alert(RuleId.R19)))!!
        assertEquals(listOf(NoticeItem.Alert(chat, NoticeKind.DENIED_ACCESS, RuleId.R19)), notice.items)
        assertEquals(setOf("R19|$now|$chat"), notice.keys)
    }

    @Test
    fun `一条变化 - 写法和动态页的一行一样，没有记号`() {
        val notice = decide(changes = listOf(special(SpecialAccessType.ACCESSIBILITY)))!!
        assertEquals(
            listOf(NoticeItem.Change(chat, NoticeKind.SPECIAL_ACCESS, FeedChange.Special(SpecialAccessType.ACCESSIBILITY, enabled = true))),
            notice.items,
        )
        assertEquals(emptySet<String>(), notice.keys)
    }

    @Test
    fun `几件事 - 合成一条，最要紧的在前，同一种里按包名`() {
        val notice = decide(
            changes = listOf(
                background(DataCategory.LOCATION, name = "com.example.notes"),
                grant("CAMERA", name = maps),
                special(SpecialAccessType.INPUT_METHOD, name = maps),
                special(SpecialAccessType.NOTIFICATION_LISTENER),
            ),
            findings = listOf(alert(RuleId.R04, name = maps), alert(RuleId.R20), alert(RuleId.R19, name = maps), alert(RuleId.R19)),
        )!!
        assertEquals(
            listOf(
                NoticeKind.DENIED_ACCESS to chat,
                NoticeKind.DENIED_ACCESS to maps,
                NoticeKind.SMS_SENT to chat,
                NoticeKind.SIGNATURE_REPLACED to maps,
                NoticeKind.SPECIAL_ACCESS to chat,
                NoticeKind.SPECIAL_ACCESS to maps,
                NoticeKind.PERMISSION_GRANTED to maps,
                NoticeKind.BACKGROUND_ACCESS to "com.example.notes",
            ),
            notice.items.map { it.kind to it.packageName },
        )
        assertEquals(4, notice.keys.size)
    }

    @Test
    fun `一个应用新授予几项危险权限 - 合成一件事，名字排好序；新申请就已授予的也算`() {
        val notice = decide(
            changes = listOf(grant("RECORD_AUDIO"), grant("CAMERA", old = null), grant("CAMERA", old = null), grant("READ_CONTACTS", name = maps)),
        )!!
        assertEquals(
            listOf(
                NoticeItem.Change(chat, NoticeKind.PERMISSION_GRANTED, FeedChange.Permissions(PermissionShift.GRANTED, listOf(p + "CAMERA", p + "RECORD_AUDIO"))),
                NoticeItem.Change(maps, NoticeKind.PERMISSION_GRANTED, FeedChange.Permissions(PermissionShift.GRANTED, listOf(p + "READ_CONTACTS"))),
            ),
            notice.items,
        )
    }

    @Test
    fun `同一个应用同一种里的几件事 - 顺序固定`() {
        val changes = listOf(
            special(SpecialAccessType.INPUT_METHOD),
            special(SpecialAccessType.ACCESSIBILITY),
            background(DataCategory.MICROPHONE),
            background(DataCategory.LOCATION),
        )
        val expected = listOf<FeedChange>(
            FeedChange.Special(SpecialAccessType.ACCESSIBILITY, enabled = true),
            FeedChange.Special(SpecialAccessType.INPUT_METHOD, enabled = true),
            FeedChange.BackgroundAccess(DataCategory.LOCATION, "LOCATION", now),
            FeedChange.BackgroundAccess(DataCategory.MICROPHONE, "MICROPHONE", now),
        )
        assertEquals(expected, decide(changes = changes)!!.items.map { (it as NoticeItem.Change).change })
        assertEquals(expected, decide(changes = changes.reversed())!!.items.map { (it as NoticeItem.Change).change })
    }

    @Test
    fun `同一类数据的后台访问 - 只说一次，取最早的那次`() {
        val notice = decide(
            changes = listOf(
                background(DataCategory.LOCATION, op = "FINE_LOCATION", time = now),
                background(DataCategory.LOCATION, op = "COARSE_LOCATION", time = now - 5),
                background(DataCategory.LOCATION, op = "FINE_LOCATION", time = now),
            ),
        )!!
        assertEquals(
            listOf(NoticeItem.Change(chat, NoticeKind.BACKGROUND_ACCESS, FeedChange.BackgroundAccess(DataCategory.LOCATION, "COARSE_LOCATION", now - 5))),
            notice.items,
        )
    }

    @Test
    fun `权限关着却有访问 - 同一个应用的首次后台访问不再说第二遍，别的应用的照说`() {
        val changes = listOf(background(DataCategory.CAMERA), background(DataCategory.LOCATION, name = maps))
        val notice = decide(changes = changes, findings = listOf(alert(RuleId.R19)))!!
        assertEquals(
            listOf(NoticeKind.DENIED_ACCESS to chat, NoticeKind.BACKGROUND_ACCESS to maps),
            notice.items.map { it.kind to it.packageName },
        )
        // 那条提示不算数（被信任、类型关了）时，后台访问照常说。
        assertEquals(2, decide(changes = changes, findings = listOf(alert(RuleId.R19)), trusted = setOf(Trust(chat, RuleId.R19)))!!.items.size)
        assertEquals(2, decide(changes = changes, findings = listOf(alert(RuleId.R19)), enabled = setOf(NoticeKind.BACKGROUND_ACCESS))!!.items.size)
    }

    // ---------------------------------------------------------------- 信任和开关

    @Test
    fun `用户信任的提示 - 不算；只管那个应用的那条规则`() {
        val findings = listOf(alert(RuleId.R19), alert(RuleId.R19, name = maps), alert(RuleId.R20))
        val notice = decide(findings = findings, trusted = setOf(Trust(chat, RuleId.R19)))!!
        assertEquals(listOf(RuleId.R19 to maps, RuleId.R20 to chat), notice.items.map { (it as NoticeItem.Alert).rule to it.packageName })
        assertEquals(setOf("R19|$now|$maps", "R20|$now|$chat"), notice.keys)
    }

    @Test
    fun `用户信任了对应的规则 - 那种变化也不算`() {
        val changes = listOf(
            special(SpecialAccessType.ACCESSIBILITY),
            special(SpecialAccessType.NOTIFICATION_LISTENER),
            special(SpecialAccessType.DEVICE_ADMIN),
            special(SpecialAccessType.INPUT_METHOD),
            grant("CAMERA"),
            background(DataCategory.CAMERA),
            background(DataCategory.CLIPBOARD),
        )
        val all = setOf(RuleId.R05, RuleId.R06, RuleId.R07, RuleId.R10, RuleId.R11, RuleId.R03, RuleId.R13)
        assertNull(decide(changes = changes, trusted = all.mapTo(HashSet()) { Trust(chat, it) }))
        // 信任的是别的应用、别的规则: 照发。
        assertEquals(7, decide(changes = changes, trusted = all.mapTo(HashSet()) { Trust(maps, it) })!!.items.size)
        assertEquals(7, decide(changes = changes, trusted = setOf(Trust(chat, RuleId.R17)))!!.items.size)
        // 没有对应规则的那几类后台访问，信任标记管不到。
        val storage = listOf(background(DataCategory.STORAGE))
        assertEquals(1, decide(changes = storage, trusted = RuleId.entries.mapTo(HashSet()) { Trust(chat, it) })!!.items.size)
    }

    @Test
    fun `关掉的类型 - 不算；全关了就不发`() {
        val changes = listOf(special(SpecialAccessType.ACCESSIBILITY), grant("CAMERA"), background(DataCategory.CAMERA, name = maps))
        val findings = listOf(alert(RuleId.R19), alert(RuleId.R20), alert(RuleId.R04))
        for (off in NoticeKind.entries) {
            val notice = decide(changes, findings, enabled = NoticeKind.entries.toSet() - off)!!
            assertEquals(NoticeKind.entries - off, notice.items.map { it.kind })
        }
        assertNull(decide(changes, findings, enabled = emptySet()))
        // 关掉的那种提示不留记号: 以后打开了，再出现时照常通知。
        assertEquals(emptySet<String>(), decide(changes, findings, enabled = setOf(NoticeKind.SPECIAL_ACCESS))!!.keys)
    }

    // ---------------------------------------------------------------- 不重复

    @Test
    fun `同一件事 - 下一次快照不再发`() {
        val findings = listOf(alert(RuleId.R19), alert(RuleId.R04, name = maps))
        val first = decide(findings = findings)!!
        // 下一次快照: 提示还在，但不是新出现的，也没有新的变化。
        assertNull(decide(notified = first.keys))
        // 提示因为某次数据读不到消失过，现在又原样出现: 认得出是同一件事。
        assertNull(decide(findings = findings, notified = first.keys))
        assertNull(decide(findings = findings.reversed(), notified = SnapshotNotice.remembered(emptySet(), first.keys, now + DAY)))
    }

    @Test
    fun `又有了新的访问 - 算新的一件事；别的照旧不发`() {
        val first = decide(findings = listOf(alert(RuleId.R19), alert(RuleId.R20)))!!
        val again = decide(findings = listOf(alert(RuleId.R19, time = now + 1), alert(RuleId.R20)), notified = first.keys)!!
        assertEquals(listOf(NoticeItem.Alert(chat, NoticeKind.DENIED_ACCESS, RuleId.R19)), again.items)
        assertEquals(setOf("R19|${now + 1}|$chat"), again.keys)
    }

    @Test
    fun `同一条提示给了两遍 - 只算一件`() {
        val notice = decide(findings = listOf(alert(RuleId.R19), alert(RuleId.R19)))!!
        assertEquals(1, notice.items.size)
    }

    @Test
    fun `依据里没有时间的提示 - 也有记号，只是记不久`() {
        val bare = Finding(chat, RuleId.R19, Severity.HIGH, listOf(Evidence.DeniedPermission(p + "CAMERA", now)))
        val empty = Finding(chat, RuleId.R20, Severity.HIGH, emptyList())
        val notice = decide(findings = listOf(bare, empty))!!
        assertEquals(setOf("R19|${Long.MIN_VALUE}|$chat", "R20|${Long.MIN_VALUE}|$chat"), notice.keys)
        assertEquals(emptySet<String>(), SnapshotNotice.remembered(emptySet(), notice.keys, now))
    }

    @Test
    fun `记住通知过的 - 加上新的，去掉太旧的和读不懂的`() {
        val keep = SnapshotNotice.KEEP_DAYS * DAY
        val fresh = "R19|${now - keep}|$chat"
        val stale = "R19|${now - keep - 1}|$chat"
        val added = "R04|$now|$maps"
        assertEquals(
            setOf(added, fresh),
            SnapshotNotice.remembered(setOf(fresh, stale, "", "R19", "R19|x|$chat", "R19|5"), setOf(added), now),
        )
        // 包名里有分隔符也读得回来。
        assertEquals(setOf("R19|$now|a|b"), SnapshotNotice.remembered(emptySet(), setOf("R19|$now|a|b"), now))
    }

    @Test
    fun `记住通知过的 - 太多时只留最新的`() {
        val many = (0 until SnapshotNotice.MAX_KEYS + 20).mapTo(HashSet()) { "R19|${now - it}|$chat" }
        val kept = SnapshotNotice.remembered(many, emptySet(), now)
        assertEquals(SnapshotNotice.MAX_KEYS, kept.size)
        assertTrue("R19|$now|$chat" in kept)
        assertTrue("R19|${now - SnapshotNotice.MAX_KEYS}|$chat" !in kept)
    }

    // ---------------------------------------------------------------- 性质

    private val names = Arb.element(chat, maps, "android")

    private val changeArb: Arb<ChangeEvent> = arbitrary {
        val name = names.bind()
        when (Arb.int(0..3).bind()) {
            0 -> ChangeEvent.SpecialAccessChanged(name, Arb.enum<SpecialAccessType>().bind(), Arb.boolean().bind())
            1 -> ChangeEvent.PermissionChanged(
                name,
                p + Arb.element("CAMERA", "RECORD_AUDIO", "INTERNET").bind(),
                old = denied.takeIf { Arb.boolean().bind() },
                new = PermissionState(true, Arb.enum<Protection>().bind()),
            )
            2 -> ChangeEvent.FirstBackgroundAccess(name, Arb.enum<DataCategory>().bind(), Arb.element("A", "B").bind(), Arb.long(now - 3..now).bind())
            else -> ChangeEvent.SignatureChanged(name, setOf("aa"), setOf("bb"))
        }
    }

    private val findingArb: Arb<Finding> = arbitrary {
        val rule = Arb.element(RuleId.R04, RuleId.R19, RuleId.R20, RuleId.R21, RuleId.R05).bind()
        alert(rule, names.bind(), time = Arb.long(now - 2..now).bind(), severity = if (Arb.int(0..4).bind() == 0) Severity.INFO else rule.severity)
    }

    private val inputArb: Arb<NoticeInput> = arbitrary {
        // 刷新流程里一个应用的一条规则最多一条提示。
        val findings = Arb.list(findingArb, 0..6).bind().distinctBy { it.packageName to it.rule }
        NoticeInput(
            changes = Arb.list(changeArb, 0..8).bind(),
            newFindings = findings,
            trusted = Arb.set(arbitrary { Trust(names.bind(), Arb.enum<RuleId>().bind()) }, 0..4).bind(),
            enabled = Arb.set(Arb.enum<NoticeKind>(), 0..NoticeKind.entries.size).bind(),
            corePackages = if (Arb.boolean().bind()) setOf("android") else emptySet(),
            notified = findings.filter { Arb.int(0..3).bind() == 0 }.mapTo(HashSet()) { SnapshotNotice.keyOf(it) },
        )
    }

    @Test
    fun `PT-44 通知的内容和输入的顺序无关`() {
        PropTest.forAll(inputArb, Arb.long()) { input, seed ->
            val random = java.util.Random(seed)
            val shuffled = input.copy(changes = input.changes.shuffled(random), newFindings = input.newFindings.shuffled(random))
            assertEquals(SnapshotNotice.decide(input), SnapshotNotice.decide(shuffled))
        }
    }

    @Test
    fun `PT-45 通知里的每一件事都属于开着的类型，不重复，没有信任的、降级的、通知过的；发过以后原样再来一遍就不发`() {
        PropTest.forAll(inputArb) { input ->
            val notice = SnapshotNotice.decide(input)
            if (notice == null) return@forAll
            assertTrue(notice.items.isNotEmpty())
            assertEquals(notice.items.size, notice.items.toSet().size)
            for (item in notice.items) {
                assertTrue(item.kind in input.enabled)
                if (item is NoticeItem.Alert) {
                    assertTrue(Trust(item.packageName, item.rule) !in input.trusted)
                    val source = input.newFindings.filter { it.packageName == item.packageName && it.rule == item.rule }
                    assertTrue(source.any { !it.downgraded && SnapshotNotice.keyOf(it) !in input.notified })
                } else {
                    assertTrue(item.packageName !in input.corePackages)
                }
            }
            assertEquals(notice.items.count { it is NoticeItem.Alert }, notice.keys.size)
            // 记下这次通知过的，同样的提示再出现一遍: 一条提示都不会再发。
            val again = SnapshotNotice.decide(input.copy(changes = emptyList(), notified = input.notified + notice.keys))
            assertNull(again)
        }
    }
}
