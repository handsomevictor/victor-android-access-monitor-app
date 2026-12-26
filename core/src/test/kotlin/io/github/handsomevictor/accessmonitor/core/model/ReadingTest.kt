package io.github.handsomevictor.accessmonitor.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ReadingTest {

    @Test
    fun `读到了 - 空的值也是读到了，和读不到不一样`() {
        val empty: Reading<List<String>> = Reading.Ok(emptyList())
        assertEquals(emptyList<String>(), empty.valueOrNull())
        assertNull(empty.reasonOrNull())
        assertEquals(Reading.Ok(0), empty.map { it.size })
    }

    @Test
    fun `读不到 - 没有值，原因在变换后不丢`() {
        for (reason in Reading.Reason.entries) {
            val missing: Reading<List<String>> = Reading.Unavailable(reason, "SecurityException")
            assertNull(missing.valueOrNull())
            assertEquals(reason, missing.reasonOrNull())
            assertEquals(Reading.Unavailable(reason, "SecurityException"), missing.map { it.size })
        }
    }
}
