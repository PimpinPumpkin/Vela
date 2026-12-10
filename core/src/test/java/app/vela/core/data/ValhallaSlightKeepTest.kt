package app.vela.core.data

import app.vela.core.data.google.PolylineCodec
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A matched car route's slight bend that keeps the road's name (Valhalla type 16, "Bear left to
 * stay on Russell Boulevard"): a keep where another road the car may take goes on near straight
 * ahead, silent where the street only curves (ValhallaRouter.carSlight). Bicycle and foot routes
 * keep it silent. Russell Boulevard in the Davis fixture, east 200 m, then 25 degrees left.
 */
class ValhallaSlightKeepTest {
    @Before fun setUp() = NavStringsRegistry.setLocale(Locale.US)

    private val p0 = LatLng(38.5449, -121.7500)
    private val p1 = LatLng(38.5449, -121.7500 + 0.0022967)
    private val p2 = LatLng(38.5449 + 0.001139, -121.7500 + 0.0022967 + 0.003122)
    private val shape = PolylineCodec.encode(listOf(p0, p1, p2), 6)

    private fun trip(after: Int = 65, sign: Boolean = false, guide: Boolean = false) = """{"trip":{"legs":[{"shape":"$shape","maneuvers":[
        {"type":1,"street_names":["Russell Boulevard"],"begin_shape_index":0,"end_shape_index":1,"length":0.2,"time":15},
        {"type":16,"street_names":["Russell Boulevard"],"begin_shape_index":1,"end_shape_index":2,"length":0.3,"time":20,
         "bearing_before":90,"bearing_after":$after${if (sign) ""","sign":{"exit_toward_elements":[{"text":"Airport"}]}""" else if (guide) ""","sign":{"guide_toward_elements":[{"text":"Terminal 2"}]}""" else ""}},
        {"type":4,"begin_shape_index":2,"end_shape_index":2,"length":0,"time":0}]}],
        "summary":{"length":0.5,"time":35}}}"""

    /** The matched path's edges, with one other road at the bend's node heading [branch] degrees. */
    private fun edges(branch: Int?, drive: String = "both", nodes: Boolean = true): List<ValhallaRouter.Edge> {
        val node = when {
            !nodes -> ""
            branch == null -> ""","end_node":{}"""
            else -> ""","end_node":{"intersecting_edges":[{"begin_heading":$branch,"driveability":"$drive"}]}"""
        }
        val text = """{"shape":"$shape","edges":[
            {"names":["Russell Boulevard"],"length":0.2,"begin_shape_index":0,"begin_heading":90,"end_heading":90$node},
            {"names":["Russell Boulevard"],"length":0.3,"begin_shape_index":1,"begin_heading":65,"end_heading":65}]}"""
        return ValhallaRouter.parseEdges(text)!!
    }

    private fun steps(text: String, edges: List<ValhallaRouter.Edge>?, car: Boolean) =
        ValhallaRouter.parse(text, edges?.let { ValhallaRouter.NameCheck(it) }, car = car).first().maneuvers

    @Test fun `the edges carry their headings and the other roads at their end`() {
        val e = edges(95, "backward")
        assertEquals(90.0, e[0].endHeading!!, 1e-9)
        assertEquals(65.0, e[1].beginHeading!!, 1e-9)
        assertEquals(listOf(ValhallaRouter.Branch(95.0, drivable = false)), e[0].branches)
        // A reply with node data and none at this node: no other road. One with no node data: unknown.
        assertEquals(emptyList<ValhallaRouter.Branch>(), edges(null)[0].branches)
        assertNull(edges(95, nodes = false)[0].branches)
    }

    @Test fun `a car is told to keep left where another road goes on ahead`() {
        val s = steps(trip(), edges(95), car = true)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.FORK_LEFT, ManeuverType.ARRIVE), s.map { it.type })
        assertEquals("Keep left to stay on Russell Boulevard", s[1].instruction)
        // With a sign, the sign: an exit sign, or a guide sign over the road.
        assertEquals("Keep left toward Airport", steps(trip(sign = true), edges(95), car = true)[1].instruction)
        assertEquals("Keep left toward Terminal 2", steps(trip(guide = true), edges(95), car = true)[1].instruction)
        // A guide sign does not make a silent curve said.
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), steps(trip(guide = true), edges(180), car = true).map { it.type })
    }

    @Test fun `the street's own curve stays silent`() {
        // The other road leaves 90 degrees off: a side street, not a way on.
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), steps(trip(), edges(180), car = true).map { it.type })
        // Ahead, but one way toward the node: the car cannot take it.
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), steps(trip(), edges(95, "backward"), car = true).map { it.type })
        // No other road at all.
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), steps(trip(), edges(null), car = true).map { it.type })
    }

    @Test fun `with no junction data or a bend of 45 degrees or more the step is said`() {
        assertTrue(steps(trip(), null, car = true).any { it.type == ManeuverType.FORK_LEFT })
        assertTrue(steps(trip(), edges(95, nodes = false), car = true).any { it.type == ManeuverType.FORK_LEFT })
        assertTrue(steps(trip(after = 40), edges(180), car = true).any { it.type == ManeuverType.FORK_LEFT })
    }

    @Test fun `a bicycle or foot route keeps the bend silent`() {
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), steps(trip(), edges(95), car = false).map { it.type })
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), steps(trip(), null, car = false).map { it.type })
    }
}
