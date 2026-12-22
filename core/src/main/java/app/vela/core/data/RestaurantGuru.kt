package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.CarriedReviews
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SiteRating
import app.vela.core.model.SiteReview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Restaurant Guru (restaurantguru.com, SPEC 5.11): what Tripadvisor, Foursquare, Facebook, OpenTable
 * and others say about a restaurant, on one page. One search by the restaurant's name at its own point
 * and one page, with no key and no cookie. When the site refuses, that is its answer: nothing else is
 * sent, nothing is shown, and it is left alone for a while.
 */
object RestaurantGuru {
    const val LABEL = "Restaurant Guru"

    /** Compiled in: a pushed bundle can change the search's path and never where it is asked. */
    const val SEARCH_HOST = "search.restaurantguru.com"
    private const val SITE = "https://restaurantguru.com/"

    /** The search's path and query (`Calibration.restaurantGuruPath`). */
    const val DEFAULT_PATH = "/term?q={QUERY}&type=short&geo_point={LAT},{LNG}"

    /** Whether a pushed path can be used: from the root, printable, with the name and the point. Without
     *  the point the site would search around the phone's own address. */
    internal fun usablePath(s: String): Boolean = s.startsWith("/") && s.length <= 1000 && s.all { it.code in 0x21..0x7E } &&
        listOf("{QUERY}", "{LAT}", "{LNG}").all { it in s }

    private const val MAX_BYTES = 6L * 1024 * 1024

    /** An answer is kept this long, also one of "not listed". One that never came, shorter. */
    internal const val KEEP_MS = 24L * 60 * 60_000
    internal const val KEEP_FAILED_MS = 60L * 60_000

    /** A rating from fewer votes than this says nothing and is left out. */
    internal const val MIN_VOTES = 5

    /** A result of the search. */
    internal data class Card(val name: String, val url: String, val address: String?)

    /** A restaurant's page: where it says it is, and what it holds. */
    internal data class Page(val at: LatLng?, val street: String?, val phone: String?, val reviews: CarriedReviews)

    private class Kept(val page: Page?, val onlyOne: Boolean, val until: Long)

    /** Where the search address and the dials come from: the adopted bundle. A test swaps these. */
    @Volatile internal var source: () -> Calibration = { CalibrationStore.latest }
    @Volatile internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }
    @Volatile internal var today: () -> LocalDate = { LocalDate.now() }

    @Volatile private var quietUntil = Long.MIN_VALUE
    private val kept = LinkedHashMap<String, Kept>(16, 0.75f, true)
    private val lock = Mutex()

    internal fun reset() { quietUntil = Long.MIN_VALUE; kept.clear() }

    /** Whether [place] is one the site is asked about at all. */
    fun wanted(place: Place): Boolean = RestaurantGuruMatch.servesFood(place)

    /**
     * What the site says about [place], or null: switched off, pausing, refused, no answer, or no page
     * that is surely the same restaurant. One at a time, two requests at most, and none for a
     * restaurant asked about in the last day, whatever came of it.
     */
    suspend fun fetch(http: OkHttpClient, place: Place): CarriedReviews? = lock.withLock {
        withContext(Dispatchers.IO) {
            val c = source()
            if (c.tune("restaurantGuruOff", 0.0) >= 0.5 || !wanted(place)) return@withContext null
            val key = keyOf(place)
            val held = kept[key]?.takeIf { clock() < it.until }
                ?: if (clock() < quietUntil) return@withContext null else ask(http, c, place).also { remember(key, it) }
            // Asked of the place as it is now: a phone or an address it gained since may settle it.
            held.page?.takeIf { RestaurantGuruMatch.fits(place, it.at, it.street, it.phone, held.onlyOne) }?.reviews
        }
    }

    private fun remember(key: String, k: Kept) {
        kept[key] = k
        if (kept.size > 200) kept.remove(kept.keys.first())
    }

    /** The restaurant by its name and its point to about 100 m, so a list row and a search result of it,
     *  which have two ids, are one. */
    private fun keyOf(p: Place) = p.name.trim().lowercase(Locale.ROOT) + String.format(Locale.US, "|%.3f,%.3f", p.location.lat, p.location.lng)

    private fun ask(http: OkHttpClient, c: Calibration, place: Place): Kept {
        // No cookie goes out or is kept. Nothing is followed and nothing repeated: an answer that sends
        // the phone elsewhere, such as to a page that asks for a human, is a refusal.
        val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).callTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
        val failed = Kept(null, false, clock() + KEEP_FAILED_MS)
        return runCatching {
            val found = get(client, c, searchUrl(c, place), search = true) ?: return failed
            val cards = parseSearch(found)
            val card = RestaurantGuruMatch.pick(place, cards) ?: return Kept(null, false, clock() + KEEP_MS)
            val html = get(client, c, card.url, search = false) ?: return failed
            Kept(parsePage(html, card.url, today()), RestaurantGuruMatch.onlyOne(place, cards, card), clock() + KEEP_MS)
        }.getOrDefault(failed)
    }

    /** One request. Null when there is no answer, and after a refusal the pause has begun. */
    private fun get(client: OkHttpClient, c: Calibration, url: String, search: Boolean): String? {
        val req = Request.Builder().url(url).header("User-Agent", c.userAgent).header("Accept-Language", "en-US,en;q=0.9").header("Referer", SITE)
        if (search) req.header("X-Requested-With", "XMLHttpRequest").header("Accept", "application/json") // the search answers in JSON
        return client.newCall(req.build()).execute().use { r ->
            val src = r.body.takeIf { r.isSuccessful }?.source()
            val body = src?.let { it.request(MAX_BYTES + 1); if (it.buffer.size > MAX_BYTES) null else it.readUtf8() }
            if (refused(r.code, body, search)) { quietUntil = clock() + pauseMs(c); null } else body
        }
    }

    private val WALL = Regex("captcha|suspicious activity|unusual (?:traffic|activity)|not a robot|are (?:you|a) human|you are human", RegexOption.IGNORE_CASE)

    /** The site said no: 403, 429, any 5xx, a redirect, or a page in place of the answer, such as one that
     *  asks whether a person is there. */
    internal fun refused(code: Int, body: String?, search: Boolean): Boolean = when {
        code == 403 || code == 429 || code >= 500 || code in 300..399 -> true
        code !in 200..299 -> false
        body == null -> true
        search -> searchHtml(body).let { it == null || (WALL.containsMatchIn(it) && !it.contains(CARD)) }
        else -> !body.contains(RATINGS) && restaurant(body) == null
    }

    /** How long the site is left alone after it refused. Dial `restaurantGuruPauseMin`, 10 to 1440. */
    internal fun pauseMs(c: Calibration): Long = (c.tune("restaurantGuruPauseMin", 60.0).coerceIn(10.0, 1440.0) * 60_000).toLong()

    internal fun searchUrl(c: Calibration, place: Place): String {
        fun num(x: Double) = String.format(Locale.US, "%.4f", x)
        return "https://$SEARCH_HOST" + c.restaurantGuruPath.replace("{LAT}", num(place.location.lat)).replace("{LNG}", num(place.location.lng))
            .replace("{QUERY}", URLEncoder.encode(place.name.trim(), "UTF-8").replace("+", "%20"))
    }

    // ---- reading ----

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val CARD = "<div class=\"v2 search_row"
    private const val RATINGS = "class=\"wrapper_ratings"
    private val CARD_LINK = Regex("<a href=\"([^\"]+)\"")
    private val CARD_NAME = Regex("suggest-card__title\">([^<]*)<")
    private val CARD_ADDRESS = Regex("suggest-card__address[^\"]*\">\\s*<span>([^<]*)<")

    private fun obj(s: String): JsonObject? = runCatching { json.parseToJsonElement(s) as? JsonObject }.getOrNull()
    private fun JsonObject.text(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
    private fun searchHtml(body: String): String? = ((obj(body) ?: return null)["html"] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** The search's cards in the site's order, nearest first. One without a page on the site is left out. */
    internal fun parseSearch(body: String): List<Card> = searchHtml(body)?.split(CARD)?.drop(1).orEmpty().mapNotNull { c ->
        val url = CARD_LINK.find(c)?.groupValues?.get(1)?.takeIf { it.startsWith(SITE) && it.length > SITE.length } ?: return@mapNotNull null
        val name = CARD_NAME.find(c)?.groupValues?.get(1)?.let(::plain)?.ifEmpty { null } ?: return@mapNotNull null
        Card(name, url.substringBefore('?').substringBefore('#'), CARD_ADDRESS.find(c)?.groupValues?.get(1)?.let(::plain)?.ifEmpty { null })
    }

    private val LD = Regex("<script type=\"application/ld\\+json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)

    /** The page's data about the restaurant itself: the one block with a point. */
    private fun restaurant(html: String): JsonObject? = LD.findAll(html).mapNotNull { obj(it.groupValues[1]) }.firstOrNull { it["geo"] is JsonObject }

    internal fun parsePage(html: String, url: String, today: LocalDate): Page {
        val o = restaurant(html)
        val geo = o?.get("geo") as? JsonObject
        fun coord(k: String) = (geo?.get(k) as? JsonPrimitive)?.content?.trim()?.toDoubleOrNull()
        val lat = coord("latitude"); val lng = coord("longitude")
        return Page(
            at = if (lat != null && lng != null && (lat != 0.0 || lng != 0.0)) LatLng(lat, lng) else null,
            street = (o?.get("address") as? JsonObject)?.text("streetAddress")?.let(::plain),
            phone = o?.text("telephone"),
            reviews = CarriedReviews(LABEL, url, parseRatings(html), parseReviews(html, url, today)),
        )
    }

    private val ROW = Regex("<(?:a|div) class=\"row ([a-z0-9_-]+)")
    private val ROW_NAME = Regex("<p>([^<]*)</p>")
    private val ROW_VALUE = Regex("agency-count\">\\((\\d+(?:\\.\\d+)?)/(\\d+)\\)")
    private val ROW_COUNT = Regex("comments_count\"\\s*>\\s*([\\d,]+)")

    /** Left out: the site's own figure, and Zomato's, which is years old. */
    private val NOT_SHOWN = setOf(LABEL, "Zomato")

    /** Each site's rating, put on five stars (Foursquare rates out of ten), Google's among them. The
     *  page's own total is always 5 and is not read. */
    internal fun parseRatings(html: String): List<SiteRating> {
        val from = html.indexOf(RATINGS).takeIf { it >= 0 } ?: return emptyList()
        val block = html.substring(from, html.indexOf("left_bottom", from).takeIf { it > 0 } ?: minOf(html.length, from + 20_000))
        val rows = ROW.findAll(block).toList()
        return rows.mapIndexedNotNull { i, m ->
            val row = block.substring(m.range.first, rows.getOrNull(i + 1)?.range?.first ?: block.length)
            val v = ROW_VALUE.find(row) ?: return@mapIndexedNotNull null
            val stars = v.groupValues[1].toDouble() / (v.groupValues[2].toInt().takeIf { it > 0 } ?: return@mapIndexedNotNull null) * 5.0
            val count = ROW_COUNT.find(row)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
            SiteRating(siteName(m.groupValues[1], ROW_NAME.find(row)?.groupValues?.get(1)?.let(::plain)), stars, count)
                .takeIf { it.site !in NOT_SHOWN && stars > 0.0 && stars <= 5.0 && (count ?: MIN_VOTES) >= MIN_VOTES }
        }.distinctBy { it.site.lowercase(Locale.ROOT) }
    }

    private val REVIEW = Regex("<div\\b[^>]*\\bclass=\"o_review(?:\\s[^\"]*)?\"[^>]*>")
    private val SCORE = Regex("data-score=\"(\\d+)\"")
    private val AUTHOR = Regex("class=\"user_info__name\"[^>]*>([^<]*)<")
    private val WHEN = Regex("class=\"gr[ae]y\">([^<]*)<")
    private val TEXT = Regex("class=\"text_full[^\"]*\">")
    private val SPAN = Regex("<(/?)span\\b[^>]*>", RegexOption.IGNORE_CASE)
    /** "Food: 5", "Meal type: Dinner", which the page sets behind the text. */
    private val ANSWER = Regex("<span class=\"text_group\">\\s*<span class=\"text_title\">[^<]*</span>\\s*<span>[^<]*</span>\\s*</span>")

    /** The page's few reviews, each with the site it was written on. One without words, stars, an author
     *  or a named site is left out. */
    internal fun parseReviews(html: String, url: String, today: LocalDate): List<SiteReview> {
        val starts = REVIEW.findAll(html).toList()
        return starts.mapIndexedNotNull { i, m ->
            val block = html.substring(m.range.first, starts.getOrNull(i + 1)?.range?.first ?: html.length)
            val t = (TEXT.find(block) ?: return@mapIndexedNotNull null).range.last + 1
            // "29 days ago on Google": when, then where.
            val stamp = WHEN.find(block)?.groupValues?.get(1)?.let(::plain).orEmpty()
            val site = stamp.substringAfterLast(" on ", "").trim().ifEmpty { return@mapIndexedNotNull null }
            SiteReview(
                site = siteName(site, site),
                author = AUTHOR.find(block)?.groupValues?.get(1)?.let(::plain)?.ifEmpty { null } ?: return@mapIndexedNotNull null,
                stars = SCORE.find(m.value)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..5 } ?: return@mapIndexedNotNull null,
                date = dayOf(stamp.substringBeforeLast(" on "), today)?.format(DAY),
                text = plain(ANSWER.replace(block.substring(t, spanEnd(block, t)), " ")).ifEmpty { return@mapIndexedNotNull null },
                url = url,
                via = LABEL,
            )
        }
    }

    /** Where the span opened before [from] ends: its own closing tag, or the end of the box around it. */
    private fun spanEnd(s: String, from: Int): Int {
        val limit = listOf(s.indexOf("<div", from), s.indexOf("</div>", from)).filter { it >= 0 }.minOrNull() ?: s.length
        var depth = 1
        for (m in SPAN.findAll(s, from)) {
            if (m.range.first >= limit) break
            if (m.groupValues[1].isEmpty()) depth++ else depth--
            if (depth == 0) return m.range.first
        }
        return limit
    }

    private val DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
    private val AGO = Regex("^(\\d+|an?|one)\\s+(minute|hour|day|week|month|year)s?\\s+ago$")

    /** "29 days ago" as a day, counted back from [today], since the answer is kept for a day. */
    internal fun dayOf(ago: String, today: LocalDate): LocalDate? {
        val t = ago.trim().lowercase(Locale.ROOT)
        if (t == "today" || t == "just now") return today
        if (t == "yesterday") return today.minusDays(1)
        val m = AGO.find(t) ?: return null
        val n = m.groupValues[1].toLongOrNull() ?: 1L
        return when (m.groupValues[2]) {
            "minute", "hour" -> today
            "day" -> today.minusDays(n)
            "week" -> today.minusWeeks(n)
            "month" -> today.minusMonths(n)
            else -> today.minusYears(n)
        }
    }

    private fun siteName(key: String, stated: String?): String = when (key.trim().lowercase(Locale.ROOT)) {
        "trip", "tripadvisor" -> "Tripadvisor"
        "opentable" -> "OpenTable"
        "restaurant guru", "restaurant-guru", "restaurantguru" -> LABEL
        else -> stated?.ifBlank { null } ?: key.replaceFirstChar { it.uppercase(Locale.ROOT) }
    }

    private val BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val TAG = Regex("<[^>]+>")
    private val SPACE = Regex("[\\s\u00a0]+")

    /** The words of a piece of HTML. A line break stays one. */
    private fun plain(html: String): String = BingPlaces.unescape(TAG.replace(BREAK.replace(html.replace('\n', ' '), "\n"), " "))
        .split('\n').map { SPACE.replace(it, " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    // ---- showing ----

    /**
     * [p] with Google's own rating as the page repeats it, where the place has none. The line on the
     * place page then says where it came from. For a place without Google only; the caller decides.
     */
    fun fillRating(p: Place, r: CarriedReviews): Place {
        val g = r.ratings.firstOrNull { it.site == "Google" } ?: return p
        if (p.rating != null) return p
        val from = p.detailsFrom?.split(", ").orEmpty() + "$LABEL (Google)"
        return p.copy(rating = g.stars, reviewCount = g.count, detailsFrom = from.distinct().joinToString(", "))
    }

    private val SITES = listOf("google", "yelp", "tripadvisor", "opentable", "booking.com")

    /** The order sites are shown in: the ones above, then the others by name. */
    private val siteOrder: Comparator<String> = compareBy<String> { s -> SITES.indexOf(s.lowercase(Locale.ROOT)).let { if (it < 0) SITES.size else it } }.thenBy { it.lowercase(Locale.ROOT) }

    /**
     * The reviews of other sites by site: [listed] (the ones with a link to their own site) and then
     * [carried]. A carried one that is in [google]'s list already is dropped. One that is in [listed]
     * gives it its text when that was cut off, and is not shown twice.
     */
    fun bySite(listed: List<SiteReview>, carried: List<SiteReview>, google: List<String?>): List<Pair<String, List<SiteReview>>> {
        val all = listed.toMutableList()
        val have = google.map(::words)
        for (r in carried) {
            val w = words(r.text)
            if (have.any { sameStart(it, w) }) continue
            val i = all.indexOfFirst { sameStart(words(it.text), w) }
            if (i < 0) all += r else if (all[i].via == null && r.text.length > all[i].text.length + 20) all[i] = all[i].copy(text = r.text)
        }
        return all.groupBy { it.site.lowercase(Locale.ROOT) }.values.map { it.first().site to it }.sortedWith(compareBy(siteOrder) { it.first })
    }

    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private fun words(t: String?) = NOT_WORD.replace(t.orEmpty().lowercase(Locale.ROOT), " ").trim()

    /** The same first 80 letters, or as many as both have. Under 30 ("Great food!") it says nothing. */
    private fun sameStart(a: String, b: String): Boolean = minOf(80, a.length, b.length).let { it >= 30 && a.regionMatches(0, b, 0, it) }
}
