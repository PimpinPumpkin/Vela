package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.model.TravelMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The walking rules' switches and their clamps (SPEC 11.5). */
class WalkDialsTest {
    @After fun noOverride() { TuneOverride.reader = null }

    private fun dials(vararg kv: Pair<String, Double>) {
        val m = kv.toMap()
        TuneOverride.reader = { key -> m[key] }
    }

    /** "At the light, turn right" is a car's landmark: a walk's traffic lights were looked up
     *  (Overpass where no region is downloaded) and said as on a drive. */
    @Test fun `a walk gets no light cues unless the switch is off, a drive and a ride keep them`() {
        assertTrue(WalkDials.lightCues(TravelMode.DRIVE))
        assertTrue(WalkDials.lightCues(TravelMode.BICYCLE))
        assertFalse(WalkDials.lightCues(TravelMode.WALK))
        dials("walkLightCues" to 0.0)
        assertTrue(WalkDials.lightCues(TravelMode.WALK))
        assertTrue(WalkDials.lightCues(TravelMode.DRIVE))
        assertTrue(WalkDials.lightCues(TravelMode.BICYCLE))
    }

    @Test fun `every rule is on by default and each switch turns it off`() {
        assertTrue(WalkDials.openNamed() && WalkDials.jogs() && WalkDials.startPass())
        dials("walkOpenNamed" to 0.0, "walkJogs" to 0.0, "walkStartPass" to 0.0)
        assertFalse(WalkDials.openNamed())
        assertFalse(WalkDials.jogs())
        assertFalse(WalkDials.startPass())
    }

    @Test fun `a pushed size is clamped`() {
        dials("walkJogM" to 500.0, "walkStartPassM" to -3.0, "walkStartPassMinM" to 99.0, "walkOpenNameMs" to 60_000.0, "walkOpenNameUrgentMs" to 1.0)
        assertEquals(40.0, WalkDials.jogM(), 0.0)
        assertEquals(20.0, WalkDials.startPassM(), 0.0)
        assertEquals(30.0, WalkDials.startPassMinM(), 0.0)
        assertEquals(8_000L, WalkDials.openNameMs(urgent = false))
        assertEquals(300L, WalkDials.openNameMs(urgent = true))
    }
}
