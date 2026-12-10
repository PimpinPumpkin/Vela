package app.vela.ui.map

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Satellite cover past Esri's last level (issues #244, #1018). */
class SatDeepTest {
    /** The level MapLibre draws the base at, at [zoom]: a 256 px raster source is drawn at
     *  round(zoom + 1) (`coveringZoomLevel`, half away from zero), capped at the source's max. */
    private fun baseLevel(zoom: Float): Int = kotlin.math.floor(zoom + 1.5f).toInt().coerceAtMost(SatDeep.BASE_MAX)

    /** Zooms from 14 to 21 in hundredths. */
    private val zooms = (1400..2100).map { it / 100f }

    @Test fun `esri deeper than the base keeps its own level`() {
        for (lvl in 20..22) assertEquals(lvl, SatDeep.of(lvl))
    }

    @Test fun `esri ending at or below 19 asks for google from there`() {
        assertEquals(-19, SatDeep.of(19))
        assertEquals(-18, SatDeep.of(18))
        assertEquals(-17, SatDeep.of(17))
        assertEquals(-17, SatDeep.of(15)) // the probe's floor
    }

    @Test fun `google is opaque wherever the base asks for esri's missing level`() {
        for (top in 17..18) {
            val (from, to) = SatDeep.fade(SatDeep.of(top))
            assertTrue("top $top", from < to)
            for (z in zooms) if (baseLevel(z) > top) assertTrue("top $top at zoom $z", z >= to)
        }
        // The base asks for level 18 from zoom 16.5 and 19 from 17.5.
        assertEquals(18, baseLevel(16.5f))
        assertEquals(17, baseLevel(16.49f))
        assertEquals(19, baseLevel(17.5f))
        // At 19 the base stops at its own max and stretches, so the old window stays.
        assertEquals(18.6f to 19.6f, SatDeep.fade(SatDeep.of(19)))
        assertEquals(18.6f to 19.6f, SatDeep.fade(21))
    }

    @Test fun `without google esri's own last level is stretched instead`() {
        assertEquals(17, SatDeep.forStyle(-17, googleFree = true))
        assertEquals(18, SatDeep.forStyle(-18, googleFree = true))
        assertEquals(0, SatDeep.forStyle(-19, googleFree = true))
        assertEquals(21, SatDeep.forStyle(21, googleFree = true))
        assertEquals(-18, SatDeep.forStyle(-18, googleFree = false))
        // Esri's stretched level shows at once, before the base asks past it.
        for (top in 17..18) {
            val (from, to) = SatDeep.fade(top)
            assertEquals(from, to)
            for (z in zooms) if (baseLevel(z) > top) assertTrue("top $top at zoom $z", z >= from)
            // and not before the base draws that level itself
            assertEquals(top, baseLevel(from))
        }
    }

    // A made-up seam over farmland west of Davis: Esri's imagery goes to 21 west of it and stops at
    // 17 east of it, so the seam crosses the box's east side and misses its center.
    private val seamLng = -121.8430

    /** Esri's depth at the west edge of tile [x] at [level]: 21 west of the seam, 17 east of it. */
    private fun depthAt(level: Int, x: Int): Int {
        val lng = x.toDouble() / (1 shl level) * 360.0 - 180.0
        return if (lng < seamLng) 21 else 17
    }

    private class Asked { val tiles = mutableListOf<Triple<Int, Int, Int>>() }

    private fun probe(points: List<LatLng>, depth: (Int, Int) -> Int, asked: Asked = Asked()): Int = runBlocking {
        SatDeep.shallowest(points) { level, x, y ->
            synchronized(asked) { asked.tiles.add(Triple(level, x, y)) }
            depth(level, x) >= level
        }
    }

    // A view about a kilometer tall, centered west of the seam.
    private val view = doubleArrayOf(38.5450, -121.8500, 38.5550, -121.8420)

    @Test fun `the shallowest depth over the box decides, not the center's`() {
        val box = SatDeep.probeBox(view[0], view[1], view[2], view[3])
        val center = SatDeep.samples(box).first()
        assertTrue("the center is west of the seam", center.lng < seamLng)
        assertEquals("the center alone", 21, probe(listOf(center), ::depthAt))
        assertEquals(17, probe(SatDeep.samples(box), ::depthAt))
    }

    @Test fun `every point deep enough keeps esri's deeper level`() {
        val box = SatDeep.probeBox(view[0], view[1], view[2], view[3])
        assertEquals(21, probe(SatDeep.samples(box), { _, _ -> 21 }))
        assertEquals(22, probe(SatDeep.samples(box), { _, _ -> 23 }))
        assertEquals(19, probe(SatDeep.samples(box), { _, _ -> 19 }))
        assertEquals(18, probe(SatDeep.samples(box), { _, _ -> 18 }))
    }

    @Test fun `a level is asked once per tile and only where it is still in question`() {
        val box = SatDeep.probeBox(view[0], view[1], view[2], view[3])
        val asked = Asked()
        assertEquals(17, probe(SatDeep.samples(box), ::depthAt, asked))
        val at19 = asked.tiles.filter { it.first == 19 }
        assertEquals("each point's tile once", at19.distinct().size, at19.size)
        // 18 is asked only at the points east of the seam.
        val at18 = asked.tiles.filter { it.first == 18 }
        assertTrue(at18.isNotEmpty())
        assertTrue(at18.all { depthAt(18, it.second) == 17 })
        assertTrue("no deeper level once a point lacks 19", asked.tiles.none { it.first > 19 })
    }

    @Test fun `points in one tile ask it once`() {
        val asked = Asked()
        val p = LatLng(38.5449, -121.7405)
        probe(listOf(p, p, p), { _, _ -> 19 }, asked)
        assertEquals(listOf(19, 20), asked.tiles.map { it.first })
    }

    @Test fun `the answer holds while the view stays in the box and the zoom band`() {
        val box = SatDeep.probeBox(view[0], view[1], view[2], view[3])
        val band = SatDeep.band(16.2)
        assertTrue(SatDeep.serves(box, band, view[0], view[1], view[2], view[3], 16.2))
        // a pan of a third of the view
        val dLat = (view[2] - view[0]) / 3
        assertTrue(SatDeep.serves(box, band, view[0] + dLat, view[1], view[2] + dLat, view[3], 16.2))
        // a pan of a whole view
        val dLat1 = view[2] - view[0]
        assertFalse(SatDeep.serves(box, band, view[0] + dLat1, view[1], view[2] + dLat1, view[3], 16.2))
        // zooming out to three times the view leaves the box
        assertFalse(SatDeep.serves(box, band, view[0] - dLat1, view[1] - (view[3] - view[1]), view[2] + dLat1, view[3] + (view[3] - view[1]), 15.2))
        // zooming in inside the band holds, past 17 asks again
        val q = (view[2] - view[0]) / 4
        assertTrue(SatDeep.serves(box, band, view[0] + q, view[1] + q, view[2] - q, view[3] - q, 16.9))
        assertFalse(SatDeep.serves(box, band, view[0] + q, view[1] + q, view[2] - q, view[3] - q, 17.0))
    }

    @Test fun `bands are whole zoom levels from 15 to 18`() {
        assertEquals(15, SatDeep.band(15.0))
        assertEquals(15, SatDeep.band(15.99))
        assertEquals(16, SatDeep.band(16.0))
        assertEquals(17, SatDeep.band(17.4))
        assertEquals(18, SatDeep.band(18.0))
        assertEquals(18, SatDeep.band(20.5))
    }

    @Test fun `tiles match esri's grid`() {
        // Davis at level 20, as Esri's tilemap index numbers its cells.
        assertEquals(169693 to 402444, SatDeep.tile(38.5449, -121.7405, 20))
    }
}
