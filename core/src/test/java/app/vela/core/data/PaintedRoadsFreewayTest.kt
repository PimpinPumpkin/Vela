package app.vela.core.data

import app.vela.core.data.PaintedRoads.Color
import app.vela.core.data.PaintedRoads.Kind
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Freeway paint: casing, deck, edge lines, layer and tunnel rules of the highway look work. */
class PaintedRoadsFreewayTest {
    private val line = listOf(LatLng(38.5400, -121.7400), LatLng(38.5430, -121.7400))
    private fun build(country: String?, vararg tags: Pair<String, String>) =
        PaintedRoads.build(listOf(PaintedRoads.Way(mapOf(*tags), line)), country = country)
    private fun of(m: List<PaintedRoads.Mark>, k: Kind) = m.filter { it.kind == k }

    @Test fun `a one way motorway gets a casing, a deck and two edge lines 0_84 m inside the deck edge`() {
        val m = build("DE", "highway" to "motorway", "lanes" to "3", "oneway" to "yes")
        val deck = of(m, Kind.SURFACE).single().widthM
        assertEquals(3 * PaintedRoads.LANE_M + 0.6, deck, 1e-6)
        assertEquals(deck + PaintedRoads.FREEWAY_CASING_EXTRA_M, of(m, Kind.CASING).single().widthM, 1e-6)
        val edges = of(m, Kind.EDGE).sortedBy { it.offsetM }
        assertEquals(2, edges.size)
        assertEquals(-(deck / 2 - PaintedRoads.FREEWAY_EDGE_IN_M), edges[0].offsetM, 1e-6)
        assertEquals(deck / 2 - PaintedRoads.FREEWAY_EDGE_IN_M, edges[1].offsetM, 1e-6)
        assertTrue(edges.all { it.widthM == PaintedRoads.FREEWAY_EDGE_W_M && it.freeway })
        assertTrue(edges.all { it.color == Color.WHITE })
        assertTrue(m.filter { it.kind != Kind.CROSSWALK }.all { it.freeway })
    }

    @Test fun `the median side edge is cream in the US, Canada and Britain, white elsewhere`() {
        for (c in listOf("US", "CA")) {
            val e = of(build(c, "highway" to "motorway", "lanes" to "2", "oneway" to "yes"), Kind.EDGE)
            assertEquals(c, Color.CREAM, e.single { it.offsetM < 0 }.color)
            assertEquals(c, Color.WHITE, e.single { it.offsetM > 0 }.color)
        }
        val gb = of(build("GB", "highway" to "motorway", "lanes" to "2", "oneway" to "yes"), Kind.EDGE)
        // Britain drives on the left: the median is on the right.
        assertEquals(Color.CREAM, gb.single { it.offsetM > 0 }.color)
    }

    @Test fun `a trunk link and a one way trunk are freeway classes, a primary is not`() {
        assertTrue(of(build("US", "highway" to "trunk", "lanes" to "2", "oneway" to "yes"), Kind.EDGE).isNotEmpty())
        assertTrue(of(build("US", "highway" to "trunk_link", "lanes" to "1", "oneway" to "yes"), Kind.CASING).isNotEmpty())
        val p = build("US", "highway" to "primary", "lanes" to "2", "oneway" to "yes")
        assertTrue(of(p, Kind.EDGE).isEmpty() && of(p, Kind.CASING).isEmpty())
        assertTrue(p.none { it.freeway })
    }

    @Test fun `no paint on a tunnel or below ground, a bridge is layer one`() {
        assertTrue(build("US", "highway" to "motorway", "lanes" to "2", "oneway" to "yes", "tunnel" to "yes").isEmpty())
        assertTrue(build("US", "highway" to "primary", "lanes" to "2", "layer" to "-1").isEmpty())
        val br = build("US", "highway" to "primary", "lanes" to "4", "bridge" to "yes")
        assertTrue(br.isNotEmpty() && br.all { it.layer == 1 })
        val br2 = build("US", "highway" to "motorway", "lanes" to "2", "oneway" to "yes", "bridge" to "viaduct", "layer" to "2")
        assertTrue(br2.all { it.layer == 2 })
    }
}
