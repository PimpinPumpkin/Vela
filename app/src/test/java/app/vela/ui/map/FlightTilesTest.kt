package app.vela.ui.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FlightTilesTest {
    @Test fun `only the vector sources are asked for, one plain layer each`() {
        val style = """{"version":8,"sources":{"streets":{"type":"vector","url":"https://example.org/tiles.json"},"land":{"type":"raster","tiles":[]},
            "more":{"type":"vector","tiles":["https://example.org/{z}/{x}/{y}"]}},"layers":[{"id":"names","type":"symbol","source":"streets"}]}"""
        val out = JSONObject(FlightTiles.styleOf(style)!!)
        assertEquals(setOf("streets", "more"), out.getJSONObject("sources").keys().asSequence().toSet())
        val layers = out.getJSONArray("layers")
        assertEquals(2, layers.length())
        assertEquals(setOf("fill"), (0 until layers.length()).map { layers.getJSONObject(it).getString("type") }.toSet())
    }

    @Test fun `a style with no vector source asks for nothing`() {
        assertNull(FlightTiles.styleOf("""{"version":8,"sources":{"land":{"type":"raster","tiles":[]}},"layers":[]}"""))
        assertNull(FlightTiles.styleOf("""{"version":8,"layers":[]}"""))
    }
}
