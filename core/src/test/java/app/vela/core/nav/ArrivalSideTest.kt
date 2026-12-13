package app.vela.core.nav

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.config.TuneOverride
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** The arrival's side when the router left it out. */
class ArrivalSideTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)

    @Before fun english() = NavStringsRegistry.setLocale(Locale.US)
    @After fun reset() { TuneOverride.reader = null }

    // Due east for 400 m, ending in a bare arrival, as the on-phone router and Google's named line build it.
    private fun route(side: String? = null): Route {
        val poly = (0..40).map { pt(it * 10.0, 0.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 400.0, 40.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", poly.last(), 0.0, 0.0, side = side),
        )
        return Route(poly, listOf(RouteLeg(400.0, 40.0, null, ms)), 400.0, 40.0, null)
    }

    /** Every spoken line driving the route east at 10 m/s to the end. */
    private fun said(r: Route): List<String> {
        var st = NavState()
        val out = ArrayList<String>()
        for (m in generateSequence(0.0) { it + 10.0 }.takeWhile { it <= 400.0 }) {
            val (s, ev) = NavEngine.update(r, st, pt(m, 0.0), speedMps = 10.0, bearingDeg = 90.0)
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { out += it.text }
            if (st.arrived) break
        }
        return out
    }

    @Test fun `the approach says the side the arrival says`() {
        val right = said(NavEngine.withArrivalSide(route(), pt(395.0, -25.0)))
        assertTrue(right.toString(), right.any { it.endsWith("your destination will be on the right") })
        assertTrue(right.toString(), right.none { "ahead" in it })
        assertEquals("Your destination is on the right", right.last())
        // No side known: the approach stays "ahead" and the arrival is the plain line.
        val none = said(route())
        assertTrue(none.toString(), none.any { it.endsWith("you will arrive at your destination") })
    }

    @Test fun `a pin on the road takes its side from where its address stands`() {
        val onRoad = pt(400.0, 0.0)
        assertNull(NavEngine.withArrivalSide(route(), onRoad).maneuvers.last().side)
        val r = NavEngine.withArrivalSide(route(), onRoad, addressAt = pt(390.0, -35.0))
        assertEquals("right", r.maneuvers.last().side)
        assertEquals("Your destination is on the right", said(r).last())
        // A pin off the road keeps its own side.
        assertEquals("left", NavEngine.withArrivalSide(route(), pt(400.0, 30.0), addressAt = pt(390.0, -35.0)).maneuvers.last().side)
    }

    @Test fun `a pin north of an eastbound end is on the left`() {
        val r = NavEngine.withArrivalSide(route(), pt(400.0, 30.0))
        assertEquals("left", r.maneuvers.last().side)
        assertEquals("Your destination is on the left", r.maneuvers.last().instruction)
        assertEquals("right", NavEngine.withArrivalSide(route(), pt(395.0, -25.0)).maneuvers.last().side)
    }

    @Test fun `a pin at the curb, 5 m or more off the line, has a side`() {
        // OSRM's and Valhalla's own limit.
        assertEquals("right", NavEngine.withArrivalSide(route(), pt(400.0, -6.0)).maneuvers.last().side)
        assertEquals("left", NavEngine.withArrivalSide(route(), pt(400.0, 6.0)).maneuvers.last().side)
        val bare = route()
        assertSame(bare, NavEngine.withArrivalSide(bare, pt(400.0, -4.0)))
    }

    @Test fun `a router's own side and a pin on the line are left alone`() {
        val sided = route(side = "right")
        assertSame(sided, NavEngine.withArrivalSide(sided, pt(400.0, 30.0)))
        val bare = route()
        assertSame(bare, NavEngine.withArrivalSide(bare, pt(400.0, 2.0)))
        assertSame(bare, NavEngine.withArrivalSide(bare, null))
    }

    /** The lines said driving [path] (east, north in meters; speed m/s; course degrees) to the end. */
    private fun drive(r: Route, path: List<DoubleArray>): List<String> {
        var st = NavState()
        val out = ArrayList<String>()
        for (p in path) {
            val (s, ev) = NavEngine.update(r, st, pt(p[0], p[1]), speedMps = p[2], bearingDeg = p[3])
            st = s
            ev.filterIsInstance<NavEvent.Speak>().forEach { out += it.text }
            if (st.arrived) break
        }
        assertTrue(out.toString(), st.arrived)
        return out
    }

    // Along the route at 10 m/s to 250 m, then 30 m north into the next aisle of the lot.
    private val intoNextAisle = (0..25).map { doubleArrayOf(it * 10.0, 0.0, 10.0, 90.0) } +
        listOf(doubleArrayOf(255.0, 15.0, 4.0, 0.0), doubleArrayOf(260.0, 30.0, 4.0, 0.0))

    @Test fun `a car that reaches the destination another way in the zone is not told a side`() {
        val r = NavEngine.withArrivalSide(route(), pt(395.0, -25.0))
        // East along the next aisle, 30 m off the line, until it is within 40 m of the end.
        val said = drive(r, intoNextAisle + (27..39).map { doubleArrayOf(it * 10.0, 30.0, 4.0, 90.0) })
        assertEquals("You have arrived", said.last())
        // The same car back on the route's line, moving its way, hears the side again.
        val back = drive(r, intoNextAisle + listOf(doubleArrayOf(280.0, 15.0, 4.0, 180.0)) +
            (29..40).map { doubleArrayOf(it * 10.0, 0.0, 5.0, 90.0) })
        assertEquals("Your destination is on the right", back.last())
    }

    @Test fun `one fix far off the line near the end does not take the side away`() {
        val r = NavEngine.withArrivalSide(route(), pt(395.0, -25.0))
        // A GPS jump 25 m off the line, then slow to the end, too slow for a course to say anything.
        val said = drive(r, (0..35).map { doubleArrayOf(it * 10.0, 0.0, 10.0, 90.0) } +
            listOf(doubleArrayOf(355.0, 25.0, 2.0, 90.0)) + (36..40).map { doubleArrayOf(it * 10.0, 0.0, 2.0, 90.0) })
        assertEquals("Your destination is on the right", said.last())
    }

    @Test fun `a corner just before the end, read late by the GPS course, keeps the side`() {
        // East 340 m, then north 60 m to the end; the destination is east of the last stretch.
        val poly = (0..34).map { pt(it * 10.0, 0.0) } + (1..6).map { pt(340.0, it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 340.0, 34.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Elm Street", pt(340.0, 0.0), 60.0, 6.0, road = "Elm Street"),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", poly.last(), 0.0, 0.0),
        )
        val r = NavEngine.withArrivalSide(Route(poly, listOf(RouteLeg(400.0, 40.0, null, ms)), 400.0, 40.0, null), pt(355.0, 55.0))
        assertEquals("right", r.maneuvers.last().side)
        // Round the corner with the course still 80 degrees off the new stretch, then slow to the end.
        val said = drive(r, (0..33).map { doubleArrayOf(it * 10.0, 0.0, 10.0, 90.0) } +
            listOf(doubleArrayOf(339.0, 4.0, 5.0, 45.0), doubleArrayOf(341.0, 12.0, 5.0, 80.0)) +
            (2..6).map { doubleArrayOf(340.0, it * 10.0, 2.0, 0.0) })
        assertEquals("Your destination is on the right", said.last())
    }

    @Test fun `a U-turn in the zone takes the side away`() {
        val r = NavEngine.withArrivalSide(route(), pt(395.0, -25.0))
        // East to 345 m, round to face west on the street, and park there, 57 m short of the end.
        val said = drive(r, (0..34).map { doubleArrayOf(it * 10.0, 0.0, 10.0, 90.0) } +
            listOf(doubleArrayOf(345.0, 0.0, 6.0, 90.0), doubleArrayOf(348.0, 3.0, 4.0, 30.0), doubleArrayOf(350.0, 6.0, 4.0, 0.0),
                doubleArrayOf(348.0, 9.0, 4.0, 300.0), doubleArrayOf(344.0, 9.0, 4.0, 270.0)) +
            List(14) { doubleArrayOf(343.0, 9.0, 0.0, 270.0) })
        assertEquals("You have arrived", said.last())
    }

    // East 300 m, then a bare left 60 m north up a driveway to the end, as a router gives a trip
    // to a house set back from its street.
    private fun driveway(side: String? = null, road: String? = null, upM: Double = 60.0, turnText: String = "Turn left"): Route {
        val poly = (0..30).map { pt(it * 10.0, 0.0) } + (1..(upM / 10).toInt()).map { pt(300.0, it * 10.0) }
        val arrive = if (side == null) "You have arrived" else "Your destination is on the $side"
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 300.0, 30.0),
            Maneuver(ManeuverType.TURN_LEFT, turnText, pt(300.0, 0.0), upM, 12.0, road = road),
            Maneuver(ManeuverType.ARRIVE, arrive, poly.last(), 0.0, 0.0, side = side),
        )
        return Route(poly, listOf(RouteLeg(300.0 + upM, 42.0, null, ms)), 300.0 + upM, 42.0, null)
    }

    /** Every spoken line driving [r] east then north at 8 m/s to the end. */
    private fun saidUp(r: Route, upM: Double): List<String> =
        drive(r, (0..30).map { doubleArrayOf(it * 10.0, 0.0, 8.0, 90.0) } + (1..(upM / 10).toInt()).map { doubleArrayOf(300.0, it * 10.0, 5.0, 0.0) })

    @Test fun `a trip that ends up a driveway says no side, whose pin sits right of the driveway's end`() {
        val r = NavEngine.withArrivalSide(driveway(), pt(312.0, 58.0))
        assertNull(r.maneuvers.last().side)
        val said = saidUp(r, 60.0)
        assertTrue(said.toString(), said.none { "right" in it && "destination" in it })
        assertEquals("You have arrived", said.last())
    }

    @Test fun `a router's own side on the driveway is dropped`() {
        val r = NavEngine.withArrivalSide(driveway(side = "right"), pt(312.0, 58.0))
        assertNull(r.maneuvers.last().side)
        assertTrue(r.maneuvers.last().instruction, "right" !in r.maneuvers.last().instruction)
    }

    @Test fun `a named last street, a long way in or a parking lot keeps the side`() {
        val pin = pt(312.0, 58.0)
        assertEquals("right", NavEngine.withArrivalSide(driveway(road = "Elm Street"), pin).maneuvers.last().side)
        assertEquals("right", NavEngine.withArrivalSide(driveway(upM = 200.0), pt(312.0, 198.0)).maneuvers.last().side)
        val lot = NavStringsRegistry.current().intoLot(true)
        assertEquals("right", NavEngine.withArrivalSide(driveway(turnText = lot), pin).maneuvers.last().side)
    }

    @Test fun `a side that agrees with the driveway's turn is kept`() {
        // Turn left up the driveway, the house left of its end: "Turn left. Then your destination will be on the left".
        assertEquals("left", NavEngine.withArrivalSide(driveway(), pt(288.0, 58.0)).maneuvers.last().side)
        val sided = driveway(side = "left")
        assertSame(sided, NavEngine.withArrivalSide(sided, pt(288.0, 58.0)))
    }

    @Test fun `a side inside a parking lot is kept against the last aisle turn`() {
        // East 300 m, left into the lot, 60 m north up an aisle, then a bare right 40 m east to the end.
        val poly = (0..30).map { pt(it * 10.0, 0.0) } + (1..6).map { pt(300.0, it * 10.0) } + (1..4).map { pt(300.0 + it * 10.0, 60.0) }
        val lot = NavStringsRegistry.current().intoLot(true)
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 300.0, 30.0),
            Maneuver(ManeuverType.TURN_LEFT, lot, pt(300.0, 0.0), 60.0, 12.0),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right", pt(300.0, 60.0), 40.0, 8.0),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", poly.last(), 0.0, 0.0),
        )
        val r = Route(poly, listOf(RouteLeg(400.0, 50.0, null, ms)), 400.0, 50.0, null)
        // The place stands north of the aisle's end: left of the car heading east, across from the right turn.
        assertEquals("left", NavEngine.withArrivalSide(r, pt(338.0, 75.0)).maneuvers.last().side)
    }

    // A big-box store on a Davis fixture street: east along the street 300 m, left into the lot's
    // entrance drive, and the line ends [lotM] into the lot, with an aisle turn [aisleM] long when
    // given. The store's door is across the lot.
    private fun intoLot(lotM: Double, aisleM: Double = 0.0, side: String? = null, source: RouteSource = RouteSource.OSRM): Route {
        val poly = (0..30).map { pt(it * 10.0, 0.0) } + (1..(lotM / 10.0).toInt()).map { pt(300.0, it * 10.0) } +
            (1..(aisleM / 10.0).toInt()).map { pt(300.0 + it * 10.0, lotM) }
        val total = 300.0 + lotM + aisleM
        val ms = listOfNotNull(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), 300.0, 30.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left into the parking lot", pt(300.0, 0.0), lotM, 10.0),
            if (aisleM > 0) Maneuver(ManeuverType.TURN_RIGHT, "Turn right", pt(300.0, lotM), aisleM, 10.0) else null,
            Maneuver(ManeuverType.ARRIVE, "You have arrived", poly.last(), 0.0, 0.0, side = side),
        )
        return Route(poly, listOf(RouteLeg(total, total / 10.0, null, ms)), total, total / 10.0, null, source = source)
    }

    @Test fun `a store whose door is ahead across its lot is ahead, not on a side`() {
        // North up the entrance drive 60 m; the door 90 m on and 20 m east, 13 degrees off straight.
        val r = NavEngine.withArrivalSide(intoLot(60.0), pt(320.0, 150.0))
        assertNull(r.maneuvers.last().side)
        val said = drive(r, (0..30).map { doubleArrayOf(it * 10.0, 0.0, 10.0, 90.0) } + (1..6).map { doubleArrayOf(300.0, it * 10.0, 4.0, 0.0) })
        assertTrue(said.toString(), said.any { it.endsWith("you will arrive at your destination") })
        assertTrue(said.toString(), said.none { "on the" in it })
        assertEquals("You have arrived", said.last())
    }

    @Test fun `a store ahead past an aisle turn is ahead too`() {
        // Into the lot 40 m, right along an aisle 100 m; the door 80 m on and 35 m right, 24 degrees off.
        val r = NavEngine.withArrivalSide(intoLot(40.0, 100.0), pt(480.0, 5.0))
        assertNull(r.maneuvers.last().side)
        // A side the router gave stands at 24 degrees, and goes only when the pin is clearly
        // straight on: 80 m on and 10 m right, 7 degrees.
        assertEquals("right", NavEngine.withArrivalSide(intoLot(40.0, 100.0, side = "right"), pt(480.0, 5.0)).maneuvers.last().side)
        val sided = NavEngine.withArrivalSide(intoLot(40.0, 100.0, side = "right"), pt(480.0, 30.0))
        assertNull(sided.maneuvers.last().side)
        assertEquals("Arrive at your destination", sided.maneuvers.last().instruction)
        // On Google's line the side on the arrive step was read at the end of the open router's
        // own line: at 24 degrees it goes.
        assertNull(NavEngine.withArrivalSide(intoLot(40.0, 100.0, side = "right", source = RouteSource.GOOGLE_HYBRID), pt(480.0, 5.0)).maneuvers.last().side)
    }

    @Test fun `a house past the end of the street keeps the router's side`() {
        // Due east 400 m; the house 30 m on and 12 m right, 22 degrees, and the router says right.
        assertEquals("right", NavEngine.withArrivalSide(route(side = "right").copy(source = RouteSource.OSRM), pt(430.0, -12.0)).maneuvers.last().side)
        // With no side from the router, the pin within 35 degrees ahead has none.
        assertNull(NavEngine.withArrivalSide(route(), pt(430.0, -12.0)).maneuvers.last().side)
    }

    // East 300 m, then a turn north up a stub [stubM] long to the end: a short lane to a lot. A
    // nameless stub would be a driveway, whose side against the turn is dropped anyway.
    private fun stub(stubM: Double): Route {
        val poly = (0..30).map { pt(it * 10.0, 0.0) } + listOf(pt(300.0, stubM))
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 300.0, 30.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Oak Lane", pt(300.0, 0.0), stubM, 3.0, road = "Oak Lane"),
            Maneuver(ManeuverType.ARRIVE, "You have arrived", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(300.0 + stubM, 33.0, null, ms)), 300.0 + stubM, 33.0, null)
    }

    @Test fun `a pin beside the end of a short last stub is on its side, not ahead`() {
        // A 12 m stub north: straight on is north. A pin 15 m east of the stub's end is abeam of
        // it, on the right; read along the chord over the last 25 m it looked 40 degrees ahead.
        assertEquals("right", NavEngine.withArrivalSide(stub(12.0), pt(315.0, 13.0)).maneuvers.last().side)
        // A 5 m stub puts its corner inside the last 8 m: no straight on to read, so a pin even
        // dead ahead of the stub keeps a side, as before the rule.
        assertTrue(NavEngine.withArrivalSide(stub(5.0), pt(300.0, 40.0)).maneuvers.last().side != null)
        // Up a 12 m stub with the door 40 m on: ahead.
        assertNull(NavEngine.withArrivalSide(stub(12.0), pt(305.0, 52.0)).maneuvers.last().side)
    }

    @Test fun `a shop beside the last aisle keeps its side`() {
        // The aisle ends 60 m east of the entrance drive. 20 m back from its end and 30 m north of
        // it: on the left.
        assertEquals("left", NavEngine.withArrivalSide(intoLot(40.0, 60.0), pt(340.0, 70.0)).maneuvers.last().side)
        // Ahead but 50 degrees off straight on: a side still.
        assertEquals("right", NavEngine.withArrivalSide(intoLot(40.0, 60.0), pt(380.0, 16.0)).maneuvers.last().side)
    }

    @Test fun `with the dial off a pin ahead gets the side of its offset`() {
        TuneOverride.reader = { key -> if (key == "arriveAheadDeg") 0.0 else null }
        assertEquals("right", NavEngine.withArrivalSide(intoLot(60.0), pt(320.0, 150.0)).maneuvers.last().side)
    }

    @Test fun `a route from Google's answer says Google's side over the pin's`() {
        // The pin is north of the eastbound end (left); Google says right.
        val g = route().copy(googleLegSides = listOf("right"))
        val r = NavEngine.withArrivalSide(g, pt(400.0, 30.0))
        assertEquals("right", r.maneuvers.last().side)
        assertEquals("Your destination is on the right", said(r).last())
        // Google gives no side: none is said, whatever the pin.
        assertNull(NavEngine.withArrivalSide(route(side = "left").copy(googleLegSides = listOf("")), pt(400.0, 30.0)).maneuvers.last().side)
        // A reply without the leg's end block, and other routers, read the pin.
        assertEquals("left", NavEngine.withArrivalSide(route().copy(googleLegSides = listOf(null)), pt(400.0, 30.0)).maneuvers.last().side)
        assertEquals("left", NavEngine.withArrivalSide(route(), pt(400.0, 30.0)).maneuvers.last().side)
    }

    @Test fun `with googleArriveSide off the pin decides again`() {
        TuneOverride.reader = { key -> if (key == "googleArriveSide") 0.0 else null }
        val g = route().copy(googleLegSides = listOf("right"))
        assertEquals("left", NavEngine.withArrivalSide(g, pt(400.0, 30.0)).maneuvers.last().side)
    }

    @Test fun `the last leg's side is the destination's`() {
        val g = route().copy(googleLegSides = listOf("left", "right"))
        assertEquals("right", NavEngine.withArrivalSide(g, pt(400.0, 30.0)).maneuvers.last().side)
    }
}
