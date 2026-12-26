package app.vela.core.placedata

import app.vela.core.VelaConfig
import app.vela.core.data.OfflineRank
import app.vela.core.model.LatLng
import app.vela.core.model.MenuItem
import app.vela.core.model.MenuSection
import app.vela.core.model.distanceTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.Currency
import java.util.Locale
import java.util.concurrent.TimeUnit

/** A menu found outside Google: [sections] (a full menu, from [provider]), and/or a page or PDF to open ([link]). */
data class ExtraMenu(val sections: List<MenuSection> = emptyList(), val provider: String? = null, val link: String? = null) {
    val hasMenu: Boolean get() = sections.isNotEmpty() || link != null
}

/**
 * Wolt, a food delivery service: its city feed lists every restaurant that delivers to a point with name,
 * position and currency, and one more request is a restaurant's whole menu with prices. Both are what
 * wolt.com itself asks, without a key. A place is found by matching the feed on name and position.
 */
object WoltMenu {
    const val LABEL = "Wolt"
    /** The venue must stand this close to the place. */
    const val MAX_DISTANCE_M = 150.0
    private const val API = "https://consumer-api.wolt.com/"
    private val json = Json { ignoreUnknownKeys = true }

    data class Venue(val name: String, val slug: String, val location: LatLng, val currency: String?)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    fun feedUrl(at: LatLng): String = String.format(Locale.US, "%sv1/pages/restaurants?lat=%.5f&lon=%.5f", API, at.lat, at.lng)
    fun assortmentUrl(slug: String): String = "${API}consumer-api/consumer-assortment/v1/venues/slug/${enc(slug)}/assortment"

    /** Every venue of a feed reply. */
    fun parseFeed(body: String): List<Venue> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull().obj() ?: return emptyList()
        return root["sections"].arr().orEmpty().flatMap { it.obj()?.get("items").arr().orEmpty() }.mapNotNull { item ->
            val v = item.obj()?.get("venue").obj() ?: return@mapNotNull null
            val name = v["name"].str()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val slug = v["slug"].str()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val loc = v["location"].arr()?.let { a -> a.getOrNull(1).num()?.let { la -> a.getOrNull(0).num()?.let { lo -> LatLng(la, lo) } } } ?: return@mapNotNull null
            Venue(name, slug, loc, v["currency"].str())
        }
    }

    /** The venue that is the place: the nearest within [MAX_DISTANCE_M] whose name matches ([MenuSources.sameName]). */
    fun pick(name: String, at: LatLng, venues: List<Venue>): Venue? =
        venues.filter { it.location.distanceTo(at) <= MAX_DISTANCE_M && MenuSources.sameName(name, it.name) }.minByOrNull { it.location.distanceTo(at) }

    /** One section per category that holds items (a subcategory is a section of its own), items in Wolt's order; a price is `kr 290` / `NOK 290` / `$12.50` by [currency]. */
    fun parseAssortment(body: String, currency: String?, locale: Locale = Locale.getDefault()): List<MenuSection> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull().obj() ?: return emptyList()
        val items = root["items"].arr().orEmpty().mapNotNull { it.obj() }.mapNotNull { o ->
            val id = o["id"].str() ?: return@mapNotNull null
            val name = o["name"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            id to MenuItem(name, o["description"].str()?.trim()?.takeIf { it.isNotEmpty() }, o["price"].num()?.let { price(it, currency, locale) })
        }.toMap()
        fun section(title: String?, ids: List<String>?): MenuSection? {
            val list = ids.orEmpty().mapNotNull { items[it] }
            return if (title.isNullOrBlank() || list.isEmpty()) null else MenuSection(title.trim(), list)
        }
        return root["categories"].arr().orEmpty().mapNotNull { it.obj() }.flatMap { c ->
            listOfNotNull(section(c["name"].str(), c["item_ids"].arr()?.mapNotNull { it.str() })) +
                c["subcategories"].arr().orEmpty().mapNotNull { it.obj() }.mapNotNull { s -> section(s["name"].str(), s["item_ids"].arr()?.mapNotNull { it.str() }) }
        }
    }

    internal fun price(minor: Double, currency: String?, locale: Locale): String {
        val cur = currency?.let { runCatching { Currency.getInstance(it) }.getOrNull() }
        val digits = cur?.defaultFractionDigits?.coerceAtLeast(0) ?: 2
        var v = java.math.BigDecimal.valueOf(minor).movePointLeft(digits)
        v = if (v.stripTrailingZeros().scale() <= 0) v.setScale(0, java.math.RoundingMode.HALF_UP) else v.setScale(digits, java.math.RoundingMode.HALF_UP)
        val sym = cur?.getSymbol(locale) ?: currency.orEmpty()
        return if (sym.isEmpty()) v.toPlainString() else if (sym.length <= 1) sym + v.toPlainString() else "$sym ${v.toPlainString()}"
    }
}

/** A restaurant's own web page: the link to its menu page (or menu PDF) found on its home page. */
object SiteMenu {
    private val ANCHOR = Regex("""<a\s[^>]*?href=["']([^"']+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val WORD = Regex("(meny|menu|menü|spisekart|spiskort|matmeny|menykart|speisekarte|speisen|jidelni|jídelní|carta|cardapio|cardápio|lunsj|lunch|a-la-carte|alacarte)", RegexOption.IGNORE_CASE)
    private val EXACT = Regex("(meny|menyen|menu|menus|menyer|menü|spisekart|spisekartet|matmeny|menykart|speisekarte|speisen|jidelni-listek|carta|our-menu|vare-menyer|food-menu)")
    private val SEASONAL = Regex("(jule|julebord|nyttaar|nyttår|christmas|påske|paaske|daily|dagens|barne|kids|catering|selskap|gavekort|vin|drikke|bar-)", RegexOption.IGNORE_CASE)

    /**
     * The best menu link on [html] (the page at [base]): a `.pdf` or same-site page whose path or link text names a menu. A page named exactly "meny"/"menu" wins, then the
     * shortest path; seasonal, daily, kids' and drink menus are left out (a chain's page for another branch's daily menu is no answer). An in-page `#meny` section answers
     * `base#meny`; a [base] whose own path names a menu is the link itself. Null when the page names none.
     */
    fun find(base: String, html: String): String? {
        val host = hostOf(base) ?: return null
        if (WORD.containsMatchIn(runCatching { URI(base).path.orEmpty() }.getOrDefault(""))) return base
        val baseNoFrag = base.substringBefore('#').trimEnd('/')
        val found = LinkedHashMap<String, Int>()
        for (m in ANCHOR.findAll(html.take(MAX_HTML))) {
            val href = m.groupValues[1].trim().replace("&amp;", "&")
            if (href.startsWith("mailto:") || href.startsWith("tel:") || href.startsWith("javascript:")) continue
            val text = m.groupValues[2].replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().lowercase()
            val abs = runCatching { URI(base).resolve(href).toString() }.getOrNull() ?: continue
            val noFrag = abs.substringBefore('#')
            val frag = abs.substringAfter('#', "")
            val path = runCatching { URI(abs).path.orEmpty() }.getOrDefault("").lowercase()
            val pdf = path.endsWith(".pdf")
            val named = WORD.containsMatchIn(path) || (text.length <= 24 && WORD.containsMatchIn(text))
            if (!named) continue
            if (!pdf && hostOf(abs)?.let { sameSite(it, host) } != true) continue
            val inPage = noFrag.trimEnd('/') == baseNoFrag
            if (inPage && !(frag.isNotEmpty() && WORD.containsMatchIn(frag))) continue
            val last = path.trimEnd('/').substringAfterLast('/').removeSuffix(".pdf")
            var score = 100 + path.length + (if (inPage) 40 else 0)
            if (EXACT.matches(last)) score -= 100
            if (SEASONAL.containsMatchIn(path) || SEASONAL.containsMatchIn(text)) continue
            if (pdf) score += 20
            found.putIfAbsent(abs, score)
        }
        return found.minByOrNull { it.value }?.key
    }

    private const val MAX_HTML = 1_500_000
    private fun hostOf(url: String) = runCatching { URI(url).host }.getOrNull()?.removePrefix("www.")?.lowercase()?.takeIf { it.isNotBlank() }
    private fun sameSite(a: String, b: String) = a == b || a.endsWith(".$b") || b.endsWith(".$a")
}

/** Gets a page or an answer as text, null on any failure. */
fun interface MenuHttp {
    suspend fun get(url: String): String?
}

/**
 * Menus for a place with Google switched off: Wolt's whole menu, else the menu link on the restaurant's own
 * website. One lookup per place while the app runs (a miss is asked again after [MISS_MS]), the Wolt feed once
 * per area of about 2 km, one request at a time.
 */
class MenuSources(private val http: MenuHttp, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()
    private val feeds = lru<String, Pair<Long, List<WoltMenu.Venue>>>(24)
    private val answers = lru<String, Pair<Long, ExtraMenu>>(60)
    private val feedFailedAt = HashMap<String, Long>()

    /** Requests made so far (tests and diagnostics). */
    @Volatile var requests = 0
        private set

    /**
     * The Wolt venue that is the place, from the cached or newly asked area feed only (one request per ~2 km cell, shared by every row of a list); no menu and no website is
     * fetched. This is what a list row may know without a page request. Null when none matches or the feed failed (a failed feed is asked again after [MISS_MS]).
     */
    suspend fun areaVenue(name: String, at: LatLng): WoltMenu.Venue? = lock.withLock { venuesAt(at)?.let { WoltMenu.pick(name, at, it) } }

    private suspend fun venuesAt(at: LatLng): List<WoltMenu.Venue>? {
        val cell = "${Math.round(at.lat * 50)}|${Math.round(at.lng * 50)}"
        feeds[cell]?.let { (t, v) -> if (now() - t < FEED_TTL_MS) return v }
        if (feedFailedAt[cell]?.let { now() - it < MISS_MS } == true) return null
        requests++
        val v = http.get(WoltMenu.feedUrl(at))?.let { WoltMenu.parseFeed(it) }
        if (v == null) feedFailedAt[cell] = now() else feeds[cell] = now() to v
        return v
    }

    suspend fun lookup(name: String, at: LatLng, website: String?, useWolt: Boolean = true): ExtraMenu = lock.withLock {
        val key = "${plain(name)}|${Math.round(at.lat * 2000)}|${Math.round(at.lng * 2000)}"
        answers[key]?.let { (t, e) -> if (e.hasMenu || now() - t < MISS_MS) return e }
        val e = find(name, at, website, useWolt)
        answers[key] = now() to e
        e
    }

    private suspend fun find(name: String, at: LatLng, website: String?, useWolt: Boolean): ExtraMenu {
        val venue = if (useWolt) venuesAt(at)?.let { WoltMenu.pick(name, at, it) } else null
        if (venue != null) {
            requests++
            val sections = http.get(WoltMenu.assortmentUrl(venue.slug))?.let { WoltMenu.parseAssortment(it, venue.currency) }.orEmpty()
            if (sections.isNotEmpty()) return ExtraMenu(sections, WoltMenu.LABEL)
        }
        val site = website?.takeIf { it.startsWith("http", ignoreCase = true) && !SOCIAL.any { s -> it.contains(s) } } ?: return ExtraMenu()
        requests++
        return ExtraMenu(link = http.get(site)?.let { SiteMenu.find(site, it) })
    }

    companion object {
        const val MISS_MS = 30L * 60 * 1000

        /** An area's Wolt feed (3 to 4 MB of JSON in Berlin, kept as a small venue list) is kept this long per ~2 km cell, in memory; 24 cells. */
        const val FEED_TTL_MS = 12L * 60 * 60 * 1000
        private val SOCIAL = listOf("facebook.com", "instagram.com", "linktr.ee", "wixsite.com")

        private val GENERIC = setOf("restaurant", "restaurante", "restaurang", "restauranten", "as", "da", "ab", "inc", "oslo", "the", "og", "and", "bar", "cafe", "kafe", "pizza", "grill", "kebab", "street", "food", "kitchen", "kjokken")

        /** Whether two names are one business: equal once filler words go, or one's words all appear in the other's ("Honsan Restaurant" / "Honsan", "La Moon" / "LA-Moon AS"). */
        fun sameName(a: String, b: String): Boolean {
            fun words(s: String) = plain(s).split(' ').filter { it.isNotEmpty() && it !in GENERIC }.toSet()
            val x = words(a); val y = words(b)
            if (x.isEmpty() || y.isEmpty()) return plain(a) == plain(b) && plain(a).isNotEmpty()
            return x == y || (x.size >= 1 && y.containsAll(x) && x.any { it.length >= 3 }) || (y.size >= 1 && x.containsAll(y) && y.any { it.length >= 3 })
        }

        private fun <K, V> lru(max: Int) = object : LinkedHashMap<K, V>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > max
        }

        /** A name in plain lower-case words without accents or punctuation. */
        private fun plain(name: String): String = NOT_WORD.split(OfflineRank.fold(name).replace("'", "").replace("\u2019", "").replace("&", " and ")).filter { it.isNotEmpty() }.joinToString(" ")
        private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

        /** The app's transport: Vela's own name, short timeouts, at most 16 MB (a big city's feed is 4 MB). */
        fun http(base: OkHttpClient): MenuHttp {
            val client = base.newBuilder().callTimeout(15, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
            return MenuHttp { url ->
                withContext(Dispatchers.IO) {
                    runCatching {
                        client.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { r ->
                            val body = r.body
                            if (!r.isSuccessful || body == null || body.contentLength() > MAX_BYTES) null
                            else body.source().let { s -> if (s.request(MAX_BYTES + 1)) null else s.buffer.readUtf8() }
                        }
                    }.getOrNull()
                }
            }
        }

        private const val MAX_BYTES = 16L * 1024 * 1024
    }
}

private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.doubleOrNull
