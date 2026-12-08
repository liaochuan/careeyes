package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Test
import org.liaocl.careeyes.util.AmbientLevel
import org.liaocl.careeyes.util.ambientLevel

class AmbientLightTest {
    @Test fun `thresholds`() {
        assertEquals(AmbientLevel.DARK, ambientLevel(0f))
        assertEquals(AmbientLevel.DARK, ambientLevel(19.9f))
        assertEquals(AmbientLevel.DIM, ambientLevel(20f))
        assertEquals(AmbientLevel.DIM, ambientLevel(99f))
        assertEquals(AmbientLevel.OK, ambientLevel(100f))
    }

    @Test fun `missing sensor is unknown`() {
        assertEquals(AmbientLevel.UNKNOWN, ambientLevel(null))
        assertEquals(AmbientLevel.UNKNOWN, ambientLevel(Float.NaN))
    }
}
