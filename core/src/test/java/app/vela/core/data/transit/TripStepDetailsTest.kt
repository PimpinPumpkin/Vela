package app.vela.core.data.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a line's page shows beside the times: the platform of each call and who runs the line (made-up run). */
class TripStepDetailsTest {
    private fun stop(name: String, lat: Double, track: String? = null) =
        Transitous.TripStop(name = name, lat = lat, lon = -121.5, departure = "2026-09-01T17:00:00Z", track = track)

    @Test fun platformAndOperatorComeWithTheRun() {
        val leg = Transitous.TripLeg(
            from = stop("A", 38.58, " 2 "), to = stop("B", 38.59), mode = "TRAM",
            agencyName = "Sample Transit", agencyUrl = "https://example.org",
        )
        val step = Transitous.buildTripStep(leg, 38.58, -121.5)!!
        assertEquals("2", step.boardStop?.platform)
        assertNull(step.alightStop?.platform)
        assertEquals("Sample Transit", step.agency)
        assertEquals("https://example.org", step.agencyUrl)
    }

    @Test fun aSiteThatIsNoWebAddressIsDropped() {
        val leg = Transitous.TripLeg(from = stop("A", 38.58), to = stop("B", 38.59), agencyUrl = "tel:5550100")
        assertNull(Transitous.buildTripStep(leg, 38.58, -121.5)!!.agencyUrl)
    }
}
