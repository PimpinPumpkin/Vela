package app.vela.core.nav

import app.vela.core.config.Calibration
import app.vela.core.config.TuneOverride
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.TrafficSpan
import app.vela.core.model.distanceTo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bridge (SPEC 4.6, Rerouting): where the open router's route runs back onto the route the car
 * left, and the route made of the two. Davis fixture: the old route runs east 2 km along one
 * street, then north 600 m; the car turned north off it 200 m in.
 */
class RouteBridgeTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double = 0.0) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)

    @After fun noOverride() { TuneOverride.reader = null }

    /** A line through [corners] (east, north meters) with a point every 5 m. */
    private fun path(vararg corners: Pair<Double, Double>): List<LatLng> {
        val out = ArrayList<LatLng>()
        for (i in 0 until corners.size - 1) {
            val (ax, ay) = corners[i]; val (bx, by) = corners[i + 1]
            val len = Math.hypot(bx - ax, by - ay)
            val n = maxOf(1, (len / 5.0).toInt())
            for (s in 0 until n) out += at(ax + (bx - ax) * s / n, ay + (by - ay) * s / n)
        }
        out += at(corners.last().first, corners.last().second)
        return out
    }

    private fun lengthOf(p: List<LatLng>) = RouteProjection.cumulative(p).last()

    private fun step(type: ManeuverType, road: String?, x: Double, y: Double, m: Double, s: Double, lights: List<Double> = emptyList(), renames: List<RoadRename> = emptyList()) =
        Maneuver(type, road?.let { "Onto $it" } ?: type.name, at(x, y), m, s, road = road, lightsBeforeM = lights, renames = renames)

    /** Google's route: east 2 km (the street takes another name 1 km on), left, north 600 m. */
    private fun old(): Route {
        val poly = path(0.0 to 0.0, 2000.0 to 0.0, 2000.0 to 600.0)
        val steps = listOf(
            step(ManeuverType.DEPART, "Covell Boulevard", 0.0, 0.0, 2000.0, 200.0, renames = listOf(RoadRename(1000.0, "Russell Boulevard", null))),
            step(ManeuverType.TURN_LEFT, "Oak Avenue", 2000.0, 0.0, 600.0, 60.0, lights = listOf(100.0, 1900.0)),
            step(ManeuverType.ARRIVE, null, 2000.0, 600.0, 0.0, 0.0),
        )
        return Route(
            poly, listOf(RouteLeg(2600.0, 260.0, 312.0, steps)), 2600.0, 260.0, 312.0,
            trafficSpans = listOf(TrafficSpan(2, 100.0, 400.0), TrafficSpan(1, 1500.0, 200.0)),
            source = RouteSource.GOOGLE_HYBRID, made = "openNames=kept3",
            typicalLowSeconds = 240.0, typicalHighSeconds = 400.0,
        )
    }

    /** The open router's route from the car on the side street: north, right, right, then left
     *  back onto the old street 300 m along it, and on as the old route goes. */
    private fun open(fromY: Double = 60.0): Route {
        val poly = path(200.0 to fromY, 200.0 to 100.0, 300.0 to 100.0, 300.0 to 0.0, 2000.0 to 0.0, 2000.0 to 600.0)
        val steps = listOf(
            step(ManeuverType.DEPART, null, 200.0, fromY, 100.0 - fromY, 4.0),
            step(ManeuverType.TURN_RIGHT, "Elm Street", 200.0, 100.0, 100.0, 10.0),
            step(ManeuverType.TURN_RIGHT, "Pine Street", 300.0, 100.0, 100.0, 10.0),
            step(ManeuverType.TURN_LEFT, "Covell Boulevard", 300.0, 0.0, 1700.0, 120.0),
            step(ManeuverType.TURN_LEFT, "Oak Avenue", 2000.0, 0.0, 600.0, 50.0),
            step(ManeuverType.ARRIVE, null, 2000.0, 600.0, 0.0, 0.0),
        )
        val d = steps.sumOf { it.distanceMeters }
        return Route(poly, listOf(RouteLeg(d, 194.0, null, steps)), d, 194.0, null, source = RouteSource.OSRM)
    }

    @Test fun `the join is where the open route comes back onto the old line going its way`() {
        val j = RouteBridge.join(old(), open(), leftAtM = 200.0, maxM = 300.0)
        assertNotNull(j)
        assertEquals(240.0, j!!.openM, 6.0)
        assertEquals(300.0, j.oldM, 6.0)
    }

    @Test fun `no join when the open route comes back past the dial's travel`() {
        // North 140 m, east 200 m, south 200 m: back on the old street 540 m on.
        val poly = path(200.0 to 60.0, 200.0 to 200.0, 400.0 to 200.0, 400.0 to 0.0, 2000.0 to 0.0, 2000.0 to 600.0)
        val far = open().copy(polyline = poly)
        assertNull(RouteBridge.join(old(), far, leftAtM = 200.0, maxM = 300.0))
        assertEquals(540.0, RouteBridge.join(old(), far, leftAtM = 200.0, maxM = 600.0)!!.openM, 6.0)
    }

    @Test fun `no join where the open route runs along the old line against it`() {
        // Back down onto the old street and west along it, then off it south.
        val poly = path(200.0 to 40.0, 200.0 to 60.0, 350.0 to 60.0, 350.0 to 0.0, 150.0 to 0.0, 150.0 to -300.0)
        assertNull(RouteBridge.join(old(), open().copy(polyline = poly), leftAtM = 200.0, maxM = 300.0))
    }

    @Test fun `no join behind where the car left the old line`() {
        assertNull(RouteBridge.join(old(), open(), leftAtM = 600.0, maxM = 300.0))
        // Within the slack behind it, the join stands.
        assertNotNull(RouteBridge.join(old(), open(), leftAtM = 320.0, maxM = 300.0))
    }

    @Test fun `no join that skips more of the old route than twice the dial`() {
        // The old route loops 500 m south and back before going on east; the open route cuts across.
        val loop = path(0.0 to 0.0, 200.0 to 0.0, 200.0 to -500.0, 400.0 to -500.0, 400.0 to 0.0, 2000.0 to 0.0, 2000.0 to 600.0)
        val oldLoop = old().copy(polyline = loop)
        val cut = open().copy(polyline = path(200.0 to 60.0, 400.0 to 60.0, 400.0 to 0.0, 2000.0 to 0.0, 2000.0 to 600.0))
        assertNull(RouteBridge.join(oldLoop, cut, leftAtM = 200.0, maxM = 300.0))
        assertEquals(1400.0, RouteBridge.join(oldLoop, cut, leftAtM = 200.0, maxM = 800.0)!!.oldM, 6.0)
    }

    @Test fun `the bridged route is the open route's steps to the join, then the old route's`() {
        val o = old()
        val r = RouteBridge.stitch(open(), o, RouteBridge.join(o, open(), 200.0, 300.0)!!)!!
        assertEquals(
            listOf(ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.TURN_RIGHT, ManeuverType.TURN_LEFT, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE),
            r.maneuvers.map { it.type },
        )
        assertEquals(listOf(null, "Elm Street", "Pine Street", "Covell Boulevard", "Oak Avenue", null), r.maneuvers.map { it.road })
        // The line: the open route's start, the old route's end, no point twice in a row.
        assertTrue(r.polyline.first().distanceTo(open().polyline.first()) < 0.01)
        assertTrue(r.polyline.last().distanceTo(o.polyline.last()) < 0.01)
        assertEquals(240.0 + 1700.0 + 600.0, lengthOf(r.polyline), 8.0)
        // The turn onto the old street takes the rest of the old step it joins (300 m to 2000 m),
        // and the step lengths still add up to the line.
        assertEquals(1700.0, r.maneuvers[3].distanceMeters, 8.0)
        assertEquals(lengthOf(r.polyline), r.maneuvers.sumOf { it.distanceMeters }, 8.0)
        assertEquals(lengthOf(r.polyline), r.distanceMeters, 0.01)
        // Where the engine places each step on the new line.
        val placed = NavEngine.placeSteps(r, RouteProjection.cumulative(r.polyline))
        listOf(0.0, 40.0, 140.0, 240.0, 1940.0, 2540.0).forEachIndexed { i, m -> assertEquals("step $i", m, placed[i], 8.0) }
        assertEquals(1, r.legs.size)
        assertEquals(r.maneuvers.sumOf { it.distanceMeters }, r.legs[0].distanceMeters, 0.01)
    }

    @Test fun `the old step cut at the join brings its later name change, lights and traffic along`() {
        val o = old()
        val j = RouteBridge.join(o, open(), 200.0, 300.0)!!
        val r = RouteBridge.stitch(open(), o, j)!!
        val bridgeM = 240.0
        // The rename 1000 m into the old step is 700 m past the join.
        val ren = r.maneuvers[3].renames.single()
        assertEquals("Russell Boulevard", ren.road)
        assertEquals(700.0, ren.atMeters, 8.0)
        // Of the lights before the left turn, the one 1900 m back was on the piece replaced.
        assertEquals(listOf(100.0), r.maneuvers[4].lightsBeforeM)
        // Congestion: the first span is cut at the join, both move by what the bridge adds.
        assertEquals(2, r.trafficSpans.size)
        assertEquals(2, r.trafficSpans[0].level)
        assertEquals(bridgeM, r.trafficSpans[0].startMeters, 8.0)
        assertEquals(500.0 - j.oldM, r.trafficSpans[0].lengthMeters, 0.01)
        assertEquals(1500.0 - j.oldM + bridgeM, r.trafficSpans[1].startMeters, 8.0)
        assertEquals(200.0, r.trafficSpans[1].lengthMeters, 0.01)
        // Times: the bridge's three steps, then the old route's share from the join, its traffic ratio kept.
        assertEquals(24.0 + 200.0 * (1700.0 / 2000.0) + 60.0, r.durationSeconds, 2.0)
        assertEquals(1.2, r.durationInTrafficSeconds!! / r.durationSeconds, 1e-9)
        assertNull(r.typicalLowSeconds)
        // The old route's source and flags carry over, and the trip file can tell it was bridged.
        assertEquals(RouteSource.GOOGLE_HYBRID, r.source)
        assertTrue(RouteBridge.bridged(r))
        assertEquals("openNames=kept3;bridge=4", r.made)
        assertFalse(RouteBridge.bridged(o))
    }

    @Test fun `a stop past the join keeps its own leg and is marked on the bridged route`() {
        val base = old()
        val legs = listOf(
            RouteLeg(1000.0, 100.0, 120.0, listOf(step(ManeuverType.DEPART, "Covell Boulevard", 0.0, 0.0, 1000.0, 100.0))),
            RouteLeg(1600.0, 160.0, 192.0, listOf(
                step(ManeuverType.DEPART, "Covell Boulevard", 1000.0, 0.0, 1000.0, 100.0),
                step(ManeuverType.TURN_LEFT, "Oak Avenue", 2000.0, 0.0, 600.0, 60.0),
                step(ManeuverType.ARRIVE, null, 2000.0, 600.0, 0.0, 0.0),
            )),
        )
        val o = base.copy(legs = legs)
        val stop = listOf(at(1000.0))
        val oldMarks = NavEngine.stopMarks(o, stop)
        assertEquals(1000.0, oldMarks[0]!!, 3.0)
        val p = RouteBridge.plan(o, open(), 200.0, 0.0, emptyList(), stop, oldMarks, 300.0)
        val r = p.route
        assertNotNull(p.why, r)
        r!!
        assertEquals(2, r.legs.size)
        assertEquals(listOf(null, "Elm Street", "Pine Street", "Covell Boulevard"), r.legs[0].maneuvers.map { it.road })
        assertEquals(700.0, r.legs[0].maneuvers.last().distanceMeters, 8.0)
        assertEquals(1000.0 - 300.0 + 240.0, p.marks.single()!!, 10.0)
        assertEquals(4, p.bridgeSteps)
        assertEquals(240.0, p.bridgeM, 8.0)
    }

    @Test fun `a stop on the piece the bridge replaces refuses it`() {
        val o = old()
        val stop = listOf(at(260.0))
        val p = RouteBridge.plan(o, open(), 200.0, 0.0, emptyList(), stop, NavEngine.stopMarks(o, stop), 300.0)
        assertNull(p.route)
        assertEquals("a stop lies on the piece it would replace", p.why)
    }

    @Test fun `an open route that turns the car round is left to the full reroute`() {
        // The car points south; the open route sets off north.
        val p = RouteBridge.plan(old(), open(), 200.0, 180.0, emptyList(), emptyList(), emptyList(), 300.0)
        assertNull(p.route)
        assertEquals("the open router's route turns the car round", p.why)
        assertNull(RouteBridge.plan(old(), null, 200.0, 0.0, emptyList(), emptyList(), emptyList(), 300.0).route)
        assertNotNull(RouteBridge.plan(old(), open(), 200.0, 0.0, emptyList(), emptyList(), emptyList(), 300.0).route)
    }

    @Test fun `a route it left that runs much longer than the open router's own is left to the full reroute`() {
        // The open router's own way to the end is 2000 m: the old route's 2540 m is over 5% plus 300 m more.
        val short = open().copy(distanceMeters = 2000.0)
        val p = RouteBridge.plan(old(), short, 200.0, 0.0, emptyList(), emptyList(), emptyList(), 300.0)
        assertNull(p.route)
        assertTrue(p.why, p.why.startsWith("the route it left runs 5"))
        // 2200 m: within 5% plus 300 m.
        assertNotNull(RouteBridge.plan(old(), open().copy(distanceMeters = 2200.0), 200.0, 0.0, emptyList(), emptyList(), emptyList(), 300.0).route)
        // The dials open it up.
        assertNotNull(RouteBridge.plan(old(), short, 200.0, 0.0, emptyList(), emptyList(), emptyList(), 300.0, longerPct = 30.0).route)
    }

    @Test fun `with no heading pinned the car's own track says which way it goes`() {
        // Up the side street 40 m: the track runs north.
        val track = (0..8).map { at(200.0, it * 5.0) }
        assertEquals(0.0, RouteBridge.trackCourse(track)!!, 1.0)
        assertNull(RouteBridge.trackCourse(track.takeLast(3)))
        // An open route that goes back down the side street to the old one turns the car round.
        val back = open().copy(polyline = path(200.0 to 40.0, 200.0 to 0.0, 2000.0 to 0.0, 2000.0 to 600.0))
        val p = RouteBridge.plan(old(), back, 200.0, RouteBridge.trackCourse(track), track, emptyList(), emptyList(), 300.0)
        assertNull(p.route)
        assertEquals("the open router's route turns the car round", p.why)
    }

    @Test fun `the note says what was done in numbers`() {
        val p = RouteBridge.plan(old(), open(), 200.0, 0.0, emptyList(), emptyList(), emptyList(), 300.0)
        val note = RouteBridge.noteFor(p, 200.0, 4.5, 3)
        assertTrue(note, Regex("""^reroute: bridged back onto the route it left at 4\.5 m/s, 2[34]\d m of the open router's route in 4 step\(s\), joining (9\d|10\d) m past where the car left it; """).containsMatchIn(note))
        assertTrue(note, note.endsWith("2 of its 3 steps kept, no Google request"))
    }

    @Test fun `the dials and their clamps`() {
        val c = Calibration.DEFAULT
        assertFalse(RouteBridge.on(c))
        assertEquals(8.0, RouteBridge.maxSpeedMps(c), 0.0)
        assertEquals(300.0, RouteBridge.rejoinM(c), 0.0)
        assertEquals(3_000L, RouteBridge.waitMs(c))
        assertEquals(5.0, RouteBridge.longerPct(c), 0.0)
        assertEquals(300.0, RouteBridge.longerM(c), 0.0)
        TuneOverride.reader = { key ->
            mapOf("bridgeReroute" to 1.0, "bridgeMaxSpeedMs" to 99.0, "bridgeRejoinM" to 1.0, "bridgeWaitMs" to 60_000.0, "bridgeLongerPct" to -3.0, "bridgeLongerM" to 1e9)[key]
        }
        assertTrue(RouteBridge.on(c))
        assertEquals(30.0, RouteBridge.maxSpeedMps(c), 0.0)
        assertEquals(50.0, RouteBridge.rejoinM(c), 0.0)
        assertEquals(6_000L, RouteBridge.waitMs(c))
        assertEquals(0.0, RouteBridge.longerPct(c), 0.0)
        assertEquals(3_000.0, RouteBridge.longerM(c), 0.0)
    }
}
