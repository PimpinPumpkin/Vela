package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardStepsTest {
    private fun step(type: ManeuverType, afterM: Double, lat: Double = 38.5449) =
        Maneuver(type, "", LatLng(lat, -121.7405), afterM, afterM / 10.0)

    // Turn, then a roundabout whose exit step follows it, then a turn 300 m on, then the arrival.
    private val ring = listOf(
        step(ManeuverType.DEPART, 400.0, 38.5400),
        step(ManeuverType.ROUNDABOUT, 40.0, 38.5410),
        step(ManeuverType.EXIT_ROUNDABOUT, 300.0, 38.5411),
        step(ManeuverType.TURN_RIGHT, 200.0, 38.5420),
        step(ManeuverType.ARRIVE, 0.0, 38.5430),
    )

    @Test fun `the then of a roundabout is the step after its exit step`() {
        assertEquals(3, CardSteps.next(ring, 1))
        assertEquals(340.0, CardSteps.gapM(ring, 1), 0.001)
        // Any other step's then is the next one.
        assertEquals(1, CardSteps.next(ring, 0))
        assertEquals(400.0, CardSteps.gapM(ring, 0), 0.001)
        assertEquals(4, CardSteps.next(ring, 3))
    }

    @Test fun `swiping back from past a roundabout lands on its entry`() {
        assertEquals(1, CardSteps.prev(ring, 3))
        assertEquals(0, CardSteps.prev(ring, 1))
    }

    @Test fun `an exit step whose roundabout is not the step before it stays`() {
        // A route that starts inside the ring.
        val inside = listOf(step(ManeuverType.EXIT_ROUNDABOUT, 100.0), step(ManeuverType.TURN_LEFT, 50.0), step(ManeuverType.ARRIVE, 0.0))
        assertFalse(CardSteps.isRingExit(inside, 0))
        assertEquals(1, CardSteps.next(inside, 0))
        assertTrue(CardSteps.isRingExit(ring, 2))
    }

    @Test fun `off the route the card shows why, no signal first`() {
        assertEquals(null, CardSteps.offLine(NavState()))
        assertEquals(CardSteps.OffLine.REROUTING, CardSteps.offLine(NavState(offRoute = true)))
        val back = BackToRoute(120.0, BackToRoute.Side.LEFT)
        assertEquals(CardSteps.OffLine.NO_SIGNAL, CardSteps.offLine(NavState(offRoute = true, backToRoute = back)))
        assertEquals(CardSteps.OffLine.NO_SIGNAL, CardSteps.offLine(NavState(backToRoute = back)))
    }

    @Test fun `off the route the small surfaces lead with why and no distance`() {
        assertEquals(CardSteps.Lead.Step(300.0), CardSteps.lead(NavState(distanceToNextManeuver = 300.0), null))
        val rerouting = CardSteps.lead(NavState(distanceToNextManeuver = 300.0, offRoute = true), null)
        assertEquals(CardSteps.Lead.Off(CardSteps.OffLine.REROUTING, null), rerouting)
        assertEquals(null, rerouting.meters)
        val back = BackToRoute(120.0, BackToRoute.Side.LEFT)
        assertEquals(CardSteps.Lead.Off(CardSteps.OffLine.NO_SIGNAL, back), CardSteps.lead(NavState(distanceToNextManeuver = 300.0, backToRoute = back), null))
    }

    @Test fun `away from a GPX track the small surfaces lead with the way to it`() {
        val away = NavState(distanceToNextManeuver = 2_300.0, toTrackM = 60.0)
        assertEquals(CardSteps.Lead.ToTrack(60.0), CardSteps.lead(away, null))
        assertEquals(60.0, CardSteps.lead(away, null).meters!!, 0.0)
        // On the track the next step leads again.
        assertEquals(CardSteps.Lead.Step(2_300.0), CardSteps.lead(away.copy(toTrackM = -1.0), null))
    }

    @Test fun `with the next step waiting for a stop every surface leads with the stop`() {
        // A U-turn 500 m on, 300 m past a stop 200 m ahead: the U-turn waits for the stop.
        val waiting = NavState(stepIndex = 2, distanceToNextManeuver = 500.0, stopFirstM = 200.0)
        val lead = CardSteps.lead(waiting, "Davis Food Co-op")
        assertEquals(CardSteps.Lead.Stop(200.0, "Davis Food Co-op", 300.0), lead)
        assertEquals(200.0, lead.meters!!, 0.0)
        // The step leads once the stop is reached, when nothing waits.
        assertEquals(CardSteps.Lead.Step(500.0), CardSteps.lead(waiting.copy(stopFirstM = -1.0), "Davis Food Co-op"))
        // A stop with no name to show leaves the step leading, as the phone's card does.
        assertEquals(CardSteps.Lead.Step(500.0), CardSteps.lead(waiting, null))
        assertEquals(CardSteps.Lead.Step(500.0), CardSteps.lead(waiting, " "))
        // Off the route and away from a track still come first.
        assertEquals(CardSteps.Lead.Off(CardSteps.OffLine.REROUTING, null), CardSteps.lead(waiting.copy(offRoute = true), "Davis Food Co-op"))
        assertEquals(CardSteps.Lead.ToTrack(60.0), CardSteps.lead(waiting.copy(toTrackM = 60.0), "Davis Food Co-op"))
    }

    @Test fun `the then behind a stop is the step that waits for it`() {
        val stop = CardSteps.lead(NavState(stepIndex = 3, distanceToNextManeuver = 450.0, stopFirstM = 150.0), "Davis Food Co-op")
        assertEquals(3 to 300.0, CardSteps.then(stop, ring, 3))
        // With the step leading, the then is the step after it, past a roundabout's own exit step.
        assertEquals(3 to 340.0, CardSteps.then(CardSteps.Lead.Step(100.0), ring, 1))
        assertEquals(4 to 200.0, CardSteps.then(CardSteps.Lead.Step(100.0), ring, 3))
        // The arrival has no then; off the route or away from a track none shows.
        assertEquals(null, CardSteps.then(CardSteps.Lead.Step(100.0), ring, 4))
        assertEquals(null, CardSteps.then(CardSteps.Lead.Off(CardSteps.OffLine.REROUTING, null), ring, 1))
        assertEquals(null, CardSteps.then(CardSteps.Lead.ToTrack(60.0), ring, 1))
    }

    @Test fun `a copy with lights added has the same steps, a new route does not`() {
        val lit = ring.mapIndexed { i, m -> if (i == 3) m.copy(lightsBeforeM = listOf(120.0), lightAtTurn = true) else m }
        assertTrue(CardSteps.sameSteps(ring, lit))
        // A reroute starts from the car: other steps, other places.
        val rerouted = listOf(step(ManeuverType.DEPART, 250.0, 38.5415), step(ManeuverType.TURN_LEFT, 200.0, 38.5425), step(ManeuverType.ARRIVE, 0.0, 38.5430))
        assertFalse(CardSteps.sameSteps(ring, rerouted))
        // A stop added: one more step.
        assertFalse(CardSteps.sameSteps(ring, ring.take(4) + step(ManeuverType.TURN_LEFT, 50.0, 38.5425) + ring.last()))
        // As many steps, one of them another turn.
        assertFalse(CardSteps.sameSteps(ring, ring.mapIndexed { i, m -> if (i == 3) m.copy(type = ManeuverType.TURN_LEFT) else m }))
    }
}
