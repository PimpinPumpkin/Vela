package app.vela.core.data

import app.vela.core.data.PaintedRoads.Color
import app.vela.core.data.PaintedRoads.Kind
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lane-line rules of [PaintedRoadRules]. */
class PaintedRoadRulesTest {
    private val line = listOf(LatLng(38.545, -121.740), LatLng(38.546, -121.740))
    private fun marks(country: String? = null, vararg tags: Pair<String, String>) =
        PaintedRoads.build(listOf(PaintedRoads.Way(mapOf(*tags), line)), country = country)
    private fun of(m: List<PaintedRoads.Mark>, k: Kind) = m.filter { it.kind == k }

    @Test fun `L2 yellow in the Americas, white elsewhere and when unknown`() {
        for (c in listOf("US", "CA", "MX", "BR", "us")) assertEquals(c, Color.YELLOW, PaintedRoadRules.centerColor(c))
        for (c in listOf("DE", "GB", "JP", "AU", "")) assertEquals(c, Color.WHITE, PaintedRoadRules.centerColor(c))
        assertEquals(Color.WHITE, PaintedRoadRules.centerColor(null))
    }

    @Test fun `L3 the center line is one solid mark and carries its color`() {
        val us = of(marks("US", "highway" to "secondary", "lanes" to "2"), Kind.CENTER)
        assertEquals(1, us.size)
        assertEquals(Color.YELLOW, us.single().color)
        assertEquals(Color.WHITE, of(marks(null, "highway" to "secondary", "lanes" to "2"), Kind.CENTER).single().color)
        // A tagged two-way left-turn lane is still one line, never a pair.
        assertEquals(1, of(marks("US", "highway" to "primary", "lanes" to "5", "lanes:both_ways" to "1"), Kind.CENTER).size)
    }

    @Test fun `L1 a residential street gets a center line only when its lanes are tagged`() {
        assertTrue(of(marks("US", "highway" to "residential"), Kind.CENTER).isEmpty())
        assertTrue(of(marks("US", "highway" to "unclassified"), Kind.CENTER).isEmpty())
        assertEquals(1, of(marks("US", "highway" to "residential", "lanes" to "2"), Kind.CENTER).size)
        assertEquals(1, of(marks("US", "highway" to "residential", "width" to "7.5"), Kind.CENTER).size)
        assertEquals(1, of(marks("US", "highway" to "tertiary"), Kind.CENTER).size)
        assertTrue(of(marks("US", "highway" to "tertiary", "oneway" to "yes", "lanes" to "2"), Kind.CENTER).isEmpty())
    }

    @Test fun `L4 lanes fill the width between the edge lines, 2_9 to 3_7 m apart`() {
        val m = marks("US", "highway" to "primary", "lanes" to "4")
        val center = of(m, Kind.CENTER).single().offsetM
        val dividers = of(m, Kind.LANE).map { it.offsetM }.sorted()
        assertEquals(2, dividers.size)
        for (d in dividers) assertTrue("lane width ${Math.abs(d - center)}", Math.abs(d - center) in 2.9..PaintedRoadRules.LANE_MAX_W + 0.01)
        assertEquals(0.94, PaintedRoadRules.DASH_M, 0.0); assertEquals(1.39, PaintedRoadRules.GAP_M, 0.0)
    }

    @Test fun `L5 retired no plain edge lines on a wide secondary road or a narrow residential`() {
        // Edge lines are off (PaintedRoadRules.DRAW_EDGE_LINES): there is one on about 12% of length and no tag predicts it.
        assertTrue(of(marks("US", "highway" to "secondary", "lanes" to "2"), Kind.EDGE).isEmpty())
        assertTrue(of(marks("US", "highway" to "residential", "lanes" to "2"), Kind.EDGE).isEmpty())
    }

    @Test fun `A2 arrows only where turn lanes is tagged, and only in left and right lanes`() {
        val south = LatLng(38.5450, -121.7400); val junction = LatLng(38.5460, -121.7400)
        val cross = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "Cross"),
            listOf(LatLng(38.5460, -121.7410), junction, LatLng(38.5460, -121.7390)))
        fun arrows(vararg tags: Pair<String, String>) = PaintedRoads.build(listOf(
            PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Main", "oneway" to "yes", *tags), listOf(south, junction)), cross), country = "US")
            .filter { it.kind == Kind.ARROW }
        assertTrue(arrows("lanes" to "3").isEmpty())
        assertEquals(listOf("arrow-left", "arrow-right"), arrows("turn:lanes" to "left|through|right").map { it.icon })
    }

    @Test fun `S3 lines stop 0_3 m past the crosswalk band, 8 m from the junction where there is none`() {
        val south = LatLng(38.5450, -121.7400); val junction = LatLng(38.5460, -121.7400)
        val main = PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Main", "lanes" to "2"), listOf(south, junction))
        val cross = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "Cross"),
            listOf(LatLng(38.5460, -121.7410), junction, LatLng(38.5460, -121.7390)))
        fun endM(vararg extra: PaintedRoads.Way): Double {
            val c = PaintedRoads.build(listOf(main, cross) + extra, country = "US").filter { it.kind == Kind.CENTER }
            return c.maxOf { m -> m.points.maxOf { it.lat } }.let { (junction.lat - it) * 110_540.0 }
        }
        assertEquals(8.0, endM(), 0.05)
        // A zebra crossing 12 m before the junction: its outer edge is half the band depth beyond its middle.
        val y = junction.lat - 12.0 / 110_540.0
        val walk = PaintedRoads.Way(mapOf("highway" to "footway", "footway" to "crossing", "crossing" to "zebra"),
            listOf(LatLng(y, -121.74008), LatLng(y, -121.73992)))
        // The walk is cut to the drawn road (10.99 m modeled + 0.6 m surface line), so the band is that deep: PaintedRoads.bandDepth.
        assertEquals(12.0 + PaintedRoads.bandDepth(10.99 + 0.6) / 2 + PaintedRoadRules.STOP_PAST_BAND_M, endM(walk), 0.3)
    }

    @Test fun `the 2D drive keeps its own lane dividers`() {
        val m = PaintedRoads.build(listOf(PaintedRoads.Way(mapOf("highway" to "primary", "lanes" to "4"), line)), mainlineArrows = true)
        assertEquals(listOf(-PaintedRoads.LANE_M, PaintedRoads.LANE_M), of(m, Kind.LANE).map { it.offsetM }.sorted())
        assertTrue(of(m, Kind.EDGE).isEmpty())
    }

    @Test fun `at a wide junction the lines still reach the crosswalk`() {
        val south = LatLng(38.5450, -121.7400); val junction = LatLng(38.5460, -121.7400)
        val main = PaintedRoads.Way(mapOf("highway" to "tertiary", "name" to "Main", "lanes" to "2"), listOf(south, junction))
        // Eight lanes read as 29.5 m, which alone would end Main's lines 16.8 m out, past the crosswalk mapped 12 m out.
        val wide = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Wide", "lanes" to "8"),
            listOf(LatLng(38.5460, -121.7410), junction, LatLng(38.5460, -121.7390)))
        val y = junction.lat - 12.0 / 110_540.0
        val walk = PaintedRoads.Way(mapOf("highway" to "footway", "footway" to "crossing", "crossing" to "zebra"), listOf(LatLng(y, -121.74008), LatLng(y, -121.73992)))
        val end = PaintedRoads.build(listOf(main, wide, walk), country = "US").filter { m -> m.kind == Kind.CENTER && m.points.all { it.lat < y } }
            .maxOf { m -> m.points.maxOf { it.lat } }.let { (junction.lat - it) * 110_540.0 }
        assertEquals(12.0 + PaintedRoads.bandDepth(11.14 + 0.6) / 2 + PaintedRoadRules.STOP_PAST_BAND_M, end, 0.3)
    }
}
