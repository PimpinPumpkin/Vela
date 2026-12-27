package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SiteReview
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/** What Bing Maps lists for a place. A field is null or empty when Bing gives none. */
data class BingDetails(
    val name: String,
    val location: LatLng? = null,
    val address: String? = null,
    val phone: String? = null,
    val website: String? = null,
    /** Day lines in the shape of `Place.hours`, Monday first. */
    val hours: List<String> = emptyList(),
    val rating: Double? = null,
    val ratingCount: Int? = null,
    /** The site the rating is from ("Yelp"). Bing has none of its own. */
    val ratingFrom: String? = null,
    /** The newest few reviews on the card, from the site each one names. */
    val reviews: List<SiteReview> = emptyList(),
    /** The way to more of them, when the card has it. */
    val pages: BingSiteReviews.Pages? = null,
)

/**
 * Bing Maps as a second source for a place's hours, phone, website, address and rating (SPEC 5.9).
 * One page request with no key and no cookie. The reply is an HTML fragment with one `data-entity`
 * JSON per candidate; an answer about a single place also has its card, with the week's hours.
 */
object BingPlaces {
    /** Compiled in: a pushed bundle can change the page's path and never where it is asked. */
    const val HOST = "www.bing.com"

    /** The page's path and query (`Calibration.bingPlacePath`). */
    const val DEFAULT_PATH = "/maps/overlaybfpr?q={QUERY}&localMapView={N}~{W}~{S}~{E}" +
        "&filters=MapCardType%3A%22unknown%22%20direction_partner%3A%22maps%22&cp={LAT}~{LNG}&bmpoint={LAT}%2C{LNG}" +
        "&count=20&ecount=20&first=0&efirst=1&form=MPSRDF&cardType=unknown&cardWidth=424&srs=na&mapsV10=1"

    /** Whether a pushed path can be used: from the root, printable, with the place's name and point. */
    internal fun usablePath(s: String): Boolean = s.startsWith("/") && s.length <= 1000 && s.all { it.code in 0x21..0x7E } &&
        listOf("{QUERY}", "{LAT}", "{LNG}").all { it in s }

    /** A candidate this near the place is that place when the names agree. */
    const val NEAR_M = 75.0

    /** With the same house number and street a candidate may be this far off: the point of an open
     *  listing can sit hundreds of meters from its door. */
    const val SAME_ADDRESS_M = 1000.0

    private const val MAX_BYTES = 4L * 1024 * 1024
    private const val CARD = "class=\"b_lcmgzentitycard\""
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val ENTITY = Regex("""data-entity="([^"]*)"""")
    private val REVIEWS = Regex("""revData="([^"]*)"""")
    private val PHONE = Regex("""aria-label="Phone ([^"]+)"""")
    private val HOURS_ROW = Regex("""<tr>\s*<td>(?:<span[^>]*>)?([A-Za-z]+)(?:</span>)?</td>\s*<td>(.*?)</td>\s*</tr>""", RegexOption.DOT_MATCHES_ALL)
    private val HOURS_RANGE = Regex("""<div class="hrRange">(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
    private val TIME = Regex("""(\d{1,2})(?::(\d{2}))?\s*([ap])\.?m\.?|noon|midnight""")
    private val TAGS = Regex("<[^>]+>")
    private val CHAR_REF = Regex("&(?:#(\\d+)|#x([0-9a-fA-F]+)|(quot|amp|lt|gt|apos|nbsp));")
    private val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    /** Where the request address and the dials come from: the adopted bundle. A test swaps it. */
    @Volatile internal var source: () -> Calibration = { CalibrationStore.latest }
    @Volatile internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    @Volatile private var quietUntil = Long.MIN_VALUE

    /** One page of [BingSiteReviews]: the body, or null when Bing refused, is paused or switched off. */
    suspend fun reviewPage(http: OkHttpClient, path: String): String? = ask(http, "https://$HOST$path")

    internal fun resetPause() { quietUntil = Long.MIN_VALUE }

    /** What is worth asking for: any of the fields people open a place for. */
    fun wanted(p: Place): Boolean =
        !p.permanentlyClosed && p.name.isNotBlank() && !p.id.startsWith("pin:") &&
            (p.hours.size < 2 || p.phone.isNullOrBlank() || p.website.isNullOrBlank() || p.address.isNullOrBlank())

    /** Bing's listing of [place], or null: switched off, pausing, no answer, or no listing that is
     *  surely the same place. */
    suspend fun fetch(http: OkHttpClient, place: Place): BingDetails? = withContext(Dispatchers.IO) {
        ask(http, requestUrl(source(), place))?.let { best(place, parse(it)) }
    }

    private suspend fun ask(http: OkHttpClient, url: String): String? = withContext(Dispatchers.IO) {
        val c = source()
        if (c.tune("bingPlacesOff", 0.0) >= 0.5 || clock() < quietUntil) return@withContext null
        // No cookie goes out or is kept, so Bing cannot tie two places to one phone by one.
        val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).callTimeout(8, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(url).header("User-Agent", c.userAgent)
            .header("Accept-Language", "en-US,en;q=0.9").header("Referer", "https://$HOST/maps").build()
        runCatching {
            client.newCall(req).execute().use { r ->
                if (r.code == 403 || r.code == 429 || r.code >= 500) quietUntil = clock() + pauseMs(c)
                val body = r.body?.takeIf { r.isSuccessful } ?: return@use null
                val src = body.source()
                src.request(MAX_BYTES + 1)
                if (src.buffer.size > MAX_BYTES) null else src.readUtf8().takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    /** How long Bing is left alone after it refused. Dial `bingPlacesPauseMin`, 5 to 1440. */
    internal fun pauseMs(c: Calibration): Long = (c.tune("bingPlacesPauseMin", 30.0).coerceIn(5.0, 1440.0) * 60_000).toLong()

    internal fun requestUrl(c: Calibration, place: Place): String {
        fun num(x: Double) = String.format(Locale.US, "%.6f", x)
        val (lat, lng) = place.location.lat to place.location.lng
        val query = listOfNotNull(place.name, place.address?.takeIf { it.isNotBlank() }).joinToString(" ")
        return "https://$HOST" + c.bingPlacePath.replace("{LAT}", num(lat)).replace("{LNG}", num(lng))
            .replace("{N}", num(lat + BOX_LAT)).replace("{S}", num(lat - BOX_LAT))
            .replace("{E}", num(lng + BOX_LNG)).replace("{W}", num(lng - BOX_LNG))
            .replace("{QUERY}", URLEncoder.encode(query, "UTF-8").replace("+", "%20"))
    }

    private const val BOX_LAT = 0.007
    private const val BOX_LNG = 0.014

    /** The candidate that is [place]: the same business by name, near it or at the same house. */
    internal fun best(place: Place, all: List<BingDetails>): BingDetails? = all.mapNotNull { b ->
        val m = b.location?.distanceTo(place.location) ?: return@mapNotNull null
        val near = m <= NEAR_M || (m <= SAME_ADDRESS_M && sameHouse(place.address, b.address))
        if (near && PlaceNames.same(place.name, b.name)) b to m else null
    }.minByOrNull { it.second }?.first

    private val DIRECTIONS = setOf("n", "s", "e", "w", "north", "south", "east", "west")

    /** The same house number and first naming word of the street, so "620 G St" and "620 G Street",
     *  and "100 N Main St" and "100 Main St", agree. */
    internal fun sameHouse(a: String?, b: String?): Boolean {
        fun key(s: String?): List<String>? {
            val words = s?.substringBefore(',')?.lowercase(Locale.ROOT)?.split(' ', '.')?.filter { it.isNotEmpty() } ?: return null
            if (words.size < 2 || !words[0][0].isDigit()) return null
            return listOf(words[0], words.drop(1).firstOrNull { it !in DIRECTIONS } ?: words[1])
        }
        return key(a)?.let { it == key(b) } == true
    }

    /** Every candidate in the reply, Bing's own first. Empty on anything unreadable. */
    fun parse(html: String): List<BingDetails> {
        val card = html.takeIf { it.contains(CARD) }
        return ENTITY.findAll(html).filter { it.groupValues[1].isNotBlank() }.mapIndexedNotNull { i, m ->
            runCatching { parseEntity(unescape(m.groupValues[1]), card.takeIf { i == 0 }) }.getOrNull()
        }.toList()
    }

    private fun parseEntity(raw: String, card: String?): BingDetails? {
        val root = json.parseToJsonElement(raw) as? JsonObject ?: return null
        val e = root["entity"] as? JsonObject ?: return null
        fun text(k: String) = (e[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        val name = text("title") ?: return null
        val point = root["routablePoint"] as? JsonObject
        fun coord(k: String) = (point?.get(k) as? JsonPrimitive)?.doubleOrNull
        val lat = coord("latitude"); val lng = coord("longitude")
        val rating = (e["ratingValue"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0.0 && it <= 5.0 }
        val reviews = card?.let { c -> runCatching { cardReviews(c) }.getOrNull() }.orEmpty()
        return BingDetails(
            name = name,
            location = if (lat != null && lng != null) LatLng(lat, lng) else null,
            address = text("address"),
            phone = card?.let { PHONE.find(it) }?.let { unescape(it.groupValues[1]) } ?: text("phone"),
            website = text("website")?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
            hours = card?.let(::weekHours)
                ?: if (text("openHoursText") == ALL_DAY) DAYS.map { "$it: $ALL_DAY" } else emptyList(),
            rating = rating,
            ratingCount = rating?.let { count(text("ratingCount")) },
            ratingFrom = rating?.let { text("ratingSourceName") },
            reviews = reviews,
            pages = card?.let { c -> runCatching { BingSiteReviews.plan(c, reviews, System.currentTimeMillis()) }.getOrNull() },
        )
    }

    /** The card's reviews, three at most in the replies seen, each cut at about 200 characters by
     *  Bing. Its stars are out of ten. One without text, stars, a site or a link is left out. */
    internal fun cardReviews(card: String): List<SiteReview> = reviewData(card)?.let(::reviewsOf).orEmpty()

    /** The reviews data in a card, in the page piece of a site's first request, or alone as JSON. */
    internal fun reviewData(body: String): JsonObject? = runCatching {
        val raw = if (body.trimStart().startsWith("{")) body else REVIEWS.find(body)?.let { unescape(it.groupValues[1]) }
        raw?.let { json.parseToJsonElement(it) as? JsonObject }
    }.getOrNull()

    internal fun reviewsOf(root: JsonObject): List<SiteReview> {
        fun JsonObject.at(k: String) = this[k] as? JsonObject
        fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        val site = root.at("Provider")?.text("Name")
        return (root.at("Reviews")?.get("Values") as? JsonArray).orEmpty().mapNotNull { v ->
            val o = v as? JsonObject ?: return@mapNotNull null
            val r = o.at("Rating") ?: return@mapNotNull null
            val ten = (r["ReviewRating"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            SiteReview(
                site = r.text("ProviderName") ?: site ?: return@mapNotNull null,
                author = r.text("ReviewerName") ?: return@mapNotNull null,
                stars = Math.round(ten / 2.0).toInt().takeIf { it in 1..5 } ?: return@mapNotNull null,
                date = r.text("ReviewTimeStamp"),
                text = o.text("Text") ?: return@mapNotNull null,
                // Tripadvisor's links come as http.
                url = o.at("FullReviewLink")?.text("Url")?.let { if (it.startsWith("http://")) "https://" + it.substring(7) else it }
                    ?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null,
            )
        }
    }

    /** The card's hours table, which starts at today, as Monday-first day lines. Null unless it
     *  names all seven days: a missing day is unknown, not closed. */
    private fun weekHours(card: String): List<String>? {
        val byDay = HashMap<String, String>()
        for (row in HOURS_ROW.findAll(card)) {
            val day = DAYS.firstOrNull { it.equals(row.groupValues[1], ignoreCase = true) } ?: continue
            byDay[day] = HOURS_RANGE.findAll(row.groupValues[2])
                .map { range(unescape(it.groupValues[1].replace(TAGS, "")).trim()) }.joinToString(", ").ifEmpty { "Closed" }
        }
        return DAYS.map { d -> "$d: " + (byDay[d] ?: return null) }
    }

    private const val ALL_DAY = "Open 24 hours"

    /** "7 a.m. - 10 p.m." in the style the hours parser reads. Any other text stays as written. */
    internal fun range(t: String): String {
        if (t.contains("24 hours", ignoreCase = true)) return ALL_DAY
        if (t.equals("closed", ignoreCase = true)) return "Closed"
        val times = TIME.findAll(t.lowercase(Locale.ROOT)).map { m ->
            when (m.value) {
                "noon" -> "12 PM"
                "midnight" -> "12 AM"
                else -> m.groupValues[1] + m.groupValues[2].let { if (it.isEmpty() || it == "00") "" else ":$it" } +
                    if (m.groupValues[3] == "p") " PM" else " AM"
            }
        }.toList()
        return if (times.size == 2) "${times[0]}\u2013${times[1]}" else t
    }

    /** "305" is 305, "3.8K" is 3800. */
    private fun count(s: String?): Int? {
        val t = s?.replace(",", "") ?: return null
        return if (t.endsWith("K", ignoreCase = true)) t.dropLast(1).toDoubleOrNull()?.times(1000)?.toInt() else t.toIntOrNull()
    }

    internal fun unescape(s: String): String = CHAR_REF.replace(s) { m ->
        fun char(cp: Int?) = cp?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
        when {
            m.groupValues[1].isNotEmpty() -> char(m.groupValues[1].toIntOrNull())
            m.groupValues[2].isNotEmpty() -> char(m.groupValues[2].toIntOrNull(16))
            else -> when (m.groupValues[3]) { "quot" -> "\""; "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "apos" -> "'"; else -> " " }
        }
    }

    /**
     * [p] with its empty fields filled from [b]. Nothing already there is replaced. Unchanged when
     * [b] adds nothing; otherwise [Place.detailsFrom] names the source, with the site a rating is from.
     */
    fun fill(p: Place, b: BingDetails): Place {
        val rate = p.rating == null && b.rating != null
        val q = p.copy(
            address = p.address?.ifBlank { null } ?: b.address ?: p.address,
            phone = p.phone?.ifBlank { null } ?: b.phone ?: p.phone,
            website = p.website?.ifBlank { null } ?: b.website ?: p.website,
            hours = if (p.hours.size < 2 && b.hours.size == 7) b.hours else p.hours,
            rating = p.rating ?: b.rating,
            reviewCount = if (rate) b.ratingCount else p.reviewCount,
        )
        return if (q == p) p else q.copy(detailsFrom = listOfNotNull("Bing", b.ratingFrom.takeIf { rate }).distinct().joinToString(", "))
    }
}
