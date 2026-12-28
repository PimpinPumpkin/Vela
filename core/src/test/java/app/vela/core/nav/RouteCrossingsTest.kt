package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.util.PlaceZones
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.TimeZone

/** The borders on a drive: the countries on the way, and pairs of towns on either side of a time zone border or only near one. */
class RouteCrossingsTest {
    private val phone = TimeZone.getDefault()
    private val winter = LocalDateTime.of(2026, 12, 22, 20, 0).toEpochSecond(ZoneOffset.UTC)
    private val summer = LocalDateTime.of(2027, 7, 1, 20, 0).toEpochSecond(ZoneOffset.UTC)

    private enum class Town(val lat: Double, val lng: Double, val zone: String) {
        DAVIS(38.5449, -121.7405, "America/Los_Angeles"), CRATER_LAKE(42.9102, -122.1405, "America/Los_Angeles"),
        EL_PASO(31.7619, -106.4850, "America/Denver"), VAN_HORN(31.0399, -104.8308, "America/Chicago"),
        BOISE(43.6150, -116.2023, "America/Boise"), MALHEUR(44.0266, -116.9629, "America/Boise"), BURNS(43.5863, -119.0541, "America/Los_Angeles"),
        PHOENIX(33.4484, -112.0740, "America/Phoenix"), ALBUQUERQUE(35.0844, -106.6504, "America/Denver"),
        INDIANAPOLIS(39.7684, -86.1581, "America/Indiana/Indianapolis"), GARY(41.5934, -87.3464, "America/Chicago"),
        LOUISVILLE(38.2527, -85.7585, "America/Kentucky/Louisville"), BOWLING_GREEN(36.9685, -86.4808, "America/Chicago"),
    }

    @Before fun learn() {
        PlaceZones.clear()
        Town.entries.forEach { PlaceZones.learn(null, it.lat, it.lng, it.zone) }
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York")) // a phone set to neither end's zone
    }

    @After fun clean() { PlaceZones.clear(); TimeZone.setDefault(phone) }

    private fun differ(a: Town, b: Town, at: Long) = RouteCrossings.of(listOf(LatLng(a.lat, a.lng), LatLng(b.lat, b.lng)), at).otherClock

    @Test fun `eight pairs of towns, winter and summer`() {
        for ((a, b, inWinter, inSummer) in listOf(
            Case(Town.DAVIS, Town.CRATER_LAKE, false, false),
            Case(Town.EL_PASO, Town.VAN_HORN, true, true), // both in Texas
            Case(Town.BOISE, Town.MALHEUR, false, false), // another state, the same clock
            Case(Town.MALHEUR, Town.BURNS, true, true), // both in Oregon
            Case(Town.PHOENIX, Town.ALBUQUERQUE, false, true), // Arizona keeps winter time
            Case(Town.PHOENIX, Town.DAVIS, true, false),
            Case(Town.INDIANAPOLIS, Town.GARY, true, true),
            Case(Town.LOUISVILLE, Town.BOWLING_GREEN, true, true),
        )) {
            assertEquals("$a to $b, winter", inWinter, differ(a, b, winter))
            assertEquals("$a to $b, summer", inSummer, differ(a, b, summer))
        }
    }

    @Test fun `an unknown start says nothing, whatever zone the phone is set to`() {
        PlaceZones.clear()
        PlaceZones.learn(null, Town.CRATER_LAKE.lat, Town.CRATER_LAKE.lng, Town.CRATER_LAKE.zone)
        assertFalse(differ(Town.DAVIS, Town.CRATER_LAKE, winter))
    }

    @Test fun `a place 40 km away does not speak for the point`() {
        PlaceZones.clear()
        PlaceZones.learn(null, Town.GARY.lat, Town.GARY.lng, Town.GARY.zone)
        assertTrue(PlaceZones.zoneFor(null, Town.GARY.lat, Town.GARY.lng + 0.48) != null)
        assertEquals(null, RouteCrossings.zoneAt(LatLng(Town.GARY.lat, Town.GARY.lng + 0.48)))
    }

    private fun line(vararg lngs: Double) = lngs.map { LatLng(45.0, it) }

    @Test fun `a drive names the country in its middle, not the ones at its ends`() {
        val isoAt = { _: Double, lng: Double -> if (lng < 0) "DE" else if (lng < 10) "AT" else if (lng < 20) "SI" else "HR" }
        assertEquals(listOf("AT", "SI"), RouteCrossings.countriesThrough(line(-5.0, -1.0, 2.0, 5.0, 12.0, 24.0), isoAt))
        assertEquals(emptyList<String>(), RouteCrossings.countriesThrough(line(-5.0, 2.0, 5.0), isoAt))
        assertEquals(emptyList<String>(), RouteCrossings.countriesThrough(line(1.0, 2.0, 3.0), isoAt))
        assertEquals("out and back in", listOf("AT"), RouteCrossings.countriesThrough(line(-5.0, 2.0, -3.0)) { a, b -> isoAt(a, b) })
    }

    private data class Case(val a: Town, val b: Town, val winter: Boolean, val summer: Boolean)
}
