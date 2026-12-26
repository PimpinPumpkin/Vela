package app.vela.core.data

import app.vela.core.data.PaintedRoads.Kind
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A median fills the strip BETWEEN the two one-way halves of a divided road, never the gap where the same street resumes across a cross street. */
class PaintedRoadsMedianTest {
    private val lat = 37.7875; private val lng = -122.4000
    private val kx = 111_320.0 * Math.cos(Math.toRadians(lat)); private val ky = 110_540.0
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / ky, lng + eastM / kx)
    private fun way(vararg pts: LatLng) = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "Minna Street", "oneway" to "yes", "lanes" to "1"), pts.toList())

    @Test fun `the same street resuming across a cross street gets no median`() {
        val west = way(at(-120.0, 0.0), at(0.0, 0.0))
        val east = way(at(130.0, 0.0), at(10.0, 0.0)) // one-way the other way: headings are opposite, the ends 10 m apart along the line
        val m = PaintedRoads.build(listOf(west, east))
        assertTrue(m.none { it.kind == Kind.MEDIAN })
    }

    @Test fun `two opposite one way halves side by side still get one`() {
        val a = way(at(-100.0, 0.0), at(100.0, 0.0))
        val b = way(at(100.0, 20.0), at(-100.0, 20.0))
        val m = PaintedRoads.build(listOf(a, b))
        assertTrue(m.any { it.kind == Kind.MEDIAN })
    }

    @Test fun `on the map's own roads the median fills the gap those leave`() {
        val a = way(at(-100.0, 0.0), at(100.0, 0.0)); val b = way(at(100.0, 20.0), at(-100.0, 20.0))
        val w = PaintedRoads.build(listOf(a, b), mapRoads = true).single { it.kind == Kind.MEDIAN }.widthM
        // A residential street is drawn 11.5 m wide at 40 degrees, a little wider here.
        assertEquals(20.0 - 11.5 * Math.cos(Math.toRadians(lat)) / Math.cos(Math.toRadians(40.0)), w, 0.3)
    }

    @Test fun `no strip is laid where a lane between the halves would lie under it`() {
        val a = way(at(-100.0, 0.0), at(100.0, 0.0)); val b = way(at(100.0, 20.0), at(-100.0, 20.0))
        val between = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "Middle"), listOf(at(-100.0, 10.0), at(100.0, 10.0)))
        assertTrue(PaintedRoads.build(listOf(a, b, between)).none { it.kind == Kind.MEDIAN })
    }

    @Test fun `the traffic island inside a slip lane is not filled as pavement`() {
        fun road(name: String, vararg pts: LatLng) = PaintedRoads.Way(mapOf("highway" to "primary", "name" to name, "oneway" to "yes", "lanes" to "2"), pts.toList())
        val nb = road("North", at(0.0, -100.0), at(0.0, -25.0), at(0.0, 0.0), at(0.0, 100.0))
        val eb = road("East", at(-100.0, 0.0), at(0.0, 0.0), at(25.0, 0.0), at(100.0, 0.0))
        val slip = PaintedRoads.Way(mapOf("highway" to "primary_link", "name" to "Slip", "oneway" to "yes"), listOf(at(0.0, -25.0), at(25.0, 0.0)))
        assertTrue(PaintedRoads.build(listOf(nb, eb, slip)).none { it.kind == Kind.INTERSECTION })
    }
}
