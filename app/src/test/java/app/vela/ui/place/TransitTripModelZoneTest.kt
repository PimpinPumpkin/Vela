package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import app.vela.core.util.PlaceZones
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.TimeZone

/**
 * Epoch-only clocks read in the trip's zone (Sacramento), not the phone's (pinned to Chicago):
 * 02:30 UTC Dec 1 is 6:30 PM Nov 30 in Sacramento, 8:30 PM on the phone. Fixtures: Davis/Sacramento.
 */
class TransitTripModelZoneTest {
    private var savedDefault: TimeZone? = null

    @Before fun setUp() {
        savedDefault = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        PlaceZones.clear()
        PlaceZones.learn(null, 38.5816, -121.4948, "America/Los_Angeles")
        PlaceZones.learn(null, 38.5449, -121.7405, "America/Los_Angeles")
    }

    @After fun tearDown() {
        TimeZone.setDefault(savedDefault)
        PlaceZones.clear()
    }

    private fun sacramentoRide() = TransitStep(
        TransitMode.BUS, durationText = "45 min", line = TransitLine("42B", TransitMode.BUS, "#4285f4"),
        boardStop = TransitStopTime("Sacramento Station", location = LatLng(38.5816, -121.4948)),
        alightStop = TransitStopTime("Davis Station", location = LatLng(38.5449, -121.7405)),
    )

    // 02:30 UTC Dec 1 2026 = 18:30 Nov 30 in Sacramento (PST), 20:30 on the Chicago phone (CST).
    private val epoch = LocalDateTime.of(2026, 12, 1, 2, 30).toEpochSecond(ZoneOffset.UTC)

    @Test fun feedClockReadsAnEpochInTheTripZone() {
        val trip = TransitItinerary(departureEpochSec = epoch, steps = listOf(sacramentoRide()))
        assertEquals("18:30", feedClock(trip.departureEpochSec, null, true, zone = tripZone(trip)))
        assertEquals("20:30", feedClock(trip.departureEpochSec, null, true))
    }

    @Test fun alsoAtTimesReadEpochsInEachTripsZone() {
        val alt = TransitItinerary(departureEpochSec = epoch, steps = listOf(sacramentoRide()))
        assertEquals(listOf("18:30"), alsoAtTimes(listOf(alt), true))
    }

    @Test fun shareTextReadsTheWindowInTheTripZone() {
        val trip = TransitItinerary(
            departureEpochSec = epoch, arrivalEpochSec = epoch, durationText = "45 min",
            steps = listOf(sacramentoRide()),
        )
        assertEquals("Central Station\n18:30 - 18:30, 45 min\n42B", tripShareText(trip, "Central Station", true))
    }

    @Test fun unknownZoneKeepsThePhoneFallback() {
        PlaceZones.clear()
        val trip = TransitItinerary(departureEpochSec = epoch, steps = listOf(sacramentoRide()))
        assertNull(tripZone(trip))
        assertEquals("20:30", feedClock(trip.departureEpochSec, null, true, zone = tripZone(trip)))
    }
}
