package app.vela.offline

import app.vela.core.config.TuneOverride
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TileKeeperTest {
    private val asked = AtomicInteger()
    private val canceled = AtomicInteger()
    /** Holds the fake host's answers back until a test lets them go. */
    private val gate = CountDownLatch(1)

    private fun many() = okhttp3.Dispatcher().apply { maxRequestsPerHost = 20 }
    private val host = OkHttpClient.Builder().dispatcher(many()).addInterceptor { chain ->
        asked.incrementAndGet()
        while (!gate.await(5, TimeUnit.MILLISECONDS)) if (chain.call().isCanceled()) { canceled.incrementAndGet(); throw IOException("Canceled") }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").header("Cache-Control", "max-age=60")
            .body(chain.request().url.encodedPath.toByteArray().toResponseBody("application/x-protobuf".toMediaType())).build()
    }.build()
    private val map = OkHttpClient.Builder().dispatcher(many()).addInterceptor(TileKeeper).eventListener(TileKeeper.events)
        .addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body("direct".toResponseBody(null)).build()
        }.build()

    @Before fun set() { TileKeeper.inner = host; TileKeeper.clear() }
    @After fun clean() { gate.countDown(); TileKeeper.inner = null; TileKeeper.clear(); TuneOverride.reader = null }

    private inner class Ask(path: String) : Callback {
        val call: Call = map.newCall(Request.Builder().url("https://tiles.invalid$path").build())
        val over = CountDownLatch(1)
        @Volatile var body: String? = null
        @Volatile var headers: String? = null
        @Volatile var error: IOException? = null
        init { call.enqueue(this) }
        override fun onFailure(call: Call, e: IOException) { error = e; over.countDown() }
        override fun onResponse(call: Call, response: Response) { headers = response.header("Cache-Control"); body = response.body?.string(); over.countDown() }
        fun result(): String? { assertTrue("no answer", over.await(5, TimeUnit.SECONDS)); return body }
    }
    private fun until(what: String, test: () -> Boolean) {
        repeat(500) { if (test()) return; Thread.sleep(5) }
        throw AssertionError("never: $what")
    }

    @Test fun `a tile dropped and asked for again is downloaded once`() {
        val first = Ask("/14/1/2.pbf")
        until("asked") { asked.get() == 1 }
        first.call.cancel()
        assertEquals(null, first.result())
        val second = Ask("/14/1/2.pbf")
        gate.countDown()
        assertEquals("/14/1/2.pbf", second.result())
        assertEquals("max-age=60", second.headers)
        assertEquals(1, asked.get())
        assertEquals(0, canceled.get())
    }

    private fun hold(path: String): String {
        val first = Ask(path)
        until("asked") { asked.get() == 1 }
        first.call.cancel(); first.result()
        gate.countDown()
        val url = first.call.request().url.toString()
        assertEquals(path, TileKeeper.peek(url, 1_000)?.decodeToString())
        return url
    }

    @Test fun `a peek leaves a dropped tile for one map request`() {
        val path = "/14/3/4.pbf"
        hold(path)
        assertEquals(path, Ask(path).result())
        assertEquals(1, asked.get())
        assertEquals(path, Ask(path).result())
        assertEquals(2, asked.get())
    }

    @Test fun `a peek expires a stale tile for every reader`() {
        val path = "/14/3/5.pbf"
        val url = hold(path)
        assertEquals(null, TileKeeper.peek(url, 0, now = System.currentTimeMillis() + 60_000))
        assertEquals(path, Ask(path).result())
        assertEquals(2, asked.get())
    }

    @Test fun `the off switch bypasses held tiles and new downloads`() {
        val path = "/14/3/6.pbf"
        val url = hold(path)
        TuneOverride.reader = { if (it == "tileKeeper") 0.0 else null }
        assertEquals(null, TileKeeper.peek(url, 0))
        assertEquals("direct", Ask(path).result())
        assertEquals("direct", Ask("/14/3/7.pbf").result())
        assertEquals(1, asked.get())
    }

    @Test fun `switching off does not join a download already running`() {
        val path = "/14/3/8.pbf"
        val first = Ask(path)
        until("asked") { asked.get() == 1 }
        TuneOverride.reader = { if (it == "tileKeeper") 0.0 else null }
        assertEquals("direct", Ask(path).result())
        gate.countDown()
        assertEquals(path, first.result())
    }

    @Test fun `a rejected download wakes its first request`() {
        host.dispatcher.executorService.shutdown()
        val ask = Ask("/14/3/9.pbf")
        try {
            assertTrue(ask.over.await(2, TimeUnit.SECONDS))
            assertTrue(ask.error is InterruptedIOException)
        } finally { ask.call.cancel() }
    }

    @Test fun `an interrupted peek does not lose a dropped tile`() {
        val path = "/14/3/10.pbf"
        val ask = Ask(path)
        until("asked") { asked.get() == 1 }
        val url = ask.call.request().url.toString()
        Thread.currentThread().interrupt()
        val e = runCatching { TileKeeper.peek(url, 1_000) }.exceptionOrNull()
        ask.call.cancel(); ask.result()
        gate.countDown()
        assertEquals(path, TileKeeper.peek(url, 1_000)?.decodeToString())
        assertEquals(path, Ask(path).result())
        assertEquals(1, asked.get())
        assertTrue(e is InterruptedIOException)
    }

    @Test fun `a failed download reaches the map as one it asks again after`() {
        fun fails(with: IOException): IOException? {
            TileKeeper.inner = OkHttpClient.Builder().addInterceptor { throw with }.build()
            return Ask("/14/5/6.pbf").apply { result() }.error
        }
        // MapLibre tells the two kinds apart by class and takes any other for final.
        assertTrue(fails(IOException("stream was reset")) is SocketException)
        assertTrue(fails(java.net.UnknownHostException("tiles")) is SocketException)
        assertTrue(fails(java.net.SocketTimeoutException("timeout")) is InterruptedIOException)
    }

    @Test fun `two requests for one tile share its download`() {
        val a = Ask("/9/1/1.pbf"); val b = Ask("/9/1/1.pbf")
        until("asked") { asked.get() == 1 }
        Thread.sleep(50)
        gate.countDown()
        assertEquals(a.result(), b.result())
        assertEquals(1, asked.get())
    }

    @Test fun `only so many dropped downloads run on, the oldest stops first`() {
        val asks = (0 until 5).map { Ask("/10/$it/0.pbf") } + (5 until 10).map { Ask("/11/$it/0.pbf").also { _ -> Thread.sleep(2) } }
        until("asked") { asked.get() == 10 }
        asks.forEach { it.call.cancel() }
        asks.forEach { it.result() }
        Thread.sleep(50)
        assertEquals(0, canceled.get())
        val more = (0 until 3).map { Ask("/12/$it/0.pbf") }
        until("asked more") { asked.get() == 13 }
        more.forEach { it.call.cancel(); it.result() }
        until("three stopped") { canceled.get() == 3 }
    }

    @Test fun `what is no tile, or asks whether its tile changed, passes through`() {
        gate.countDown()
        assertEquals("direct", Ask("/style.json").result())
        val conditional = Request.Builder().url("https://tiles.invalid/14/1/2.pbf").header("If-None-Match", "W/1").build()
        map.newCall(conditional).execute().use { assertEquals("direct", it.body?.string()) }
        assertEquals(0, asked.get())
    }
}
