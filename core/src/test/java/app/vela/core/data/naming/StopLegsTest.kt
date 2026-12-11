package app.vela.core.data.naming

import app.vela.core.model.LatLng
import app.vela.core.model.LegTime
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.StepHead
import app.vela.core.model.StepName
import app.vela.core.model.TrafficSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cutting a trip with stops into legs and joining them back ([StopLegs]). Davis fixture. */
class StopLegsTest {
    private val lat0 = 38.55
    private val lng0 = -121.70
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double = 0.0) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)
    private fun east(from: Double, to: Double, n: Double = 0.0) = (0..((to - from) / 20).toInt()).map { pt(from + it * 20.0, n) }

    @Test fun `a stop passed twice is cut where google's own leg lengths put it`() {
        // East 2 km, back west 1 km on the same road: the stop's pin at 1500 m is passed on the
        // way out and reached on the way back, 2500 m in.
        val line = east(0.0, 2000.0) + east(1000.0, 1980.0).reversed()
        val pin = pt(1500.0, 3.0)
        val nearest = StopLegs.cuts(line, listOf(pin))!!
        assertEquals(1500.0, nearest[0], 5.0)
        val hinted = StopLegs.cuts(line, listOf(pin), legM = listOf(2500.0, 500.0))!!
        assertEquals(2500.0, hinted[0], 5.0)
    }

    @Test fun `a stop off the line, or two at one place, is no cut`() {
        val line = east(0.0, 3000.0)
        assertNull(StopLegs.cuts(line, listOf(pt(1500.0, 400.0))))
        assertNull(StopLegs.cuts(line, listOf(pt(1500.0), pt(1501.0))))
        assertNotNull(StopLegs.cuts(line, listOf(pt(1000.0), pt(2000.0))))
    }

    @Test fun `google's legs take their own steps, spans and times`() {
        val line = east(0.0, 3000.0)
        val g = Route(
            line, emptyList(), 3000.0, 300.0, 330.0,
            trafficSpans = listOf(TrafficSpan(2, 800.0, 400.0)),
            legTimes = listOf(LegTime(1000.0, 90.0, 100.0), LegTime(2000.0, 210.0, 230.0)),
            stepNames = listOf(StepName(pt(500.0), "B Street", true), StepName(pt(2500.0), "Covell Boulevard", false)),
            stepPoints = listOf(pt(0.0), pt(500.0), pt(2500.0)),
            stepHeads = listOf(StepHead(pt(0.0), "Anderson Road", null), StepHead(pt(1500.0), null, "Russell Boulevard")),
            source = RouteSource.GOOGLE_NAMED,
        )
        val legs = StopLegs.googleLegs(g, listOf(1000.0))
        assertEquals(2, legs.size)
        assertEquals(1000.0, legs[0].distanceMeters, 1.0)
        assertEquals(listOf(90.0, 210.0), legs.map { it.durationSeconds })
        assertEquals(listOf(100.0, 230.0), legs.map { it.durationInTrafficSeconds })
        assertEquals(listOf("B Street"), legs[0].stepNames.map { it.road })
        assertEquals(listOf("Covell Boulevard"), legs[1].stepNames.map { it.road })
        assertEquals(listOf("Anderson Road"), legs[0].stepHeads.map { it.on })
        assertEquals(listOf("Russell Boulevard"), legs[1].stepHeads.map { it.toward })
        // The span from 800 to 1200 m is cut at the stop.
        // (Line meters, a few meters off the stated ones on this fixture.)
        assertEquals(1, legs[0].trafficSpans.size)
        assertEquals(800.0, legs[0].trafficSpans[0].startMeters, 5.0)
        assertEquals(1000.0, legs[0].trafficSpans[0].startMeters + legs[0].trafficSpans[0].lengthMeters, 1.0)
        assertEquals(1, legs[1].trafficSpans.size)
        assertEquals(0.0, legs[1].trafficSpans[0].startMeters, 1e-6)
        assertEquals(200.0, legs[1].trafficSpans[0].lengthMeters, 5.0)
    }

    private fun m(type: ManeuverType, e: Double, len: Double, road: String?, renames: List<RoadRename> = emptyList()) =
        Maneuver(type, "$type $road", pt(e), len, len / 10, road = road, renames = renames)

    @Test fun `the open route is cut through the step that runs past a stop`() {
        val open = Route(
            east(0.0, 3000.0),
            listOf(RouteLeg(3000.0, 300.0, null, listOf(
                m(ManeuverType.DEPART, 0.0, 400.0, "Russell Boulevard"),
                m(ManeuverType.TURN_LEFT, 400.0, 2600.0, "Anderson Road", renames = listOf(RoadRename(1800.0, "Highway 113", "CA 113"))),
                m(ManeuverType.ARRIVE, 3000.0, 0.0, "Highway 113"),
            ))),
            3000.0, 300.0, null, source = RouteSource.OSRM,
        )
        val legs = StopLegs.openLegs(open, listOf(1000.0))!!
        assertEquals(2, legs.size)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), legs[0].maneuvers.map { it.type })
        assertEquals(600.0, legs[0].maneuvers[1].distanceMeters, 5.0)
        assertEquals("Anderson Road", legs[0].maneuvers.last().road)
        // The second leg sets off on the road the step was on at the stop, and keeps its later
        // name change, now 1200 m from the stop.
        val dep = legs[1].maneuvers.first()
        assertEquals(ManeuverType.DEPART, dep.type)
        assertEquals("Anderson Road", dep.road)
        assertEquals(2000.0, dep.distanceMeters, 5.0)
        assertEquals(1, dep.renames.size)
        assertEquals(1200.0, dep.renames[0].atMeters, 5.0)
        assertEquals(ManeuverType.ARRIVE, legs[1].maneuvers.last().type)
    }

    @Test fun `joined, a road taken at a stop is a name change on the step before it`() {
        val gl = east(0.0, 3000.0)
        val google = Route(gl, emptyList(), 3000.0, 300.0, 320.0, source = RouteSource.GOOGLE_NAMED)
        fun leg(from: Double, to: Double, ms: List<Maneuver>, t: Double) =
            Route(east(from, to), listOf(RouteLeg(to - from, t, t, ms)), to - from, t, t, source = RouteSource.GOOGLE_HYBRID)
        val one = leg(0.0, 1000.0, listOf(
            m(ManeuverType.DEPART, 0.0, 400.0, "Russell Boulevard"),
            m(ManeuverType.TURN_LEFT, 400.0, 600.0, "Anderson Road"),
            m(ManeuverType.ARRIVE, 1000.0, 0.0, "Anderson Road"),
        ), 100.0)
        val two = leg(1000.0, 3000.0, listOf(
            m(ManeuverType.DEPART, 1000.0, 2000.0, "Highway 113"),
            m(ManeuverType.ARRIVE, 3000.0, 0.0, "Highway 113"),
        ), 200.0)
        val r = StopLegs.join(google, listOf(one, two))!!
        assertEquals(2, r.legs.size)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), r.maneuvers.map { it.type })
        assertEquals(0, r.legs[1].maneuvers.count { it.type == ManeuverType.DEPART })
        val left = r.maneuvers[1]
        assertEquals(2600.0, left.distanceMeters, 1.0)
        assertEquals(listOf(600.0 to "Highway 113"), left.renames.map { Math.round(it.atMeters).toDouble() to it.road })
        // The road pill past the stop has the new road.
        assertEquals("Highway 113", left.roadAt(1500.0).first)
        assertEquals("Anderson Road", left.roadAt(300.0).first)
        assertEquals(listOf(100.0, 200.0), r.legTimes.map { it.typicalSeconds })
        assertEquals(300.0, r.durationSeconds, 1e-6)
        assertEquals(RouteSource.GOOGLE_HYBRID, r.source)
        // The same road on both sides of a stop adds nothing.
        val same = StopLegs.join(google, listOf(one, two.copy(legs = listOf(two.legs[0].copy(maneuvers = two.maneuvers.map { it.copy(road = "Anderson Road") })))))!!
        assertTrue(same.maneuvers[1].renames.isEmpty())
    }

    @Test fun `a stop is reached where its leg ends, not round the corner nearer its pin`() {
        // Google arrives 50 m short of a corner; the pin sits by the street round it.
        val line = east(0.0, 1000.0) + (1..15).map { pt(1000.0, it * 20.0) }
        val google = Route(line, emptyList(), 1300.0, 130.0, null, source = RouteSource.GOOGLE_NAMED)
        fun leg(pts: List<LatLng>, len: Double, ms: List<Maneuver>) =
            Route(pts, listOf(RouteLeg(len, len / 10, null, ms)), len, len / 10, null, source = RouteSource.GOOGLE_HYBRID)
        val one = leg(east(0.0, 940.0) + pt(950.0), 950.0, listOf(m(ManeuverType.DEPART, 0.0, 950.0, "Russell Boulevard"), m(ManeuverType.ARRIVE, 950.0, 0.0, "Russell Boulevard")))
        val two = leg(listOf(pt(950.0)) + east(960.0, 1000.0) + (1..15).map { pt(1000.0, it * 20.0) }, 350.0, listOf(
            m(ManeuverType.DEPART, 950.0, 50.0, "Russell Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Anderson Road", pt(1000.0), 300.0, 30.0, road = "Anderson Road"),
            Maneuver(ManeuverType.ARRIVE, "", pt(1000.0, 300.0), 0.0, 0.0),
        ))
        val r = StopLegs.join(google, listOf(one, two))!!
        val pin = pt(1030.0, 60.0)
        assertEquals(950.0, app.vela.core.nav.NavEngine.stopMarks(r, listOf(pin))[0]!!, 5.0)
        // Read off the whole line, the stop was round the corner, after the turn.
        assertTrue(app.vela.core.nav.NavEngine.stopMarks(r, listOf(pin), byLeg = false)[0]!! > 1000.0)
    }

    /** A line through [p] (meters east, north), a point every 10 m. */
    private fun path(vararg p: Pair<Double, Double>): List<LatLng> {
        val out = ArrayList<LatLng>()
        for (i in 0 until p.size - 1) {
            val (a, b) = p[i] to p[i + 1]
            val n = maxOf(1, (Math.hypot(b.first - a.first, b.second - a.second) / 10).toInt())
            for (k in (if (out.isEmpty()) 0 else 1)..n) out += pt(a.first + (b.first - a.first) * k / n, a.second + (b.second - a.second) * k / n)
        }
        return out
    }
    private fun mAt(type: ManeuverType, e: Double, n: Double, len: Double, road: String?) =
        Maneuver(type, "$type $road", pt(e, n), len, len / 10, road = road)

    /** Google goes straight up Elm Street past a stop pinned 15 m along Oak Street, then left onto
     *  Oak Avenue. The open router reaches the stop round the block on Oak Street, leaves along
     *  Oak and turns right onto Elm. */
    private fun cornerStop(): Triple<Route, Route, LatLng> {
        val google = Route(
            path(0.0 to -1000.0, 0.0 to 800.0, -500.0 to 800.0), emptyList(), 2300.0, 230.0, 230.0,
            legTimes = listOf(LegTime(1000.0, 100.0, 100.0), LegTime(1300.0, 130.0, 130.0)), source = RouteSource.GOOGLE_NAMED,
        )
        val ms = listOf(
            mAt(ManeuverType.DEPART, 0.0, -1000.0, 850.0, "Elm Street"),
            mAt(ManeuverType.TURN_RIGHT, 0.0, -150.0, 150.0, "Second St"),
            mAt(ManeuverType.TURN_LEFT, 150.0, -150.0, 150.0, "Pine St"),
            mAt(ManeuverType.TURN_LEFT, 150.0, 0.0, 150.0, "Oak Street"),
            mAt(ManeuverType.TURN_RIGHT, 0.0, 0.0, 800.0, "Elm Street"),
            mAt(ManeuverType.TURN_LEFT, 0.0, 800.0, 500.0, "Oak Avenue"),
            mAt(ManeuverType.ARRIVE, -500.0, 800.0, 0.0, null),
        )
        val open = Route(
            path(0.0 to -1000.0, 0.0 to -150.0, 150.0 to -150.0, 150.0 to 0.0, 0.0 to 0.0, 0.0 to 800.0, -500.0 to 800.0),
            listOf(RouteLeg(2600.0, 260.0, null, ms)), 2600.0, 260.0, null, source = RouteSource.OSRM,
        )
        return Triple(google, open, pt(15.0, -2.0))
    }

    @Test fun `a leg after a stop departs on the road the car leaves on along google's line`() {
        val (google, open, pin) = cornerStop()
        val g = StopLegs.googleLegs(google, StopLegs.cuts(google.polyline, listOf(pin), google.legTimes.map { it.distanceMeters })!!)
        val o = StopLegs.openLegs(open, StopLegs.cuts(open.polyline, listOf(pin))!!, g)!!
        // The departure is on Elm Street and the right turn onto it, the open router's way back
        // from Oak Street, is gone.
        val two = o[1].maneuvers
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), two.map { it.type })
        assertEquals("Elm Street", two[0].road)
        assertEquals(814.0, two[0].distanceMeters, 3.0)
        val legs = g.indices.map { j -> HybridRoute.stitch(g[j], o[j], emptyList())!! }
        val r = StopLegs.join(google, legs)!!
        // The road pill stays on Elm Street past the stop.
        assertTrue(r.maneuvers[0].renames.isEmpty())
        assertEquals("Elm Street", r.maneuvers[0].roadAt(1200.0).first)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), r.maneuvers.map { it.type })
    }

    @Test fun `with stopDepartOnLine at 0 the open router's departure stands`() {
        app.vela.core.config.TuneOverride.reader = { k -> if (k == "stopDepartOnLine") 0.0 else null }
        try {
            val (google, open, pin) = cornerStop()
            val g = StopLegs.googleLegs(google, StopLegs.cuts(google.polyline, listOf(pin), google.legTimes.map { it.distanceMeters })!!)
            val o = StopLegs.openLegs(open, StopLegs.cuts(open.polyline, listOf(pin))!!, g)!!
            assertEquals("Oak Street", o[1].maneuvers[0].road)
        } finally {
            app.vela.core.config.TuneOverride.reader = null
        }
    }
}
