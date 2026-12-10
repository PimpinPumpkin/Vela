package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.config.TuneOverride
import app.vela.core.data.CalibrationNeededException
import app.vela.core.data.RouteEngine
import app.vela.core.diag.TripLines
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** A Google session answered with HTTP 400 (SPEC 3.6, Sessions): `GoogleMapsDataSource` through a
 *  fake HTTP client. A 400 on a request the session serves starts a new session and asks once more;
 *  a 400 on that second ask, or within `sessionHealGapMin` of the last new session, is drift. */
class SessionHealTest {
    private val at = LatLng(38.5449, -121.7405) // Davis

    /** New sessions started, through the app's hook. */
    private val resets = AtomicInteger()
    /** The paths asked, the start page included, in order. */
    private val asked = CopyOnWriteArrayList<String>()
    private val notes = CopyOnWriteArrayList<String>()

    @Before @After fun reset() {
        SessionHeal.clear()
        SessionHeal.startNew = null
        SearchRefusal.clear()
        TuneOverride.reader = null
        TripLines.sink = null
    }

    @Before fun hooks() {
        SessionHeal.startNew = { resets.incrementAndGet() }
        TripLines.sink = { tag, line -> notes += "$tag $line" }
    }

    private fun context(): Context {
        val dir = kotlin.io.path.createTempDirectory("vela-heal").toFile().apply { deleteOnExit() }
        @Suppress("UNCHECKED_CAST")
        val prefs = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)) { proxy, m, args ->
            when (m.name) {
                "edit", "putBoolean", "putString", "putInt", "putLong", "putFloat", "putStringSet", "remove", "clear" -> proxy
                "commit", "equals", "contains" -> false
                "getBoolean", "getString", "getInt", "getLong", "getFloat", "getStringSet" -> args?.getOrNull(1)
                "getAll" -> emptyMap<String, Any>()
                "hashCode" -> 0
                else -> null
            }
        } as SharedPreferences
        return object : ContextWrapper(null) {
            override fun getFilesDir() = dir
            override fun getCacheDir() = dir
            override fun getSharedPreferences(name: String?, mode: Int) = prefs
        }
    }

    private val noEngine = object : RouteEngine {
        override fun isReady(mode: TravelMode) = false
        override fun route(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, maxMs: Long?) = emptyList<Route>()
    }

    private fun reply(r: Request, code: Int, body: String = ""): Response =
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()

    /** Google's answer to a search with no place: the query echoed and an empty list. */
    private val empty = ")]}'\n[[\"pizza\",[]]]"

    /** A source whose search and autocomplete requests get [codes] in turn, then 200. */
    private fun source(vararg codes: Int): GoogleMapsDataSource {
        val left = ArrayDeque(codes.toList())
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            asked += r.url.encodedPath
            if (r.url.encodedPath == "/search" || r.url.encodedPath == "/s") {
                val code = synchronized(left) { left.removeFirstOrNull() } ?: 200
                reply(r, code, if (code == 200) empty else "<title>Error 400 (Bad Request)</title>")
            } else {
                reply(r, 200)
            }
        }.build()
        val ctx = context()
        val store = CalibrationStore(ctx, http)
        return GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
    }

    private fun drift(block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("expected CalibrationNeededException")
        } catch (e: CalibrationNeededException) {
        }
    }

    @Test fun a400Then200HealsWithOneNewSession() {
        val source = source(400)
        val r = runBlocking { source.search("pizza", at) }
        assertTrue(r.places.isEmpty())
        assertEquals(1, resets.get())
        // The start page, the 400, the start page of the new session, the search again.
        assertEquals(listOf("/maps", "/search", "/maps", "/search"), asked.filter { it == "/maps" || it == "/search" })
        assertEquals(listOf("K google: new session after HTTP 400 (search)"), notes)
        assertEquals(1, SessionHeal.count.get())
    }

    @Test fun a400Then400IsDrift() {
        val source = source(400, 400)
        drift { source.search("pizza", at) }
        assertEquals(1, resets.get())
        assertEquals("asked once more and no further", 2, asked.count { it == "/search" })
    }

    @Test fun aSecond400WithinTheGapStartsNoNewSession() {
        val source = source(400, 200, 400)
        runBlocking { source.search("pizza", at) }
        assertEquals(1, resets.get())
        drift { source.search("pizza", at) }
        assertEquals(1, resets.get())
        assertEquals("the third 400 is not asked again", 3, asked.count { it == "/search" })
    }

    @Test fun switchedOffA400IsDriftAsBefore() {
        TuneOverride.reader = { key -> if (key == "sessionHeal400") 0.0 else null }
        val source = source(400)
        drift { source.search("pizza", at) }
        assertEquals(0, resets.get())
        assertEquals(listOf("/maps", "/search"), asked.filter { it == "/maps" || it == "/search" })
        assertTrue(notes.isEmpty())
    }

    @Test fun suggestionsHealToo() {
        val source = source(400)
        val r = runBlocking { source.suggest("piz", at) }
        assertTrue(r.places.isEmpty())
        assertEquals(1, resets.get())
        assertEquals(listOf("K google: new session after HTTP 400 (suggestions)"), notes)
    }

    @Test fun anotherFailureStartsNoNewSession() {
        val source = source(500)
        drift { source.search("pizza", at) }
        assertEquals(0, resets.get())
        assertEquals(1, asked.count { it == "/search" })
    }

    @Test fun requestsThatGotTheir400TogetherShareOneNewSession() {
        // Three searches out at once on one session, all answered 400 after all three are sent: one
        // starts the new session, the other two wait for it and ask once more on it.
        val gate = java.util.concurrent.CyclicBarrier(3)
        val refusing = java.util.concurrent.atomic.AtomicBoolean(false)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            asked += r.url.encodedPath
            when {
                r.url.encodedPath != "/search" -> reply(r, 200)
                refusing.get() && SessionHeal.epoch() == sessionAtStart -> { gate.await(); reply(r, 400) }
                else -> reply(r, 200, empty)
            }
        }.build()
        val ctx = context()
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        runBlocking { source.search("pizza", at) } // the start page first, so the three go out on one session
        asked.clear()
        sessionAtStart = SessionHeal.epoch()
        refusing.set(true)
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            (1..3).map { async { source.search("pizza", at) } }.awaitAll()
        }
        assertEquals(1, resets.get())
        assertEquals("three 400s, three asked again", 6, asked.count { it == "/search" })
        assertEquals("one start page for the new session", 1, asked.count { it == "/maps" })
    }

    @Volatile private var sessionAtStart = -1

    @Test fun theGapEndsAfterItsMinutesAndTheDialIsClamped() {
        var renewed = 0
        SessionHeal.startNew = null
        val e0 = SessionHeal.epoch()
        assertEquals(SessionHeal.Step.RENEWED, SessionHeal.after400(e0, { renewed++ }, at = 1_000L))
        val e1 = SessionHeal.epoch()
        assertTrue(e1 != e0)
        // Sent before the new session: asked again on it, nothing renewed.
        assertEquals(SessionHeal.Step.AGAIN, SessionHeal.after400(e0, { renewed++ }, at = 2_000L))
        assertEquals(SessionHeal.Step.NONE, SessionHeal.after400(e1, { renewed++ }, at = 1_000L + 599_999L))
        assertEquals(SessionHeal.Step.RENEWED, SessionHeal.after400(e1, { renewed++ }, at = 1_000L + 600_000L))
        assertEquals(2, renewed)
        val c = Calibration.DEFAULT
        assertEquals(60_000L, SessionHeal.gapMs(c.copy(tuning = mapOf("sessionHealGapMin" to 0.0))))
        assertEquals(1440 * 60_000L, SessionHeal.gapMs(c.copy(tuning = mapOf("sessionHealGapMin" to 1e9))))
        assertEquals(SessionHeal.Step.NONE, SessionHeal.after400(SessionHeal.epoch(), { renewed++ }, at = 1e12.toLong(), c = c.copy(tuning = mapOf("sessionHeal400" to 0.0))))
    }
}
