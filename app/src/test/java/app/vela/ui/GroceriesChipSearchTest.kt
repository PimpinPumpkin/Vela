package app.vela.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.RouteEngine
import app.vela.core.data.google.GoogleMapsDataSource
import app.vela.core.data.google.GoogleSession
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The groceries chip through the whole core search, against fixture replies at Davis that answer
 * the two wordings the way Google does (SPEC 5.6, One quick-category list): "Groceries" gets the
 * same stores across town whatever the window, "Grocery store" is ranked around the window. The
 * chip's search must lead with the store beside the user.
 */
class GroceriesChipSearchTest {
    private val user = LatLng(38.5449, -121.7405) // Davis

    private class Store(val name: String, val lat: Double, val lng: Double)

    private val beside = Store("Corner Market", 38.5462, -121.7405) // about 145 m from the user
    private val close = listOf(beside, Store("Harvest Co-op", 38.5490, -121.7380), Store("Valley Grocery", 38.5410, -121.7450))
    private val acrossTown = listOf(
        Store("Big Basket", 38.5600, -121.7550),
        Store("Fresh Fields", 38.5650, -121.7300),
        Store("Daily Greens", 38.5300, -121.7700),
        Store("Acme Foods", 38.5700, -121.7600),
    )

    private fun row(s: Store, i: Int): String {
        val cells = MutableList(14) { "null" }
        cells[4] = "[null,null,null,null,null,null,null,4.4,${100 + i}]"
        cells[9] = "[null,null,${s.lat},${s.lng}]"
        cells[10] = "\"0x1:0x${i + 1}\""
        cells[11] = "\"${s.name}\""
        cells[13] = "[\"Grocery store\"]"
        return "[null,${cells.joinToString(",", "[", "]")}]"
    }

    /** A search reply: the words at [0][0], the results at [64]. */
    private fun reply(q: String, stores: List<Store>): String {
        val all = close + acrossTown
        return ")]}'\n[[\"$q\"]" + ",null".repeat(63) + ",[" + stores.joinToString(",") { row(it, all.indexOf(it)) } + "]]"
    }

    /** What Google answered at a test point in a dense city (2026-12-10): for "Groceries" a 2.5 km
     *  window held 19 of the 20 places a 5 km one did and none within 1 km of its center; for
     *  "grocery store" the 2.5 km window led with the store nearest its center. */
    private fun answer(r: Request): String {
        val q = r.url.queryParameter("q").orEmpty()
        val span = Regex("!1d([0-9.]+)").find(r.url.queryParameter("pb").orEmpty())?.groupValues?.get(1)?.toDouble() ?: 0.0
        val around = q.equals("grocery store", ignoreCase = true)
        return reply(q, if (around && span < 3_000.0) close + acrossTown.take(1) else acrossTown)
    }

    private fun response(r: Request, body: String): Response =
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("").body(body.toResponseBody()).build()

    private fun context(): Context {
        val dir = kotlin.io.path.createTempDirectory("vela-groceries").toFile().apply { deleteOnExit() }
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

    private fun source(): GoogleMapsDataSource {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            response(r, if (r.url.encodedPath == "/search") answer(r) else "")
        }.build()
        val ctx = context()
        val store = CalibrationStore(ctx, http)
        return GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
    }

    @Test fun `the groceries chip leads with the store beside the user`() {
        val chip = QuickCategories.catalog().single { it.key == QuickCategories.GROCERIES_KEY }
        // A 5 km view around the user: Google's pages over the view, and the nearby page around the user.
        val places = runBlocking { source().search(chip.query, user, 5_000.0, rankFrom = user) }.places
        assertEquals(beside.name, places.first().name)
        assertTrue(places.first().location.distanceTo(user) < 200.0)
        assertEquals(close.map { it.name }.toSet(), places.take(3).map { it.name }.toSet())
    }
}
