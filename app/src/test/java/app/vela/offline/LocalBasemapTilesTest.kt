package app.vela.offline

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** The car's file tiles (SPEC 7.5): every request to the template is answered on the phone. */
class LocalBasemapTilesTest {
    private val client = OkHttpClient.Builder().addInterceptor(LocalBasemapTiles).build()

    private fun get(template: String, z: Int, x: Int, y: Int): Pair<Int, String> {
        val url = template.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
        client.newCall(Request.Builder().url(url).build()).execute().use { r -> return r.code to (r.body?.string() ?: "") }
    }

    @Test fun `the preferred file answers its tiles, the world file the rest, and nothing else goes out`() {
        val region = archive(14, 12, 655, 1583, "region tile")
        val world = archive(6, 3, 1, 3, "world tile")
        LocalBasemapTiles.refresh(mapOf("region-a" to region, "world" to world), "world", 14)
        val tiles = LocalBasemapTiles.fileTiles("region-a")
        assertTrue(tiles.startsWith("https://vela-basemap.invalid/"))
        assertEquals(200 to "region tile", get(tiles, 12, 655, 1583))
        assertEquals(200 to "world tile", get(tiles, 3, 1, 3))
        assertEquals(204, get(tiles, 12, 656, 1583).first)
        assertEquals(204, get(tiles, 15, 1, 1).first)
    }

    @Test fun `the cached map holds until each of the car's maps lets go`() {
        val main = Any()
        val cluster = Any()
        try {
            LocalBasemapTiles.holdCacheOnly(main, true)
            LocalBasemapTiles.holdCacheOnly(main, true)
            LocalBasemapTiles.holdCacheOnly(cluster, true)
            LocalBasemapTiles.holdCacheOnly(cluster, false)
            assertTrue(LocalBasemapTiles.cacheOnly)
            LocalBasemapTiles.holdCacheOnly(main, false)
            assertFalse(LocalBasemapTiles.cacheOnly)
        } finally {
            LocalBasemapTiles.holdCacheOnly(main, false)
            LocalBasemapTiles.holdCacheOnly(cluster, false)
        }
    }

    @Test fun `for the car's cached map the hook settles what the cache could not, with no network`() {
        LocalBasemapTiles.refresh(emptyMap(), "world", 14)
        val tile = "https://tiles.openfreemap.org/planet/20260101_001001_pt/15/5000/12000.pbf"
        LocalBasemapTiles.holdCacheOnly("car", true)
        try {
            // A tile the cache lacks: empty, and stored as unusable.
            client.newCall(Request.Builder().url(tile).build()).execute().use { r ->
                assertEquals(204, r.code)
                assertEquals("must-revalidate", r.header("Cache-Control"))
            }
            // The tile index asked again after its cached copy expired: that copy stands.
            client.newCall(Request.Builder().url("https://tiles.openfreemap.org/planet").build()).execute().use { r ->
                assertEquals(304, r.code)
            }
        } finally {
            LocalBasemapTiles.holdCacheOnly("car", false)
        }
    }

    @Test fun `a template names no region`() {
        val region = archive(14, 12, 1, 1, "x")
        LocalBasemapTiles.refresh(mapOf("some-region" to region), "world", 14)
        assertTrue("some-region" !in LocalBasemapTiles.fileTiles("some-region"))
    }

    /** A v3 archive holding one uncompressed tile. */
    private fun archive(maxZoom: Int, z: Int, x: Int, y: Int, body: String): File {
        val data = body.toByteArray()
        val dir = ByteArrayOutputStream()
        fun varint(v: Long) {
            var n = v
            while (true) {
                val b = (n and 0x7F).toInt()
                n = n ushr 7
                if (n == 0L) { dir.write(b); return }
                dir.write(b or 0x80)
            }
        }
        varint(1)
        varint(PmtilesReader.tileId(z, x, y))
        varint(1)
        varint(data.size.toLong())
        varint(1) // offset 0, stored as offset + 1
        val dirBytes = dir.toByteArray()
        val head = ByteArray(127)
        "PMTiles".toByteArray().copyInto(head)
        head[7] = 3
        fun le64(at: Int, v: Long) { for (i in 0 until 8) head[at + i] = ((v shr (8 * i)) and 0xFF).toByte() }
        le64(8, 127L)
        le64(16, dirBytes.size.toLong())
        le64(40, 127L + dirBytes.size)
        le64(56, 127L + dirBytes.size)
        head[97] = 1
        head[98] = 1
        head[100] = 0
        head[101] = maxZoom.toByte()
        val f = File.createTempFile("vela", ".pmtiles")
        f.deleteOnExit()
        f.outputStream().use { it.write(head); it.write(dirBytes); it.write(data) }
        return f
    }
}
