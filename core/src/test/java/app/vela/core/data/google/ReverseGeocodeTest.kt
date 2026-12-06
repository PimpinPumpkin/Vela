package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.NoGoogle
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** `GoogleMapsDataSource.reverseGeocode` through a fake HTTP client: Google first, Nominatim
 *  when Google is off, fails or names nothing. */
class ReverseGeocodeTest {
    private val at = LatLng(37.788, -122.401)

    private val google = javaClass.getResource("/reveal/sf-market.txt")!!.readText()

    /** A Nominatim answer (jsonv2, trimmed) for the fixture address. The fakes answer whatever the
     *  point; only which service named the pin matters here. */
    private val nominatim =
        """{"address":{"house_number":"1451","road":"West Covell Boulevard","city":"Davis","state":"California","postcode":"95616"}}"""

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

    private fun reply(r: Request, code: Int, body: String = ""): Response =
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()

    /** The pin for [at] with Google's reveal request answered by [googleAnswer], and the hosts
     *  and paths asked, in order. The session warm and Nominatim answer as they would. */
    private fun lookup(noGoogle: Boolean = false, googleAnswer: (Request) -> Response): Pair<app.vela.core.model.Place?, List<String>> {
        val asked = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            asked += r.url.host + r.url.encodedPath
            when {
                r.url.encodedPath == "/maps/preview/reveal" -> googleAnswer(r)
                r.url.host == "nominatim.openstreetmap.org" -> reply(r, 200, nominatim)
                else -> reply(r, 200)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-reverse").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        val was = NoGoogle.enabled
        NoGoogle.enabled = noGoogle
        try {
            return runBlocking { source.reverseGeocode(at) } to asked.toList()
        } finally {
            NoGoogle.enabled = was
        }
    }

    private val reveal = "www.google.com/maps/preview/reveal"
    private val osm = "nominatim.openstreetmap.org/reverse"

    @Test fun googleAnswersFirstAndNominatimIsNotAsked() {
        var url: okhttp3.HttpUrl? = null
        val (pin, asked) = lookup { url = it.url; reply(it, 200, google) }
        assertEquals("55 New Montgomery St", pin!!.name)
        assertEquals("55 New Montgomery St, San Francisco, CA 94105", pin.address)
        assertEquals("pin:37.788,-122.401", pin.id)
        assertTrue(reveal in asked)
        assertTrue(asked.none { it == osm })
        // The request: the calibrated endpoint, the point as the view and as the point.
        val pb = url!!.queryParameter("pb")!!
        assertEquals("0", url!!.queryParameter("authuser"))
        assertTrue(pb, Regex("""^!2m9!1m3!1d1\d{3}\.\d+!2d-122\.401!3d37\.788!2m0!3m2!1i\d+!2i\d+!4f13\.1!3m2!2d-122\.401!3d37\.788!5m5""").containsMatchIn(pb))
    }

    @Test fun aFailedOrEmptyGoogleReplyFallsBackToNominatim() {
        val answers = listOf<(Request) -> Response>(
            { reply(it, 500) },
            { reply(it, 429) },
            { reply(it, 200, "<!doctype html><title>consent</title>") },
            { reply(it, 200, ")]}'\n[]") },
            { throw java.io.IOException("reset") },
        )
        for (answer in answers) {
            val (pin, asked) = lookup(googleAnswer = answer)
            assertEquals("1451 West Covell Boulevard", pin!!.name)
            assertEquals("1451 West Covell Boulevard, Davis, California 95616", pin.address)
            assertEquals(listOf(reveal, osm), asked.filter { it == reveal || it == osm })
        }
    }

    @Test fun withoutGoogleOnlyNominatimIsAsked() {
        val (pin, asked) = lookup(noGoogle = true) { reply(it, 200, google) }
        assertEquals("1451 West Covell Boulevard", pin!!.name)
        assertEquals(listOf(osm), asked)
    }

    @Test fun bothFailingIsNoPin() {
        val asked = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request().url.encodedPath
            reply(chain.request(), 503)
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-reverse").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        assertNull(runBlocking { source.reverseGeocode(at) })
        assertTrue("/reverse" in asked)
    }
}
