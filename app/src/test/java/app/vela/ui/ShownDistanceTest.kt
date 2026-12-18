package app.vela.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** A shown distance in meters moves in the car's steps (`ManeuverMapper.carDistance`): the turn
 *  card counted down 933 m, 897 m, 853 m where feet already went in fifties. */
class ShownDistanceTest {
    private var wasImperial = false

    @Before fun metric() { wasImperial = Units.imperial.value; Units.imperial.value = false }

    @After fun restore() { Units.imperial.value = wasImperial }

    @Test fun `from 100 m a distance goes in fifties`() {
        assertEquals("950 m", formatDistance(933.0))
        assertEquals("900 m", formatDistance(897.0))
        assertEquals("850 m", formatDistance(853.0))
        assertEquals("150 m", formatDistance(130.0))
        assertEquals("100 m", formatDistance(120.0))
    }

    @Test fun `under 100 m it goes in tens and never shows 0`() {
        assertEquals("100 m", formatDistance(97.0))
        assertEquals("40 m", formatDistance(44.0))
        assertEquals("10 m", formatDistance(3.0))
        assertEquals("10 m", formatDistance(0.0))
    }

    @Test fun `kilometers keep their tenth`() {
        assertEquals("1.2 km", formatDistance(1240.0))
        assertEquals("1.0 km", formatDistance(1000.0))
    }
}
