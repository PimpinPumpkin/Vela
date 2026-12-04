package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.NavSession
import app.vela.core.nav.NavState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpcomingTurnsTest {
    private val maneuvers = listOf(
        ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.TURN_LEFT,
        ManeuverType.KEEP_RIGHT, ManeuverType.ARRIVE,
    ).mapIndexed { i, type ->
        Maneuver(type, type.name, LatLng(38.55 - i * 0.001, -121.74), 110.0, 30.0)
    }
    private val route = Route(maneuvers.map { it.location }, listOf(RouteLeg(440.0, 120.0, null, maneuvers)), 440.0, 120.0, null)
    private val drive = NavSession.State(navigating = true, route = route, nav = NavState(stepIndex = 1))

    @Test fun `the live step starts the window and each number points at that exact maneuver`() {
        assertEquals(maneuvers.subList(1, 4), UpcomingTurns.open(drive, 100)!!.turns)
        assertEquals(maneuvers.subList(1, 3), UpcomingTurns.open(drive, 2)!!.turns)
        val last = drive.copy(nav = NavState(stepIndex = 4))
        assertEquals(listOf(maneuvers.last()), UpcomingTurns.open(last, 3)!!.turns)
        assertNull(UpcomingTurns.open(drive, 0))
        assertNull(UpcomingTurns.open(drive.copy(nav = NavState(stepIndex = 5)), 3))
    }

    @Test fun `ordinary progress keeps the window but an advance or replacement invalidates old rows`() {
        val window = UpcomingTurns.open(drive, 3)!!
        assertTrue(window.isCurrent(drive.copy(nav = drive.nav.copy(distanceToNextManeuver = 83.0), remainingDuration = 78.0)))
        assertFalse(window.isCurrent(drive.copy(nav = drive.nav.copy(stepIndex = 2))))
        assertFalse(window.isCurrent(drive.copy(route = route.copy())))
    }

    @Test fun `a paused off-route arrived or ended drive has no interactive preview`() {
        val window = UpcomingTurns.open(drive, 3)!!
        for (s in listOf(drive.copy(paused = true), drive.copy(nav = drive.nav.copy(offRoute = true)),
            drive.copy(arrived = true), NavSession.State())) {
            assertFalse(window.isCurrent(s))
            assertNull(UpcomingTurns.open(s, 3))
        }
    }

    @Test fun `selected junctions hold the posted approach angle unless north is locked`() {
        val angle = TurnPreviewBearing()
        angle.posted(drive, 176.5)
        assertEquals(176.5, angle.forTurn(drive, northLock = false), 0.0)
        assertEquals(0.0, angle.forTurn(drive, northLock = true), 0.0)
    }

    @Test fun `browse and a different route or live step cannot inherit a southbound approach`() {
        val angle = TurnPreviewBearing()
        angle.posted(drive, 180.0)
        for (changed in listOf(drive.copy(route = route.copy()), drive.copy(nav = drive.nav.copy(stepIndex = 2)))) {
            assertEquals(0.0, angle.forTurn(changed, northLock = false), 0.0)
        }
        angle.clear()
        assertEquals(0.0, angle.forTurn(drive, northLock = false), 0.0)
    }
}
