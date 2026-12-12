package app.vela.core.nav

import app.vela.core.config.TuneOverride
import app.vela.core.data.google.PolylineCodec
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.location.DemoTrace
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.distanceTo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * The straight-line arrival on a line that runs on into a parking lot ([NavEngine.straightLineArrives]).
 *
 * The fixture is Google's line for a drive to the Davis Food Co-op, asked as the place: its last
 * 420 m, right onto G Street, right off G Street into the store's lot 43 m before the end, and
 * left between the aisles 25 m before it. The steps are the ones Vela builds for it. Where the
 * last turn of such a line is too near its end for the matcher's path or the tiles to give it a
 * step, the route ends with the turn into the lot and the arrival.
 */
class LotArrivalTest {
    @Before fun english() = NavStringsRegistry.setLocale(Locale.US)
    @After fun reset() { TuneOverride.reader = null }

    private val line = PolylineCodec.decode("k{gjFn{_fV@JBXJbABL@RLnABR??@H@JFr@Ht@JbABXcARc@HyCh@g@HGg@k@J")
    private val cum = RouteProjection.cumulative(line)
    private val total = cum.last()

    private val gStreet = LatLng(38.547494, -121.739995)
    private val lotTurn = LatLng(38.548997, -121.740414)
    private val aisleTurn = LatLng(38.549034, -121.740188)

    /** Meters before the end of the line at [p]. */
    private fun before(p: LatLng) = total - RouteProjection.alongMeters(line, cum, p, 30.0)!!

    private fun coop(aisle: Boolean): Route {
        val g = before(gStreet); val lot = before(lotTurn); val ai = before(aisleTurn)
        val ms = listOfNotNull(
            Maneuver(ManeuverType.DEPART, "Head east", line.first(), total - g, 30.0),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto G Street", gStreet, g - lot, 20.0, road = "G Street"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right into the parking lot", lotTurn, if (aisle) lot - ai else lot, 8.0),
            if (aisle) Maneuver(ManeuverType.TURN_LEFT, "Turn left", aisleTurn, ai, 5.0) else null,
            Maneuver(ManeuverType.ARRIVE, "Your destination is on the right", line.last(), 0.0, 0.0, side = "right"),
        )
        return Route(line, listOf(RouteLeg(total, 63.0, null, ms)), total, 63.0, null, source = RouteSource.GOOGLE_HYBRID)
    }

    /** Where a drive down [r] at the demo's speeds arrives, in meters of line before its end. */
    private fun arrivesAt(r: Route, fixes: List<LatLng>? = null, speedMps: Double? = null): Double? {
        var st = NavState()
        val trace = fixes?.map { it to (speedMps ?: 6.0) } ?: DemoTrace.fromRoute(r).map { LatLng(it.lat, it.lng) to it.speed.toDouble() }
        for ((p, v) in trace) {
            val (s, ev) = NavEngine.update(r, st, p, speedMps = v, cornerQuiet = true)
            st = s
            if (ev.any { it is NavEvent.Arrived }) {
                val c = RouteProjection.cumulative(r.polyline)
                return c.last() - RouteProjection.alongMeters(r.polyline, c, p, 60.0)!!
            }
        }
        return null
    }

    @Test fun `a lot line whose aisle turn has no step arrives in the lot, not on G Street`() {
        val lot = before(lotTurn)
        val at = arrivesAt(coop(aisle = false))!!
        assertTrue("arrived $at m before the end, the turn into the lot is $lot m before it", at < lot)
        val ai = before(aisleTurn)
        assertTrue("arrived $at m before the end, the aisle turn is $ai m before it", at <= ai + NavEngine.ARRIVE_DETOUR_M + 2.0)
    }

    @Test fun `with the aisle turn a step the drive arrives at that corner, not before it`() {
        val ai = before(aisleTurn)
        val at = arrivesAt(coop(aisle = true))!!
        assertTrue("arrived $at m before the end, the aisle turn is $ai m before it", at <= ai + NavEngine.ARRIVE_DETOUR_M + 2.0)
    }

    @Test fun `the dial puts back the straight-line arrival`() {
        TuneOverride.reader = { key -> if (key == "arriveOnLine") 0.0 else null }
        val lot = before(lotTurn)
        val at = arrivesAt(coop(aisle = false))!!
        // Off, the drive ends on G Street short of the turn into the lot.
        assertTrue("arrived $at m before the end, the turn into the lot is $lot m before it", at > lot)
    }

    @Test fun `a car that leaves the line for a lot beside its end still arrives`() {
        // North 300 m, then the road bends east 40 m to the end, with no step at the bend. The car
        // leaves the road 40 m short of the bend for a lot inside it.
        val lat0 = 38.5449; val lng0 = -121.7405
        val k = 111_320.0 * Math.cos(Math.toRadians(lat0))
        fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / k)
        val poly = (0..30).map { pt(0.0, it * 10.0) } + (1..4).map { pt(it * 10.0, 300.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head north", poly.first(), 340.0, 35.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", poly.last(), 0.0, 0.0),
        )
        val r = Route(poly, listOf(RouteLeg(340.0, 35.0, null, ms)), 340.0, 35.0, null)
        val inLot = pt(22.0, 272.0)
        val fixes = (0..26).map { pt(0.0, it * 10.0) } + listOf(pt(10.0, 266.0), inLot)
        var st = NavState()
        var arrivedAt: LatLng? = null
        for (p in fixes) {
            val (s, ev) = NavEngine.update(r, st, p, speedMps = 4.0, cornerQuiet = true)
            st = s
            if (ev.any { it is NavEvent.Arrived }) { arrivedAt = p; break }
        }
        // 33 m from the end in a straight line and 22 m off the line, with the line's bend between.
        assertTrue(poly.last().distanceTo(inLot) in 25.0..40.0)
        assertEquals(inLot, arrivedAt)
        // Held to the line, the same car would drive on.
        TuneOverride.reader = { key -> mapOf("arriveOffLineM" to 30.0)[key] }
        st = NavState()
        arrivedAt = null
        for (p in fixes) {
            val (s, ev) = NavEngine.update(r, st, p, speedMps = 4.0, cornerQuiet = true)
            st = s
            if (ev.any { it is NavEvent.Arrived }) { arrivedAt = p; break }
        }
        assertEquals(null, arrivedAt)
    }

    @Test fun `a straight end still arrives 40 m out`() {
        val lat0 = 38.5449; val lng0 = -121.7405
        val k = 111_320.0 * Math.cos(Math.toRadians(lat0))
        fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / k)
        val poly = (0..30).map { pt(it * 10.0, 0.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 300.0, 30.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", poly.last(), 0.0, 0.0),
        )
        val r = Route(poly, listOf(RouteLeg(300.0, 30.0, null, ms)), 300.0, 30.0, null)
        // A fix every 2 m, 3 m to the side of the line, as a lane is: the first within 40 m of the end.
        val at = arrivesAt(r, (0..150).map { pt(it * 2.0, -3.0) }, 8.0)!!
        assertEquals(38.0, at, 1.0)
    }

    @Test fun `the rule and its dials`() {
        // On the line, a corner still ahead: no.
        assertFalse(NavEngine.straightLineArrives(alongM = 49.0, crowM = 38.0, offLineM = 2.0))
        // About straight to the end: yes.
        assertTrue(NavEngine.straightLineArrives(alongM = 39.0, crowM = 38.0, offLineM = 2.0))
        // Off the line: yes.
        assertTrue(NavEngine.straightLineArrives(alongM = 49.0, crowM = 38.0, offLineM = 21.0))
        // 25 m from the end in a straight line, whatever the line does: yes.
        assertTrue(NavEngine.straightLineArrives(alongM = 49.0, crowM = 25.0, offLineM = 2.0))
        TuneOverride.reader = { key -> mapOf("arriveNearM" to 20.0)[key] }
        assertFalse(NavEngine.straightLineArrives(alongM = 49.0, crowM = 25.0, offLineM = 2.0))
        TuneOverride.reader = { key -> mapOf("arriveDetourM" to 12.0)[key] }
        assertTrue(NavEngine.straightLineArrives(alongM = 49.0, crowM = 38.0, offLineM = 2.0))
        TuneOverride.reader = { key -> mapOf("arriveOffLineM" to 40.0)[key] }
        assertFalse(NavEngine.straightLineArrives(alongM = 49.0, crowM = 38.0, offLineM = 21.0))
        TuneOverride.reader = { key -> mapOf("arriveOnLine" to 0.0)[key] }
        assertTrue(NavEngine.straightLineArrives(alongM = 49.0, crowM = 38.0, offLineM = 2.0))
    }
}
