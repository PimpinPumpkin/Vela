package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.ui.place.AlsoConsider.Badge
import app.vela.ui.place.AlsoConsider.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** When a drive's sheet suggests public transport or a walk (SPEC 4.9b). Times in minutes. */
class AlsoConsiderTest {
    private val louvre = LatLng(48.8606, 2.3376)
    private val paris = AlsoConsider.cityOf(louvre, LatLng(48.8600, 2.3266))
    private fun pick(drive: Int, transit: Int?, walk: Int?, city: AlsoConsider.City? = paris) =
        AlsoConsider.pick(city, drive * 60.0, transit?.times(60.0), walk?.times(60.0))

    @Test fun `public transport up to one and a half times the drive`() {
        assertEquals(Mode.TRANSIT, pick(24, 34, 46))
        assertNull(pick(16, 24, 54))
    }

    @Test fun `a walk of up to twenty minutes, and next to one transit has to beat the car`() {
        assertEquals(Mode.WALK, pick(5, 12, 19))
        assertNull(pick(5, 12, 21))
        assertEquals(Mode.TRANSIT, pick(16, 11, 18))
        assertEquals(Mode.WALK, pick(16, 18, 15)) // the walk is quicker
    }

    @Test fun `an unknown time is never suggested`() {
        assertNull(pick(20, null, null))
        assertEquals(Mode.WALK, pick(20, null, 16))
    }

    @Test fun `both ends have to lie in one of the cities`() {
        assertNotNull(paris)
        val davis = LatLng(38.5449, -121.7405)
        assertNull(AlsoConsider.cityOf(davis, LatLng(38.5480, -121.7400)))
        assertNull(AlsoConsider.cityOf(LatLng(37.7880, -122.4075), davis))
        assertNull(pick(5, 3, 6, city = null))
    }

    @Test fun `where only a walk is suggested transit is not, however fast`() {
        val tokyo = AlsoConsider.cityOf(LatLng(35.681, 139.767), LatLng(35.690, 139.700))
        assertNull(pick(20, 16, 101, tokyo))
        assertEquals(Mode.WALK, pick(6, 8, 19, tokyo))
    }

    @Test fun `one badge, the fastest first`() {
        fun badge(m: Mode, drive: Int, own: Int, rides: Int? = null) = AlsoConsider.badge(m, drive * 60.0, own * 60.0, rides)
        assertEquals(Badge.FASTER, badge(Mode.TRANSIT, 31, 18, 1))
        assertEquals(Badge.NO_TRANSFERS, badge(Mode.TRANSIT, 19, 26, 1))
        assertNull(badge(Mode.TRANSIT, 24, 34, 2))
        assertEquals(Badge.SHORT_WALK, badge(Mode.WALK, 3, 9))
        assertNull(badge(Mode.WALK, 4, 12))
    }
}
