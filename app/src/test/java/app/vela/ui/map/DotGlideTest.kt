package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class DotGlideTest {
    @Test fun aLongerStepTakesLongerAndOneAcrossTheScreenIsAtOnce() {
        assertEquals(DotGlide.NEAR_MS, DotGlide.ms(20.0, 400.0))
        assertEquals(DotGlide.MID_MS, DotGlide.ms(200.0, 400.0))
        assertEquals(0, DotGlide.ms(500.0, 400.0))
    }

    @Test fun aShortStepIsSteadyAndALongOneEasesAtBothEnds() {
        assertEquals(0.25, DotGlide.progress(0.25, DotGlide.NEAR_MS), 1e-9)
        assertEquals(0.0, DotGlide.progress(0.0, DotGlide.MID_MS), 1e-9)
        assertEquals(0.5, DotGlide.progress(0.5, DotGlide.MID_MS), 1e-9)
        assertEquals(1.0, DotGlide.progress(1.0, DotGlide.MID_MS), 1e-9)
    }

    @Test fun theShortWayOverTheDateLine() {
        assertEquals(181.0, DotGlide.nearLng(-179.0, 179.0), 1e-9)
    }
}
