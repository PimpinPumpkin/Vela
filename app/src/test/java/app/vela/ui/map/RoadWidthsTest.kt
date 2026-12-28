package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The road classes keep their order at every zoom, and minor streets stay well under the main roads
 *  ([RoadWidths]). Two-way widths at `roadWidthScale` 1, edges on and off. */
class RoadWidthsTest {
    private val zooms = (25..40).map { it / 2.0 } // z12.5 .. z20
    private fun m(cls: String) = RoadWidths.WIDTH_M.getValue(cls)
    private fun fill(cls: String, z: Double) = RoadWidths.fill(cls, z, m(cls))
    private fun casing(cls: String, z: Double, edges: Boolean) = RoadWidths.casing(cls, z, m(cls), edges)

    @Test fun `classes keep their order wherever both are drawn`() {
        val order = listOf("service_track", "minor", "secondary_tertiary", "trunk_primary", "motorway")
        for (edges in listOf(true, false)) for (z in zooms) {
            for ((lo, hi) in order.zipWithNext()) {
                if (fill(lo, z) <= 0.0 || fill(hi, z) <= 0.0) continue
                // Trunk and motorway share a base curve; service can meet minor at its cap.
                val strict = lo == "minor" || lo == "secondary_tertiary"
                for ((what, a, b) in listOf(
                    Triple("fill", fill(lo, z), fill(hi, z)),
                    Triple("casing", casing(lo, z, edges), casing(hi, z, edges)),
                )) {
                    val ok = if (strict) a < b else a <= b
                    assertTrue("$what $lo $a vs $hi $b at z$z edges=$edges", ok)
                }
            }
        }
    }

    @Test fun `minor streets stay about three quarters of a secondary road, as Google's do`() {
        // Google at z16, z17 and z18: a residential street 14, 27 and 53 px, a tertiary street 17, 33
        // and 65, a secondary road 21, 42 and 82 (0.70 to 0.74 of their mean).
        // From z16, where both are drawn at their real width. Under it the class order holds.
        for (edges in listOf(true, false)) for (z in zooms.filter { it >= 16.0 }) {
            val ratio = casing("minor", z, edges) / casing("secondary_tertiary", z, edges)
            assertTrue("minor/secondary casing $ratio at z$z edges=$edges", ratio <= 0.76)
        }
        for ((z, google) in listOf(16.0 to 14.0, 17.0 to 27.0, 18.0 to 53.0)) {
            assertEquals("minor casing at z$z", google, casing("minor", z, true), google * 0.1)
        }
        for ((z, google) in listOf(16.0 to 19.0, 17.0 to 37.5, 18.0 to 73.5)) {
            assertEquals("secondary casing at z$z", google, casing("secondary_tertiary", z, true), google * 0.1)
        }
        // At z15 streets are still lines, as on Google (5 px, and 4 to 7 for a secondary road).
        assertEquals(5.0, casing("minor", 15.0, true), 1.0)
        assertEquals(6.0, casing("secondary_tertiary", 15.0, true), 1.5)
    }

    @Test fun `widths never shrink as the map zooms in`() {
        val all = (10..40).map { it / 2.0 }
        for (cls in RoadWidths.BASE.keys) for (edges in listOf(true, false)) {
            for ((z0, z1) in all.zipWithNext()) {
                assertTrue("$cls fill z$z0 -> z$z1", fill(cls, z1) >= fill(cls, z0) - 1e-9)
                assertTrue("$cls casing z$z0 -> z$z1 edges=$edges", casing(cls, z1, edges) >= casing(cls, z0, edges) - 1e-9)
            }
        }
    }

    @Test fun `scale 0 leaves the base curves`() {
        for (cls in RoadWidths.BASE.keys) for (z in zooms) {
            assertEquals(RoadWidths.expInterp(RoadWidths.BASE.getValue(cls).first, z), RoadWidths.fill(cls, z, 0.0), 1e-9)
        }
    }

    /** Up close the pavement and its 2 m of sidewalk a side cover the map's own road line. */
    @Test fun `the road line under the pavement does not show beside it`() {
        val narrowest = mapOf( // two-way, one-way
            "minor" to listOf(mapOf("highway" to "unclassified"), mapOf("highway" to "unclassified", "oneway" to "yes")),
            "secondary_tertiary" to listOf(mapOf("highway" to "tertiary"), mapOf("highway" to "tertiary", "oneway" to "yes")),
            "trunk_primary" to listOf(mapOf("highway" to "primary", "lanes" to "2"), mapOf("highway" to "primary", "lanes" to "2", "oneway" to "yes")),
        )
        for ((cls, ways) in narrowest) for ((i, tags) in ways.withIndex()) {
            val map = (if (i == 1) RoadWidths.ONEWAY_WIDTH_M[cls] else null) ?: m(cls)
            assertTrue("$cls $tags", RoadWidths.underPavement(cls, i == 1, map, 17.0) <= app.vela.core.roadsurface.PavementWidths.widthM(tags) + 4.0)
            assertEquals("the map's own width where there is no pavement yet", map, RoadWidths.underPavement(cls, i == 1, map, 16.5), 1e-9)
        }
        assertEquals(m("motorway"), RoadWidths.underPavement("motorway", false, m("motorway"), 18.0), 0.0)
    }

    /** Seen flat, a drive's streets are wider than the browse map's, in the same order; freeways, ramps and service roads are the same. */
    @Test fun `a drive's streets are wider and keep their order`() {
        for (oneway in listOf(false, true)) {
            for (cls in RoadWidths.BASE.keys) {
                val browse = RoadWidths.meters(cls, oneway, drive = false); val drive = RoadWidths.meters(cls, oneway, drive = true)
                if (cls in RoadWidths.DRIVE_WIDTH_M) assertTrue("$cls $oneway", drive in browse * 1.05..browse * 1.55) else assertEquals(cls, browse, drive, 0.0)
            }
            assertTrue(RoadWidths.meters("secondary_tertiary", oneway, true) < RoadWidths.meters("trunk_primary", oneway, true))
        }
        assertEquals(RoadWidths.WIDTH_M.getValue("minor"), RoadWidths.meters("minor", true, false), 0.0) // a one-way local street is a whole street
    }

    /** Outside the US, flat-drive street widths scale by country while browse widths, freeways, ramps and service roads stay unchanged. */
    @Test fun `flat-drive widths scale by country`() {
        assertEquals(1.0, RoadWidths.driveCountryScale(null), 0.0)
        assertEquals(1.0, RoadWidths.driveCountryScale("XX"), 0.0)
        assertEquals(1.0, RoadWidths.driveCountryScale("US"), 0.0)
        for (cc in listOf("AU", "CA", "DE", "FR", "GB", "NL")) assertEquals(cc, 0.67, RoadWidths.driveCountryScale(cc), 0.0)
        for (cc in listOf("IT", "ES", "JP")) assertEquals(cc, 0.47, RoadWidths.driveCountryScale(cc), 0.0)
        for (cc in listOf("US", "DE", "JP")) {
            val k = RoadWidths.driveCountryScale(cc)
            assertEquals(20.0 * k, RoadWidths.meters("secondary_tertiary", false, drive = true, country = cc), 1e-9)
            assertEquals(RoadWidths.meters("secondary_tertiary", false, drive = false), RoadWidths.meters("secondary_tertiary", false, drive = false, country = cc), 0.0)
            assertEquals(RoadWidths.meters("motorway", false, drive = false), RoadWidths.meters("motorway", false, drive = true, country = cc), 0.0)
            assertTrue(RoadWidths.meters("minor", false, true, cc) < RoadWidths.meters("secondary_tertiary", false, true, cc))
            assertTrue(RoadWidths.meters("secondary_tertiary", false, true, cc) < RoadWidths.meters("trunk_primary", false, true, cc))
        }
    }
}
