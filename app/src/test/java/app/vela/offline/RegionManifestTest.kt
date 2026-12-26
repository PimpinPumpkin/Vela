package app.vela.offline

import android.content.ContextWrapper
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * A region download tells a manifest it could not read from one with nothing for the region
 * (SPEC 7.2, Region downloads). Read as an empty list, an unreachable places or basemap manifest
 * let a download announce the region ready with neither file on the phone.
 */
class RegionManifestTest {
    private val json = """
        {"regions":[
          {"id":"delaware","name":"Delaware","url":"https://x/basemap-delaware.pmtiles","sizeMb":20.6,
           "bbox":[38.45,-75.79,39.84,-74.98],"rev":20261127},
          {"id":"kentucky","name":"Kentucky","url":"https://x/basemap-kentucky.pmtiles","sizeMb":131.3,
           "bbox":[36.49,-89.58,39.15,-81.96],"rev":20261127,
           "delta":{"fromRev":20261120,"url":"https://x/kentucky.vpatch","sizeMb":4.1}}
        ]}
    """.trimIndent()

    /** A client whose answers come from [answer]: a body, an HTTP code, or null for a dropped connection. */
    private fun client(calls: AtomicInteger, answer: (Int) -> Any?): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            val n = calls.incrementAndGet()
            when (val a = answer(n)) {
                null -> throw IOException("connection dropped")
                is Int -> Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(a).message("HTTP $a").body("".toResponseBody("text/plain".toMediaType())).build()
                else -> Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(a.toString().toResponseBody("application/json".toMediaType())).build()
            }
        })
        .build()

    @Test
    fun `manifest rows carry the box, rev and delta`() {
        val rows = PmtilesRegionStore.parseManifest(json)
        assertEquals(listOf("delaware", "kentucky"), rows.map { it.id })
        assertEquals(39.84, rows[0].n, 1e-9)
        assertNull(rows[0].delta)
        assertEquals(20261120, rows[1].delta?.fromRev)
    }

    @Test
    fun `an unreadable manifest is null for a download, after a second try`() = runBlocking {
        val calls = AtomicInteger()
        val store = BasemapTileStore(ContextWrapper(null), client(calls) { null })
        assertNull(store.manifestOrNull("https://x/basemap-manifest.json"))
        assertEquals(2, calls.get())
        assertTrue(store.manifest("https://x/basemap-manifest.json").isEmpty())
    }

    @Test
    fun `an HTTP error is null for a download`() = runBlocking {
        val store = PlacesTileStore(ContextWrapper(null), client(AtomicInteger()) { 404 })
        assertNull(store.manifestOrNull("https://x/places-overlay-manifest.json"))
    }

    @Test
    fun `a dropped first try is read on the second`() = runBlocking {
        val calls = AtomicInteger()
        val store = BasemapTileStore(ContextWrapper(null), client(calls) { n -> if (n == 1) null else json })
        assertEquals(2, store.manifestOrNull("https://x/basemap-manifest.json")?.size)
    }

    @Test
    fun `a download reads past a remembered miss, and the map's lookups then see the rows`() = runBlocking {
        var up = false
        val calls = AtomicInteger()
        val store = BasemapTileStore(ContextWrapper(null), client(calls) { if (up) json else null })
        assertTrue(store.manifest("https://x/m.json").isEmpty()) // the miss is remembered
        up = true
        assertTrue(store.manifest("https://x/m.json").isEmpty()) // still inside the miss memo
        val rows = store.manifestOrNull("https://x/m.json")
        assertNotNull(rows)
        assertEquals(2, rows!!.size)
        assertEquals(2, store.manifest("https://x/m.json").size) // the download's read is kept
    }

    @Test
    fun `the pack catalog tells unreadable from empty`() = runBlocking {
        val down = PoiPackStore(ContextWrapper(null), client(AtomicInteger()) { null })
        assertNull(down.manifestOrNull("https://x/poi-pack-manifest.json"))
        assertTrue(down.manifest("https://x/poi-pack-manifest.json").isEmpty())
        val empty = PoiPackStore(ContextWrapper(null), client(AtomicInteger()) { """{"regions":[]}""" })
        assertEquals(emptyList<RoutingRegion>(), empty.manifestOrNull("https://x/poi-pack-manifest.json"))
    }
}
