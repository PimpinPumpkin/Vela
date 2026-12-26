package app.vela.offline

import app.vela.car.CarStyle
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineStyleJsonTest {
    private val style = """
        {"version":8,"glyphs":"https://fonts.example/{fontstack}/{range}.pbf","sprite":"https://sprites.example/ofm",
         "sources":{
          "ne2_shaded":{"type":"raster","tiles":["https://t.example/ne2/{z}/{x}/{y}.png"],"maxzoom":6},
          "openmaptiles":{"type":"vector","url":"https://t.example/planet","attribution":"OSM"}},
         "layers":[
          {"id":"background","type":"background"},
          {"id":"natural_earth","type":"raster","source":"ne2_shaded"},
          {"id":"park","type":"fill","source":"openmaptiles","source-layer":"landuse"},
          {"id":"road_minor","type":"line","source":"openmaptiles","source-layer":"transportation"},
          {"id":"building","type":"fill","source":"openmaptiles","source-layer":"building"},
          {"id":"label_city","type":"symbol","source":"openmaptiles","source-layer":"place",
           "layout":{"text-field":"{name}","text-font":["Roboto Regular"],"icon-image":"dot"}}
         ]}
    """.trimIndent()

    private val glyphs = "file:///files/glyphs/{fontstack}/{range}.pbf"
    private val sprite = "file:///files/sprites/ofm"

    private fun layers(json: String) = JSONObject(json).getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    @Test fun `the phone mount moves every basemap layer to the local source and reads fonts and sprite from disk`() {
        val m = OfflineStyleJson.mount(style, glyphs, sprite)
        val o = JSONObject(m.json)
        assertFalse(o.getJSONObject("sources").has("openmaptiles"))
        assertTrue(o.getJSONObject("sources").has("ne2_shaded"))
        assertEquals(setOf("park", "road_minor", "building", "label_city"), m.layerIds)
        assertTrue(layers(m.json).filter { it.optString("id") in m.layerIds }.all { it.getString("source") == OfflineStyleJson.LOCAL_SRC })
        assertEquals("Noto Sans Regular", layers(m.json).last().getJSONObject("layout").getJSONArray("text-font").getString(0))
        assertEquals(glyphs, o.getString("glyphs"))
        assertEquals(sprite, o.getString("sprite"))
    }

    @Test fun `the streamed map held offline keeps its sources and reads fonts and sprite from disk`() {
        val out = OfflineStyleJson.filesFonts(style, glyphs, sprite)
        val o = JSONObject(out)
        val sources = o.getJSONObject("sources")
        assertEquals("https://t.example/planet", sources.getJSONObject("openmaptiles").getString("url"))
        assertTrue(sources.has("ne2_shaded"))
        assertFalse(sources.has(OfflineStyleJson.LOCAL_SRC))
        assertEquals(JSONObject(style).getJSONArray("layers").length(), layers(out).size)
        assertTrue(layers(out).filter { it.has("source") && it.getString("type") != "raster" }.all { it.getString("source") == "openmaptiles" })
        assertEquals("Noto Sans Regular", layers(out).last().getJSONObject("layout").getJSONArray("text-font").getString(0))
        assertEquals(glyphs, o.getString("glyphs"))
        assertEquals(sprite, o.getString("sprite"))
    }

    @Test fun `without the pack on disk the phone keeps the remote glyphs`() {
        val o = JSONObject(OfflineStyleJson.mount(style, null, null).json)
        assertEquals("https://fonts.example/{fontstack}/{range}.pbf", o.getString("glyphs"))
        assertEquals("https://sprites.example/ofm", o.getString("sprite"))
    }

    @Test fun `the car keeps openmaptiles as a tile template and drops every source that needs the network`() {
        val car = CarStyle.inject(style, "https://traffic.example/{z}/{x}/{y}.png")
        val out = OfflineStyleJson.fromFiles(car, "https://vela-basemap.invalid/a/b/{z}/{x}/{y}.pbf", 14, glyphs, sprite)!!
        val o = JSONObject(out)
        val sources = o.getJSONObject("sources")
        assertEquals(listOf("openmaptiles"), sources.keys().asSequence().toList())
        val src = sources.getJSONObject("openmaptiles")
        assertEquals("https://vela-basemap.invalid/a/b/{z}/{x}/{y}.pbf", src.getJSONArray("tiles").getString(0))
        assertEquals(14, src.getInt("maxzoom"))
        assertFalse(src.has("url"))
        assertEquals("OSM", src.getString("attribution"))
        val ids = layers(out).map { it.getString("id") }
        assertFalse("natural_earth" in ids)
        assertFalse(CarStyle.TRAFFIC_LAYER in ids)
        assertTrue("background" in ids)
        assertTrue("vela-trails" in ids) // the car's twins stay
        assertEquals("{name}", layers(out).last().getJSONObject("layout").getString("text-field"))
        assertEquals("Noto Sans Regular", layers(out).last().getJSONObject("layout").getJSONArray("text-font").getString(0))
        assertEquals(glyphs, o.getString("glyphs"))
        assertEquals(sprite, o.getString("sprite"))
    }

    @Test fun `without the pack or the sprite copy the car drops the labels and the sprite`() {
        val out = OfflineStyleJson.fromFiles(style, "https://vela-basemap.invalid/a/b/{z}/{x}/{y}.pbf", 13, null, null)!!
        val o = JSONObject(out)
        val label = layers(out).last().getJSONObject("layout")
        assertFalse(label.has("text-field"))
        assertEquals("dot", label.getString("icon-image"))
        assertFalse(o.has("sprite"))
    }

    @Test fun `the car's cached map keeps the streamed source and drops every source that needs the network`() {
        val car = CarStyle.inject(style, "https://traffic.example/{z}/{x}/{y}.png")
        val out = OfflineStyleJson.cachedStreets(car, glyphs, sprite)!!
        val o = JSONObject(out)
        val sources = o.getJSONObject("sources")
        assertEquals(listOf("openmaptiles"), sources.keys().asSequence().toList())
        val src = sources.getJSONObject("openmaptiles")
        assertEquals("https://t.example/planet", src.getString("url")) // the cache's own addresses
        assertFalse(src.has("tiles"))
        val ids = layers(out).map { it.getString("id") }
        assertFalse("natural_earth" in ids)
        assertFalse(CarStyle.TRAFFIC_LAYER in ids)
        assertTrue("background" in ids)
        assertTrue("vela-trails" in ids)
        assertEquals("Noto Sans Regular", layers(out).last().getJSONObject("layout").getJSONArray("text-font").getString(0))
        assertEquals(glyphs, o.getString("glyphs"))
        assertEquals(sprite, o.getString("sprite"))
    }

    @Test fun `the car's cached map without the pack or the sprite copy drops the labels and the sprite`() {
        val out = OfflineStyleJson.cachedStreets(style, null, null)!!
        assertFalse(layers(out).last().getJSONObject("layout").has("text-field"))
        assertFalse(JSONObject(out).has("sprite"))
        val raster = """{"version":8,"sources":{"sat":{"type":"raster","tiles":["https://s/{z}/{x}/{y}.jpg"]}},"layers":[]}"""
        assertNull(OfflineStyleJson.cachedStreets(raster, glyphs, sprite))
        assertNull(OfflineStyleJson.cachedStreets("not json", glyphs, sprite))
    }

    @Test fun `a style without the basemap source cannot be drawn from the files`() {
        val raster = """{"version":8,"sources":{"sat":{"type":"raster","tiles":["https://s/{z}/{x}/{y}.jpg"]}},"layers":[{"id":"sat","type":"raster","source":"sat"}]}"""
        assertNull(OfflineStyleJson.fromFiles(raster, "x", 14, glyphs, sprite))
        assertNull(OfflineStyleJson.fromFiles("not json", "x", 14, glyphs, sprite))
    }
}
