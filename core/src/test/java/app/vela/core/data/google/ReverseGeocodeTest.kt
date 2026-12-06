package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.GooglePinAddresses
import app.vela.core.data.NoGoogle
import app.vela.core.data.OfflineAddressStore
import app.vela.core.data.PinAddressCache
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Place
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

/** `GoogleMapsDataSource.reverseGeocode` through a fake HTTP client and a fake pack hook: the
 *  phone's cache first, then Google, then the address packs, then Nominatim (SPEC 3.1). */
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

    // ---- The phone's cache and the address packs ----

    /** Which source was asked, in order: "google", "packs", "nominatim". */
    private val order = CopyOnWriteArrayList<String>()
    private var now = 1_000_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private val packHouse = OfflineAddressStore.ReverseHit(
        street = "1 Market St", address = "1 Market St, San Francisco, CA 94105", house = true, at = LatLng(37.7882, -122.401),
    )
    private val packStreet = OfflineAddressStore.ReverseHit(
        street = "Market St", address = "Market St, San Francisco, CA 94105", house = false, at = null,
    )

    private fun newCache() = PinAddressCache(
        File(kotlin.io.path.createTempDirectory("vela-pins").toFile().apply { deleteOnExit() }, PinAddressCache.FILE_NAME),
        clock = { now },
    )

    /** A source whose Google and Nominatim answer as given, with [packs] as the address packs'
     *  answer wherever asked. */
    private fun source(
        cache: PinAddressCache? = null,
        packs: OfflineAddressStore.ReverseHit? = null,
        online: Boolean = true,
        googleAnswer: (Request) -> Response = { reply(it, 200, google) },
        nominatimAnswer: (Request) -> Response = { reply(it, 200, nominatim) },
    ): GoogleMapsDataSource {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            when {
                r.url.encodedPath == "/maps/preview/reveal" -> { order += "google"; googleAnswer(r) }
                r.url.host == "nominatim.openstreetmap.org" -> { order += "nominatim"; nominatimAnswer(r) }
                else -> reply(r, 200)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-reverse").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        return GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine).apply {
            pinCache = cache
            addressPacks = { order += "packs"; packs }
            this.online = { online }
        }
    }

    /** [block] with "Use Vela without Google" and "Look up dropped pins on Google" as given. */
    private fun flags(noGoogle: Boolean = false, pinLookup: Boolean = true, block: () -> Unit) {
        val was = NoGoogle.enabled to GooglePinAddresses.on
        NoGoogle.enabled = noGoogle
        GooglePinAddresses.on = pinLookup
        try {
            block()
        } finally {
            NoGoogle.enabled = was.first
            GooglePinAddresses.on = was.second
        }
    }

    private fun GoogleMapsDataSource.ask(p: LatLng = at, packs: Boolean = true): Place? = runBlocking { reverseGeocode(p, packs) }

    @Test fun aKeptAnswerAsksNoService() = flags {
        val cache = newCache()
        val first = source(cache).ask()!!
        assertEquals(listOf("google"), order)
        order.clear()
        // A fresh source where only the cache could answer: nothing is asked.
        val again = source(cache, packs = packHouse, googleAnswer = { reply(it, 500) }, nominatimAnswer = { reply(it, 500) }).ask()!!
        assertEquals(emptyList<String>(), order)
        assertEquals(first.name, again.name)
        assertEquals(first.address, again.address)
        assertEquals("pin:37.788,-122.401", again.id)
    }

    @Test fun anAnswerPastThirtyDaysIsAskedAgain() = flags {
        val ds = source(newCache())
        ds.ask()
        now += 29 * day
        ds.ask()
        assertEquals(listOf("google"), order)
        now += 2 * day
        ds.ask()
        assertEquals(listOf("google", "google"), order)
    }

    @Test fun aPointThreeMetersOffSharesTheAnswerAndThirtyMetersOffDoesNot() = flags {
        val ds = source(newCache())
        ds.ask(LatLng(37.78801, -122.40101))
        ds.ask(LatLng(37.78803, -122.40103))
        assertEquals(listOf("google"), order)
        ds.ask(LatLng(37.78828, -122.40101))
        assertEquals(listOf("google", "google"), order)
    }

    @Test fun withGoogleTheOrderIsGoogleThenPacksThenNominatim() = flags {
        // Google answers: nothing else is asked.
        assertEquals("55 New Montgomery St", source(packs = packStreet).ask()!!.name)
        assertEquals(listOf("google"), order)
        // Google fails and the packs have only the street: all three, in order.
        order.clear()
        val pin = source(packs = packStreet, googleAnswer = { reply(it, 500) }).ask()!!
        assertEquals(listOf("google", "packs", "nominatim"), order)
        assertEquals("1451 West Covell Boulevard", pin.name)
    }

    @Test fun withoutGoogleTheOrderIsPacksThenNominatim() {
        // "Use Vela without Google", then "Look up dropped pins on Google" off.
        for ((noGoogle, pinLookup) in listOf(true to true, false to false)) flags(noGoogle, pinLookup) {
            order.clear()
            val pin = source(packs = packStreet).ask()!!
            assertEquals(listOf("packs", "nominatim"), order)
            assertEquals("1451 West Covell Boulevard", pin.name)
        }
    }

    @Test fun aPackHouseNumberSkipsNominatim() {
        flags(noGoogle = true) {
            val pin = source(packs = packHouse).ask()!!
            assertEquals(listOf("packs"), order)
            assertEquals("pin:37.788,-122.401", pin.id)
            assertEquals("1 Market St", pin.name)
            assertEquals("1 Market St, San Francisco, CA 94105", pin.address)
            assertEquals(at, pin.location)
            assertEquals(LatLng(37.7882, -122.401), pin.addressAt)
        }
        // With Google on, the packs come after a Google failure and still end the search.
        flags {
            order.clear()
            assertEquals("1 Market St", source(packs = packHouse, googleAnswer = { reply(it, 429) }).ask()!!.name)
            assertEquals(listOf("google", "packs"), order)
        }
    }

    @Test fun aStreetOnlyPackAnswerGoesToNominatimOnlineAndIsUsedOffline() = flags {
        assertEquals("1451 West Covell Boulevard", source(packs = packStreet, googleAnswer = { reply(it, 500) }).ask()!!.name)
        assertEquals(listOf("google", "packs", "nominatim"), order)
        order.clear()
        val offline = source(packs = packStreet, online = false).ask()!!
        assertEquals(listOf("packs"), order)
        assertEquals("Market St", offline.name)
        assertEquals("Market St, San Francisco, CA 94105", offline.address)
        assertNull(offline.addressAt)
        // Online with Nominatim failing, the street is better than nothing.
        order.clear()
        val noNominatim = source(packs = packStreet, googleAnswer = { reply(it, 500) }, nominatimAnswer = { reply(it, 503) }).ask()!!
        assertEquals(listOf("google", "packs", "nominatim"), order)
        assertEquals("Market St", noNominatim.name)
    }

    @Test fun offlineAsksNoService() = flags {
        assertEquals("1 Market St", source(packs = packHouse, online = false).ask()!!.name)
        assertEquals(listOf("packs"), order)
        order.clear()
        assertNull(source(packs = null, online = false).ask())
        assertEquals(listOf("packs"), order)
    }

    @Test fun failuresAreNotKept() = flags {
        val cache = newCache()
        assertNull(source(cache, googleAnswer = { reply(it, 503) }, nominatimAnswer = { reply(it, 503) }).ask())
        assertNull(cache.get(at))
        // Nor is the street-only answer used for want of Nominatim: the next look online asks again.
        assertEquals("Market St", source(cache, packs = packStreet, online = false).ask()!!.name)
        assertNull(cache.get(at))
        order.clear()
        assertEquals("55 New Montgomery St", source(cache).ask()!!.name)
        assertEquals(listOf("google"), order)
        assertEquals("55 New Montgomery St", cache.get(at)!!.name)
    }

    @Test fun thePacksAndNominatimAnswersAreKept() = flags(noGoogle = true) {
        val packCache = newCache()
        source(packCache, packs = packHouse).ask()
        assertEquals("1 Market St", packCache.get(at)!!.name)
        val nominatimCache = newCache()
        source(nominatimCache, packs = packStreet).ask()
        assertEquals("1451 West Covell Boulevard", nominatimCache.get(at)!!.name)
    }

    // ---- A number the packs estimated between two houses ----

    private val packEstimate = OfflineAddressStore.ReverseHit(
        street = "17 Market St", address = "17 Market St, San Francisco, CA 94105", house = false, at = null, estimate = true,
    )

    /** Nominatim naming the fixture house matched at ([lat], [lng]); without a number when not [house]. */
    private fun nominatimAt(lat: Double, lng: Double, house: Boolean = true): (Request) -> Response = { r ->
        val number = if (house) "\"house_number\":\"1451\"," else ""
        reply(r, 200, """{"lat":"$lat","lon":"$lng","address":{$number"road":"West Covell Boulevard","city":"Davis","state":"California","postcode":"95616"}}""")
    }

    @Test fun anEstimateIsUsedOfflineAndNotKept() = flags {
        val cache = newCache()
        val pin = source(cache, packs = packEstimate, online = false).ask()!!
        assertEquals(listOf("packs"), order)
        assertEquals("17 Market St", pin.name)
        assertEquals("17 Market St, San Francisco, CA 94105", pin.address)
        assertEquals("pin:37.788,-122.401", pin.id)
        assertNull(pin.addressAt)
        assertNull(cache.get(at))
    }

    @Test fun onlineNominatimBeatsAnEstimateOnlyWithAHouseNearThePoint() = flags(noGoogle = true) {
        // A house 11 m off, or a number with no point to tell: Nominatim's.
        for (answer in listOf(nominatimAt(37.7881, -122.401), { r: Request -> reply(r, 200, nominatim) })) {
            order.clear()
            assertEquals("1451 West Covell Boulevard", source(packs = packEstimate, nominatimAnswer = answer).ask()!!.name)
            assertEquals(listOf("packs", "nominatim"), order)
        }
        // A house 167 m off, or the road alone: the estimate, kept like any answer.
        for (answer in listOf(nominatimAt(37.7895, -122.401), nominatimAt(37.7881, -122.401, house = false))) {
            order.clear()
            val cache = newCache()
            val pin = source(cache, packs = packEstimate, nominatimAnswer = answer).ask()!!
            assertEquals(listOf("packs", "nominatim"), order)
            assertEquals("17 Market St", pin.name)
            assertNull(pin.addressAt)
            assertEquals("17 Market St", cache.get(at)!!.name)
        }
        // Nominatim failing: the estimate, not kept, so the next look asks again.
        order.clear()
        val cache = newCache()
        assertEquals("17 Market St", source(cache, packs = packEstimate, nominatimAnswer = { reply(it, 503) }).ask()!!.name)
        assertEquals(listOf("packs", "nominatim"), order)
        assertNull(cache.get(at))
    }

    @Test fun withGoogleAnEstimateWaitsForGoogle() = flags {
        assertEquals("55 New Montgomery St", source(packs = packEstimate).ask()!!.name)
        assertEquals(listOf("google"), order)
        order.clear()
        val pin = source(packs = packEstimate, googleAnswer = { reply(it, 500) }, nominatimAnswer = nominatimAt(37.7895, -122.401)).ask()!!
        assertEquals(listOf("google", "packs", "nominatim"), order)
        assertEquals("17 Market St", pin.name)
    }

    @Test fun aCallerThatAskedThePacksSkipsThem() = flags(noGoogle = true) {
        val pin = source(packs = packHouse).ask(packs = false)!!
        assertEquals(listOf("nominatim"), order)
        assertEquals("1451 West Covell Boulevard", pin.name)
    }
}
