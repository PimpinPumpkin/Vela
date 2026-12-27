package app.vela.core.placedata

import app.vela.core.VelaConfig
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Apple Maps' suggestions for the text in the search box (`/v1/searchAutocomplete`). The token is the one Apple's home page
 * hands every visitor, exchanged as that page does and kept in memory for its half hour. These requests carry Vela's own name
 * and no Origin or Referer. A refusal (401, 403 or 429) ends all of them for [REFUSED_MS]; nothing is retried as someone else.
 */
class AppleSuggest(
    private val http: Http = OkHttp(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** [body] is null for anything but a 2xx. A null reply means no answer at all. */
    class Reply(val status: Int, val body: String?)

    /** The network seam: tests pass a fake. */
    fun interface Http {
        suspend fun get(url: String, headers: Map<String, String>): Reply?
    }

    /** Apple's place rows in its order, with the kind of each (by [Place.id]) as a suggestion writes it, and its query rows. */
    class Answer(val places: List<Place>, val kinds: Map<String, String>, val queries: List<String>)

    private var token: String? = null
    private var tokenEndsMs = 0L
    private val lock = Mutex()
    @Volatile private var quietUntilMs = 0L

    /** Null when Apple is not being asked or gave no usable answer. */
    suspend fun suggest(query: String, near: LatLng, lang: String): Answer? {
        val text = query.trim()
        if (text.length < MIN_CHARS) return null
        val body = authorized(
            "$API/v1/searchAutocomplete?q=${URLEncoder.encode(text, "UTF-8")}&searchLocation=${degrees(near)}&lang=${URLEncoder.encode(lang, "UTF-8")}",
        ) ?: return null
        return parse(body)
    }

    /** Apple's live driving time and road length for one trip. */
    class Drive(val seconds: Double, val meters: Double?)

    /** The live time from [origin] to [dest] (`/v1/etas`), null past [MAX_DRIVE_M] or without a usable answer. */
    suspend fun drive(origin: LatLng, dest: LatLng): Drive? {
        if (origin.distanceTo(dest) > MAX_DRIVE_M) return null
        val body = authorized("$API/v1/etas?origin=${degrees(origin)}&destinations=${degrees(dest)}&transportType=Automobile") ?: return null
        return parseDrive(body)
    }

    /** One GET with the token, taken first when there is none. */
    private suspend fun authorized(url: String): String? {
        val pass = token() ?: return null
        return ask(url, mapOf("Authorization" to "Bearer $pass"))
    }

    private suspend fun token(): String? = lock.withLock {
        token?.takeIf { clock() + AppleToken.SAFETY_MARGIN_SEC * 1000L < tokenEndsMs }?.let { return it }
        val page = ask("${AppleMapsPlaces.HOST}/", mapOf("Accept" to "text/html")) ?: return null
        val pass = AppleMapsPlaces.parseHomeToken(page) ?: return null.also { quiet(FAILED_MS) }
        val boot = ask(BOOTSTRAP + PlaceSources.calibration().appleBootstrapPath, mapOf("Authorization" to "Bearer $pass"))
            ?.let { AppleToken.parseBootstrap(it) } ?: return null.also { quiet(FAILED_MS) }
        token = boot.accessToken
        tokenEndsMs = clock() + boot.expiresInSec * 1000L
        boot.accessToken
    }

    private suspend fun ask(url: String, headers: Map<String, String>): String? {
        if (clock() < quietUntilMs) return null
        val reply = http.get(url, headers + ("User-Agent" to VelaConfig.VELA_UA)) ?: return null
        if (reply.status == 401 || reply.status == 403 || reply.status == 429) quiet(REFUSED_MS)
        return reply.body
    }

    private fun quiet(ms: Long) {
        quietUntilMs = maxOf(quietUntilMs, clock() + ms)
    }

    class OkHttp(
        private val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS).build(),
    ) : Http {
        override suspend fun get(url: String, headers: Map<String, String>): Reply? = suspendCancellableCoroutine { cont ->
            val request = try {
                Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            } catch (e: IllegalArgumentException) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }
            val call = client.newCall(request)
            // A new key drops the request that is out.
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val reply = try {
                        response.use { r ->
                            val src = r.body?.source()
                            val text = if (!r.isSuccessful || src == null) null else {
                                src.request(MAX_BYTES + 1)
                                if (src.buffer.size > MAX_BYTES) null else src.readUtf8()
                            }
                            Reply(r.code, text)
                        }
                    } catch (e: IOException) {
                        null
                    }
                    if (cont.isActive) cont.resume(reply)
                }
            })
        }
    }

    companion object {
        const val MIN_CHARS = 3
        const val REFUSED_MS = 6L * 3600 * 1000
        private const val FAILED_MS = 10L * 60 * 1000
        private const val MAX_BYTES = 2L * 1024 * 1024
        private const val API = "https://api.apple-mapkit.com"
        private const val BOOTSTRAP = "https://cdn.apple-mapkit.com"

        /** A suggestion within this of a row of the same name is that place. */
        const val SAME_PLACE_M = 150.0
        /** The same for a town or a region, whose middle two maps set far apart. */
        const val SAME_AREA_M = 30_000.0

        private val json = Json { ignoreUnknownKeys = true }
        private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

        private fun degrees(p: LatLng) = String.format(Locale.US, "%.5f,%.5f", p.lat, p.lng)

        /** A trip longer than this as the crow flies is not asked. */
        const val MAX_DRIVE_M = 400_000.0

        /** One token for the app: the suggestions and the drive times share it. */
        val shared: AppleSuggest by lazy { AppleSuggest() }

        fun parseDrive(body: String): Drive? {
            val e = runCatching { json.parseToJsonElement(body) }.getOrNull().obj()?.get("etas").arr()?.firstOrNull().obj() ?: return null
            val seconds = e["expectedTravelTimeSeconds"].num()?.takeIf { it > 0.0 } ?: return null
            return Drive(seconds, e["distanceMeters"].num()?.takeIf { it > 0.0 })
        }

        fun parse(body: String): Answer? {
            val results = runCatching { json.parseToJsonElement(body) }.getOrNull().obj()?.get("results").arr() ?: return null
            val places = ArrayList<Place>()
            val kinds = LinkedHashMap<String, String>()
            val queries = ArrayList<String>()
            for (e in results) {
                val o = e.obj() ?: continue
                val lines = o["displayLines"].arr().orEmpty().mapNotNull { it.str()?.takeIf { s -> s.isNotBlank() } }
                val name = lines.firstOrNull() ?: continue
                val type = o["type"].str()
                if (type == "QUERY") {
                    queries.add(name)
                    continue
                }
                if (type != "BUSINESS" && type != "ADDRESS") continue
                val at = o["location"].obj() ?: continue
                val lat = at["lat"].num() ?: continue
                val lng = at["lng"].num() ?: continue
                val id = "apple:" + (o["muid"].str() ?: o["id"].str() ?: "$lat,$lng")
                val category = o["poiCategory"].str()?.takeIf { it.isNotBlank() }
                kind(category)?.takeIf { type == "BUSINESS" }?.let { kinds[id] = it }
                places.add(Place(id = id, name = name, location = LatLng(lat, lng), address = lines.drop(1).joinToString(", ").takeIf { it.isNotBlank() }))
            }
            return Answer(places, kinds, queries)
        }

        /** Apple's category written as a suggestion writes it ("FoodMarket" is "Grocery store"). */
        fun kind(raw: String?): String? {
            val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (' ' in s) return s
            return when (s.lowercase(Locale.ROOT)) {
                "cafe" -> "Coffee shop"
                "gasstation" -> "Gas station"
                "evcharger" -> "EV charging station"
                "movietheater" -> "Movie theater"
                "foodmarket" -> "Grocery store"
                "fitness", "fitnesscenter" -> "Gym"
                "publictransport" -> "Transit station"
                "nightlife" -> "Bar"
                else -> s.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ").lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
            }
        }

        private fun words(name: String) = name.substringBefore(',').lowercase(Locale.ROOT).split(NOT_WORD).filter { it.isNotEmpty() }

        /**
         * One place as two maps list it: the same name, at the same spot, or for a row with no kind of business, within a
         * town's span. A business one map names longer ("Starbucks Coffee Company" for "Starbucks") is the same one at the spot.
         */
        fun samePlace(row: Place, apple: Place, appleKind: String?): Boolean {
            val a = words(row.name)
            val b = words(apple.name)
            if (a.isEmpty() || b.isEmpty()) return false
            val d = row.location.distanceTo(apple.location)
            if (a != b) return appleKind != null && d <= SAME_PLACE_M && a.zip(b).all { (x, y) -> x == y }
            return d <= SAME_PLACE_M || (appleKind == null && row.category == null && row.address?.any(Char::isDigit) != true && d <= SAME_AREA_M)
        }

        /**
         * [shown] as it stands, then Apple's places it does not hold yet, at most [limit] rows in all. The kinds are keyed by the
         * row that stays: a shown row takes the kind its Apple twin sent.
         */
        fun merge(shown: List<Place>, apple: Answer, limit: Int = 8): Pair<List<Place>, Map<String, String>> {
            val kinds = LinkedHashMap<String, String>()
            val rows = ArrayList(shown)
            for (a in apple.places) {
                val kind = apple.kinds[a.id]
                val twin = shown.firstOrNull { samePlace(it, a, kind) }
                if (twin == null) rows.add(a)
                if (kind != null) kinds.putIfAbsent((twin ?: a).id, kind)
            }
            return rows.take(limit) to kinds
        }

        /** A suggestion's second line: the kind and the address, or the one that is there. */
        fun subtitle(kind: String?, address: String?): String? {
            val a = address?.trim()?.takeIf { it.isNotEmpty() }
            val k = kind?.trim()?.takeIf { it.isNotEmpty() }
            return when {
                k == null -> a
                a == null -> k
                a.startsWith(k, ignoreCase = true) -> a
                else -> "$k \u00b7 $a"
            }
        }
    }
}
