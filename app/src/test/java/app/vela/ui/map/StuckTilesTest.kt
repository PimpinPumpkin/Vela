package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.tile.TileOperation

class StuckTilesTest {
    private val none = emptySet<String>()

    @Test fun `only a tile that was begun and never ended counts, from its last beginning`() {
        val o = StuckTiles.Open()
        for (k in listOf("a/14", "b/14", "c/14")) o.step(TileOperation.StartParse, "map", k, 0)
        o.step(TileOperation.EndParse, "map", "a/14", 100)
        o.step(TileOperation.Cancelled, "map", "b/14", 100)
        o.step(TileOperation.StartParse, "map", "c/14", 2_000)
        o.step(TileOperation.StartParse, "pins", "a/14", 0)
        o.step(TileOperation.EndParse, "pins", "a/14", 50)
        assertEquals(none, o.longer(3_000, 4_000, 14))
        assertEquals(setOf("map"), o.longer(3_000, 5_000, 14))
        o.step(TileOperation.EndParse, "map", "d/14", 4_900)
        assertEquals("others of the same source are still being done", none, o.longer(3_000, 5_000, 14))
        o.clear("map")
        assertEquals(none, o.longer(3_000, 9_000, 14))
    }

    @Test fun `a tile that still waits for letters is not a stuck one`() {
        val o = StuckTiles.Open()
        o.step(TileOperation.StartParse, "map", "a/14", 0)
        o.letters("Regular0", true, 10)
        assertEquals("asked for, not come", none, o.longer(4_000, 20_000, 14))
        o.letters("Regular0", false, 20_000)
        assertEquals("just come", none, o.longer(4_000, 22_000, 14))
        assertEquals(setOf("map"), o.longer(4_000, 24_000, 14))
    }

    @Test fun `only tiles of the zoom on screen count`() {
        val o = StuckTiles.Open()
        o.step(TileOperation.StartParse, "map", "13/2288/2989/0/9", 0) // a stand-in from further out, dropped without a word
        assertEquals(none, o.longer(1_000, 5_000, 13))
        assertFalse(o.waiting(13))
        o.step(TileOperation.StartParse, "map", "13/2288/2989/0/13", 0)
        assertEquals(setOf("map"), o.longer(1_000, 5_000, 13))
        assertTrue(o.waiting(13))
        assertFalse("given up on", o.waiting(13) { it == "map" })
    }

    @Test fun `the style's text asks for no road badge of its own`() {
        val json = """{"layers":[{"id":"road_shield_us","layout":{"icon-image":"us-highway_2","text-field":"x"}},{"id":"poi","layout":{"icon-image":"bus"}}]}"""
        val layers = org.json.JSONObject(RoadShields.bare(json)).getJSONArray("layers")
        assertFalse(layers.getJSONObject(0).getJSONObject("layout").has("icon-image"))
        assertEquals("bus", layers.getJSONObject(1).getJSONObject("layout").getString("icon-image"))
        assertEquals("not JSON: left as it is", "nonsense", RoadShields.bare("nonsense"))
    }
}
