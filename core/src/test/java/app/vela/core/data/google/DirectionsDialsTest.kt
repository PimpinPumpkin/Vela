package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.RouteEngine
import app.vela.core.data.RouterTestHooks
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class DirectionsDialsTest {
    private fun with(vararg kv: Pair<String, Double>) = Calibration.DEFAULT.copy(tuning = mapOf(*kv))

    @Test fun withNoDialTheCompiledTriesAndBackoffHold() {
        val c = Calibration.DEFAULT
        assertEquals(3, DirectionsDials.tries(urgent = false, c))
        assertEquals(1, DirectionsDials.tries(urgent = true, c))
        assertEquals(300L, DirectionsDials.retryMs(c))
    }

    @Test fun aPushedDialIsClampedAndANonNumberIsTheDefault() {
        val c = with("directionsTries" to 2.0, "directionsRerouteTries" to 2.0, "directionsRetryMs" to 1000.0)
        assertEquals(2, DirectionsDials.tries(urgent = false, c))
        assertEquals(2, DirectionsDials.tries(urgent = true, c))
        assertEquals(1000L, DirectionsDials.retryMs(c))
        val low = with("directionsTries" to 0.0, "directionsRerouteTries" to -5.0, "directionsRetryMs" to 0.0)
        assertEquals(1, DirectionsDials.tries(urgent = false, low))
        assertEquals(1, DirectionsDials.tries(urgent = true, low))
        assertEquals(200L, DirectionsDials.retryMs(low))
        val high = with("directionsTries" to 50.0, "directionsRerouteTries" to 50.0, "directionsRetryMs" to 1e9)
        assertEquals(3, DirectionsDials.tries(urgent = false, high))
        assertEquals(3, DirectionsDials.tries(urgent = true, high))
        assertEquals(5000L, DirectionsDials.retryMs(high))
        val bad = with("directionsTries" to Double.NaN, "directionsRetryMs" to Double.NEGATIVE_INFINITY)
        assertEquals(3, DirectionsDials.tries(urgent = false, bad))
        assertEquals(300L, DirectionsDials.retryMs(bad))
    }

    @Test fun theRefusalRuleIsA429TheSorryPageOrTheConsentWall() {
        val maps = "https://www.google.com/maps/preview/directions?authuser=0".toHttpUrl()
        assertTrue(GoogleRefusal.refused(429, maps))
        assertTrue(GoogleRefusal.refused(200, "https://www.google.com/sorry/index?continue=x".toHttpUrl()))
        assertTrue(GoogleRefusal.refused(503, "https://www.google.com/sorry/index".toHttpUrl()))
        assertTrue(GoogleRefusal.refused(200, "https://consent.google.com/ml?continue=x".toHttpUrl()))
        assertFalse(GoogleRefusal.refused(200, maps))
        assertFalse(GoogleRefusal.refused(500, maps))
        assertFalse(GoogleRefusal.refused(403, maps))
        // "sorry" in a query is not the sorry page.
        assertFalse(GoogleRefusal.refused(200, "https://www.google.com/maps/preview/directions?q=/sorry/".toHttpUrl()))
    }

    private class Loop(val answers: List<() -> List<Int>>) {
        val asked = AtomicInteger()
        val pauses = mutableListOf<Long>()
        suspend fun run(tries: Int) = DirectionsDials.retried(tries, 300L, pause = { pauses += it }) {
            answers[asked.getAndIncrement()]()
        }
    }

    @Test fun anEmptyReplyOrAFailureIsRetriedWithAGrowingPause() = runBlocking {
        val empty = Loop(List(3) { { emptyList() } })
        val got = empty.run(3)
        assertEquals(3, empty.asked.get())
        assertEquals(listOf(300L, 600L), empty.pauses)
        assertEquals(DirectionsDials.Asked(emptyList<Int>(), 3, refused = false), got)
        val failing = Loop(listOf({ error("drift") }, { throw java.io.IOException("reset") }, { listOf(7) }))
        val second = failing.run(3)
        assertEquals(3, failing.asked.get())
        assertEquals(DirectionsDials.Asked(listOf(7), 3, refused = false), second)
    }

    @Test fun aRefusalIsNeverRetried() = runBlocking {
        val refused = Loop(List(3) { { throw GoogleRefusedException("HTTP 429") } })
        val got = refused.run(3)
        assertEquals(1, refused.asked.get())
        assertTrue(refused.pauses.isEmpty())
        assertEquals(DirectionsDials.Asked(emptyList<Int>(), 1, refused = true), got)
        // One empty reply, then a refusal: it stops there.
        val late = Loop(listOf({ emptyList() }, { throw GoogleRefusedException("sorry page") }, { listOf(1) }))
        assertTrue(late.run(3).refused)
        assertEquals(2, late.asked.get())
    }

    // The whole path: a planning fetch through GoogleMapsDataSource, its HTTP client answering
    // every Google directions request the way a refusing Google does. The open router is off so
    // only Google is asked.

    private fun context(dir: File): Context {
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

    /** How many times one planning fetch asked Google for directions, with [answer] building
     *  Google's reply to each. Every other request gets a 503. */
    private fun directionsAsks(answer: (Request) -> Response): Int {
        val asks = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            if (r.url.encodedPath == "/maps/preview/directions") {
                asks.incrementAndGet()
                answer(r)
            } else {
                reply(r, 503)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-refusal").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        val was = RouterTestHooks.openRouterDown
        RouterTestHooks.openRouterDown = true
        try {
            runBlocking {
                source.directions(
                    LatLng(38.5449, -121.7405), LatLng(38.5816, -121.4944), TravelMode.DRIVE, emptyList(),
                    avoidTolls = false, avoidHighways = false, avoidFerries = false, urgent = false,
                    departBearingDeg = null, budgetMs = null, behind = emptyList(), turnRound = null,
                )
            }
        } finally {
            RouterTestHooks.openRouterDown = was
        }
        return asks.get()
    }

    private fun reply(r: Request, code: Int, landed: String? = null): Response =
        Response.Builder().request(landed?.let { r.newBuilder().url(it).build() } ?: r).protocol(Protocol.HTTP_1_1)
            .code(code).message("").body("".toResponseBody()).build()

    @Test fun aPlanningFetchAsksGoogleOnceWhenRefused() {
        assertEquals(1, directionsAsks { reply(it, 429) })
        assertEquals(1, directionsAsks { reply(it, 429, landed = "https://www.google.com/sorry/index?continue=x") })
        assertEquals(1, directionsAsks { reply(it, 200, landed = "https://consent.google.com/ml?continue=x") })
    }

    @Test fun aPlanningFetchStillRetriesAnEmptyOrFailedReply() {
        assertEquals(3, directionsAsks { reply(it, 200) })
        assertEquals(3, directionsAsks { reply(it, 500) })
    }
}
