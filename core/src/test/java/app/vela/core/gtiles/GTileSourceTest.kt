package app.vela.core.gtiles

import app.vela.core.config.Calibration
import app.vela.core.data.LowDataMode
import app.vela.core.data.NoGoogle
import app.vela.core.net.GoogleUsage
import app.vela.core.net.NoSession
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [GTileSource] and [GTileStore] with a fake network: what is asked, what is kept, and when asking stops. */
class GTileSourceTest {
    private val a = TileWriter(16, 10604, 25154).full(0, 543)
    private val b = TileWriter(16, 10605, 25154).full(0, 543)
    private val ka = GTileKey(16, 10604, 25154); private val kb = GTileKey(16, 10605, 25154)
    private var clock = 1_000_000_000_000L
    private val asked = ArrayList<Request>()
    private var answer: (Request) -> Pair<Int, ByteArray> = { 200 to TileWriter.reply(listOf(a, b)) }
    private var cal = Calibration.DEFAULT
    private val dir = kotlin.io.path.createTempDirectory("gtiles").toFile()
    private val http = OkHttpClient.Builder().addInterceptor { c ->
        asked += c.request()
        val (code, body) = answer(c.request())
        Response.Builder().request(c.request()).protocol(Protocol.HTTP_2).code(code).message("").body(body.toResponseBody()).build()
    }.build()
    private fun source() = GTileSource(http, dir, { cal }, { clock })
    private val hour = GTileGate.HOUR

    @Before @After fun reset() { NoGoogle.enabled = false; LowDataMode.enabled = false; GTileRequest.onLearned = null; if (asked.isNotEmpty()) dir.deleteRecursively() }

    @Test fun `one request brings what is missing, and a kept tile is not asked for again`() {
        val s = source()
        assertTrue(s.fetch(listOf(ka, kb, ka), "en", "us"))
        assertEquals(1, asked.size)
        assertArrayEquals(a.payload(), s.tile("en", ka))
        assertFalse(s.fetch(listOf(ka, kb), "en", "us"))
        assertEquals(1, asked.size)
        assertTrue("another language has its own names", s.lacks("fr", ka))
        clock += GTileStore.KEEP_MS
        assertTrue(s.lacks("en", ka))
    }

    @Test fun `the request carries no session and is counted by its purpose`() {
        source().fetch(listOf(ka), "en", "us")
        val r = asked.single()
        assertEquals(NoSession, r.tag(NoSession::class.java))
        assertEquals(GTileSource.USAGE, r.tag(GoogleUsage.Kind::class.java)?.name)
        assertEquals(cal.userAgent, r.header("User-Agent"))
    }

    @Test fun `a tile the answer leaves out is not asked for again`() {
        answer = { 200 to TileWriter.reply(listOf(a)) }
        val s = source()
        assertTrue(s.fetch(listOf(ka, kb), "en", "us"))
        assertFalse(s.lacks("en", kb)); assertNull(s.tile("en", kb))
    }

    @Test fun `a reply of many megabytes is read`() {
        val small = TileWriter.reply(listOf(a))
        // A field the reader does not know, so the reply is 7 MB and still holds its one tile.
        answer = { 200 to small + Bytes().bytes(15, ByteArray(7_000_000)).done() }
        val s = source()
        assertTrue(s.fetch(listOf(ka), "en", "us"))
        assertArrayEquals(a.payload(), s.tile("en", ka))
    }

    @Test fun `a reply too long to read is asked again with fewer tiles`() {
        val keys = listOf(ka) + (0 until 39).map { GTileKey(16, it, 1) }
        answer = { 200 to if (asked.size == 1) ByteArray(24_000_001) else TileWriter.reply(listOf(a)) }
        val s = source()
        assertTrue(s.fetch(keys, "en", "us"))
        assertEquals(2, asked.size)
        assertTrue("the second request names fewer tiles", asked[1].url.toString().length < asked[0].url.toString().length)
        assertFalse("a tile of the second request that did not come is left alone", s.lacks("en", keys[1]))
        assertTrue("a tile only the first one named is asked for later", s.lacks("en", keys[30]))
    }

    @Test fun `nothing is asked without Google, under low data, or with the dial off`() {
        val s = source()
        NoGoogle.enabled = true; assertFalse(s.fetch(listOf(ka), "en", "us")); NoGoogle.enabled = false
        LowDataMode.enabled = true; assertFalse(s.fetch(listOf(ka), "en", "us")); LowDataMode.enabled = false
        cal = cal.copy(tuning = mapOf("googleTiles" to 0.0)); assertFalse(s.fetch(listOf(ka), "en", "us"))
        assertTrue(asked.isEmpty())
    }

    @Test fun `a refusal stops asking for an hour, also after a restart`() {
        for (code in listOf(429, 403)) {
            asked.clear(); File(dir, GTileSource.STATE).delete()
            answer = { code to ByteArray(0) }
            assertFalse(source().fetch(listOf(ka), "en", "us"))
            assertEquals("asked once, nothing tried another way", 1, asked.size)
            val next = source()
            assertFalse(next.mayAsk()); assertEquals(hour, next.wait())
            clock += hour
            assertTrue(next.mayAsk())
        }
    }

    @Test fun `lost answers wait longer each time, half an hour from the third`() {
        answer = { 500 to ByteArray(0) }
        val s = source()
        s.fetch(listOf(ka), "en", "us"); assertEquals(15_000L, s.wait()); clock += 15_000
        s.fetch(listOf(ka), "en", "us"); assertEquals(30_000L, s.wait()); clock += 30_000
        s.fetch(listOf(ka), "en", "us"); assertEquals(hour / 2, s.wait())
    }

    @Test fun `a retired format number is replaced from the Maps page, once`() {
        val s = source()
        val new = GTileRequest.format + 1
        answer = { r -> if (r.url.encodedPath == "/maps") 200 to """["/maps/vt"],$new,""".toByteArray() else if (GTileRequest.format == new) 200 to TileWriter.reply(listOf(a)) else 410 to ByteArray(0) }
        assertTrue(s.fetch(listOf(ka), "en", "us"))
        assertEquals(3, asked.size)
        answer = { r -> if (r.url.encodedPath == "/maps") 200 to """["/maps/vt"],$new,""".toByteArray() else 410 to ByteArray(0) }
        assertFalse(s.fetch(listOf(kb), "en", "us"))
        assertEquals("the page and no second try", 5, asked.size); assertEquals(6 * hour, s.wait())
    }

    @Test fun `in a drive one request in twenty seconds`() {
        val s = source()
        assertTrue(s.mayAsk(moving = true)); s.fetch(listOf(ka), "en", "us")
        assertFalse(s.mayAsk(moving = true)); assertTrue(s.mayAsk())
        clock += GTileSource.DRIVE_GAP_MS
        assertTrue(s.mayAsk(moving = true))
    }

    @Test fun `the store drops damaged and old files and stays under its size`() {
        val store = GTileStore(dir, limit = 10_000, now = { clock })
        val keys = (0 until 20).map { GTileKey(16, it, 0) }
        keys.forEach { clock += 1000; store.put("en", it, ByteArray(1000) { i -> i.toByte() }) }
        store.trim()
        assertTrue("the newest stays", store.has("en", keys.last())); assertFalse("the oldest goes", store.has("en", keys.first()))
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 10_000)
        val f = checkNotNull(dir.listFiles()!!.find { it.name == "en_16_19_0" }); val at = f.lastModified()
        f.writeBytes(f.readBytes().also { it[500] = 0x55 }); f.setLastModified(at)
        assertNull(store.get("en", keys.last())); assertFalse(store.has("en", keys.last()))
        dir.deleteRecursively()
    }
}
