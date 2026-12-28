package app.vela.offline

import app.vela.core.tiles.PlaceTileMerge
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Neighborhoods, villages and hamlets a zoom before the basemap's own tiles carry them (SPEC 6.3, Names). OpenFreeMap has
 * `place` points of class quarter and neighbourhood only from zoom 14 and villages from 11, so a city's
 * neighborhoods showed up a whole zoom late. The style gets two more sources, copies of the online basemap fixed to
 * zoom 13 ([SOURCE]) and zoom 10 ([TOWN_SOURCE]), whose tile addresses carry a mark. A marked request is answered
 * here: the four tiles one zoom deeper are fetched as they are, only their points of the wanted classes are kept
 * and put into one tile ([PlaceTileMerge]), a few hundred bytes. A child that fails is left out and the tile is not
 * kept, so the next request tries again. MapLibre caches the answers and the deeper tiles are the ones the map asks
 * for next when it zooms in.
 *
 * Nothing is added over an installed region: its style has no online source.
 */
object HoodTiles : Interceptor {
    const val SOURCE = "vela-omt-hood"
    /** Full before 13, so a view resting on exactly 13 does not show the names at half strength. */
    const val FADE_FROM = 12.4f
    const val FADE_FULL = 12.8f
    /** The basemap's own tiles have the names from here. */
    const val END = 14f
    const val TOWN_SOURCE = "vela-omt-town"
    /** One merged source: its id, the mark on its URLs, its only zoom and the place classes it keeps. */
    private class Ahead(val source: String, val mark: String, val z: Int, val classes: Set<String>)
    private val HOOD = Ahead(SOURCE, "vela_hood=1", 13, setOf("quarter", "neighbourhood"))
    private val TOWN = Ahead(TOWN_SOURCE, "vela_town=1", 10, setOf("village", "hamlet"))
    private const val CAP = 192
    private val TILE = Regex("""^(https://tiles\.openfreemap\.org/(?:backup_)?planet/[^/]+)/(\d+)/(\d+)/(\d+)\.pbf""")
    private val PLAIN_JSON = Regex("""^(https://tiles\.openfreemap\.org/(?:backup_)?planet)(?:\?.*)?$""")

    private val cache = object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > CAP
    }

    /** The style JSON with the merged sources added next to the online basemap source, or [json] untouched (no such source). */
    fun withSource(json: String): String = add(add(json, HOOD), TOWN)

    private fun add(json: String, a: Ahead): String {
        return runCatching {
            val root = org.json.JSONObject(json)
            val sources = root.getJSONObject("sources")
            val omt = sources.optJSONObject("openmaptiles") ?: return json
            val copy = org.json.JSONObject(omt.toString())
            val url = copy.optString("url")
            val tiles = copy.optJSONArray("tiles")
            when {
                PLAIN_JSON.matches(url) -> copy.put("url", url.substringBefore('?') + "?${a.mark}")
                tiles != null && tiles.length() > 0 && TILE.find(tiles.getString(0).replace("{z}/{x}/{y}", "0/0/0")) != null ->
                    copy.put("tiles", org.json.JSONArray().also { o -> for (i in 0 until tiles.length()) o.put(mark(tiles.getString(i), a)) })
                else -> return json
            }
            copy.put("minzoom", a.z).put("maxzoom", a.z)
            sources.put(a.source, copy)
            root.toString()
        }.getOrElse { json }
    }

    private fun mark(u: String, a: Ahead) = u.substringBefore('?') + "?${a.mark}"

    override fun intercept(chain: Interceptor.Chain): Response = answer(chain, chain.request()) ?: chain.proceed(chain.request())

    /** The answer for a marked index or tile request, or null to leave the request alone. */
    private fun answer(chain: Interceptor.Chain, req: Request): Response? {
        val u = req.url.toString()
        val a = if (u.contains(HOOD.mark)) HOOD else if (u.contains(TOWN.mark)) TOWN else return null
        if (u.endsWith("?${a.mark}") && PLAIN_JSON.matches(u)) return tileJson(chain, req, u, a)
        val s = TILE.find(u) ?: return null
        val z = s.groupValues[2].toInt()
        if (z != a.z) return ok(req, ByteArray(0))
        return tile(chain, req, a, s.groupValues[1], s.groupValues[3].toInt(), s.groupValues[4].toInt())
    }

    private fun tileJson(chain: Interceptor.Chain, req: Request, u: String, ahead: Ahead): Response {
        val resp = chain.proceed(req.newBuilder().url(u.substringBefore('?')).build())
        if (!resp.isSuccessful) return resp
        val type = resp.body?.contentType()
        val text = resp.body?.string() ?: return resp
        val out = runCatching {
            val j = org.json.JSONObject(text).put("minzoom", ahead.z).put("maxzoom", ahead.z)
            j.optJSONArray("tiles")?.let { a -> for (i in 0 until a.length()) a.put(i, mark(a.getString(i), ahead)) }
            j.toString()
        }.getOrElse { text }
        return resp.newBuilder().body(out.toResponseBody(type)).build()
    }

    private fun tile(chain: Interceptor.Chain, req: Request, a: Ahead, base: String, x: Int, y: Int): Response {
        val key = "$base/${a.z}/$x/$y"
        synchronized(cache) { cache[key] }?.let { return ok(req, it) }
        val kids = arrayOfNulls<ByteArray>(4)
        var clean = true
        for (c in 0 until 4) {
            val cx = 2 * x + c % 2; val cy = 2 * y + c / 2
            kids[c] = try {
                val resp = chain.proceed(req.newBuilder().url("$base/${a.z + 1}/$cx/$cy.pbf")
                    .removeHeader("If-None-Match").removeHeader("If-Modified-Since").build())
                val code = resp.code
                val b = if (resp.isSuccessful) runCatching { resp.body?.byteStream()?.use(PlaceTileMerge::readAtMost) }.getOrNull() else null
                resp.close()
                if (b == null && code != 404 && code != 204) clean = false
                b
            } catch (e: java.io.IOException) { clean = false; null }
        }
        val merged = PlaceTileMerge.mergeUp(kids, "place", "class", a.classes)
            ?: return Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(502).message("no children")
                .body(ByteArray(0).toResponseBody(null)).build()
        if (clean) synchronized(cache) { cache[key] = merged }
        return ok(req, merged)
    }

    private fun ok(req: Request, bytes: ByteArray): Response = Response.Builder()
        .request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
        .header("Content-Type", "application/x-protobuf")
        .header("Cache-Control", "max-age=604800")
        .body(bytes.toResponseBody("application/x-protobuf".toMediaType()))
        .build()
}
