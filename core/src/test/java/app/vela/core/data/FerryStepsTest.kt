package app.vela.core.data

import app.vela.core.data.google.parse.DirectionsParser
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.TollNote
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A ferry crossing reads like Google's: Seattle terminal to Bainbridge Island (real replies). */
class FerryStepsTest {
    private fun google(): Route {
        val text = javaClass.getResourceAsStream("/google/directions_seattle_bainbridge_ferry.json")!!.readBytes().toString(Charsets.UTF_8)
        return DirectionsParser.parse(Json.parseToJsonElement(text)).first()
    }

    @Test fun googleReplyHasAFerryStepAndNotices() {
        val r = google()
        val ferry = r.maneuvers.single { it.ferry }
        assertEquals("Take the Seattle - Bainbridge Ferry to Bainbridge Island", ferry.instruction)
        assertEquals(13849.0, ferry.distanceMeters, 700.0) // the line's own length
        assertEquals(ManeuverType.STRAIGHT, ferry.type)
        assertTrue(r.includesFerry)
        assertEquals(TollNote.MAY_HAVE_TOLLS, r.tolls)
        val span = r.ferrySpans.single()
        assertEquals(ferry.distanceMeters, span.lengthMeters, 0.5)
        assertTrue(span.startMeters in 50.0..900.0)
    }

    @Test fun aRouteThatStartsOnTheBoatStillSaysFerry() {
        val text = javaClass.getResourceAsStream("/google/directions_seattle_ferry_midcrossing.json")!!.readBytes().toString(Charsets.UTF_8)
        val r = DirectionsParser.parse(Json.parseToJsonElement(text)).first()
        assertTrue(r.includesFerry)
        assertEquals(TollNote.MAY_HAVE_TOLLS, r.tolls)
        assertEquals("Head west on Seattle - Bainbridge Ferry", r.maneuvers.first().instruction)
        assertTrue(r.maneuvers.first().ferry)
        assertFalse(r.maneuvers.drop(1).any { it.ferry })
    }

    @Test fun aRouteWithoutAFerryHasNoNotice() {
        val plain = google().let { it.copy(legs = it.legs.map { l -> l.copy(maneuvers = l.maneuvers.map { m -> m.copy(ferry = false) }) }, ferrySpans = emptyList(), ferryNotice = false) }
        assertFalse(plain.includesFerry)
        assertEquals(plain, FerrySteps.apply(plain))
    }

    @Test fun theMatchersTurnOnTheCrossingBecomesTheFerryStep() {
        val g = google()
        val span = g.ferrySpans.single()
        val at = LatLng(47.6, -122.4)
        fun step(t: ManeuverType, text: String, len: Double) = Maneuver(t, text, at, len, 10.0)
        val before = span.startMeters
        // What the hybrid made of it: a boarding turn, then a 9-mile "turn" for the crossing.
        val steps = listOf(
            step(ManeuverType.DEPART, "Head out on Colman Dock", 26.0),
            step(ManeuverType.TURN_RIGHT, "Turn right onto Colman Dock", before - 26.0),
            step(ManeuverType.SHARP_LEFT, "Turn sharp left", span.lengthMeters + 20.0),
            step(ManeuverType.SLIGHT_RIGHT, "Turn slight right", 200.0),
            step(ManeuverType.ARRIVE, "Arrive", 0.0),
        )
        val total = steps.sumOf { it.distanceMeters }
        val hybrid = g.copy(legs = listOf(RouteLeg(total, 100.0, null, steps)))
        val out = FerrySteps.apply(hybrid).maneuvers
        assertEquals(listOf("Head out on Colman Dock", "Turn right onto Colman Dock", "Take the Seattle - Bainbridge Ferry to Bainbridge Island", "Turn slight right", "Arrive"), out.map { it.instruction })
        assertTrue(out[2].ferry)
        assertEquals(total, out.sumOf { it.distanceMeters }, 0.01) // the steps still tile the line
        assertEquals(before, out[0].distanceMeters + out[1].distanceMeters, 0.01)
    }

    @Test fun crossingLineIsTheWaterStretchOfTheLine() {
        val g = google()
        val line = FerrySteps.crossingLines(g).single()
        val len = line.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }
        assertEquals(13849.0, len, 700.0) // step meters and the geometry differ by a few percent
        assertTrue(line.first().lng > -122.36 && line.last().lng < -122.49) // Seattle terminal to Bainbridge
    }

    @Test fun anExistingFerryStepIsLeftAlone() {
        val g = google()
        assertEquals(g.maneuvers, FerrySteps.apply(g).maneuvers)
    }

    @Test fun theOpenRoutersFerryIsAFerryStep() {
        val text = javaClass.getResourceAsStream("/valhalla/route_seattle_bainbridge_ferry.json")!!.readBytes().toString(Charsets.UTF_8)
        val r = ValhallaRouter.parse(text).first()
        val ferry = r.maneuvers.single { it.ferry }
        assertEquals("Take the ferry", ferry.instruction)
        assertTrue(ferry.distanceMeters in 13500.0..14200.0) // the crossing and the road ashore up to the next turn
        assertTrue(r.includesFerry)
    }
}
