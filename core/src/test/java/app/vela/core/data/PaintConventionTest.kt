package app.vela.core.data

import app.vela.core.data.PaintedRoads.CrossStyle
import app.vela.core.data.PaintedRoads.Kind
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The country conventions and tag rules of the street paint: stop lines, unmarked ways, center lines, crossing style. */
class PaintConventionTest {
    private val south = LatLng(38.5450, -121.7400)
    private val junction = LatLng(38.5460, -121.7400)
    private fun cross() = PaintedRoads.Way(mapOf("highway" to "residential", "name" to "Cross"),
        listOf(LatLng(38.5460, -121.7410), junction, LatLng(38.5460, -121.7390)))
    private fun main(vararg tags: Pair<String, String>) =
        PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Main", "lanes" to "2") + tags, listOf(south, junction))
    private fun stops(country: String?, node: Map<String, String>, drive: Boolean = false) =
        PaintedRoads.build(listOf(main(), cross()), listOf(PaintedRoads.Node(node, junction)), mainlineArrows = drive, country = country).filter { it.kind == Kind.STOP }
    private fun kinds(w: PaintedRoads.Way, country: String?, k: Kind) = PaintedRoads.build(listOf(w), emptyList(), country = country).filter { it.kind == k }

    // a. stop lines
    @Test fun `a signal draws a stop line only in a country that paints one at signals`() {
        val sig = mapOf("highway" to "traffic_signals")
        for (c in listOf("JP", "AU", "DE", "PL", "IE", "US", "CA")) assertTrue("$c", stops(c, sig).isNotEmpty())
        for (c in listOf("FR", "ES", "SE", "IT", "TW", "IN", "KR", "NZ", "MX", "ZA", "GB", "NL", "XX")) assertTrue("$c", stops(c, sig).isEmpty())
        assertTrue("no country, no stop line", stops(null, sig).isEmpty())
    }

    @Test fun `a stop sign draws a stop line where stop signs carry one`() {
        val sign = mapOf("highway" to "stop")
        assertTrue(stops("DE", sign).isNotEmpty())
        assertTrue(stops("FR", sign).isNotEmpty())
        assertTrue(stops("TW", sign).isEmpty())
        assertTrue(stops(null, sign).isEmpty())
    }

    @Test fun `a tagged stop line draws anywhere and the 2D drive keeps its own stop lines`() {
        assertTrue(stops(null, mapOf("road_marking" to "solid_stop_line")).isNotEmpty())
        assertTrue(stops("TW", mapOf("road_marking" to "stop_line")).isNotEmpty())
        assertTrue(stops(null, mapOf("highway" to "traffic_signals"), drive = true).isNotEmpty())
    }

    // b. unmarked ways
    @Test fun `plazas, pavers, covered and unmarked ways carry no lane, center or bike paint`() {
        val base = arrayOf("highway" to "tertiary", "name" to "Main", "lanes" to "4", "cycleway" to "lane")
        fun paint(vararg extra: Pair<String, String>): Int {
            val w = PaintedRoads.Way(mapOf(*base, *extra), listOf(south, junction))
            return PaintedRoads.build(listOf(w), emptyList(), country = "FR").count { it.kind == Kind.LANE || it.kind == Kind.CENTER || it.kind == Kind.BIKE }
        }
        assertTrue(paint() > 0)
        assertEquals(0, paint("surface" to "sett"))
        assertEquals(0, paint("surface" to "gravel"))
        assertEquals(0, paint("covered" to "yes"))
        assertEquals(0, paint("area" to "yes"))
        assertEquals(0, paint("junction" to "circular"))
        assertEquals(0, paint("lane_markings" to "no"))
        assertTrue("asphalt keeps its paint", paint("surface" to "asphalt") > 0)
        // A primary boulevard tagged sett keeps its paint (the aerial study found real center lines on those).
        val prim = PaintedRoads.Way(mapOf("highway" to "primary", "name" to "Bd", "lanes" to "4", "surface" to "sett"), listOf(south, junction))
        assertTrue(PaintedRoads.build(listOf(prim), emptyList(), country = "FR").any { it.kind == Kind.CENTER })
    }

    // c. center lines
    @Test fun `outside the US a center line needs a tag or a class of secondary or above`() {
        fun center(c: String?, hw: String, vararg t: Pair<String, String>) =
            kinds(PaintedRoads.Way(mapOf("highway" to hw, "name" to "Main", "lanes" to "2") + t, listOf(south, junction)), c, Kind.CENTER).isNotEmpty()
        assertFalse(center("DE", "residential"))
        assertFalse(center("DE", "tertiary"))
        assertTrue(center("DE", "secondary"))
        assertTrue(center("DE", "residential", "lane_markings" to "yes"))
        assertTrue(center("GB", "residential", "centre_line" to "yes"))
        assertTrue("US keeps the measured rule", center("US", "tertiary"))
        assertTrue("US counted residential", center("US", "residential"))
        assertTrue("no country keeps the measured rule", center(null, "tertiary"))
    }

    // d. crossing style
    @Test fun `crossing style follows the markings tag, then the country default`() {
        fun st(country: String?, vararg t: Pair<String, String>) = PaintConvention.crossingStyle(mapOf(*t), country)
        assertEquals(CrossStyle.ZEBRA, st("GB", "crossing:markings" to "zebra"))
        assertEquals(CrossStyle.LINES, st("DE", "crossing:markings" to "lines"))
        assertEquals(CrossStyle.LINES, st("GB", "crossing:markings" to "dots"))
        assertEquals(CrossStyle.DASHES, st("NL", "crossing:markings" to "dashes"))
        assertEquals(CrossStyle.ZEBRA, st("US", "crossing:markings" to "ladder"))
        assertEquals("yes says painted, not how", CrossStyle.LINES, st("NZ", "crossing:markings" to "yes", "crossing" to "traffic_signals"))
        assertEquals(CrossStyle.ZEBRA, st("NZ", "crossing:markings" to "yes", "crossing" to "uncontrolled"))
        assertEquals(CrossStyle.LINES, st("GB", "crossing" to "traffic_signals"))
        assertEquals(CrossStyle.LINES, st("AU", "crossing" to "traffic_signals"))
        assertEquals(CrossStyle.LINES, st("NZ", "crossing" to "traffic_signals"))
        assertEquals(CrossStyle.DASHES, st("NL", "crossing" to "traffic_signals"))
        assertEquals(CrossStyle.ZEBRA, st("FR", "crossing" to "traffic_signals"))
        assertEquals(CrossStyle.ZEBRA, st("GB", "crossing" to "zebra"))
        assertEquals(CrossStyle.ZEBRA, st("GB", "crossing" to "marked"))
        assertEquals(CrossStyle.ZEBRA, st(null, "crossing" to "traffic_signals"))
        assertEquals(CrossStyle.LINES, st("GB", "crossing:markings" to "surface", "crossing" to "traffic_signals"))
        assertTrue(PaintConvention.crossingPainted(mapOf("crossing:markings" to "lines")))
        assertFalse(PaintConvention.crossingPainted(mapOf("crossing:markings" to "no", "crossing" to "marked")))
        assertFalse(PaintConvention.crossingPainted(mapOf("crossing" to "unmarked")))
    }

    @Test fun `a crossing way carries its style and lines and dashes draw their own shapes`() {
        val a = LatLng(38.5455, -121.7401); val b = LatLng(38.5455, -121.7399)
        val road = PaintedRoads.Way(mapOf("highway" to "secondary", "name" to "Main", "lanes" to "2"), listOf(south, junction))
        val xw = PaintedRoads.Way(mapOf("highway" to "footway", "footway" to "crossing", "crossing" to "traffic_signals"), listOf(a, b))
        val gb = PaintedRoads.build(listOf(road, xw), country = "GB").filter { it.kind == Kind.CROSSWALK }
        assertEquals(CrossStyle.LINES, gb.single().style)
        assertEquals(CrossStyle.ZEBRA, PaintedRoads.build(listOf(road, xw), country = "FR").single { it.kind == Kind.CROSSWALK }.style)
        val walk = listOf(LatLng(38.5455, -121.74010), LatLng(38.5455, -121.73990))
        assertEquals(2, PaintedRoads.zebraBars(walk, fit = true, style = CrossStyle.LINES).size)
        val dashes = PaintedRoads.zebraBars(walk, fit = true, style = CrossStyle.DASHES)
        assertTrue(dashes.size >= 6 && dashes.size % 2 == 0)
        assertTrue(PaintedRoads.zebraBars(walk, fit = true).size >= 8)
    }
}
