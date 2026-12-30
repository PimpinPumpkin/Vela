package app.vela.core.net

import app.vela.core.config.TuneOverride
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The lists of Vela's data files, kept between launches ([ManifestCache]). */
class ManifestCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_000_000_000L
    private var served = "one"
    private var down = false
    /** What reached the host: "full" or "304". */
    private val asked = ArrayList<String>()

    private val http = OkHttpClient.Builder().addInterceptor(ManifestCache).addInterceptor { chain ->
        if (down) throw IOException("no network")
        val same = chain.request().header("If-None-Match") == "\"$served\""
        asked += if (same) "304" else "full"
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(if (same) 304 else 200).message("").header("ETag", "\"$served\"")
            .body((if (same) "" else "{\"v\":\"$served\"}\n").toResponseBody()).build()
    }.build()

    @Before fun set() { ManifestCache.dir = tmp.root; ManifestCache.clock = { now } }
    @After fun clear() { ManifestCache.dir = null; ManifestCache.clock = System::currentTimeMillis; TuneOverride.reader = null }

    private val list = "https://github.com/x/y/releases/download/places-overlays/places-overlay-manifest.json"
    private fun get(url: String = list): String =
        http.newCall(Request.Builder().url(url).build()).execute().use { assertEquals(200, it.code); it.body!!.string() }

    @Test fun `within the hour a list is not asked for again, after it only its ETag is`() {
        assertEquals("{\"v\":\"one\"}\n", get())
        now += 59 * 60_000L
        assertEquals("{\"v\":\"one\"}\n", get())
        assertEquals(listOf("full"), asked)
        now += 2 * 60_000L
        assertEquals("{\"v\":\"one\"}\n", get())
        assertEquals(listOf("full", "304"), asked)
        now += 30 * 60_000L // the 304 confirmed it, so the hour starts there
        get()
        assertEquals(listOf("full", "304"), asked)
    }

    @Test fun `a new list replaces the kept one`() {
        get()
        served = "two"
        now += 61 * 60_000L
        assertEquals("{\"v\":\"two\"}\n", get())
        assertEquals("{\"v\":\"two\"}\n", get())
        assertEquals(listOf("full", "full"), asked)
    }

    @Test fun `an old copy does not stand in for a list that cannot be read`() {
        get()
        down = true
        assertEquals("{\"v\":\"one\"}\n", get())
        now += 61 * 60_000L
        assertThrows(IOException::class.java) { get() }
    }

    @Test fun `only the lists are kept`() {
        fun on(path: String) = ManifestCache.applies("https://github.com/x/y/releases/download/$path".toHttpUrl())
        assertTrue(on("poi-packs/poi-pack-manifest.json"))
        assertTrue(on("cells-delaware/cells-delaware.json"))
        assertFalse(on("places-overlays/places-delaware.pmtiles"))
        assertFalse(on("fuel-gb/fuel-gb.json"))
        assertFalse(ManifestCache.applies("https://raw.githubusercontent.com/x/y/main/calibration.json".toHttpUrl()))
    }

    @Test fun `the dial at 0 asks each time`() {
        TuneOverride.reader = { if (it == "manifestFreshMin") 0.0 else null }
        get(); get()
        assertEquals(listOf("full", "304"), asked)
    }
}
