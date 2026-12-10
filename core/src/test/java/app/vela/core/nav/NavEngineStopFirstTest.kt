package app.vela.core.nav

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** What the voice says around a stop whose next step comes after it. */
class NavEngineStopFirstTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun pt(e: Double, n: Double) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    @After fun reset() {
        SpokenDetail.mode = SpokenDetail.Mode.FULL
        NavStringsRegistry.setLocale(Locale.US)
    }

    /** East [uturnAt] m, a U-turn, back west 700 m on the far side of the road. */
    private fun route(uturnAt: Double = 1700.0): Route {
        val n = (uturnAt / 10).toInt()
        val poly = (0..n).map { pt(it * 10.0, 0.0) } + (0..70).map { pt(uturnAt - it * 10.0, 15.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Russell Boulevard", poly.first(), uturnAt, uturnAt / 12),
            Maneuver(ManeuverType.UTURN, "Make a U-turn onto Russell Boulevard", pt(uturnAt, 0.0), 715.0, 60.0, road = "Russell Boulevard", instructionNoRoad = "Make a U-turn"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(uturnAt + 715.0, 200.0, null, ms)), uturnAt + 715.0, 200.0, null)
    }

    private class Drive(val said: List<String>, val stopFirstSeen: List<Double>)

    /** Drives [r] at 12 m/s past a stop at [stopE] meters east (its pin 20 m to the right), waiting
     *  [parkS] fixes once the stop is reached, as NavSession hands the engine the stop: until the
     *  car is [NavSession.STOP_ARRIVE_TOL_M] short of its mark. Each line with where it was said. */
    private fun drive(r: Route, stopE: Double, holds: Boolean = true, parkS: Int = 0, uturnAt: Double = 1700.0): Drive {
        val pin = pt(stopE, -20.0)
        val mark = NavEngine.stopMarks(r, listOf(pin))[0]!!
        val said = ArrayList<String>()
        val seen = ArrayList<Double>()
        var st = NavState()
        var passed = false
        var parked = 0
        var m = 0.0
        while (m <= r.distanceMeters - 40.0) {
            val here = if (m <= uturnAt) pt(m, 0.0) else pt(uturnAt - (m - uturnAt), 15.0)
            val stop = if (!passed) StopAhead(mark, "Davis Food Co-op", NavEngine.stopSide(r, pin, mark), holdsNext = holds) else null
            val (s, ev) = NavEngine.update(r, st, here, speedMps = 12.0, bearingDeg = if (m < uturnAt) 90.0 else 270.0, stop = stop, cornerQuiet = true)
            st = s
            if (st.stopFirstM >= 0.0) seen += st.stopFirstM
            // NavSession says the stop before the fix's own lines (unless one of them interrupts).
            if (!passed && st.traveledM >= mark - NavSession.STOP_ARRIVE_TOL_M) { passed = true; said += "(reached)" }
            ev.filterIsInstance<NavEvent.Speak>().forEach { said += it.text }
            if (passed && parked < parkS) { parked++; continue }
            m += 12.0
        }
        return Drive(said, seen)
    }

    private fun Drive.uturns() = said.withIndex().filter { "U-turn" in it.value }.map { it.index }
    private fun Drive.reached() = said.indexOf("(reached)")

    @Test fun `a turn past the stop is said after the stop, not before it`() {
        val d = drive(route(), 1500.0, parkS = 30)
        assertTrue(d.said.toString(), d.reached() >= 0)
        assertTrue(d.said.toString(), d.uturns().isNotEmpty() && d.uturns().all { it > d.reached() })
        // The stop's own line comes before it, and the turn's first line after it carries its
        // distance: 200 m on at 12 m/s, its near line (FarNearGapTest).
        assertTrue(d.said.toString(), d.said.take(d.reached()).any { it.startsWith("In 150 meters, Davis Food Co-op will be on your right") })
        assertTrue(d.said.toString(), d.said[d.uturns().first()].startsWith("In 150 meters, make a U-turn"))
        // Until the stop the banner has the stop, counting down.
        assertTrue(d.stopFirstSeen.size > 5)
        assertEquals(d.stopFirstSeen, d.stopFirstSeen.sortedDescending())
    }

    @Test fun `with the dial off the turn is said before the stop, as before`() {
        val d = drive(route(), 1500.0, holds = false, parkS = 30)
        assertTrue(d.said.toString(), d.uturns().first() < d.reached())
        assertTrue(d.stopFirstSeen.isEmpty())
    }

    @Test fun `a turn close past the stop keeps its lines`() {
        // 60 m past the stop: a stop driven through would leave the U-turn unsaid until the corner.
        val r = route(uturnAt = 1560.0)
        val d = drive(r, 1500.0, uturnAt = 1560.0)
        assertTrue(d.said.toString(), d.uturns().first() < d.reached())
        assertTrue(d.stopFirstSeen.isEmpty())
    }
}
