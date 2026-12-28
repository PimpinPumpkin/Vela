package app.vela.core.util

import app.vela.core.model.LatLng
import java.time.LocalDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class DepartTimeZoneTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)

    @Before fun clear() = PlaceZones.clear()
    @After fun tidy() = PlaceZones.clear()

    @Test
    fun aPickIsReadOnTheStartsClock() {
        PlaceZones.learn(null, davis.lat, davis.lng, "America/Los_Angeles")
        val zone = DepartTimeZone.of(davis, sacramento)!!
        // 6:30 PM in Davis on 12 August 2026 is 01:30 UTC the next day, whatever zone the phone is in.
        val at = zone.epochSec(LocalDateTime.of(2026, 8, 12, 18, 30))
        assertEquals(1_786_584_600L, at)
        assertEquals(-7 * 3600, zone.offsetSec(at))
    }

    @Test
    fun anUndescribedStartBorrowsANearDestinationOnly() {
        PlaceZones.learn(null, sacramento.lat, sacramento.lng, "America/Los_Angeles")
        assertEquals("America/Los_Angeles", DepartTimeZone.of(davis, sacramento)?.id)
        assertNull(DepartTimeZone.of(null, sacramento))
        PlaceZones.clear()
        // Nothing described and a country with several clocks: the phone's stands in.
        assertNull(DepartTimeZone.of(davis, sacramento))
    }
}
