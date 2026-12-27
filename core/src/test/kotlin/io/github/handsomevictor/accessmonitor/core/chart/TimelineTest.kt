package io.github.handsomevictor.accessmonitor.core.chart

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpEventSource
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.float
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimelineTest {

    private val hour = TimeBuckets.HOUR
    private val day = TimeBuckets.DAY
    private val now = Generators.NOW
    private val week = TimeWindow(now - 7 * day, now)
    private val name = "com.example.chat"

    private fun event(
        op: String,
        time: Long,
        background: Boolean = false,
        source: OpEventSource = OpEventSource.SNAPSHOT,
        durationMs: Long? = null,
    ) = OpEvent(name, op, time, background, source, durationMs)

    // ---------------------------------------------------------------- 整理

    @Test
    fun `没有访问 - 一行都没有`() {
        val data = Timeline.build(emptyList(), week)
        assertTrue(data.isEmpty)
        assertFalse(data.inferred)
        assertEquals(week, data.window)
    }

    @Test
    fun `按数据的类别分行，行按类别的固定顺序，每行按时间排`() {
        val data = Timeline.build(
            listOf(
                event("android:record_audio", now - 2 * hour),
                event("android:camera", now - 3 * hour, background = true),
                event("android:camera", now - 5 * day),
                event("android:fine_location", now - day),
            ),
            week,
        )
        assertEquals(listOf(DataCategory.LOCATION, DataCategory.CAMERA, DataCategory.MICROPHONE), data.rows.map { it.category })
        val camera = data.rows[1]
        assertEquals(listOf(now - 5 * day, now - 3 * hour), camera.marks.map { it.time })
        assertEquals(1, camera.foreground)
        assertEquals(1, camera.background)
        assertEquals(listOf(Timeline.FOREGROUND, Timeline.BACKGROUND), camera.marks.map { it.series })
        assertTrue(data.inferred)
    }

    @Test
    fun `同一类、同一时刻、同是前台的几个操作合成一个标记；前台和后台分开`() {
        val time = now - hour
        val data = Timeline.build(
            listOf(
                event("android:fine_location", time),
                event("android:coarse_location", time),
                event("android:coarse_location", time),
                event("android:fine_location", time, background = true),
            ),
            week,
        )
        val marks = data.rows.single().marks
        assertEquals(2, marks.size)
        assertEquals(listOf("android:coarse_location", "android:fine_location"), marks[0].ops)
        assertFalse(marks[0].background)
        assertEquals(listOf("android:fine_location"), marks[1].ops)
        assertTrue(marks[1].background)
    }

    @Test
    fun `范围之外的、不认识的操作不画`() {
        val data = Timeline.build(
            listOf(
                event("android:camera", week.start - 1),
                event("android:camera", week.end),
                event("android:some_future_op", now - hour),
                event("android:camera", week.start),
            ),
            week,
        )
        assertEquals(listOf(week.start), data.rows.single().marks.map { it.time })
    }

    @Test
    fun `有时长的画成一段，最晚到范围的结尾；负数的时长当成没有`() {
        val data = Timeline.build(
            listOf(
                event("android:camera", now - 3 * hour, durationMs = 20 * 60_000L),
                event("android:camera", now - hour, durationMs = 5 * hour),
                event("android:camera", now - 2 * hour, durationMs = -5),
                event("android:camera", now - 4 * hour, durationMs = Long.MAX_VALUE),
            ),
            week,
        )
        val marks = data.rows.single().marks
        assertEquals(listOf(now, now - 3 * hour + 20 * 60_000L, now - 2 * hour, now), marks.map { it.end })
        assertEquals(listOf(4 * hour, 20 * 60_000L, 0L, hour), marks.map { it.durationMs })
    }

    @Test
    fun `系统历史里的记录不算推断出来的；合在一起时只要有一个是推断的就算`() {
        val history = Timeline.build(listOf(event("android:camera", now - hour, source = OpEventSource.HISTORY)), week)
        assertFalse(history.inferred)
        assertFalse(history.rows.single().marks.single().inferred)
        val mixed = Timeline.build(
            listOf(
                event("android:fine_location", now - hour, source = OpEventSource.HISTORY),
                event("android:coarse_location", now - hour),
            ),
            week,
        )
        assertTrue(mixed.rows.single().marks.single().inferred)
    }

    // ---------------------------------------------------------------- 点中了哪个

    private val marks = Timeline.build(
        listOf(
            event("android:camera", week.start + day),
            event("android:camera", week.start + 3 * day, background = true),
            event("android:camera", week.start + 5 * day, durationMs = day),
        ),
        week,
    ).rows.single().marks

    @Test
    fun `点中 - 离得最近的那个；太远就没点中`() {
        assertEquals(0, Timeline.hit(marks, week, emptySet(), x = 1f / 7, tolerance = 0.02f))
        assertEquals(0, Timeline.hit(marks, week, emptySet(), x = 1f / 7 + 0.015f, tolerance = 0.02f))
        assertEquals(-1, Timeline.hit(marks, week, emptySet(), x = 2f / 7, tolerance = 0.02f))
        // 两个之间: 靠近哪个算哪个。
        assertEquals(1, Timeline.hit(marks, week, emptySet(), x = 2.2f / 7, tolerance = 0.5f))
        assertEquals(0, Timeline.hit(marks, week, emptySet(), x = 1.8f / 7, tolerance = 0.5f))
        assertEquals(-1, Timeline.hit(marks, week, emptySet(), Float.NaN, tolerance = 0.5f))
        assertEquals(-1, Timeline.hit(emptyList(), week, emptySet(), 0.5f, tolerance = 0.5f))
    }

    @Test
    fun `点中 - 一段访问的中间哪里都算`() {
        assertEquals(2, Timeline.hit(marks, week, emptySet(), x = 5.5f / 7, tolerance = 0f))
        assertEquals(-1, Timeline.hit(marks, week, emptySet(), x = 4.5f / 7, tolerance = 0f))
    }

    @Test
    fun `点中 - 隐藏的系列和看不见的标记点不到`() {
        assertEquals(-1, Timeline.hit(marks, week, setOf(Timeline.BACKGROUND), x = 3f / 7, tolerance = 0.02f))
        assertEquals(1, Timeline.hit(marks, week, setOf(Timeline.FOREGROUND), x = 3f / 7, tolerance = 0.02f))
        // 放大到只看第 2、3 天: 第 1 天的标记不在里面，离得再近也点不到。
        val zoomed = TimeWindow(week.start + 2 * day, week.start + 4 * day)
        assertEquals(1, Timeline.hit(marks, zoomed, emptySet(), x = 0f, tolerance = 1f))
        assertEquals(-1, Timeline.hit(marks, zoomed, setOf(Timeline.BACKGROUND), x = 0f, tolerance = 1f))
    }

    // ---------------------------------------------------------------- 性质

    private val events: Arb<List<OpEvent>> = Arb.list(
        arbitrary {
            OpEvent(
                packageName = name,
                op = Arb.element(Generators.OPS).bind(),
                time = Arb.long((week.start - day)..(week.end + day)).bind(),
                background = Arb.boolean().bind(),
                source = Arb.enum<OpEventSource>().bind(),
                durationMs = Arb.element(-1L, 0L, 1L, 90_000L, 3 * day, Long.MAX_VALUE).orNull(0.5).bind(),
            )
        },
        0..40,
    )

    @Test
    fun `PT-49 时间线不丢不多 - 每条在范围里的、认识的访问都在它那一类的行里，标记都在范围里并且按时间排`() {
        PropTest.forAll(events) { list ->
            val data = Timeline.build(list, week)
            val expected = list
                .filter { it.time in week && OpCatalog.categoryOf(it.op) != null }
                .map { Triple(OpCatalog.categoryOf(it.op), it.time, it.background) }
                .toSet()
            val actual = data.rows.flatMap { row -> row.marks.map { Triple(row.category, it.time, it.background) } }
            // 同一类、同一时刻、同是前台（后台）的只有一个标记。
            assertEquals(expected.size, actual.size)
            assertEquals(expected, actual.toSet())
            for (row in data.rows) {
                assertTrue(row.marks.isNotEmpty())
                assertEquals(row.marks.size, row.foreground + row.background)
                assertEquals(row.marks.map { it.time }.sorted(), row.marks.map { it.time })
                for (mark in row.marks) {
                    assertTrue(mark.time in week && mark.end >= mark.time && mark.end <= week.end)
                    assertEquals(mark.ops.sorted().distinct(), mark.ops)
                    assertTrue(mark.ops.all { OpCatalog.categoryOf(it) == row.category })
                }
            }
            assertEquals(data.rows.map { it.category }.sorted(), data.rows.map { it.category })
            // 和输入的顺序无关。
            assertEquals(data, Timeline.build(list.reversed(), week))
        }
    }

    @Test
    fun `PT-50 点中的标记一定看得见 - 和现在看的时间有重叠、系列没有隐藏、离得不超过给的距离`() {
        val windows = arbitrary {
            val start = Arb.long(week.start..(week.end - hour)).bind()
            TimeWindow(start, Arb.long((start + hour)..week.end).bind())
        }
        val taps = arbitrary {
            Arb.set(Arb.element(Timeline.FOREGROUND, Timeline.BACKGROUND), 0..2).bind() to Arb.float(-0.2f, 1.2f).bind()
        }
        PropTest.forAll(events, windows, taps) { list, visible, (hide, x) ->
            val tolerance = 0.05f
            for (row in Timeline.build(list, week).rows) {
                val index = Timeline.hit(row.marks, visible, hide, x, tolerance)
                val candidates = row.marks.filter { visible.overlaps(it.time, it.end) && it.series !in hide }
                fun distance(mark: TimelineMark): Float {
                    val from = visible.fraction(mark.time)
                    val to = visible.fraction(mark.end)
                    return if (x < from) from - x else if (x > to) x - to else 0f
                }
                if (x.isNaN()) {
                    assertEquals(-1, index)
                } else if (index < 0) {
                    assertTrue(candidates.none { distance(it) <= tolerance }, "有够近的却没点中")
                } else {
                    val mark = row.marks[index]
                    assertTrue(mark in candidates)
                    assertTrue(distance(mark) <= tolerance)
                    // 没有比它更近的。
                    assertTrue(candidates.none { distance(it) < distance(mark) })
                }
            }
        }
    }
}
