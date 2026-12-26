package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.ui.place.AlsoConsider.Badge
import app.vela.ui.place.AlsoConsider.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun `transit only with both ends in one of the cities`() {
        assertNotNull(paris)
        val davis = LatLng(38.5449, -121.7405)
        assertNull(AlsoConsider.cityOf(davis, LatLng(38.5480, -121.7400)))
        assertNull(AlsoConsider.cityOf(LatLng(37.7880, -122.4075), davis))
        assertNotNull(AlsoConsider.cityOf(LatLng(37.7880, -122.4075), LatLng(37.8044, -122.2712)))
        assertNull(pick(16, 11, null, city = null))
        assertEquals(Mode.WALK, pick(5, 3, 6, city = null))
    }

    @Test fun `a short walk everywhere but where it was seen missing`() {
        val davis = LatLng(38.5449, -121.7405)
        val woodland = LatLng(38.68, -121.77)
        val cordoba = LatLng(-31.42, -64.18)
        assertEquals(listOf(false, false, true), listOf(davis, woodland, cordoba).map(AlsoConsider::walksAt))
        assertNull(AlsoConsider.pick(null, 300.0, 200.0, 400.0, walks = false))
    }

    @Test fun `where transit was quick enough and not offered, only the walk is`() {
        val tokyo = AlsoConsider.cityOf(LatLng(35.681, 139.767), LatLng(35.690, 139.700))
        assertNull(tokyo)
        assertNull(pick(20, 16, 101, tokyo))
        assertEquals(Mode.WALK, pick(6, 8, 19, tokyo))
    }

    @Test fun `every entry of the two lists can be read`() {
        for (c in ALSO_CONSIDER_CITIES.split(';')) assertTrue(c, c.split(',').size in 3..4 && c.split(',')[1].toDoubleOrNull() != null)
        for (c in ALSO_CONSIDER_NO_WALK.split(';')) assertEquals(c, 3, c.split(',').size)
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
