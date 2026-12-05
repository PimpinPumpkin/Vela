package app.vela.car

import androidx.car.app.model.CarColor
import androidx.car.app.model.Distance
import app.vela.core.model.LatLng
import app.vela.core.model.LegTime
import app.vela.core.model.Route
import app.vela.core.nav.NavSession
import org.junit.Assert.*
import org.junit.Test
import java.util.TimeZone

class CarEtasTest {
    private val route = Route(
        listOf(LatLng(38.54, -121.76), LatLng(38.54, -121.74)), emptyList(), 1740.0, 500.0, 600.0,
        legTimes = listOf(LegTime(870.0, 150.0, 240.0), LegTime(870.0, 350.0, 360.0)),
    )
    private val now = 1_800_000_000_000L
    private fun estimates(r: Route = route, stop: Boolean = true, stale: Boolean = false) = CarEtas(
        NavSession.State(route = r, remainingDistance = r.distanceMeters, remainingDuration = if (stop) 600.0 else 645.0,
            nextStop = if (stop) NavSession.NextStop("Davis stop", 870.0, 240.0) else null, destinationLabel = "Library"),
        stale, false, now,
    )

    @Test fun `stop and end keep their own native seconds distances clocks and traffic colors`() {
        val e = estimates()
        assertSame(e.stop!!.estimate, e.shown)
        assertEquals(listOf(240L, 600L), listOf(e.shown, e.end.estimate).map { it.remainingTimeSeconds })
        assertEquals(listOf(CarColor.RED, CarColor.YELLOW), listOf(e.shown, e.end.estimate).map { it.remainingTimeColor })
        assertEquals(Distance.create(850.0, Distance.UNIT_METERS), e.shown.remainingDistance)
        val direct = estimates(stop = false)
        assertSame(direct.end.estimate, direct.shown)
        assertEquals(645L, direct.shown.remainingTimeSeconds)
        for (estimate in listOf(e.shown, e.end.estimate, direct.shown)) {
            assertNull(estimate.tripText)
            assertNull(estimate.tripIcon)
            val arrival = now + estimate.remainingTimeSeconds * 1000
            assertEquals(arrival, estimate.arrivalTimeAtDestination!!.timeSinceEpochMillis)
            assertEquals(TimeZone.getDefault().getOffset(arrival) / 1000, estimate.arrivalTimeAtDestination!!.zoneOffsetSeconds)
            assertEquals(CarColor.DEFAULT, estimate.remainingDistanceColor)
        }
    }

    @Test fun `a stop without local traffic and both targets with stale traffic keep native defaults`() {
        val unknown = estimates(route.copy(legTimes = emptyList()))
        assertEquals(CarColor.DEFAULT, unknown.shown.remainingTimeColor)
        assertEquals(CarColor.YELLOW, unknown.end.estimate.remainingTimeColor)
        val stale = estimates(stale = true)
        assertEquals(CarColor.DEFAULT, stale.shown.remainingTimeColor)
        assertEquals(CarColor.DEFAULT, stale.end.estimate.remainingTimeColor)
        assertEquals(240L, stale.shown.remainingTimeSeconds)
    }
}
