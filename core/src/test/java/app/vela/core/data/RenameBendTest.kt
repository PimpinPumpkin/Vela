package app.vela.core.data

import app.vela.core.config.TuneOverride
import app.vela.core.data.google.PolylineCodec
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A matched car route's bend onto a road of another name (ValhallaRouter.carRenameBend): Google
 * says "Continue onto Anderson Road" at a slight bend with nothing going on ahead, and writes "Russell
 * Boulevard turns left and becomes Anderson Road" where the road only bends, with no turn said.
 * East 200 m in the Davis fixture, then a bend of [after] degrees of heading.
 */
class RenameBendTest {
    @Before fun setUp() = NavStringsRegistry.setLocale(Locale.US)
    @After fun tearDown() { TuneOverride.reader = null }

    private val p0 = LatLng(38.5449, -121.7500)
    private val p1 = LatLng(38.5449, -121.7500 + 0.0022967)

    private fun shape(after: Int): String {
        val h = Math.toRadians(after.toDouble())
        val p2 = LatLng(p1.lat + 300.0 * Math.cos(h) / 111_320.0, p1.lng + 300.0 * Math.sin(h) / (111_320.0 * Math.cos(Math.toRadians(p1.lat))))
        return PolylineCodec.encode(listOf(p0, p1, p2), 6)
    }

    private fun trip(type: Int, after: Int) = """{"trip":{"legs":[{"shape":"${shape(after)}","maneuvers":[
        {"type":1,"street_names":["Russell Boulevard"],"begin_shape_index":0,"end_shape_index":1,"length":0.2,"time":15},
        {"type":$type,"street_names":["Anderson Road"],"begin_shape_index":1,"end_shape_index":2,"length":0.3,"time":20,
         "bearing_before":90,"bearing_after":$after},
        {"type":4,"begin_shape_index":2,"end_shape_index":2,"length":0,"time":0}]}],
        "summary":{"length":0.5,"time":35}}}"""

    /** The matched path's edges, with one other road at the bend's node heading [branch] degrees,
     *  none ([branch] null), or no node data at all ([nodes] false). */
    private fun edges(after: Int, branch: Int?, nodes: Boolean = true, drive: String = "both"): List<ValhallaRouter.Edge> {
        val node = when {
            !nodes -> ""
            branch == null -> ""","end_node":{}"""
            else -> ""","end_node":{"intersecting_edges":[{"begin_heading":$branch,"driveability":"$drive"}]}"""
        }
        val text = """{"shape":"${shape(after)}","edges":[
            {"names":["Russell Boulevard"],"length":0.2,"begin_shape_index":0,"begin_heading":90,"end_heading":90$node},
            {"names":["Anderson Road"],"length":0.3,"begin_shape_index":1,"begin_heading":$after,"end_heading":$after}]}"""
        return ValhallaRouter.parseEdges(text)!!
    }

    private fun steps(type: Int, after: Int, edges: List<ValhallaRouter.Edge>?) =
        ValhallaRouter.parse(trip(type, after), edges?.let { ValhallaRouter.NameCheck(it) }, car = true).first().maneuvers

    @Test fun `a slight bend onto another name with nothing going on ahead is a rename`() {
        // A side street 90 degrees off, as at a T where the road bends on.
        val s = steps(16, 65, edges(65, 180))
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), s.map { it.type })
        assertEquals("Anderson Road", s[0].renames.single().road)
    }

    @Test fun `a slight bend is said where a road goes on ahead or the node cannot be read`() {
        assertEquals(ManeuverType.SLIGHT_LEFT, steps(16, 65, edges(65, 95))[1].type)
        assertEquals("Turn slight left onto Anderson Road", steps(16, 65, edges(65, 95))[1].instruction)
        assertEquals(ManeuverType.SLIGHT_LEFT, steps(16, 65, edges(65, 180, nodes = false))[1].type)
        assertEquals(ManeuverType.SLIGHT_LEFT, steps(16, 65, null)[1].type)
        // A bend of 45 degrees or more is not slight.
        assertEquals(ManeuverType.SLIGHT_LEFT, steps(16, 40, edges(40, 180))[1].type)
    }

    @Test fun `a turn where the road only bends is a rename`() {
        // 90 degrees left, no other road at the node.
        val s = steps(15, 0, edges(0, null))
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), s.map { it.type })
        assertEquals("Anderson Road", s[0].renames.single().road)
    }

    @Test fun `a turn where another road meets the path stays a turn`() {
        // Russell Boulevard goes on east past the corner.
        assertEquals(ManeuverType.TURN_LEFT, steps(15, 0, edges(0, 90))[1].type)
        assertEquals("Turn left onto Anderson Road", steps(15, 0, edges(0, 90))[1].instruction)
        // A one-way street toward the corner is still a street there.
        assertEquals(ManeuverType.TURN_LEFT, steps(15, 0, edges(0, 90, drive = "backward"))[1].type)
        // No node data: unknown, so the turn stays.
        assertEquals(ManeuverType.TURN_LEFT, steps(15, 0, edges(0, null, nodes = false))[1].type)
    }

    @Test fun `a road meeting the path a few meters before the corner keeps the turn`() {
        // A side street 10 m before the corner, where the name changes.
        val pj = LatLng(p0.lat, p1.lng - 10.0 / (111_320.0 * Math.cos(Math.toRadians(p1.lat))))
        val p2 = LatLng(p1.lat + 300.0 / 111_320.0, p1.lng)
        val shape = PolylineCodec.encode(listOf(p0, pj, p1, p2), 6)
        val trip = """{"trip":{"legs":[{"shape":"$shape","maneuvers":[
            {"type":1,"street_names":["Russell Boulevard"],"begin_shape_index":0,"end_shape_index":2,"length":0.2,"time":15},
            {"type":15,"street_names":["Anderson Road"],"begin_shape_index":2,"end_shape_index":3,"length":0.3,"time":20,"bearing_before":90,"bearing_after":0},
            {"type":4,"begin_shape_index":3,"end_shape_index":3,"length":0,"time":0}]}],"summary":{"length":0.5,"time":35}}}"""
        val edges = ValhallaRouter.parseEdges("""{"shape":"$shape","edges":[
            {"names":["Russell Boulevard"],"length":0.19,"begin_shape_index":0,"begin_heading":90,"end_heading":90,"end_node":{"intersecting_edges":[{"begin_heading":180,"driveability":"both"}]}},
            {"names":["Russell Boulevard"],"length":0.01,"begin_shape_index":1,"begin_heading":90,"end_heading":90,"end_node":{}},
            {"names":["Anderson Road"],"length":0.3,"begin_shape_index":2,"begin_heading":0,"end_heading":0}]}""")!!
        val s = ValhallaRouter.parse(trip, ValhallaRouter.NameCheck(edges), car = true).first().maneuvers
        assertEquals(ManeuverType.TURN_LEFT, s[1].type)
    }

    @Test fun `a ramp's unnamed end bending onto a street keeps its turn`() {
        val unnamed = trip(15, 0).replace(""""type":1,"street_names":["Russell Boulevard"],""", """"type":1,""")
        val s = ValhallaRouter.parse(unnamed, ValhallaRouter.NameCheck(edges(0, null)), car = true).first().maneuvers
        assertEquals(ManeuverType.TURN_LEFT, s[1].type)
    }

    @Test fun `a footpath at the bend does not make it a junction`() {
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), steps(15, 0, edges(0, 90, drive = "none")).map { it.type })
    }

    @Test fun `the dials put the turns back`() {
        TuneOverride.reader = { key -> if (key == "renameCurveOnly" || key == "renameSlightQuiet") 0.0 else null }
        assertEquals(ManeuverType.TURN_LEFT, steps(15, 0, edges(0, null))[1].type)
        assertEquals(ManeuverType.SLIGHT_LEFT, steps(16, 65, edges(65, 180))[1].type)
    }
}
