package org.pingpimp.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UiValidationTest {
    @Test
    fun speedLimitRejectsMalformedNegativeAndNonFiniteInput() {
        listOf("oops", "-1", "NaN", "Infinity", "1e309", "1,2,3").forEach {
            assertNull("Invalid speed limit: $it", parseLimitMbps(it))
        }
    }

    @Test
    fun speedLimitAcceptsUnlimitedAndDecimalSeparators() {
        assertEquals(0.0, parseLimitMbps("")!!, 0.0)
        assertEquals(0.0, parseLimitMbps(" 0 ")!!, 0.0)
        assertEquals(12.5, parseLimitMbps("12.5")!!, 0.0)
        assertEquals(12.5, parseLimitMbps("12,5")!!, 0.0)
    }
}
