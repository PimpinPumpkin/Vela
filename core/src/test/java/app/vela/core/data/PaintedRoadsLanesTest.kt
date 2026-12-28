package app.vela.core.data

import app.vela.core.data.PaintedRoads.Kind
import app.vela.core.model.LatLng
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lane geometry and arrows of the browse-map rules that the older paint tests do not pin. */
class PaintedRoadsLanesTest {
    private val line = listOf(LatLng(37.7749, -122.4194), LatLng(37.7759, -122.4194))
    private fun marks(country: String?, vararg tags: Pair<String, String>) =
        PaintedRoads.build(listOf(PaintedRoads.Way(mapOf(*tags), line)), country = country)

    @Test fun `lanes are laid at least 3_3 m apart centered on the road, with or without a country`() {
        for (c in listOf(null, "US", "GB")) {
            val m = marks(c, "highway" to "primary", "lanes" to "6")
            val offs = m.filter { it.kind == Kind.LANE || it.kind == Kind.CENTER }.map { it.offsetM }.sorted()
            assertEquals(c, listOf(-6.6, -3.3, 0.0, 3.3, 6.6), offs.map { Math.round(it * 10) / 10.0 })
        }
    }

    @Test fun `a lane block never leaves a narrow road`() {
        val m = marks("US", "highway" to "tertiary", "width" to "6", "lanes" to "4")
        for (o in m.filter { it.kind == Kind.LANE || it.kind == Kind.CENTER }.map { it.offsetM }) assertTrue("$o", Math.abs(o) < 3.0)
    }

    @Test fun `an untagged residential street with a bike lane is marked, one without is not`() {
        assertEquals(1, marks("US", "highway" to "residential", "cycleway:right" to "lane").count { it.kind == Kind.CENTER })
        assertEquals(0, marks("US", "highway" to "residential", "cycleway:right" to "shared_lane").count { it.kind == Kind.CENTER })
    }

    @Test fun `left-hand traffic puts the center line after the lanes of the left direction`() {
        val tags = arrayOf("highway" to "secondary", "lanes" to "3", "lanes:forward" to "1", "lanes:backward" to "2")
        assertEquals(1.65, marks("US", *tags).single { it.kind == Kind.CENTER }.offsetM, 1e-6)
        assertEquals(-1.65, marks("GB", *tags).single { it.kind == Kind.CENTER }.offsetM, 1e-6)
    }

    @Test fun `a crossing mapped short of the road edge is drawn out to it, and a street with no lines still has its surface`() {
        val road = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "Side"), listOf(LatLng(37.7740, -122.4194), LatLng(37.7760, -122.4194)))
        val mid = LatLng(37.7750, -122.4194)
        val east = mid.destinationPoint(2.0, 90.0); val west = mid.destinationPoint(9.0, 270.0)
        val walk = PaintedRoads.Way(mapOf("highway" to "footway", "footway" to "crossing", "crossing" to "zebra"), listOf(east, west))
        val m = PaintedRoads.build(listOf(road, walk))
        val cw = m.single { it.kind == Kind.CROSSWALK }
        val drawn = m.single { it.kind == Kind.SURFACE }.widthM
        assertEquals("the walk spans the drawn road", drawn, cw.points.first().distanceTo(cw.points.last()), 0.8)
    }

    @Test fun `the browse layer draws only plain left and right arrows`() {
        assertTrue(PaintedRoadRules.browseArrow("arrow-left"))
        assertTrue(PaintedRoadRules.browseArrow("arrow-right"))
        for (i in listOf("arrow-through", "arrow-through-right", "arrow-left-through", "arrow-uturn-left")) assertFalse(i, PaintedRoadRules.browseArrow(i))
    }
}
