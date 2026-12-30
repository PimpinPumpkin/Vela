package app.vela.core.data

import app.vela.core.data.SideRoads.Driver
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Two roadways of one road ([SideRoads]): made-up lanes on a Davis fixture, and Google's and the
 * open router's own answers for trips past express lanes (`side_roads/`: `G` and `O` route lines
 * as id, meters, seconds, seconds in traffic, polyline; `S` Google's steps).
 */
class SideRoadsTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)

    @After fun over() = SideRoads.driveOver()

    /** 8 km east; from 2 km to 6 km [offM] north of the main lanes, reached and left at a slant. */
    private fun lanes(offM: Double) = listOf(at(0.0, 0.0), at(2000.0, 0.0), at(2000.0 + offM * 5, offM), at(6000.0 - offM * 5, offM), at(6000.0, 0.0), at(8000.0, 0.0))
    private val straight = listOf(at(0.0, 0.0), at(8000.0, 0.0))
    private val end = at(7900.0, 0.0)

    private fun route(line: List<LatLng>, s: Double, vararg steps: LatLng) =
        Route(line, emptyList(), RouteProjection.cumulative(line).last(), s, s, stepPoints = steps.toList())

    private fun express(s: Double) = route(lanes(25.0), s, at(1990.0, 0.0), at(5990.0, 2.0), end)
    private fun main(s: Double) = route(straight, s, end)

    @Test fun `a roadway beside the road is one stretch`() {
        val s = SideRoads.beside(lanes(25.0), straight).single()
        assertTrue("$s", s.starts && s.ends)
        assertEquals(2030.0, s.fromM, 40.0)
        assertEquals(5970.0, s.toM, 40.0)
        assertEquals(25.0, s.medianM, 1.0)
    }

    @Test fun `the next street over is not a roadway of this one`() {
        // Same distance off, reached and left at corners: a block's other side.
        val block = listOf(at(0.0, 0.0), at(2000.0, 0.0), at(2000.0, 60.0), at(6000.0, 60.0), at(6000.0, 0.0), at(8000.0, 0.0))
        assertTrue(SideRoads.beside(block, straight).none { it.starts && it.ends })
        assertTrue(SideRoads.settle(listOf(route(block, 400.0, at(2000.0, 0.0), at(2000.0, 60.0), end), main(410.0)), null).google.first().stepPoints.size == 3)
    }

    @Test fun `a short lane, a far road and the way back are not roadways of it`() {
        val short = listOf(at(0.0, 0.0), at(2000.0, 0.0), at(2100.0, 20.0), at(2300.0, 20.0), at(2400.0, 0.0), at(8000.0, 0.0))
        assertTrue(SideRoads.beside(short, straight).isEmpty())
        assertTrue(SideRoads.beside(lanes(120.0), straight).none { it.starts && it.ends })
        assertTrue(SideRoads.beside(lanes(25.0).reversed(), straight).isEmpty())
    }

    @Test fun `the main lanes lead when they cost little`() {
        val e = express(400.0); val m = main(470.0)
        val s = SideRoads.settle(listOf(e, m), null)
        assertTrue(s.mainFirst)
        assertSame(m, s.google.first())
        assertEquals(2, s.google.size)
    }

    @Test fun `express lanes that save minutes still lead`() {
        val e = express(400.0); val m = main(600.0)
        assertSame(e, SideRoads.settle(listOf(e, m), null).google.first())
        // The driver has stayed out of them on this drive.
        assertSame(m, SideRoads.settle(listOf(e, m), null, Driver.MAIN).google.first())
    }

    @Test fun `a driver in the express lanes gets Google's order`() {
        val e = express(400.0); val m = main(410.0)
        assertSame(e, SideRoads.settle(listOf(e, m), null, Driver.OPTIONAL).google.first())
    }

    @Test fun `neither roadway is optional when Google says as much for both`() {
        val e = express(400.0)
        val m = main(410.0).copy(stepPoints = listOf(at(1990.0, 0.0), at(5990.0, 0.0), end))
        assertFalse(SideRoads.settle(listOf(e, m), null).mainFirst)
    }

    @Test fun `a reroute does not take the main lanes by turning round`() {
        val e = express(400.0); val m = main(410.0)
        assertSame(e, SideRoads.settle(listOf(e, m), null, may = { it !== m }).google.first())
    }

    @Test fun `past the express lanes, the open router's line stands in for the main ones`() {
        val e = express(400.0)
        assertFalse("not before the driver has shown it", SideRoads.settle(listOf(e), main(500.0)).mainFirst)
        val r = SideRoads.settle(listOf(e), main(500.0), Driver.MAIN).google.single()
        val c = RouteProjection.cumulative(straight)
        assertTrue(r.polyline.all { p -> p.distanceTo(RouteProjection.pointAt(straight, c, RouteProjection.alongMeters(straight, c, p)!!)) < SideRoads.SAME_OPEN_M + 0.5 })
        assertEquals("Google's steps into and out of the lanes are gone", listOf(end), r.stepPoints)
        assertEquals(e.durationInTrafficSeconds!!, r.durationInTrafficSeconds!!, 1.0)
    }

    private fun answer(name: String): Pair<List<Route>, Route> {
        val google = LinkedHashMap<String, Route>()
        val steps = HashMap<String, ArrayList<LatLng>>()
        var open: Route? = null
        javaClass.getResourceAsStream("/side_roads/$name.txt")!!.bufferedReader().forEachLine { l ->
            val p = l.split('|', limit = 6)
            fun route() = Route(PolylineCodec.decode(p[5]), emptyList(), p[1].toDouble(), p[2].toDouble(), p[3].toDoubleOrNull())
            when (l[0]) {
                'G' -> google[p[0].drop(1)] = route()
                'O' -> if (open == null) open = route()
                'S' -> steps.getOrPut(p[0].drop(1)) { ArrayList() } += p[1].split(',').let { LatLng(it[0].toDouble(), it[1].toDouble()) }
            }
        }
        return google.map { (k, r) -> r.copy(stepPoints = steps[k].orEmpty()) } to open!!
    }

    @Test fun `San Diego, express lanes a minute quicker, the main lanes lead`() {
        val (g, _) = answer("san-diego")
        val s = SideRoads.settle(g, null)
        assertTrue(s.note, s.mainFirst)
        assertSame(g[1], s.google.first())
    }

    @Test fun `Dallas and Miami, express lanes five minutes quicker, they lead`() {
        for (name in listOf("dallas", "miami")) {
            val (g, _) = answer(name)
            assertFalse(name, SideRoads.settle(g, null).mainFirst)
            val stayed = SideRoads.settle(g, null, Driver.MAIN)
            assertTrue(name, stayed.mainFirst)
            assertSame(name, g[1], stayed.google.first())
        }
    }

    @Test fun `New Jersey, two roadways and none optional`() {
        val (g, _) = answer("new-jersey")
        assertTrue(SideRoads.beside(g[0].polyline, g[1].polyline).any { it.starts && it.ends && it.toM - it.fromM > 25_000 })
        assertFalse(SideRoads.settle(g, null).mainFirst)
    }

    @Test fun `Houston, every Google route in the express lanes`() {
        val (g, open) = answer("houston")
        assertSame(g.first(), SideRoads.settle(g, open).google.first())
        val on = SideRoads.entered(g.first(), open).single()
        assertTrue("$on", on.toM - on.fromM > 25_000)
        val r = SideRoads.settle(g, open, Driver.MAIN).google.first()
        assertTrue(SideRoads.entered(r, open).isEmpty())
        // The rest of the line is Google's.
        val c = RouteProjection.cumulative(r.polyline)
        assertEquals(g.first().polyline.last(), r.polyline.last())
        assertTrue(kotlin.math.abs(c.last() - r.distanceMeters) < 300.0)
    }

    private fun drive(watch: SideRoads.Watch, line: List<LatLng>, northM: (Int) -> Double, acc: Double = 5.0, n: Int = 60): SideRoads.Beside? {
        for (i in 0 until n) {
            val east = 2500.0 + i * 30.0
            watch.next(line, east, at(east, northM(i)), acc)?.let { return it }
        }
        return null
    }

    @Test fun `a car that stays in the main lanes beside the route's express lanes is seen`() {
        val e = express(400.0); val m = main(600.0)
        SideRoads.remember(listOf(e), listOf(e, m), null)
        val w = SideRoads.Watch()
        val b = drive(w, e.polyline, { 2.0 })
        assertNotNull(b)
        assertTrue(b!!.pair.ownOptional)
        w.took(b)
        assertEquals(Driver.MAIN, SideRoads.driver)
    }

    @Test fun `a car in the express lanes beside the route's main lanes is seen`() {
        val e = express(400.0); val m = main(410.0)
        SideRoads.remember(listOf(m, e), listOf(e, m), null)
        val w = SideRoads.Watch()
        val b = drive(w, m.polyline, { 24.0 })
        assertNotNull(b)
        assertTrue(b!!.pair.otherOptional)
        w.took(b)
        assertEquals(Driver.OPTIONAL, SideRoads.driver)
    }

    @Test fun `a car on the route, between the two or badly placed is not moved`() {
        val e = express(400.0); val m = main(600.0)
        SideRoads.remember(listOf(e), listOf(e, m), null)
        assertNull(drive(SideRoads.Watch(), e.polyline, { 24.0 }))
        assertNull(drive(SideRoads.Watch(), e.polyline, { 11.0 }))
        assertNull(drive(SideRoads.Watch(), e.polyline, { if (it % 4 == 3) 22.0 else 0.0 }))
        assertNull(drive(SideRoads.Watch(), e.polyline, { 0.0 }, acc = 30.0))
    }

    @Test fun `the open router's line shows the main lanes when Google gives only the express ones`() {
        val e = express(400.0)
        SideRoads.remember(listOf(e), listOf(e), main(600.0))
        val b = drive(SideRoads.Watch(), e.polyline, { 1.0 })
        assertTrue(b!!.pair.ownOptional)
    }
}
