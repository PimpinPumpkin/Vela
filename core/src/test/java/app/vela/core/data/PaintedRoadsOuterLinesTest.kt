package app.vela.core.data

import app.vela.core.data.PaintedRoads.Kind
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Round 3 of the lane-line accuracy work: no plain edge lines (see PaintedRoadRules.DRAW_EDGE_LINES), lane dividers unchanged. */
class PaintedRoadsOuterLinesTest {
    private val line = listOf(LatLng(38.5450, -121.7400), LatLng(38.5465, -121.7400))
    private fun of(m: List<PaintedRoads.Mark>, k: Kind) = m.filter { it.kind == k }
    private fun marks(vararg tags: Pair<String, String>) = PaintedRoads.build(listOf(PaintedRoads.Way(mapOf(*tags), line)), country = "US")

    @Test fun `no plain edge line on any ruled class`() {
        for (hw in listOf("trunk", "primary", "secondary", "tertiary", "residential")) {
            assertTrue(hw, of(marks("highway" to hw, "lanes" to "4"), Kind.EDGE).isEmpty())
        }
        assertTrue(of(marks("highway" to "secondary", "lanes" to "2", "cycleway:both" to "lane"), Kind.EDGE).isEmpty())
    }

    @Test fun `a four lane secondary keeps its dividers and center line`() {
        val m = marks("highway" to "secondary", "lanes" to "4")
        assertEquals(1, of(m, Kind.CENTER).size)
        assertEquals(2, of(m, Kind.LANE).size)
    }

    @Test fun `tagged bike lanes still get their green lane marks and no edge line`() {
        val m = marks("highway" to "secondary", "lanes" to "2", "cycleway:both" to "lane")
        assertTrue(of(m, Kind.BIKE).isNotEmpty())
        assertTrue(of(m, Kind.EDGE).isEmpty())
    }
}
