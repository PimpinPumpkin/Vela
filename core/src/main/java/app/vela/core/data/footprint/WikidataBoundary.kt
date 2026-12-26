package app.vela.core.data.footprint

import app.vela.core.VelaConfig
import app.vela.core.model.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Second source for a city outline when the name search finds only the place node (155 of 599 cities tried). The node's `wikidata` tag (from the same search reply, no extra request) names the city on Wikidata; the
 * Wikidata item's Who's On First id (P6766) names a Who's On First locality record, which carries the polygon when it has one.
 * Two requests, both after the name search failed: one Wikidata claim, one Who's On First file. The id link is the identity proof,
 * so the polygon's own name is not compared (it is often in the local script).
 */
internal object WikidataBoundary {
    private const val WIKIDATA = "https://www.wikidata.org/w/api.php?action=wbgetclaims&format=json&property=P6766&entity="
    private const val WOF = "https://data.whosonfirst.org/"
    private const val MAX_REPLY = 3_000_000L
    private val http = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()
    private val gate = Mutex()
    private var lastMs = 0L

    /** Node wikidata ids seen in name-search replies, by normalized place name (the live city lookup reads it once the search failed). */
    private val seen = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>) = size > 32
    }

    /** The `wikidata` id of the place node in a Nominatim search reply that is the place [name] near [at], or null. */
    fun nodeWikidata(body: String, name: String, at: LatLng): String? {
        val arr = runCatching { Json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return null
        for (el in arr) {
            val o = runCatching { el.jsonObject }.getOrNull() ?: continue
            fun s(k: String) = runCatching { o[k]?.jsonPrimitive?.content }.getOrNull()
            if (s("osm_type") != "node" || s("category") != "place") continue
            val q = runCatching { o["extratags"]?.jsonObject?.get("wikidata")?.jsonPrimitive?.content }.getOrNull()
            if (q == null || !Regex("Q\\d{1,12}").matches(q)) continue
            val lat = s("lat")?.toDoubleOrNull() ?: continue
            val lon = s("lon")?.toDoubleOrNull() ?: continue
            if (kotlin.math.abs(lat - at.lat) > 0.5 || kotlin.math.abs(lon - at.lng) > 0.5) continue
            val names = listOfNotNull(s("name")) + (runCatching { o["namedetails"]?.jsonObject?.values?.mapNotNull { v -> runCatching { v.jsonPrimitive.content }.getOrNull() } }.getOrNull() ?: emptyList())
            if (names.any { PlaceFootprint.nameMatches(it, name) }) return q
        }
        return null
    }

    fun remember(name: String, body: String, at: LatLng) {
        val q = nodeWikidata(body, name, at) ?: return
        synchronized(seen) { seen[PlaceFootprint.normName(name)] = q }
    }

    /** The Who's On First id from a `wbgetclaims` reply for P6766, or null. */
    fun wofId(body: String): String? = runCatching {
        Json.parseToJsonElement(body).jsonObject["claims"]?.jsonObject?.get("P6766")?.jsonArray?.firstNotNullOfOrNull { c ->
            c.jsonObject["mainsnak"]?.jsonObject?.get("datavalue")?.jsonObject?.get("value")?.jsonPrimitive?.content?.takeIf { it.matches(Regex("\\d{1,12}")) }
        }
    }.getOrNull()

    fun wofUrl(id: String): String = WOF + id.chunked(3).joinToString("/") + "/$id.geojson"

    /** The polygon of a Who's On First record (Point records have none), typed as an administrative boundary of the place. */
    fun parseWof(body: String, name: String, id: String): List<RemoteArea>? {
        val o = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val g = o["geometry"]?.jsonObject ?: return null
        val coords = g["coordinates"]?.jsonArray ?: return null
        fun ring(a: kotlinx.serialization.json.JsonElement) = a.jsonArray.map { val p = it.jsonArray; LatLng(p[1].jsonPrimitive.double, p[0].jsonPrimitive.double) }
        fun poly(c: JsonArray): RemoteArea? {
            val rings = c.map { ring(it) }
            return if (rings.isEmpty()) null else RemoteArea(rings[0], rings.drop(1), name, "administrative", "wof:$id")
        }
        return when (g["type"]?.jsonPrimitive?.content) {
            "Polygon" -> listOfNotNull(poly(coords))
            "MultiPolygon" -> coords.mapNotNull { poly(it.jsonArray) }
            else -> null
        }?.ifEmpty { null }
    }

    /** The polygon for node item [qid]: [getClaim] and [getWof] fetch the two bodies (live: HTTP; the world replay: recordings). */
    suspend fun areas(qid: String, name: String, getClaim: suspend (String) -> String?, getWof: suspend (String) -> String?): List<RemoteArea>? {
        val id = wofId(getClaim(qid) ?: return null) ?: return null
        return parseWof(getWof(id) ?: return null, name, id)
    }

    /** Live lookup for the place [name]: null when its search reply named no wikidata node or the record has no polygon. */
    suspend fun cityAreas(name: String): List<RemoteArea>? {
        val q = synchronized(seen) { seen[PlaceFootprint.normName(name)] } ?: return null
        return areas(q, name, { fetch(WIKIDATA + it, "wikidata") }, { fetch(wofUrl(it), "whosonfirst") })
    }

    private suspend fun fetch(url: String, label: String): String? = gate.withLock {
        val wait = lastMs + 1_100 - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastMs = System.currentTimeMillis()
        withContext(Dispatchers.IO) {
            FootprintRemote.log("$label GET ${url.substringBefore("entity=")}")
            val req = Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()
            try {
                http.newCall(req).execute().use { r ->
                    val body = if (r.isSuccessful) FootprintRemote.readBounded(r.body, MAX_REPLY) else null
                    FootprintRemote.log("$label http=${r.code} bytes=${body?.length ?: -1}")
                    body
                }
            } catch (e: java.io.IOException) { FootprintRemote.log("$label failed ${e.javaClass.simpleName}"); null }
        }
    }
}
