package app.vela.core.roadsurface

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pavement's width, sidewalk and which ways have one, from the tags alone. */
class PavementWidthsTest {
    private fun width(vararg t: Pair<String, String>) = PavementWidths.widthM(mapOf(*t))

    @Test fun `width is a constant by class and 2_25 m a lane, else the median of the class`() {
        assertEquals(5.25 + 2 * 2.25, width("highway" to "residential", "lanes" to "2"), 1e-9)
        assertEquals(6.25 + 4 * 2.25, width("highway" to "primary", "lanes" to "4"), 1e-9)
        assertEquals(4.0 + 2 * 2.25, width("highway" to "primary", "lanes" to "2", "oneway" to "yes"), 1e-9)
        assertEquals(7.0 + 3 * 2.25, width("highway" to "tertiary", "oneway" to "yes", "turn:lanes" to "left|through|right"), 1e-9)
        assertEquals(16.75, width("highway" to "secondary"), 1e-9)
        assertEquals(10.0, width("highway" to "residential"), 1e-9)
        assertEquals("never under 5 m", 5.0, width("highway" to "unclassified", "oneway" to "yes"), 1e-9)
        assertEquals(5.0, width("highway" to "service"), 1e-9)
    }

    @Test fun `a width tag counts up to 1_15 times that, and not when no street is so wide or narrow`() {
        assertEquals(6.0, width("highway" to "residential", "width" to "6"), 1e-9)
        assertEquals(1.15 * 10.0, width("highway" to "residential", "width" to "16"), 1e-9)
        assertEquals(3.6576, width("highway" to "residential", "width" to "12 ft"), 1e-3)
        assertEquals(10.0, width("highway" to "residential", "width" to "1"), 1e-9)
    }

    @Test fun `sidewalks`() {
        fun has(vararg t: Pair<String, String>) = PavementWidths.hasSidewalk(mapOf(*t))
        assertTrue(has("highway" to "residential"))
        assertFalse(has("highway" to "motorway"))
        assertFalse(has("highway" to "service"))
        assertFalse(has("highway" to "residential", "sidewalk" to "no"))
        assertFalse(has("highway" to "residential", "sidewalk:left" to "no", "sidewalk:right" to "none"))
        assertTrue(has("highway" to "residential", "sidewalk:left" to "no", "sidewalk:right" to "yes"))
    }

    @Test fun `streets on the ground have pavement`() {
        fun drawn(vararg t: Pair<String, String>) = PavementWidths.drawn(mapOf(*t))
        assertTrue(drawn("highway" to "primary_link")); assertTrue(drawn("highway" to "primary", "tunnel" to "no"))
        assertTrue(drawn("highway" to "service")); assertTrue(drawn("highway" to "service", "service" to "alley"))
        assertFalse(drawn("highway" to "service", "service" to "parking_aisle")); assertFalse(drawn("highway" to "service", "service" to "driveway"))
        assertFalse(drawn("highway" to "footway")); assertFalse(drawn("highway" to "primary", "tunnel" to "yes"))
        assertFalse(drawn("highway" to "primary", "bridge" to "yes")); assertFalse(drawn("highway" to "primary", "layer" to "1"))
        assertTrue(PavementWidths.isFreeway(mapOf("highway" to "trunk_link"))); assertFalse(PavementWidths.isFreeway(mapOf("highway" to "primary")))
    }
}
