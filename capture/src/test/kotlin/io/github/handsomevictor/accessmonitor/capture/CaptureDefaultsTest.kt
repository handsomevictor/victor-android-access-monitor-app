package io.github.handsomevictor.accessmonitor.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureDefaultsTest {

    @Test
    fun `默认时长在可选项里`() {
        assertTrue(CaptureDefaults.DEFAULT_DURATION_MINUTES in CaptureDefaults.DURATION_OPTIONS_MINUTES)
        assertEquals(30, CaptureDefaults.DEFAULT_DURATION_MINUTES)
    }

    @Test
    fun `可选项里有不限时`() {
        assertTrue(CaptureDefaults.UNLIMITED in CaptureDefaults.DURATION_OPTIONS_MINUTES)
    }
}
