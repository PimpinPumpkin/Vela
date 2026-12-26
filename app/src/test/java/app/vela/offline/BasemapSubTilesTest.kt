package app.vela.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which styles ask for tiles below zoom 14. */
class BasemapSubTilesTest {
    private fun source(json: String) = org.json.JSONObject(json).getJSONObject("sources").getJSONObject("openmaptiles")

    @Test fun `a tile index is marked and an inline source raised`() {
        val live = """{"sources":{"openmaptiles":{"type":"vector","url":"https://tiles.openfreemap.org/planet"}}}"""
        assertEquals("https://tiles.openfreemap.org/planet?vela_sub=17", source(BasemapSubTiles.raised(live, 17)).getString("url"))
        assertTrue(BasemapSubTiles.TILEJSON.matches("https://tiles.openfreemap.org/planet?vela_sub=17"))
        val bundled = """{"sources":{"openmaptiles":{"type":"vector","tiles":["https://tiles.openfreemap.org/planet/20261220_080001_pt/{z}/{x}/{y}.pbf"],"maxzoom":14}}}"""
        assertEquals(17, source(BasemapSubTiles.raised(bundled, 17)).getInt("maxzoom"))
    }

    @Test fun `a downloaded archive or another style is left alone`() {
        val archive = """{"sources":{"openmaptiles":{"type":"vector","url":"pmtiles://file:///x.pmtiles"}}}"""
        assertEquals(archive, BasemapSubTiles.raised(archive, 17))
        assertEquals("not JSON", BasemapSubTiles.raised("not JSON", 17))
    }
}
