package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.SearchResult
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections

/** A search with more pages to come hands out its first one (SPEC 5.6). */
class EarlySearchTest {
    private val davis = LatLng(38.5449, -121.7405)

    private class Shop(val name: String, val at: LatLng)

    private fun shops(kind: String, from: Int, n: Int) = (from until from + n).map { Shop("$kind Shop $it", LatLng(davis.lat + 0.002 * it, davis.lng)) }

    /** A reply that lists [found] where the parser reads them: results at [64], each entry's place
     *  at [1] with the name at [11] and the point at [9][2] and [9][3]. */
    private fun answer(found: List<Shop>): String {
        fun row(vararg at: Pair<Int, String>) = (0..at.maxOf { it.first }).joinToString(",", "[", "]") { i -> at.firstOrNull { it.first == i }?.second ?: "null" }
        val entries = found.joinToString(",", "[", "]") { s -> row(1 to row(9 to row(2 to "${s.at.lat}", 3 to "${s.at.lng}"), 11 to "\"${s.name}\"")) }
        return ")]}'\n" + row(0 to "[\"q\"]", 64 to entries)
    }

    private val order = Collections.synchronizedList(mutableListOf<String>())

    private fun source(page: (offset: Int, tight: Boolean) -> List<Shop>): GoogleMapsDataSource {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val pb = r.url.queryParameter("pb").orEmpty()
            val body = if (pb.isEmpty()) "ok" else {
                val offset = Regex("!8i(\\d+)").find(pb)?.groupValues?.get(1)?.toInt() ?: 0
                val span = Regex("!1d([0-9.]+)").find(pb)!!.groupValues[1].toDouble()
                answer(page(offset, span < 5_000)).also { order += "page $offset" }
            }
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-early").toFile().apply { deleteOnExit() }
        val prefs: SharedPreferences = LiveGoogle.stub(SharedPreferences::class.java, SharedPreferences.Editor::class.java)
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int) = prefs
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = dir
        }
        val store = CalibrationStore(ctx, http)
        return GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), LiveGoogle.stub(RouteEngine::class.java))
    }

    private fun search(s: GoogleMapsDataSource, q: String): Pair<SearchResult?, SearchResult> {
        var first: SearchResult? = null
        val all = runBlocking { s.search(q, davis, 20_000.0, davis, early = { check(first == null); first = it; order += "shown" }) }
        return first to all
    }

    @Test fun `the first page is handed out before the others and leads the answer`() {
        val (first, all) = search(source { offset, tight -> if (tight) shops("Near", 0, 5) else shops("Pizza", offset, 20) }, "pizza")
        assertEquals("the nearby page and the first", 25, first!!.places.size)
        assertEquals(65, all.places.size)
        assertEquals(first.places, all.places.take(25))
        assertTrue("$order", order.indexOf("shown") < order.indexOf("page 20"))
        assertTrue("$order", order.indexOf("shown") < order.indexOf("page 40"))
    }

    @Test fun `chain branches lead both pages ahead of a nearby competitor`() {
        val (first, all) = search(source { offset, tight ->
            if (tight) shops("Coffee", 0, 1)
            else shops("Starbucks", offset + 1, 20).map { Shop("Starbucks", it.at) }
        }, "starbucks")
        assertEquals("Starbucks", first!!.places.first().name)
        assertEquals(first.places.first(), all.places.first())
        assertEquals("Coffee Shop 0", first.places.last().name)
    }

    @Test fun `a name keeps its order and appends nearby places only once`() {
        val names = shops("Finch", 0, 60).map { Shop("${it.name} Studio", it.at) }
        val (first, all) = search(source { offset, tight ->
            if (tight) names.take(1) + shops("Near", 0, 1) else names.subList(offset, offset + 20)
        }, "Cedar Finch")
        assertTrue(all.nameOrder)
        assertEquals(first!!.places, all.places.take(20))
        assertEquals(61, all.places.size)
        assertEquals("Near Shop 0", all.places.last().name)
    }

    @Test fun `a short first page is the answer`() {
        val (first, all) = search(source { _, tight -> if (tight) emptyList() else shops("Pizza", 0, 7) }, "pizza")
        assertNull(first)
        assertEquals(7, all.places.size)
    }
}
