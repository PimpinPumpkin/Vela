package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.StepHead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class FirstCardTest {
    private val start = LatLng(38.5449, -121.7405)
    private fun step(type: ManeuverType, road: String?, meters: Double, toward: String? = null) =
        Maneuver(type = type, instruction = "", location = start, distanceMeters = meters, durationSeconds = 0.0, road = road, departToward = toward)
    private fun trip(first: Double, road: String? = "F St", toward: String? = null) =
        listOf(step(ManeuverType.DEPART, road, first, toward), step(ManeuverType.TURN_LEFT, "E 8th St", 900.0), step(ManeuverType.ARRIVE, null, 0.0))

    @Test fun aFarFirstTurnNamesTheRoadTheCarIsOn() = assertEquals(FirstCard.Face("F St", false), FirstCard.of(trip(700.0), 1, 0.0))

    @Test fun aNearOneNamesTheRoadItEnters() {
        assertEquals(FirstCard.Face("E 8th St", true), FirstCard.of(trip(200.0), 1, 0.0))
        assertEquals(FirstCard.Face("E 8th St", true), FirstCard.of(trip(700.0, road = null), 0, 0.0))
    }

    @Test fun theNextCrossStreetWins() = assertEquals(FirstCard.Face("4th St", true), FirstCard.of(trip(700.0, toward = "4th St"), 1, 0.0))

    @Test fun itGoesOnceTheCarHasMovedOrTheFirstTurnIsBehind() {
        assertNull(FirstCard.of(trip(700.0), 1, FirstCard.HOLD_M))
        assertNull(FirstCard.of(trip(700.0), 2, 0.0))
        assertNull(FirstCard.of(trip(700.0).drop(1), 0, 0.0)) // no departure step
        assertNull(FirstCard.of(listOf(step(ManeuverType.DEPART, "F St", 80.0), step(ManeuverType.ARRIVE, null, 0.0)), 1, 0.0))
    }

    private fun route(line: List<LatLng>, heads: List<StepHead> = emptyList()) = Route(
        polyline = line, legs = listOf(RouteLeg(700.0, 60.0, null, trip(700.0))), distanceMeters = 700.0, durationSeconds = 60.0, durationInTrafficSeconds = null, stepHeads = heads,
    )
    private val north = listOf(start, LatLng(38.5509, -121.7405))
    private val south = listOf(start, LatLng(38.5389, -121.7405))

    @Test fun googlesFirstStepGivesItsCrossStreet() {
        val google = route(north, listOf(StepHead(start, null, "4th St")))
        assertEquals("4th St", FirstCard.headed(route(north.map { LatLng(it.lat, it.lng + 0.00005) }), google).maneuvers.first().departToward)
    }

    @Test fun notWhenItNamesTheRoadItselfOrLeavesTheOtherWay() {
        val r = route(north)
        assertSame(r, FirstCard.headed(r, route(north, listOf(StepHead(start, "F St", "4th St")))))
        assertSame(r, FirstCard.headed(r, route(south, listOf(StepHead(start, null, "4th St")))))
        assertSame(r, FirstCard.headed(r, route(north)))
    }
}
