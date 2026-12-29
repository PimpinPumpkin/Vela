package app.vela.core.net

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ManifestsTest {
    @get:Rule val folder = TemporaryFolder()

    /** A server that holds one file and answers a request with its mark by 304. */
    private var text = """{"regions":[]}"""
    private var tag: String? = "\"one\""
    private var broken = false
    private val asked = AtomicInteger()
    private val sent = AtomicInteger()
    private val agents = mutableListOf<String?>()
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        asked.incrementAndGet()
        synchronized(agents) { agents += chain.request().header("User-Agent") }
        val b = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("")
        when {
            broken -> b.code(502).body("bad gateway".toResponseBody()).build()
            tag != null && chain.request().header("If-None-Match") == tag -> b.code(304).body("".toResponseBody()).build()
            else -> { sent.incrementAndGet(); b.code(200).apply { tag?.let { header("ETag", it) } }.body(text.toResponseBody()).build() }
        }
    }.build()
    private var clock = 1_700_000_000_000L
    private fun read(old: Boolean = false, url: String = URL) = Manifests.read(http, url, old, now = { clock })

    @Before fun setUp() { Manifests.dir = folder.root.resolve("m") }
    @After fun tearDown() { Manifests.dir = null }

    @Test fun `an unchanged file is sent once`() {
        assertEquals(text, read().text)
        clock += 3_600_000
        val again = read()
        assertEquals(text, again.text)
        assertTrue(again.checked)
        assertEquals(2, asked.get())
        assertEquals(1, sent.get())
        text = """{"regions":["é"]}"""; tag = "\"two\""
        clock += 3_600_000
        assertEquals(text, read().text)
        clock += 3_600_000
        assertEquals(text, read().text)
        assertEquals(2, sent.get())
    }

    @Test fun `two askers at once make one request`() {
        val go = CountDownLatch(1)
        val got = java.util.Collections.synchronizedList(mutableListOf<String>())
        val all = (0 until 6).map { thread { go.await(); got += read().text } }
        go.countDown(); all.forEach { it.join() }
        assertEquals(List(6) { text }, got.toList())
        assertEquals(1, asked.get())
    }

    @Test fun `the map takes the kept copy and the check runs behind it`() {
        read()
        val first = text
        text = """{"regions":[1]}"""; tag = "\"two\""
        clock += 2 * 3_600_000
        val r = read(old = true)
        assertEquals(first, r.text)
        assertFalse(r.checked)
        waitFor { asked.get() == 2 && read(old = true).text == text }
        assertEquals("checked just now, so nothing is asked", 2, asked.get())
        clock += 40L * 24 * 3_600_000
        read(old = true)
        assertEquals("a month-old copy is not handed out", 3, asked.get())
    }

    @Test fun `a download finishing after a stale read saves a second check`() {
        read()
        clock += 7_200_000
        text = "latest"
        tag = "new"
        // Complete the download between reading the cached file and checking its age.
        Manifests.read(http, URL, mayBeOld = true, now = { read(); clock })
        waitFor { http.dispatcher.runningCallsCount() == 0 }
        assertEquals(2, asked.get())
    }

    @Test fun `a late map refresh cannot replace a newer download`() {
        read()
        clock += 3_600_001
        val release = CountDownLatch(1)
        val slow = OkHttpClient.Builder().addInterceptor { chain ->
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("")
                .code(200).header("ETag", "late").body("older".toResponseBody()).build()
        }.build()
        try {
            assertFalse(Manifests.read(slow, URL, mayBeOld = true, now = { clock }).checked)
            tag = "different-length"
            text = "latest"
            assertEquals(text, read().text)
        } finally { release.countDown() }
        waitFor { slow.dispatcher.runningCallsCount() == 0 }
        assertEquals(text, read().text)
    }

    @Test fun `with nothing kept the map waits for the server`() {
        val r = read(old = true)
        assertTrue(r.checked)
        assertEquals(text, r.text)
    }

    @Test fun `a failure is thrown and the kept copy stays`() {
        read()
        broken = true
        clock += 3_600_000
        try { read(); fail() } catch (e: IllegalStateException) { assertEquals("HTTP 502", e.message) }
        broken = false
        assertEquals(text, read().text)
        assertEquals("still kept: 304", 1, sent.get())
    }

    @Test fun `no mark, too large or no folder is not kept`() {
        tag = null
        read(); clock += 3_600_000; read()
        assertEquals(2, sent.get())
        tag = "\"big\""; text = "x".repeat(2_000_001)
        read(url = "$URL?b"); clock += 3_600_000; read(url = "$URL?b")
        assertEquals(4, sent.get())
        Manifests.dir = null; text = "{}"
        read(); read()
        assertEquals(6, sent.get())
    }

    @Test fun `the honest agent goes with a check too`() {
        Manifests.read(http, URL, agent = "Vela", now = { clock }); clock += 3_600_000
        Manifests.read(http, URL, agent = "Vela", now = { clock })
        assertEquals(listOf<String?>("Vela", "Vela"), agents)
    }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what()) { assertTrue("waited 5 s", System.currentTimeMillis() < until); Thread.sleep(10) }
    }

    private companion object { const val URL = "https://example.org/places-manifest.json" }
}
