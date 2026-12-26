package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.util.scan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.net.URLEncoder

/**
 * Bing web place card, keyless: a GET of `/maps/overlaybfpr` answers with an HTML fragment (about
 * 100 to 400 KB) holding one `data-entity` JSON per candidate. A single-place answer ALSO carries
 * the full card for the FIRST candidate only (weekly hours table, description, review snippets,
 * photo carousel); a list answer carries entity data only. Bing's first card is often a different
 * place of the same name, so the caller must run [PlaceMatcher] before using any of it.
 */
object BingPlaceCard {
    /** Compiled in: a pushed bundle can change the page's path and never where it is asked. */
    const val HOST = "https://www.bing.com"

    /** The page's path and query (`Calibration.bingPlacePath`). */
    const val DEFAULT_PATH = "/maps/overlaybfpr?q={QUERY}&localMapView={N}~{W}~{S}~{E}" +
        "&filters=MapCardType%3A%22unknown%22%20direction_partner%3A%22maps%22&cp={LAT}~{LNG}&bmpoint={LAT}%2C{LNG}" +
        "&count=20&ecount=20&first=0&efirst=1&form=MPSRDF&cardType=unknown&cardWidth=424&srs=na&suppressBrandBundle=1&mapsV10=1"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val ENTITY = Regex("""data-entity="([^"]*)"""")
    private val REV_DATA = Regex("""revData="([^"]*)"""")
    private val HOURS_ROW = Regex("""<tr>\s*<td>(?:<span[^>]*>)?([A-Za-z]+)(?:</span>)?</td>\s*<td>(.*?)</td>\s*</tr>""", RegexOption.DOT_MATCHES_ALL)
    private val HOURS_RANGE = Regex("""<div class="hrRange">(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
    private val DESCRIPTION = Regex("""ed_entity_desc_text">(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
    private val PHONE = Regex("""aria-label="Phone ([^"]+)"""")
    private val PHOTO_ID = Regex("""(?:th/id/|th\?id=)(OLC\.[^&?"'\s]+)""")
    private val TIME = Regex("""(\d{1,2})(?::(\d{2}))?\s*([ap])\.?m\.?|noon|midnight""")
    private val CLOSED_WORDS = Regex("permanently closed|location closed|closed permanently", RegexOption.IGNORE_CASE)
    private val TAGS = Regex("<[^>]+>")
    // The card's "Menu" and "Book" buttons: `<a role="button" aria-label="Menu" ... href="https://...">`.
    private val ACTION_BUTTON = Regex("""<a[^>]*role="button"[^>]*aria-label="(Menu|Book)"[^>]*href="(https?://[^"]+)"""")
    // The class attribute, not the bare word: the answer's inline stylesheet names both card classes
    // (`.b_loccardans .b_lcmgzinfocard{...}`), so a bare search found the stylesheet and the carousel came back empty.
    private const val AMENITIES_CARD = "data-card=\"LocalMagazineCard.Amenities\""
    private val AMENITY_ROW = Regex("""<span title="[^"]*">(<svg.*?</svg>)<span>([^<]+)</span></span>""", RegexOption.DOT_MATCHES_ALL)
    private const val ENTITY_CARD = "class=\"b_lcmgzentitycard\""
    private const val INFO_CARD = "class=\"b_lcmgzinfocard\""

    /**
     * [utcOffsetMin] is the place's own offset in minutes east of UTC (Bing's `UTC=` client-clock cookie, which its "Closed now, opens at"
     * text is judged on); left out of the cookie when the place's zone is unknown, never a fixed guess.
     */
    fun request(query: String, at: LatLng, utcOffsetMin: Int? = null): PlaceRequest {
        fun f6(x: Double) = String.format(java.util.Locale.US, "%.6f", x)
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val (la, ln, d) = Triple(at.lat, at.lng, 0.007)
        val url = HOST + PlaceSources.calibration().bingPlacePath
            .replace("{LAT}", f6(la)).replace("{LNG}", f6(ln))
            .replace("{N}", f6(la + d)).replace("{S}", f6(la - d)).replace("{W}", f6(ln - 2 * d)).replace("{E}", f6(ln + 2 * d))
            .replace("{QUERY}", enc(query))
        return PlaceRequest(url, mapOf(
            "Accept-Language" to "en-US,en;q=0.9", "Accept" to "*/*", "User-Agent" to BROWSER_UA,
            "Referer" to "$HOST/maps/search?q=" + enc(query),
            "Cookie" to "mapc=rm=1; SRCHHPGUSR=PREFCOL=0&BRW=XW&BRH=M&CW=1680&CH=916&SCW=1680&SCH=916&DPR=1.0" + (utcOffsetMin?.let { "&UTC=$it" } ?: ""),
        ))
    }

    suspend fun search(http: PlaceHttp, query: String, at: LatLng, utcOffsetMin: Int? = null): List<ParsedPlace> =
        http.fetch(request(query, at, utcOffsetMin))?.let { parse(it) } ?: emptyList()

    /** Every candidate in the fragment, Bing's first card first. Empty on anything unreadable. */
    fun parse(html: String): List<ParsedPlace> {
        val fullCard = html.contains(ENTITY_CARD)
        return ENTITY.scan(html).filter { it.groupValues[1].isNotBlank() }.mapIndexedNotNull { i, m ->
            runCatching { parseEntity(unescape(m.groupValues[1]), if (i == 0 && fullCard) html else null) }.getOrNull()
        }.toList()
    }

    private fun parseEntity(raw: String, card: String?): ParsedPlace? {
        val root = json.parseToJsonElement(raw).obj() ?: return null
        val e = root["entity"].obj() ?: return null
        val name = e["title"].str()?.takeIf { it.isNotBlank() } ?: return null
        val pt: JsonObject? = root["routablePoint"].obj()
        val location = pt?.let { p -> p["latitude"].num()?.let { la -> p["longitude"].num()?.let { ln -> LatLng(la, ln) } } }
        val status = e["openHoursText"].str()
        val closed = e["isPermanentlyClosed"].bool() || (status != null && CLOSED_WORDS.containsMatchIn(status))
        val rating = e["ratingValue"].num()?.takeIf { it.isFinite() && it > 0.0 }?.let { RatingInfo(it, parseCount(e["ratingCount"].str()), e["ratingSourceName"].str(), true) }

        var hours = if (status == HoursText.ALL_DAY) HoursText.lines(List(7) { listOf(HoursText.ALL_DAY) }) else emptyList()
        var description: String? = null
        var reviews = emptyList<ReviewSnippet>()
        var providerTotals = emptyList<app.vela.core.model.ProviderTotal>()
        var photos = e["imageUrl"].str()?.takeIf { it.isNotEmpty() }?.let { listOf(normalizePhotoUrl(it)) } ?: emptyList()
        var phone = e["phone"].str()
        if (card != null) {
            weekHours(card)?.let { hours = it }
            description = DESCRIPTION.find(card)?.groupValues?.get(1)?.let { unescape(it.replace(TAGS, "")).trim() }?.ifEmpty { null }
            val rev = parseRevData(card)
            reviews = rev.first; providerTotals = rev.second
            if (providerTotals.isEmpty()) rating?.let { r ->
                r.provider?.takeIf { it.isNotBlank() }?.let { providerTotals = listOf(app.vela.core.model.ProviderTotal(it, r.value, r.count)) }
            }
            carouselPhotos(card).takeIf { it.isNotEmpty() }?.let { photos = it }
            PHONE.find(card)?.groupValues?.get(1)?.let { phone = it }
        }
        var menuUrl: String? = null
        val links = ArrayList<PartnerLink>()
        if (card != null) for (m in ACTION_BUTTON.scan(card)) {
            val url = unescape(m.groupValues[2])
            if (m.groupValues[1] == "Menu") { if (menuUrl == null) menuUrl = url } else if (links.isEmpty()) links += PartnerLink(1, url)
        }
        return ParsedPlace(
            features = card?.let { AboutFromSources.fromBing(amenityLabels(it)) } ?: emptyMap(),
            source = PlaceDataSource.BING, name = name, location = location, address = e["address"].str(),
            phone = phone, website = e["website"].str(), category = e["primaryCategoryName"].str(), hours = hours,
            statusText = status, rating = rating, reviews = reviews, photoUrls = photos, description = description,
            permanentlyClosed = closed, temporarilyClosed = status?.contains("temporarily closed", ignoreCase = true) == true,
            menuUrl = menuUrl, partnerLinks = links, listingId = e["id"].str(), providerTotals = providerTotals,
        )
    }

    /** The labels the card's "Details" block marks with a check (every item seen was a check; another icon is skipped). */
    internal fun amenityLabels(card: String): List<String> {
        val start = card.indexOf(AMENITIES_CARD).takeIf { it >= 0 } ?: return emptyList()
        val end = card.indexOf("data-card=\"", start + AMENITIES_CARD.length).takeIf { it > 0 } ?: card.length
        return AMENITY_ROW.scan(card.substring(start, end))
            .filter { it.groupValues[1].contains("checkmark") }.map { unescape(it.groupValues[2]).trim() }.filter { it.isNotEmpty() }.toList()
    }

    /** The card's hours table (today first on the page) as Monday-first day lines. */
    private fun weekHours(card: String): List<String>? {
        val perDay = HoursText.DAYS.associateWith { ArrayList<String>() }
        var rows = 0
        for (m in HOURS_ROW.scan(card)) {
            val day = HoursText.DAYS.firstOrNull { it.equals(m.groupValues[1], ignoreCase = true) } ?: continue
            HOURS_RANGE.findAll(m.groupValues[2]).forEach { r -> perDay.getValue(day) += rangeText(unescape(r.groupValues[1].replace(TAGS, "")).trim()) }
            rows++
        }
        return if (rows == 0) null else HoursText.lines(HoursText.DAYS.map { perDay.getValue(it) })
    }

    /** "7 a.m. - 10 p.m." to "7 AM–10 PM"; "Open 24 hours" and "Closed" pass through, anything else stays as written. */
    internal fun rangeText(t: String): String {
        if (t.contains("24 hours", ignoreCase = true)) return HoursText.ALL_DAY
        if (t.equals("closed", ignoreCase = true)) return "Closed"
        val times = TIME.findAll(t.lowercase()).map { m ->
            when (m.value) {
                "noon" -> 12 * 3600
                "midnight" -> 0
                else -> (m.groupValues[1].toInt() % 12 + if (m.groupValues[3] == "p") 12 else 0) * 3600 + (m.groupValues[2].toIntOrNull() ?: 0) * 60
            }
        }.toList()
        return if (times.size == 2) "${HoursText.clock(times[0])}–${HoursText.clock(times[1])}" else t
    }

    /** Reviews plus the provider's own totals from the card's `revData`. Bing's per-review rating is 0..10, halved. */
    private fun parseRevData(card: String): Pair<List<ReviewSnippet>, List<app.vela.core.model.ProviderTotal>> {
        val root = revDataOf(card) ?: return emptyList<ReviewSnippet>() to emptyList()
        return parseRev(root)
    }

    /** The card's `revData` attribute as JSON. Optional extra: an empty or cut-off one is null and must cost the reviews only, not the whole place. */
    internal fun revDataOf(card: String): JsonObject? {
        val raw = REV_DATA.find(card)?.groupValues?.get(1) ?: return null
        return runCatching { json.parseToJsonElement(unescape(raw)).obj() }.getOrNull()
    }

    /** The reviews and provider totals of one `revData` object: the card's own. */
    internal fun parseRev(root: JsonObject): Pair<List<ReviewSnippet>, List<app.vela.core.model.ProviderTotal>> {
        val reviewsObj = root["Reviews"].obj()
        val provider = root["Provider"].obj()
        val providerName = normalizeProvider(provider?.get("Name").str())
        val totals = providerName?.takeIf { it.isNotBlank() }?.let { pn ->
            val avg = provider?.get("AverageRating").num()?.let { if (it > 5.0) it / 2.0 else it }
            listOf(app.vela.core.model.ProviderTotal(pn, avg, provider?.get("ReviewCount").num()?.toInt()))
        } ?: emptyList()
        val values = reviewsObj?.get("Values").arr() ?: return emptyList<ReviewSnippet>() to totals
        val reviews = values.mapNotNull { v ->
            val o = v.obj() ?: return@mapNotNull null
            val text = o["Text"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val r = o["Rating"].obj()
            val link = o["FullReviewLink"].obj()
            val url = link?.get("Url").str()?.takeIf { isWebLink(it) }
            val uid = link?.get("UniqueId").obj()?.get("K").num()?.toLong()?.toString()
                ?: link?.get("UniqueId").str()
            ReviewSnippet(
                text, r?.get("ReviewRating").num()?.let { it / 2.0 }, r?.get("ReviewerName").str(), r?.get("ReviewTimeStamp").str(),
                provider = normalizeProvider(r?.get("ProviderName").str()) ?: providerName,
                reviewId = reviewIdOf(url) ?: uid,
                fullReviewUrl = url,
                isPreview = url != null,
            )
        }
        return reviews to totals
    }

    /** Normalizes Bing publisher labels (`Booking` -> `Booking.com`, `TripAdvisor` -> `Tripadvisor`, etc.) so cross-provider merges never split one source in two. */
    internal fun normalizeProvider(raw: String?): String? {
        val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when (t.lowercase(java.util.Locale.ROOT)) {
            "booking", "booking.com" -> "Booking.com"
            "hotels", "hotels.com" -> "Hotels.com"
            "tripadvisor", "trip advisor" -> "Tripadvisor"
            "opentable" -> "OpenTable"
            "yelp" -> "Yelp"
            "expedia" -> "Expedia"
            "foursquare" -> "Foursquare"
            "zomato" -> "Zomato"
            else -> t
        }
    }

    /** Bing's `/th/id/OLC.*` path returns HTTP 404 placeholders; `/th?id=OLC.*` serves the real JPEG. */
    internal fun normalizePhotoUrl(url: String): String {
        val idx = url.indexOf("/th/id/OLC.")
        if (idx < 0) return url
        val after = url.substring(idx + "/th/id/".length)
        val q = after.indexOf('?')
        return if (q < 0) url.substring(0, idx) + "/th?id=" + after
        else url.substring(0, idx) + "/th?id=" + after.substring(0, q) + "&" + after.substring(q + 1)
    }

    /** The stable review id inside a provider link (Yelp `hrid=`, Tripadvisor `r<digits>`), when it carries one. */
    internal fun reviewIdOf(url: String?): String? {
        url ?: return null
        Regex("""[?&]hrid=([^&#]+)""").find(url)?.let { return it.groupValues[1] }
        Regex("""[-/]r(\d{5,})(?:[-&#/?]|$)""").find(url)?.let { return it.groupValues[1] }
        return null
    }

    /** The entity card's own image strip (everything before the info card), one URL per distinct image. */
    private fun carouselPhotos(card: String): List<String> {
        val start = card.indexOf(ENTITY_CARD).takeIf { it >= 0 } ?: return emptyList()
        val end = card.indexOf(INFO_CARD, start).takeIf { it > 0 } ?: return emptyList()
        return PHOTO_ID.scan(card.substring(start, end)).map { it.groupValues[1] }
            .filter { !it.endsWith(".png") }.distinct()
            .map { "https://www.bing.com/th?id=$it&w=800&h=600&c=8&rs=1&qlt=90&cdv=1&pid=Local" }.toList()
    }

    /** "305" to 305, "3.8K" to 3800. */
    private fun parseCount(s: String?): Int? {
        val t = s?.trim()?.replace(",", "") ?: return null
        return if (t.endsWith("K", ignoreCase = true)) t.dropLast(1).toDoubleOrNull()?.times(1000)?.toInt() else t.toIntOrNull()
    }

    private val ENTITY_REF = Regex("&(?:#(\\d+)|#x([0-9a-fA-F]+)|(quot|amp|lt|gt|apos|nbsp));")

    private fun codePoint(cp: Int?): String? = cp?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) }

    internal fun unescape(s: String): String = ENTITY_REF.replace(s) { m ->
        when {
            // An out-of-range number stays as written instead of throwing out of the whole parse.
            m.groupValues[1].isNotEmpty() -> codePoint(m.groupValues[1].toIntOrNull()) ?: m.value
            m.groupValues[2].isNotEmpty() -> codePoint(m.groupValues[2].toIntOrNull(16)) ?: m.value
            else -> when (m.groupValues[3]) { "quot" -> "\""; "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "apos" -> "'"; else -> " " }
        }
    }
}
