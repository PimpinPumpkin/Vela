package app.vela.core.util

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * The arrival clock of a drive reads in the destination's zone however the drive starts (a real Start or the demo /
 * simulated drive): both ask [ArrivalClock.zoneForDestination]. A demo drive that skipped it showed the
 * phone's clock.
 */
class ArrivalClockDestinationZoneTest {
    private val sf = LatLng(37.7749, -122.4194)
    private val nyc = LatLng(40.7128, -74.0060)
    private val phone = ZoneId.of("America/Chicago")

    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int, zone: String) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()

    @Test fun aDescribedPlaceNearTheDestinationGivesItsZone() {
        PlaceZones.learn("0xsf:demo", sf.lat, sf.lng, "America/Los_Angeles")
        PlaceZones.learn("0xny:demo", nyc.lat, nyc.lng, "America/New_York")
        // A pin a few meters from the learned place and no selected place at all: the nearest described place decides.
        assertEquals("America/Los_Angeles", ArrivalClock.zoneForDestination(null, null, LatLng(sf.lat + 0.0005, sf.lng))?.id)
        assertEquals("America/New_York", ArrivalClock.zoneForDestination(null, null, LatLng(nyc.lat, nyc.lng + 0.0005))?.id)
    }

    @Test fun theSelectedPlaceWinsOnlyWhenItIsTheDestination() {
        PlaceZones.learn("0xsf:demo", sf.lat, sf.lng, "America/Los_Angeles")
        PlaceZones.learn("0xny:demo", nyc.lat, nyc.lng, "America/New_York")
        // Selected a New York place but the route ends in San Francisco (2,500 km apart): its feature id must not decide.
        assertEquals("America/Los_Angeles", ArrivalClock.zoneForDestination("0xny:demo", nyc, sf)?.id)
        // Selected place within 1 km of the end: its own zone.
        assertEquals("America/New_York", ArrivalClock.zoneForDestination("0xny:demo", nyc, LatLng(nyc.lat + 0.002, nyc.lng))?.id)
    }

    @Test fun nothingKnownKeepsThePhoneClock() {
        assertNull(ArrivalClock.zoneForDestination(null, null, LatLng(-80.0, 0.0)))
    }

    @Test fun aChicagoPhoneReadsASanFranciscoArrivalInPacificTime() {
        PlaceZones.learn("0xsf:demo", sf.lat, sf.lng, "America/Los_Angeles")
        val arrival = ms(2026, 12, 4, 6, 6, "America/Los_Angeles")
        val zone = ArrivalClock.zoneForDestination(null, null, sf)
        val with = ArrivalClock.format(arrival, zone, phone, false, Locale.US, ArrivalClock.jvmShortName, arrival - 20 * 60_000L)
        assertEquals("6:06", with.clock.replace(Regex("[\\s\\u202f\\u00a0]*(AM|PM)$"), ""))
        assertEquals("PST", with.suffix)
        // With no zone set (the demo drive's old state) the bar reads the phone's clock, two hours off.
        val without = ArrivalClock.format(arrival, null, phone, false, Locale.US, ArrivalClock.jvmShortName, arrival - 20 * 60_000L)
        assertEquals("8:06", without.clock.replace(Regex("[\\s\\u202f\\u00a0]*(AM|PM)$"), ""))
        assertNull(without.suffix)
    }
}
