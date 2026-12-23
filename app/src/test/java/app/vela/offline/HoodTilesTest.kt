package app.vela.offline

import app.vela.core.tiles.PlaceTileMerge
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two sources of names a zoom early, and the requests a merged tile makes. */
class HoodTilesTest {
    private val style = """{"sources":{"openmaptiles":{"type":"vector","url":"https://tiles.openfreemap.org/planet"}},"layers":[]}"""

    @Test fun `the online basemap gets two sources fixed to one zoom each`() {
        val sources = JSONObject(HoodTiles.withSource(style)).getJSONObject("sources")
        val hood = sources.getJSONObject(HoodTiles.SOURCE)
        assertEquals("https://tiles.openfreemap.org/planet?vela_hood=1", hood.getString("url"))
        assertEquals(13 to 13, hood.getInt("minzoom") to hood.getInt("maxzoom"))
        assertEquals(10, sources.getJSONObject(HoodTiles.TOWN_SOURCE).getInt("maxzoom"))
        assertEquals("https://tiles.openfreemap.org/planet", sources.getJSONObject("openmaptiles").getString("url"))
    }

    @Test fun `a style with another basemap is left alone`() {
        val other = style.replace("tiles.openfreemap.org/planet", "tiles.example.test/x")
        assertEquals(other, HoodTiles.withSource(other))
        assertEquals("{", HoodTiles.withSource("{"))
    }

    private fun client(seen: MutableList<String>, answer: (Request) -> Pair<Int, ByteArray>) = OkHttpClient.Builder()
        .addInterceptor(HoodTiles)
        .addInterceptor(Interceptor { chain ->
            seen += chain.request().url.toString()
            val (code, body) = answer(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body.toResponseBody(null)).build()
        }).build()

    @Test fun `a marked tile is made of the four below it and asked for once`() {
        val seen = mutableListOf<String>()
        val c = client(seen) { 200 to ByteArray(0) }
        val base = "https://tiles.openfreemap.org/planet/20260101_test"
        repeat(2) {
            c.newCall(Request.Builder().url("$base/13/1319/3142.pbf?vela_hood=1").build()).execute().use { assertEquals(200, it.code) }
        }
        assertEquals(listOf("2638/6284", "2639/6284", "2638/6285", "2639/6285").map { "$base/14/$it.pbf" }, seen)
    }

    @Test fun `with no tile below it the answer is an error, and nothing is kept`() {
        val seen = mutableListOf<String>()
        val c = client(seen) { 503 to ByteArray(0) }
        val url = "https://tiles.openfreemap.org/planet/20260101_down/10/164/392.pbf?vela_town=1"
        repeat(2) { c.newCall(Request.Builder().url(url).build()).execute().use { assertEquals(502, it.code) } }
        assertEquals(8, seen.size)
    }

    @Test fun `every other request passes`() {
        val seen = mutableListOf<String>()
        val url = "https://tiles.openfreemap.org/planet/20260101_test/13/1319/3142.pbf"
        client(seen) { 200 to byteArrayOf(1) }.newCall(Request.Builder().url(url).build()).execute().use { assertEquals(1, it.body!!.bytes().size) }
        assertEquals(listOf(url), seen)
        assertTrue(PlaceTileMerge.MAX_TILE_BYTES > 0)
    }
}
