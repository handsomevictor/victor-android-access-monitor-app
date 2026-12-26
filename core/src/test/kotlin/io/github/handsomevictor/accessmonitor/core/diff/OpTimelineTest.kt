package io.github.handsomevictor.accessmonitor.core.diff

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpEventSource
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OpTimelineTest {

    private val name = "com.example.app0"
    private val camera = "android:camera"
    private val location = "android:fine_location"

    private fun event(op: String, time: Long, background: Boolean, duration: Long? = null) =
        OpEvent(name, op, time, background, OpEventSource.SNAPSHOT, duration)

    // ---------------------------------------------------------------- 性质

    @Test
    fun `PT-25 和自己比没有新访问`() {
        PropTest.forAll(Generators.ops(Generators.anyTime)) { ops ->
            assertEquals(emptyList<OpEvent>(), OpTimeline.infer(name, ops, ops))
        }
    }

    @Test
    fun `PT-25 每个事件都对应一个确实变新了的时间，变新了的一个不漏`() {
        PropTest.forAll(Generators.ops(Generators.anyTime), Generators.ops(Generators.anyTime)) { old, new ->
            val events = OpTimeline.infer(name, old, new)
            val expected = HashSet<Triple<String, Long, Boolean>>()
            for ((op, access) in new) {
                val fg = access.lastAccessForeground
                val bg = access.lastAccessBackground
                val oldFg = old[op]?.lastAccessForeground
                val oldBg = old[op]?.lastAccessBackground
                if (fg != null && (oldFg == null || fg > oldFg)) expected += Triple(op, fg, false)
                if (bg != null && (oldBg == null || bg > oldBg)) expected += Triple(op, bg, true)
            }
            assertEquals(expected, events.map { Triple(it.op, it.time, it.background) }.toSet())
            assertEquals(expected.size, events.size)
            assertTrue(events.all { it.packageName == name && it.source == OpEventSource.SNAPSHOT })
            assertEquals(events.sortedBy { it.time }.map { it.time }, events.map { it.time })
            assertTrue(events.all { it.durationMs == null || it.durationMs >= 0 })
        }
    }

    @Test
    fun `PT-25 连续几次刷新，同一次访问不会被记两遍`() {
        // 时间只会往前走的一串读数: 每一步都在上一步的基础上把某些时间推后。
        PropTest.forAll(Arb.list(Generators.ops(Generators.time), 1..6)) { steps ->
            var current = emptyMap<String, OpAccess>()
            val all = ArrayList<OpEvent>()
            for (step in steps) {
                val next = HashMap(current)
                for ((op, access) in step) {
                    val before = current[op]
                    next[op] = access.copy(
                        lastAccessForeground = later(before?.lastAccessForeground, access.lastAccessForeground),
                        lastAccessBackground = later(before?.lastAccessBackground, access.lastAccessBackground),
                    )
                }
                all += OpTimeline.infer(name, current, next)
                current = next
            }
            val keys = all.map { Triple(it.op, it.time, it.background) }
            assertEquals(keys.toSet().size, keys.size)
            // 最后一次读数里的每个时间，时间线里都有。
            for ((op, access) in current) {
                access.lastAccessForeground?.let { assertTrue(Triple(op, it, false) in keys) }
                access.lastAccessBackground?.let { assertTrue(Triple(op, it, true) in keys) }
            }
        }
    }

    private fun later(a: Long?, b: Long?): Long? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }

    @Test
    fun `PT-26 首次后台访问 - 每个新类别只报一次，取最早的一次，已经见过的不报`() {
        val events = Arb.list(
            arbitrary {
                OpEvent(
                    name,
                    Arb.element(Generators.OPS).bind(),
                    Generators.anyTime.bind(),
                    Arb.boolean().bind(),
                    OpEventSource.SNAPSHOT,
                )
            },
            0..12,
        )
        val seen = Arb.list(Arb.enum<DataCategory>(), 0..4)
        PropTest.forAll(events, seen) { list, seenList ->
            val seenBefore = seenList.toSet()
            val result = OpTimeline.firstBackgroundAccesses(seenBefore, list)
            val categories = result.map { it.category }
            assertEquals(categories.toSet().size, categories.size)
            assertTrue(categories.none { it in seenBefore })
            val background = list.filter { it.background }
            for (first in result) {
                val sameCategory = background.filter {
                    OpCatalog.categoryOf(it.op) == first.category
                }
                assertEquals(sameCategory.minOf { it.time }, first.time)
                assertTrue(sameCategory.any { it.op == first.op && it.time == first.time })
            }
            // 有后台访问的新类别一个不漏。
            val expected = background
                .mapNotNull { OpCatalog.categoryOf(it.op) }
                .filter { it !in seenBefore }
                .toSet()
            assertEquals(expected, categories.toSet())
            // 输入的顺序不影响结果。
            assertEquals(result.toSet(), OpTimeline.firstBackgroundAccesses(seenBefore, list.reversed()).toSet())
        }
    }

    // ---------------------------------------------------------------- 例子

    @Test
    fun `第一次读到时，已有的每个时间各算一次访问`() {
        val ops = mapOf(camera to OpAccess(OpMode.ALLOWED, lastAccessForeground = 200, lastAccessBackground = 100))
        assertEquals(
            listOf(event(camera, 100, background = true), event(camera, 200, background = false)),
            OpTimeline.infer(name, emptyMap(), ops),
        )
    }

    @Test
    fun `时间变新才算，没变、变旧、消失都不算`() {
        val old = mapOf(
            camera to OpAccess(OpMode.ALLOWED, lastAccessForeground = 100, lastAccessBackground = 100),
            location to OpAccess(OpMode.ALLOWED, lastAccessForeground = 100, lastAccessBackground = 100),
        )
        val new = mapOf(
            camera to OpAccess(OpMode.ALLOWED, lastAccessForeground = 100, lastAccessBackground = 150),
            location to OpAccess(OpMode.ALLOWED, lastAccessForeground = 50, lastAccessBackground = null),
        )
        assertEquals(listOf(event(camera, 150, background = true)), OpTimeline.infer(name, old, new))
        assertEquals(emptyList<OpEvent>(), OpTimeline.infer(name, old, emptyMap()))
    }

    @Test
    fun `只有被拒绝的尝试不产生访问事件`() {
        val new = mapOf(camera to OpAccess(OpMode.IGNORED, lastReject = 500))
        assertEquals(emptyList<OpEvent>(), OpTimeline.infer(name, emptyMap(), new))
    }

    @Test
    fun `时长只记在最近的那一次访问上，负数的时长不要`() {
        val both = OpAccess(OpMode.ALLOWED, lastAccessForeground = 200, lastAccessBackground = 100, lastDurationMs = 3_000)
        assertEquals(
            listOf(event(camera, 100, background = true), event(camera, 200, background = false, duration = 3_000)),
            OpTimeline.infer(name, emptyMap(), mapOf(camera to both)),
        )
        val unknown = OpAccess(OpMode.ALLOWED, lastAccessForeground = 200, lastDurationMs = -1)
        assertEquals(listOf(event(camera, 200, background = false)), OpTimeline.infer(name, emptyMap(), mapOf(camera to unknown)))
    }

    @Test
    fun `首次后台访问的例子`() {
        val events = listOf(
            event(camera, 300, background = true),
            event(location, 200, background = true),
            event("android:coarse_location", 100, background = true),
            event("android:record_audio", 50, background = false),
            event("android:some_future_op", 10, background = true),
        )
        assertEquals(
            listOf(
                ChangeEvent.FirstBackgroundAccess(name, DataCategory.LOCATION, "android:coarse_location", 100),
                ChangeEvent.FirstBackgroundAccess(name, DataCategory.CAMERA, camera, 300),
            ),
            OpTimeline.firstBackgroundAccesses(emptySet(), events),
        )
        assertEquals(
            listOf(ChangeEvent.FirstBackgroundAccess(name, DataCategory.CAMERA, camera, 300)),
            OpTimeline.firstBackgroundAccesses(setOf(DataCategory.LOCATION), events),
        )
        assertEquals(emptyList<ChangeEvent>(), OpTimeline.firstBackgroundAccesses(DataCategory.entries.toSet(), events))
    }
}
