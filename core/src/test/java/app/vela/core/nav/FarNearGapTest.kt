package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A drive's roundabout whose far line comes late, its step shorter than the far band, says one
 * approach line, not two with the same words a few seconds apart (SPEC 4.6, Guidance,
 * [NavEngine.farNearHold]). Davis fixture: a right turn, then a roundabout [gapM] on.
 */
class FarNearGapTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun pt(e: Double) = LatLng(lat, lng0 + e / mPerDegLng)
    private val ring = "At the roundabout, take the 1st exit onto Anderson Road"

    @Before fun english() = NavStringsRegistry.setLocale(Locale.US)
    @After fun reset() { TuneOverride.reader = null }

    // Drawn straight east: the voice reads distances along the line only.
    private fun route(gapM: Double): Route {
        val turnAt = 1000.0
        val ringAt = turnAt + gapM
        val poly = (0..((ringAt + 800.0) / 10.0).toInt()).map { pt(it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", pt(0.0), turnAt, 100.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto F Street", pt(turnAt), gapM, gapM / 10.0, road = "F Street", instructionNoRoad = "Turn right"),
            Maneuver(ManeuverType.ROUNDABOUT, ring, pt(ringAt), 30.0, 3.0, road = "Anderson Road", roundaboutExit = 1),
            Maneuver(ManeuverType.EXIT_ROUNDABOUT, ring, pt(ringAt + 30.0), 770.0, 77.0, road = "Anderson Road", roundaboutExit = 1),
            Maneuver(ManeuverType.ARRIVE, "Arrive", pt(ringAt + 800.0), 0.0, 0.0),
        )
        val d = ringAt + 800.0
        return Route(poly, listOf(RouteLeg(d, d / 10.0, null, ms)), d, d / 10.0, null)
    }

    /** The lines about the roundabout, with where each was said (meters before it), and whether
     *  the entry buzzed. A drive at [speed] m/s, a fix every 2 m. */
    private fun drive(r: Route, gapM: Double, speed: Double): Pair<List<Pair<Double, String>>, Boolean> {
        val ringAt = 1000.0 + gapM
        var st = NavState()
        val said = ArrayList<Pair<Double, String>>()
        var buzz = false
        var m = 0.0
        while (m <= ringAt + 60.0) {
            val (s, ev) = NavEngine.update(r, st, pt(m), imperial = true, speedMps = speed, bearingDeg = 90.0, cornerQuiet = true)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().filter { "roundabout" in it.text }.forEach { said += (ringAt - m) to it.text }
            if (ev.any { it is NavEvent.Haptic && !it.approaching && it.type == ManeuverType.ROUNDABOUT }) buzz = true
            m += 2.0
        }
        return said to buzz
    }

    @Test fun `a roundabout 270 m past a turn at town speed says one approach line`() {
        val (said, buzz) = drive(route(270.0), 270.0, 11.0)
        assertEquals("$said", 1, said.size)
        assertEquals("In 500 feet, at the roundabout, take the 1st exit onto Anderson Road", said[0].second)
        assertTrue("$said", said[0].first in 140.0..152.0)
        assertTrue("the entry still buzzes", buzz)
    }

    @Test fun `a roundabout far enough on keeps its far and near lines`() {
        val (said, _) = drive(route(700.0), 700.0, 11.0)
        assertEquals("$said", 2, said.size)
        assertTrue("$said", said[0].second.startsWith("In a quarter mile, at the roundabout"))
        assertTrue("$said", said[1].second.startsWith("In 500 feet, at the roundabout"))
    }

    @Test fun `a slow car hears the far line where the gap is long enough`() {
        // At 6 m/s the 400 m band is 42 s from the 150 m one; the step's 270 m is 20 s from it.
        val (said, _) = drive(route(270.0), 270.0, 6.0)
        assertEquals("$said", 2, said.size)
    }

    @Test fun `the dial says both lines again`() {
        TuneOverride.reader = { key -> if (key == "farNearGapS") 0.0 else null }
        val (said, _) = drive(route(270.0), 270.0, 11.0)
        assertEquals("$said", 2, said.size)
        assertTrue("$said", said.all { it.second.startsWith("In ") })
    }

    @Test fun `the voice prepares the line it will say`() {
        val r = route(270.0)
        val prepared = NavEngine.upcomingPrompts(r, 2, emptySet(), 11.0, true, cornerQuiet = true, toTurnM = 270.0)
        val ringLines = prepared.filter { "roundabout" in it }
        assertTrue("$prepared", ringLines.isNotEmpty() && ringLines.all { it.startsWith("In 500 feet, at the roundabout") })
    }
}
