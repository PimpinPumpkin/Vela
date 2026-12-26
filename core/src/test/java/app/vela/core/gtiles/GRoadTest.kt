package app.vela.core.gtiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GRoadTest {
    private fun of(vararg t: Int) = GRoad.of(t)

    @Test fun `a line's class comes from its type chain`() {
        assertEquals(GRoad.LOCAL, of(0, 581, 908, 909, 911, 912, 914, 970, 973))
        assertEquals("Japan's", GRoad.LOCAL_JAPAN, of(0, 581, 908, 909, 911, 912, 913, 970, 974))
        assertEquals("Japan's as anywhere", GRoad.LESSER, of(0, 581, 908, 909, 911, 917, 918, 923, 970, 974))
        assertEquals(GRoad.PRIVATE, of(0, 581, 908, 909, 911, 912, 914, 968))
        assertEquals(GRoad.LESSER, of(0, 581, 908, 909, 911, 917, 919, 923, 970, 973))
        assertEquals(GRoad.MAIN, of(0, 581, 908, 909, 911, 924, 925, 930, 970, 974))
        assertEquals(GRoad.MAJOR, of(0, 581, 908, 909, 911, 924, 931, 936, 970, 973))
        assertEquals(GRoad.HIGHWAY, of(0, 581, 908, 909, 911, 937, 941, 970, 973))
        assertEquals(GRoad.EXPRESS, of(0, 581, 908, 909, 911, 937, 941, 942, 970, 974))
        assertEquals(GRoad.FREEWAY, of(0, 581, 908, 909, 943, 945, 949, 950))
        assertEquals(GRoad.TUNNEL, of(0, 581, 908, 909, 943, 945, 970, 973))
    }

    @Test fun `what is no road for cars stays the map's own`() {
        assertEquals(null, of(0, 581, 908, 909, 957, 960, 963)) // a path
        assertEquals(null, of(0, 581, 1024, 1025)) // a railway
        assertEquals(null, of(0, 16, 557, 558, 559)) // a brook
    }

    @Test fun `the larger roads have ranks that differ further out`() {
        assertEquals(GRoad.HIGHWAY_SLIM, of(0, 581, 908, 909, 911, 937, 938, 970, 973))
        assertEquals(GRoad.HIGHWAY, of(0, 581, 908, 909, 911, 937, 939, 970, 973))
        assertEquals(GRoad.HIGHWAY_DIM, of(0, 581, 908, 909, 911, 937, 940, 970, 973))
        assertEquals(GRoad.MAJOR, of(0, 581, 908, 909, 911, 924, 931, 933, 936, 970, 973))
        assertEquals(GRoad.MAJOR_EDGED, of(0, 581, 908, 909, 911, 924, 931, 934, 936, 970, 973))
        assertEquals(GRoad.MAIN, of(0, 581, 908, 909, 911, 924, 925, 927, 930, 970, 973))
        assertEquals(GRoad.MAIN_FAINT, of(0, 581, 908, 909, 911, 924, 925, 928, 930, 970, 973))
        assertEquals(GRoad.FREEWAY, of(0, 581, 908, 909, 943, 944, 951, 970, 973))
        assertEquals("under the ground", GRoad.TUNNEL, of(0, 581, 908, 909, 943, 946, 970, 973))
        assertEquals("a ferry", null, of(0, 581, 908, 909, 911, 937, 939, 978))
    }

    /** What Google's tiles hold at each of its zooms 5 to 13 (504 tiles, Dec 25 2026) must have a width there, or it is lost when the basemap's roads go off. */
    @Test fun `no road is without a width at a zoom whose tiles hold it`() {
        for (r in GRoad.entries) { assertEquals(9, r.farFill.size); assertEquals(9, r.farEdge.size) }
        for (r in listOf(GRoad.FREEWAY, GRoad.HIGHWAY, GRoad.HIGHWAY_DIM, GRoad.EXPRESS, GRoad.TUNNEL)) assertTrue("$r", r.farFill.all { it > 0 })
        assertTrue(GRoad.HIGHWAY_SLIM.farFill.drop(1).all { it > 0 })
        for (r in listOf(GRoad.MAJOR, GRoad.MAJOR_EDGED)) assertTrue("$r", r.farFill.drop(3).all { it > 0 })
        for (r in listOf(GRoad.MAIN, GRoad.MAIN_FAINT)) assertTrue("$r", r.farFill.drop(5).all { it > 0 })
        for (r in listOf(GRoad.LESSER, GRoad.PRIVATE)) assertTrue("$r", r.farFill.drop(7).all { it > 0 })
        for (r in GRoad.entries) for (i in 1..8) assertTrue("$r narrower at ${5 + i}", r.farFill[i] >= r.farFill[i - 1])
    }

    @Test fun `each class has a width at every zoom and never gets narrower`() {
        for (i in 0..3) assertTrue(GRoad.entries.all { it.fill[i] > 0 && it.edge[i] >= 0 })
        for (r in GRoad.entries) for (i in 1..3) assertTrue("$r", r.fill[i] >= r.fill[i - 1])
    }

    @Test fun `a tile's roads go up by class, cut at its border`() {
        val tile = TileWriter(15, 5302, 12577, extent = 4096).full(0, 543)
            .line(0, 581, 908, 909, 911, 912, 914, 970, 973, paths = listOf(intArrayOf(-100, 50, 4200, 50)))
        val pack = checkNotNull(GAreaJson.pack(tile.tile()))
        assertTrue("R_LOCAL" in pack.kinds)
        val cut = GRoad.clip(intArrayOf(-100, 50, 300, 50), 256).single()
        assertEquals(0, cut[0]); assertEquals(256, cut[cut.size - 2])
    }

    @Test fun `close tiles carry no road lines`() {
        val tile = TileWriter(17, 21208, 50309, extent = 4096).full(0, 543).line(0, 581, 908, 909, 911, 912, 914, 970, 973, paths = listOf(intArrayOf(0, 50, 300, 50)))
        assertTrue(checkNotNull(GAreaJson.pack(tile.tile())).kinds.none { it.startsWith(GRoad.PREFIX) })
    }
}
