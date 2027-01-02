package io.github.handsomevictor.accessmonitor.core.detail

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.Generators.HOUR
import io.github.handsomevictor.accessmonitor.core.testing.Generators.NOW
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.pair
import io.kotest.property.arbitrary.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DetailNotesTest {

    private val p = "android.permission."
    private val seenOff = NOW - 24 * HOUR

    /** 访问在看到权限关着之前。 */
    private val used = OpAccess(OpMode.IGNORED, lastAccessBackground = seenOff - HOUR)

    /** 访问在看到权限关着之后。 */
    private val usedLater = OpAccess(OpMode.IGNORED, lastAccessBackground = seenOff + HOUR)

    private fun line(permission: String, granted: Boolean, access: OpAccess?, deniedSince: Long? = seenOff) = PermissionLine(
        permission = permission,
        granted = granted,
        protection = Protection.DANGEROUS,
        deniedSince = if (granted) null else deniedSince,
        op = PermissionCatalog.opOf(permission),
        access = access,
    )

    private fun finding(rule: RuleId, vararg evidence: Evidence) = Finding("com.example.app", rule, rule.severity, evidence.toList())

    // ---------------------------------------------------------------- 权限关着、却有访问时间

    @Test
    fun `已授予的权限 - 有访问时间是正常的，不加说明`() {
        for (access in listOf(used, usedLater)) {
            assertNull(DetailNotes.deniedAccess(line(p + "CAMERA", granted = true, access = access), alerted = emptySet()))
            assertNull(DetailNotes.deniedAccess(line(p + "CAMERA", granted = true, access = access), alerted = setOf(OpCatalog.CAMERA)))
        }
    }

    @Test
    fun `未授予、没有访问时间 - 不加说明`() {
        val camera = p + "CAMERA"
        assertNull(DetailNotes.deniedAccess(line(camera, granted = false, access = null), emptySet()))
        // 只有模式，没有任何时间。
        assertNull(DetailNotes.deniedAccess(line(camera, granted = false, access = OpAccess(OpMode.IGNORED)), emptySet()))
        // 只有"被系统拒绝"的时间: 它没有用成，和"关着"不矛盾。
        assertNull(DetailNotes.deniedAccess(line(camera, granted = false, access = OpAccess(OpMode.IGNORED, lastReject = NOW - HOUR)), emptySet()))
    }

    @Test
    fun `没有对应操作的权限 - 不加说明`() {
        val line = PermissionLine(p + "POST_NOTIFICATIONS", granted = false, protection = Protection.DANGEROUS, deniedSince = null, op = null, access = null)
        assertNull(DetailNotes.deniedAccess(line, emptySet()))
    }

    @Test
    fun `未授予、有访问时间、这次访问已经在提示里 - 指到那条提示`() {
        val line = line(p + "CAMERA", granted = false, access = usedLater)
        assertEquals(DeniedAccessNote.SEE_ALERT, DetailNotes.deniedAccess(line, alerted = setOf(OpCatalog.CAMERA)))
    }

    @Test
    fun `未授予、访问在看到它关着之前、没有对应的提示 - 说可能是权限还开着时用的`() {
        val line = line(p + "CAMERA", granted = false, access = used)
        assertEquals(DeniedAccessNote.MAYBE_EARLIER, DetailNotes.deniedAccess(line, alerted = emptySet()))
        // 提示说的是别的操作: 这一行照样按"没有对应的提示"写。
        assertEquals(DeniedAccessNote.MAYBE_EARLIER, DetailNotes.deniedAccess(line, alerted = setOf(OpCatalog.RECORD_AUDIO)))
        // 前台的访问时间一样算。
        val foreground = OpAccess(OpMode.IGNORED, lastAccessForeground = seenOff - HOUR)
        assertEquals(DeniedAccessNote.MAYBE_EARLIER, DetailNotes.deniedAccess(line(p + "CAMERA", granted = false, access = foreground), emptySet()))
    }

    @Test
    fun `未授予、访问在看到它关着之后、没有对应的提示 - 不说是关掉之前用的`() {
        val camera = p + "CAMERA"
        assertEquals(DeniedAccessNote.LATER_UNSURE, DetailNotes.deniedAccess(line(camera, granted = false, access = usedLater), emptySet()))
        assertEquals(DeniedAccessNote.LATER_UNSURE, DetailNotes.deniedAccess(line(camera, granted = false, access = usedLater), setOf(OpCatalog.RECORD_AUDIO)))
        val foreground = OpAccess(OpMode.IGNORED, lastAccessForeground = seenOff + HOUR)
        assertEquals(DeniedAccessNote.LATER_UNSURE, DetailNotes.deniedAccess(line(camera, granted = false, access = foreground), emptySet()))
    }

    @Test
    fun `前台和后台两个时间一前一后 - 有一个在之后就按之后写`() {
        val camera = p + "CAMERA"
        val backgroundLater = OpAccess(OpMode.IGNORED, lastAccessForeground = seenOff - HOUR, lastAccessBackground = seenOff + HOUR)
        assertEquals(DeniedAccessNote.LATER_UNSURE, DetailNotes.deniedAccess(line(camera, granted = false, access = backgroundLater), emptySet()))
        val foregroundLater = OpAccess(OpMode.IGNORED, lastAccessForeground = seenOff + HOUR, lastAccessBackground = seenOff - HOUR)
        assertEquals(DeniedAccessNote.LATER_UNSURE, DetailNotes.deniedAccess(line(camera, granted = false, access = foregroundLater), emptySet()))
    }

    @Test
    fun `访问时间和看到它关着是同一刻 - 不算之后（和规则的比法一样）`() {
        val same = OpAccess(OpMode.IGNORED, lastAccessBackground = seenOff)
        assertEquals(DeniedAccessNote.MAYBE_EARLIER, DetailNotes.deniedAccess(line(p + "CAMERA", granted = false, access = same), emptySet()))
        val justAfter = OpAccess(OpMode.IGNORED, lastAccessBackground = seenOff + 1)
        assertEquals(DeniedAccessNote.LATER_UNSURE, DetailNotes.deniedAccess(line(p + "CAMERA", granted = false, access = justAfter), emptySet()))
    }

    @Test
    fun `没记过什么时候看到它关着 - 分不出先后，不说在之后`() {
        val camera = p + "CAMERA"
        for (access in listOf(used, usedLater, OpAccess(OpMode.IGNORED, running = true))) {
            val line = line(camera, granted = false, access = access, deniedSince = null)
            assertEquals(DeniedAccessNote.MAYBE_EARLIER, DetailNotes.deniedAccess(line, emptySet()), access.toString())
        }
    }

    @Test
    fun `正在使用 - 算有访问；看到过它关着时按之后写`() {
        val camera = p + "CAMERA"
        val running = OpAccess(OpMode.IGNORED, running = true)
        assertEquals(DeniedAccessNote.LATER_UNSURE, DetailNotes.deniedAccess(line(camera, granted = false, access = running), emptySet()))
        // 记着的时间都在之前，但现在正在用: 也是之后。
        val both = OpAccess(OpMode.IGNORED, lastAccessBackground = seenOff - HOUR, running = true)
        assertEquals(DeniedAccessNote.LATER_UNSURE, DetailNotes.deniedAccess(line(camera, granted = false, access = both), emptySet()))
    }

    @Test
    fun `只有被系统拒绝的时间在之后 - 不算访问在之后`() {
        val rejectedLater = OpAccess(OpMode.IGNORED, lastAccessBackground = seenOff - HOUR, lastReject = seenOff + HOUR)
        assertEquals(DeniedAccessNote.MAYBE_EARLIER, DetailNotes.deniedAccess(line(p + "CAMERA", granted = false, access = rejectedLater), emptySet()))
    }

    @Test
    fun `不靠这项权限也用得到的数据 - 说这样的记录不说明什么，不说会列进提示`() {
        // 读存储、读手机状态: 没有权限也有合法的办法用到，"权限关着却有访问"那条规则不管它们。
        for (permission in listOf(p + "READ_MEDIA_IMAGES", p + "READ_PHONE_STATE", p + "BLUETOOTH_SCAN")) {
            // 先后都一样: 这类记录规则不管，不按时间分。
            for (access in listOf(used, usedLater)) {
                val line = line(permission, granted = false, access = access)
                assertEquals(DeniedAccessNote.NOT_REQUIRED, DetailNotes.deniedAccess(line, alerted = emptySet()), permission)
            }
        }
    }

    @Test
    fun `任意一行 - 只有未授予并且有访问时间才加；指到提示的那种一定真有那条提示`() {
        val permissions = PermissionCatalog.OP_BY_PERMISSION.keys.toList()
        val alertedOps = Arb.set(Arb.element(OpCatalog.WATCHED_OPS.toList()), 0..4)
        // 一半的权限记着"什么时候看到它关着"，时间和访问时间在同一个范围里: 之前、之后两种都会出现。
        val seen = Arb.map(Arb.element(permissions), Generators.time, minSize = 0, maxSize = permissions.size)
        var earlier = 0
        var later = 0
        PropTest.forAll(Arb.pair(Generators.permissions, seen), Generators.ops(), alertedOps) { (states, deniedSince), ops, alerted ->
            val sections = PermissionSections.build(states, ops, deniedSince)
            val lines = sections.categories.flatMap { it.permissions } + sections.otherDangerous + sections.rest
            for (line in lines) {
                val note = DetailNotes.deniedAccess(line, alerted)
                val access = line.access
                val shown = !line.granted && line.op != null && access != null && (access.lastAccess != null || access.running)
                assertEquals(shown, note != null, line.toString())
                val gated = line.op in OpCatalog.GATING_PERMISSIONS && line.op !in alerted
                val since = line.deniedSince
                val after = since != null && access != null &&
                    (access.running || listOfNotNull(access.lastAccessForeground, access.lastAccessBackground).any { it > since })
                when (note) {
                    DeniedAccessNote.SEE_ALERT -> assertEquals(true, line.op in alerted)
                    DeniedAccessNote.MAYBE_EARLIER -> {
                        // 说"可能是权限还开着时用的": 一定没有哪个访问在看到它关着之后。
                        assertEquals(true, gated && !after, line.toString())
                        earlier++
                    }
                    DeniedAccessNote.LATER_UNSURE -> {
                        assertEquals(true, gated && after, line.toString())
                        later++
                    }
                    DeniedAccessNote.NOT_REQUIRED -> assertEquals(true, line.op !in OpCatalog.GATING_PERMISSIONS && line.op !in alerted)
                    null -> Unit
                }
            }
        }
        // 两种说明都真的走到了，上面的断言不是空转。
        assertEquals(true, earlier > 0 && later > 0, "之前 $earlier 次，之后 $later 次")
        // 上面的性质依赖名单里真的两种都有。
        assertEquals(true, permissions.any { PermissionCatalog.opOf(it) in OpCatalog.GATING_PERMISSIONS })
        assertEquals(true, permissions.any { PermissionCatalog.opOf(it) !in OpCatalog.GATING_PERMISSIONS })
    }

    // ---------------------------------------------------------------- 哪些操作已经在提示里

    @Test
    fun `提示里点到的操作 - 只看“权限关着却有访问记录”那一条的访问依据`() {
        val findings = listOf(
            finding(
                RuleId.R19,
                Evidence.DeniedPermission(p + "CAMERA", NOW - 24 * HOUR),
                Evidence.Access(OpCatalog.CAMERA, NOW - HOUR, background = true),
            ),
            // 别的规则也拿访问当依据（在后台用过位置）: 那不是"关着却用了"，不算。
            finding(RuleId.R03, Evidence.Access(OpCatalog.FINE_LOCATION, NOW - HOUR, background = true)),
        )
        assertEquals(setOf(OpCatalog.CAMERA), DetailNotes.deniedAccessAlerted(findings))
    }

    @Test
    fun `没有那条提示 - 一个操作都没有`() {
        assertEquals(emptySet<String>(), DetailNotes.deniedAccessAlerted(emptyList()))
        val other = finding(RuleId.R08, Evidence.GrantedPermission(p + "ACCESS_BACKGROUND_LOCATION"))
        assertEquals(emptySet<String>(), DetailNotes.deniedAccessAlerted(listOf(other)))
    }

    @Test
    fun `精确位置和大致位置 - 提示说的是哪一个操作，就只指那一行`() {
        val findings = listOf(
            finding(
                RuleId.R19,
                Evidence.DeniedPermission(p + "ACCESS_COARSE_LOCATION", NOW - 24 * HOUR),
                Evidence.DeniedPermission(p + "ACCESS_FINE_LOCATION", NOW - 24 * HOUR),
                Evidence.Access(OpCatalog.FINE_LOCATION, NOW - HOUR, background = false),
            ),
        )
        val alerted = DetailNotes.deniedAccessAlerted(findings)
        val states = mapOf(
            p + "ACCESS_FINE_LOCATION" to PermissionState(false, Protection.DANGEROUS),
            p + "ACCESS_COARSE_LOCATION" to PermissionState(false, Protection.DANGEROUS),
        )
        val ops = mapOf(
            OpCatalog.FINE_LOCATION to OpAccess(OpMode.IGNORED, lastAccessForeground = NOW - HOUR),
            OpCatalog.COARSE_LOCATION to OpAccess(OpMode.IGNORED, lastAccessForeground = NOW - 48 * HOUR),
        )
        val deniedSince = states.keys.associateWith { NOW - 24 * HOUR }
        val lines = PermissionSections.build(states, ops, deniedSince).categories.single().permissions.associateBy { it.permission }
        assertEquals(DeniedAccessNote.SEE_ALERT, DetailNotes.deniedAccess(lines.getValue(p + "ACCESS_FINE_LOCATION"), alerted))
        assertEquals(DeniedAccessNote.MAYBE_EARLIER, DetailNotes.deniedAccess(lines.getValue(p + "ACCESS_COARSE_LOCATION"), alerted))
    }
}
