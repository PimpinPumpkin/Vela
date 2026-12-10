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
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Google refusing a search (SPEC 5.6, When Google refuses a search): `GoogleMapsDataSource` through
 *  a fake HTTP client. A refused reply ends the search with [GoogleRefusedException], is not asked
 *  again, and holds every search request for a while; an empty answer is still an empty answer. */
class SearchRefusalTest {
    private val at = LatLng(38.5449, -121.7405) // Davis

    @Before @After fun reset() {
        SearchRefusal.clear()
        TuneOverride.reader = null
    }

    private fun context(): Context {
        val dir = kotlin.io.path.createTempDirectory("vela-refusal").toFile().apply { deleteOnExit() }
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

    /** A reply that answered after redirects to [url], reported as OkHttp and the Cronet transport
     *  report it: the reply's request is the last hop's. */
    private fun landed(r: Request, url: String): Response =
        reply(r.newBuilder().url(url.toHttpUrl()).build(), 200, "<!doctype html><title>Google</title>")

    /** Google's answer to a search with no place: the query echoed and an empty list. */
    private val empty = ")]}'\n[[\"pizza\",[]]]"

    /** Paths of the search and autocomplete requests sent, in order. */
    private val asked = CopyOnWriteArrayList<String>()

    private fun source(search: (Request) -> Response): GoogleMapsDataSource {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            if (r.url.encodedPath == "/search" || r.url.encodedPath == "/s") {
                asked += r.url.encodedPath
                search(r)
            } else {
                reply(r, 200)
            }
        }.build()
        val ctx = context()
        val store = CalibrationStore(ctx, http)
        return GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
    }

    private fun refused(block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("expected GoogleRefusedException")
        } catch (e: GoogleRefusedException) {
        }
    }

    @Test fun http429IsARefusalAskedOnceAndHoldsSearch() {
        val source = source { reply(it, 429) }
        refused { source.search("pizza", at) }
        assertEquals("one request, no retry and no later pages", listOf("/search"), asked)
        assertTrue(SearchRefusal.held())
        // Held: the next search, the suggestions and the next pages send nothing.
        refused { source.search("coffee", at) }
        refused { source.suggest("cof", at) }
        refused { source.searchMore("pizza", at, null, null, fromPage = 3) }
        refused { source.searchOnce("pizza", at) }
        assertEquals(listOf("/search"), asked)
    }

    @Test fun aReplyThatLandedOnTheSorryPageIsARefusal() {
        val source = source { landed(it, "https://www.google.com/sorry/index?continue=https://www.google.com/search") }
        refused { source.search("pizza", at) }
        assertEquals(listOf("/search"), asked)
        assertTrue(SearchRefusal.held())
    }

    @Test fun aReplyThatLandedOnTheConsentWallIsARefusal() {
        val source = source { landed(it, "https://consent.google.com/ml?continue=https://www.google.com/search") }
        refused { source.search("pizza", at) }
        assertEquals(listOf("/search"), asked)
        assertTrue(SearchRefusal.held())
    }

    @Test fun aRefusedAutocompleteHoldsTheSearchToo() {
        val source = source { if (it.url.encodedPath == "/s") reply(it, 429) else reply(it, 200, empty) }
        refused { source.suggest("piz", at) }
        refused { source.search("pizza", at) }
        assertEquals(listOf("/s"), asked)
    }

    @Test fun anEmptyAnswerIsNoResultsAndNotARefusal() {
        val source = source { reply(it, 200, empty) }
        val r = runBlocking { source.search("pizza", at) }
        assertTrue(r.places.isEmpty())
        assertFalse(SearchRefusal.held())
        // Still asked: an empty answer starts no hold.
        runBlocking { source.search("pizza", at) }
        assertEquals(listOf("/search", "/search"), asked)
    }

    @Test fun anotherFailureIsNotARefusal() {
        val source = source { reply(it, 500) }
        try {
            runBlocking { source.search("pizza", at) }
            fail("expected CalibrationNeededException")
        } catch (e: CalibrationNeededException) {
        }
        assertFalse(SearchRefusal.held())
    }

    @Test fun switchedOffA429IsDriftAndNothingIsHeld() {
        TuneOverride.reader = { key -> if (key == "searchRefusals") 0.0 else null }
        val source = source { reply(it, 429) }
        try {
            runBlocking { source.search("pizza", at) }
            fail("expected CalibrationNeededException")
        } catch (e: CalibrationNeededException) {
        }
        assertFalse(SearchRefusal.held())
    }

    @Test fun theHoldEndsAfterItsSecondsAndTheDialIsClamped() {
        SearchRefusal.refused(at = 1_000L)
        assertTrue(SearchRefusal.held(at = 1_000L + 59_999L))
        assertFalse(SearchRefusal.held(at = 1_000L + 60_000L))
        val c = Calibration.DEFAULT
        assertEquals(600_000L, SearchRefusal.holdMs(c.copy(tuning = mapOf("searchRefusalHoldS" to 5000.0))))
        assertEquals(0L, SearchRefusal.holdMs(c.copy(tuning = mapOf("searchRefusalHoldS" to -5.0))))
        assertFalse(SearchRefusal.held(at = 1_000L, c = c.copy(tuning = mapOf("searchRefusalHoldS" to 0.0))))
        assertFalse(SearchRefusal.held(at = 1_000L, c = c.copy(tuning = mapOf("searchRefusals" to 0.0))))
    }
}
