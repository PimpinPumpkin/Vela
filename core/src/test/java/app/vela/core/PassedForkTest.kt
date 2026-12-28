package app.vela.core

import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteGeometry
import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** A fork the car only drives on through has no step where Google has none ([RouteGeometry.foldPassedForks]). */
class PassedForkTest {
    private val perM = 1.0 / 111_320.0
    private fun at(m: Double) = LatLng(38.50 + m * perM, -121.50)
    private fun lanes(mask: String) = mask.map { Lane(listOf(if (it == 'X') "straight" else "slight right"), it == 'X') }
    private fun step(type: ManeuverType, m: Double, len: Double, text: String, lanes: String = "", runsOn: Boolean? = null, road: String? = null) =
        Maneuver(type, text, at(m), len, len / 20.0, road = road, lanes = lanes(lanes), runsOn = runsOn)

    /** On I 80, exit 82 at 2,000 m, a fork at 2,300 m on its ramp, a turn at 5,000 m. */
    private fun route(fork: Maneuver, google: List<Double> = listOf(0.0, 2_000.0, 5_000.0, 6_000.0), exitLanes: List<Lane> = emptyList()): Route {
        val ms = listOf(
            step(ManeuverType.DEPART, 0.0, 2_000.0, "Head out on I 80", road = "I 80"),
            step(ManeuverType.RAMP_RIGHT, 2_000.0, 300.0, "Take exit 82 toward US 50 East: Sacramento").copy(lanes = exitLanes),
            fork,
            step(ManeuverType.TURN_LEFT, 5_000.0, 1_000.0, "Turn left onto Jefferson Boulevard"),
            step(ManeuverType.ARRIVE, 6_000.0, 0.0, "Arrive at your destination"),
        )
        return Route((0..60).map { at(it * 100.0) }, listOf(RouteLeg(6_000.0, 300.0, null, ms)), 6_000.0, 300.0, null, stepPoints = google.map(::at))
    }
    private fun fork(lanes: String = "", runsOn: Boolean? = null, text: String = "Keep left toward US 50 East") =
        step(ManeuverType.FORK_LEFT, 2_300.0, 2_700.0, text, lanes, runsOn, road = "US 50")
    private fun types(r: Route) = RouteGeometry.foldPassedForks(r).maneuvers.map { it.type }
    private val kept = listOf(ManeuverType.DEPART, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE)
    private val gone = kept - ManeuverType.FORK_LEFT

    @After fun reset() { TuneOverride.reader = null }

    @Test fun `a fork every lane goes through is folded into the step before it`() {
        val r = RouteGeometry.foldPassedForks(route(fork("XX")))
        assertEquals(gone, r.maneuvers.map { it.type })
        val exit = r.maneuvers[1]
        assertEquals(3_000.0, exit.distanceMeters, 0.01)
        assertEquals("US 50", exit.roadAt(400.0).first)
        assertNull(exit.roadAt(200.0).first)
        assertEquals(6_000.0, r.maneuvers.sumOf { it.distanceMeters }, 0.01)
        // The road that leaves on the right holds the lanes of a later exit until it is passed.
        assertEquals(listOf(false), r.diverges.map { it.left })
        assertSame(r, RouteGeometry.foldPassedForks(r))
    }

    @Test fun `most lanes are enough unless the route bends off, and half are not`() {
        assertEquals(gone, types(route(fork("XXX."))))
        assertEquals(gone, types(route(fork("XX.", runsOn = true))))
        assertEquals(kept, types(route(fork("XX.", runsOn = false))))
        assertEquals(kept, types(route(fork("XX.."))))
        assertEquals(kept, types(route(fork("X."))))
    }

    @Test fun `with no lanes the road has to run straight on`() {
        assertEquals(gone, types(route(fork(runsOn = true))))
        assertEquals(kept, types(route(fork(runsOn = false))))
        assertEquals(kept, types(route(fork())))
    }

    @Test fun `a fork Google has a step for stays`() {
        assertEquals(kept, types(route(fork("XX"), google = listOf(0.0, 2_000.0, 2_320.0, 5_000.0, 6_000.0))))
        assertEquals(kept, types(route(fork("XX"), google = listOf(0.0, 2_000.0, 2_650.0, 5_000.0, 6_000.0)))) // Google's point can be past ours
        assertEquals(gone, types(route(fork("XX"), google = listOf(0.0, 2_100.0, 5_000.0, 6_000.0)))) // nearer to the exit: the exit's own
        assertEquals(kept, types(route(fork("XX"), google = emptyList())))
    }

    @Test fun `a fork that is an exit or narrows the exit's lanes stays, and so does every fork with the dial at 0`() {
        assertEquals(kept, types(route(fork("XX", text = "Take exit 82B toward US 50 East"))))
        val narrowed = lanes(".XX").mapIndexed { i, l -> if (i == 1) l.copy(valid = false, awayFromNext = true) else l }
        assertEquals(kept, types(route(fork("XX."), exitLanes = narrowed)))
        TuneOverride.reader = { if (it == "forkQuiet") 0.0 else null }
        assertEquals(kept, types(route(fork("XX"))))
    }

    @Test fun `the road runs straight on where the others bend off it`() {
        fun on(bearings: String, entry: String = "[false,true,true]", inAt: Int = 0, out: Int = 1) =
            RouteGeometry.runsOn(Json.parseToJsonElement("""{"bearings":$bearings,"entry":$entry,"in":$inAt,"out":$out}""").jsonObject)
        assertEquals(true, on("[180,0,15]"))
        assertEquals(true, on("[180,8,20]"))
        assertEquals(false, on("[180,10,3]"))
        assertEquals(false, on("[180,0,1]"))
        assertEquals(false, on("[180,15,40]"))
        assertNull(on("[180,0,170]", entry = "[false,true,false]")) // the other road cannot be entered
        assertNull(RouteGeometry.runsOn(null))
    }
}
