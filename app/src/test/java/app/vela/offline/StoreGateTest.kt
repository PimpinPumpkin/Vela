package app.vela.offline

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.tile.TileOperation

/** The order of a start: streets, then everything else that writes to the map's store. */
class StoreGateTest {
    private val fonts = "https://pimpinpumpkin.github.io/Vela/fonts"
    private fun streets(url: String) = StoreGate.forStreets(url.toHttpUrl(), fonts)

    @Test fun `only what the streets need goes at once`() {
        assertTrue(streets("https://tiles.openfreemap.org/planet"))
        assertTrue(streets("https://tiles.openfreemap.org/planet/20261220_080001_pt/14/2651/6287.pbf"))
        assertTrue(streets("$fonts/Noto%20Sans%20Regular/0-255.pbf"))
        assertTrue("the car's file tiles", streets("https://vela-basemap.invalid/1a/2b/14/2651/6287.pbf"))
        assertFalse(streets("https://tiles.openfreemap.org/natural_earth/ne2sr/5/5/12.png"))
        assertFalse(streets("https://github.com/x/y/releases/download/building-overlays/california.pmtiles?rev=662"))
    }

    @Test fun `the streets stand when every tile asked for is read`() {
        val t = StoreGate.Tiles()
        assertFalse(t.step(TileOperation.RequestedFromCache, "a", "openmaptiles"))
        assertFalse(t.step(TileOperation.RequestedFromCache, "b", "openmaptiles"))
        assertFalse(t.step(TileOperation.EndParse, "p", "vela-places-src"))
        assertFalse(t.step(TileOperation.EndParse, "a", "openmaptiles"))
        assertTrue(t.step(TileOperation.EndParse, "b", "openmaptiles"))
    }

    @Test fun `tiles that all failed are no streets`() {
        val t = StoreGate.Tiles()
        t.step(TileOperation.RequestedFromNetwork, "a", "openmaptiles")
        assertFalse(t.step(TileOperation.Error, "a", "openmaptiles"))
    }
}
