package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteEngine
import app.vela.core.data.RouteGeometry
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File


/** Where `reviewFeed` sends a review request: Search's feed, Maps' `qv9Egd` feed, or nowhere. */
class SearchReviewFeedRoutingTest {
    private val noEngine = object : RouteEngine {
        override fun isReady(mode: TravelMode) = false
        override fun route(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, maxMs: Long?) = emptyList<Route>()
    }

    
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
    private fun reply(r: Request, code: Int, body: String = ""): Response =
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()

    enum class Google { THROUGH, DIRECT, DOWN, DIVIDED }

    @org.junit.After fun reset() {
        app.vela.core.config.TuneOverride.reader = null
        SearchRefusal.clear()
    }

    /** What [times] calls with [token] asked, with Search answering [searchCode]. */
    private fun asked(searchCode: Int, token: String, times: Int = 1, search: Boolean = true, maps: Boolean = false): List<String> {
        app.vela.core.config.TuneOverride.reader = { k ->
            when (k) { "searchReviews" -> if (search) 1.0 else 0.0; "nativeReviewFeed" -> if (maps) 1.0 else 0.0; else -> null }
        }
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { c ->
            val r = c.request(); val p = r.url.encodedPath
            val body = r.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            when {
                "GetLocalBoqProxy" in p -> asked += "SEARCH"
                "batchexecute" in p -> asked += "MAPS" + (if (token.isNotEmpty() && "TOK123" in java.net.URLDecoder.decode(body, "UTF-8")) "+token" else "")
            }
            if ("GetLocalBoqProxy" in p) reply(r, searchCode, "<html></html>") else reply(r, 200, ")]}'\n")
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-route").toFile().apply { deleteOnExit() }
        val ctx = context(dir); val store = CalibrationStore(ctx, http)
        SearchRefusal.clear()
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        kotlinx.coroutines.runBlocking { repeat(times) { source.reviewFeed("0x1:0x2", "en", token) } }
        return asked.toList()
    }

    @org.junit.Test fun `a refusal holds search and asks nothing else`() {
        org.junit.Assert.assertEquals(listOf("SEARCH"), asked(429, "", times = 3, maps = true))
        org.junit.Assert.assertTrue(SearchRefusal.held())
    }

    @org.junit.Test fun `a search page token goes back to search only`() {
        org.junit.Assert.assertEquals(listOf("SEARCH"), asked(500, "s:TOK123", maps = true))
    }

    @org.junit.Test fun `a failed first search page reaches the maps feed only when that is on`() {
        org.junit.Assert.assertEquals(listOf("SEARCH"), asked(500, ""))
        org.junit.Assert.assertEquals(listOf("SEARCH", "MAPS"), asked(500, "", maps = true))
    }

    @org.junit.Test fun `with search off a maps token goes to maps`() {
        org.junit.Assert.assertEquals(listOf("MAPS+token"), asked(200, "TOK123", search = false, maps = true))
    }
}
