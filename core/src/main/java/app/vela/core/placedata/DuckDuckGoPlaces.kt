package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.ProviderTotal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * DuckDuckGo's place search (`duckduckgo.com/local.js`), the third source: one JSON reply with the Yelp or Tripadvisor
 * rating and its count, hours, photos, amenities, price range, menu link and time zone of up to 20 places, and Apple's
 * own id for the place, which opens Apple's page for it in one request.
 */
object DuckDuckGoPlaces {
    /** Compiled in, like every host here. */
    const val HOST = "https://duckduckgo.com"
    const val DEFAULT_PATH = "/local.js?q={QUERY}&tg=maps_places&rt=D&mkexp=b&wiki_info=1&is_requery=1"
    const val MAX_PHOTOS = 20

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val AUID_PARAM = Regex("""[?&]auid=(\d+)""")
    private val DAY_KEYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    private val RANGE_SPLIT = Regex("\\s*[\u2013\u2014-]\\s*")

    /** One parsed candidate together with its IANA timezone and Apple Maps `auid` . */
    data class Entry(
        val place: ParsedPlace,
        val timezone: String? = null,
        val appleAuid: String? = null,
    )

    /** Query for a single place: name plus address without zip/country, anchored near [at]. */
    fun request(query: String, at: LatLng): PlaceRequest {
        val enc = URLEncoder.encode(query.trim(), "UTF-8")
        val url = HOST + PlaceSources.calibration().duckPlacePath.replace("{QUERY}", enc) +
            "&latitude=${String.format(Locale.US, "%.6f", at.lat)}" +
            "&longitude=${String.format(Locale.US, "%.6f", at.lng)}&strict_bbox=0"
        return PlaceRequest(
            url,
            mapOf(
                "User-Agent" to BROWSER_UA,
                "Accept" to "application/json, */*",
                "Accept-Language" to "en-US,en;q=0.9",
                "Referer" to "$HOST/",
            ),
        )
    }

    /** Viewport-locked category/list query (`bbox_tl` + `bbox_br` + `strict_bbox=1`), for search-row enrichment backup. */
    fun listRequest(query: String, at: LatLng, spanDeg: Double): PlaceRequest {
        val enc = URLEncoder.encode(query.trim(), "UTF-8")
        val half = (spanDeg / 2.0).coerceIn(0.005, 0.2)
        val top = String.format(Locale.US, "%.5f", (at.lat + half).coerceIn(-89.9, 89.9))
        val bot = String.format(Locale.US, "%.5f", (at.lat - half).coerceIn(-89.9, 89.9))
        val left = String.format(Locale.US, "%.5f", (at.lng - half).coerceIn(-179.9, 179.9))
        val right = String.format(Locale.US, "%.5f", (at.lng + half).coerceIn(-179.9, 179.9))
        val url = HOST + PlaceSources.calibration().duckPlacePath.replace("{QUERY}", enc) +
            "&bbox_tl=$top,$left&bbox_br=$bot,$right&strict_bbox=1"
        return PlaceRequest(
            url,
            mapOf(
                "User-Agent" to BROWSER_UA,
                "Accept" to "application/json, */*",
                "Accept-Language" to "en-US,en;q=0.9",
                "Referer" to "$HOST/",
            ),
        )
    }

    suspend fun searchEntries(http: PlaceHttp, query: String, at: LatLng): List<Entry> =
        http.fetch(request(query, at))?.let { parseEntries(it) } ?: emptyList()

    suspend fun searchList(http: PlaceHttp, query: String, at: LatLng, spanDeg: Double): List<Entry> =
        http.fetch(listRequest(query, at, spanDeg))?.let { parseEntries(it) } ?: emptyList()

    fun parse(body: String): List<ParsedPlace> = parseEntries(body).map { it.place }

    fun parseEntries(body: String): List<Entry> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull().obj() ?: return emptyList()
        val results = root["results"].arr() ?: return emptyList()
        return results.mapNotNull { el -> runCatching { parseOne(el.obj()) }.getOrNull() }
    }

    private fun parseOne(o: JsonObject?): Entry? {
        o ?: return null
        val name = o["name"].str()?.trim()?.takeIf { it.isNotEmpty() }
            ?: o["mapkit_name"].str()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val coords = o["coordinates"].obj()
        val location = coords?.let { c ->
            c["latitude"].num()?.let { la -> c["longitude"].num()?.let { ln -> LatLng(la, ln) } }
        }
        val address = o["address"].str()?.trim()?.ifEmpty { null }
            ?: o["mapkit_address"].str()?.trim()?.ifEmpty { null }
        val phone = o["display_phone"].str()?.trim()?.ifEmpty { null }
            ?: o["phone"].str()?.trim()?.ifEmpty { null }
            ?: o["mapkit_phone"].str()?.trim()?.ifEmpty { null }
        val website = o["website"].str()?.trim()?.takeIf { isWebLink(it) }
        val category = o["ddg_category"].str()?.trim()?.ifEmpty { null }
            ?: o["returned_categories"].arr()?.firstOrNull()?.arr()?.firstOrNull().str()?.trim()?.ifEmpty { null }
        val engine = normalizeEngine(o["engine"].str())
        val ratingVal = o["rating"].num()?.takeIf { it.isFinite() && it > 0.0 && it <= 5.0 }
        val reviewCount = o["reviews"].num()?.toInt()?.takeIf { it >= 0 }
        val rating = ratingVal?.let { RatingInfo(it, reviewCount, engine ?: PlaceDataSource.DUCKDUCKGO.label, true) }
        val providerTotals = if (ratingVal != null && engine != null && engine != "Apple Maps") {
            listOf(ProviderTotal(engine, ratingVal, reviewCount))
        } else emptyList()

        val listingUrl = o["url"].str()?.trim()?.takeIf { isWebLink(it) }
        val listingId = o["yelp_business_id"].str()?.trim()?.ifEmpty { null }
            ?: o["hotel_id"].str()?.trim()?.ifEmpty { null }
            ?: o["id"].str()?.trim()?.ifEmpty { null }

        val reviews = o["review_detail"].arr().orEmpty().mapNotNull { el ->
            val r = el.obj() ?: return@mapNotNull null
            val text = r["excerpt"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val stars = r["rating"].num()?.takeIf { it.isFinite() && it > 0.0 && it <= 5.0 }
            val user = r["user"].obj()
            val author = user?.get("name").str()?.trim()?.ifEmpty { null }
            val avatar = user?.get("image_url").str()?.trim()?.takeIf { isWebLink(it) }
            val rid = r["id"].str()?.trim()?.ifEmpty { null } ?: r["id"].num()?.toLong()?.toString()
            val dateText = r["time_created"].num()?.toLong()?.takeIf { it > 0L }?.let { ts ->
                runCatching { Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).toLocalDate().toString() }.getOrNull()
            }
            val revProvider = engine ?: PlaceDataSource.DUCKDUCKGO.label
            val revUrl = buildReviewUrl(listingUrl, revProvider, rid)
            val preview = text.endsWith("...") || text.endsWith("…")
            ReviewSnippet(
                text = text,
                rating = stars,
                author = author,
                dateText = dateText,
                provider = revProvider,
                reviewId = rid,
                fullReviewUrl = revUrl,
                listingId = listingId,
                listingProvider = engine,
                authorPhoto = avatar,
                isPreview = preview,
            )
        }

        val hours = parseHours(o["hours"].obj())
        val photos = buildList {
            o["image"].str()?.trim()?.takeIf { isWebLink(it) }?.let { add(it) }
            for (t in o["thumbnails"].arr().orEmpty()) {
                val u = t.str()?.trim()?.takeIf { isWebLink(it) } ?: continue
                if (u !in this) add(u)
                if (size >= MAX_PHOTOS) break
            }
        }
        val priceLevel = o["price"].num()?.toInt()?.takeIf { it in 1..4 }
        val priceText = priceLevel?.let { "$".repeat(it) }
        val menuUrl = o["menu"].str()?.trim()?.takeIf { isWebLink(it) }
        val closed = o["closed"].bool() || (o["closed"].num() ?: 0.0) >= 1.0

        val amenities = parseAmenities(o["amenities"].obj())
        val partnerLinks = buildList {
            o["order_url"].str()?.trim()?.takeIf { isWebLink(it) }?.let {
                add(PartnerLink(PartnerKinds.ORDER, it))
            }
            o["offers"].arr()?.firstOrNull().obj()?.get("clickUrl").str()?.trim()
                ?.takeIf { isWebLink(it) }
                ?.let { add(PartnerLink(PartnerKinds.BOOK_ROOM, it)) }
        }

        val appleAuid = o["provider_meta"].obj()?.get("apple").obj()?.get("place_id").str()?.trim()?.takeIf { it.all(Char::isDigit) && it.length >= 6 }
            ?: listingUrl?.let { AUID_PARAM.find(it)?.groupValues?.get(1) }
        val tz = o["timezone"].str()?.trim()?.ifEmpty { null }

        val place = ParsedPlace(
            source = PlaceDataSource.DUCKDUCKGO,
            name = name,
            location = location,
            address = address,
            phone = phone,
            website = website,
            category = category,
            hours = hours,
            rating = rating,
            reviews = reviews,
            photoUrls = photos,
            permanentlyClosed = closed,
            menuUrl = menuUrl,
            partnerLinks = partnerLinks,
            listingId = listingId,
            listingProvider = engine,
            providerTotals = providerTotals,
            features = AboutFromSources.fromDuckDuckGo(amenities),
            priceText = priceText,
            priceLevel = priceLevel,
        )
        return Entry(place, tz, appleAuid)
    }

    internal fun normalizeEngine(raw: String?): String? {
        val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when (t.lowercase(Locale.ROOT)) {
            "yelp" -> "Yelp"
            "tripadvisor", "trip advisor" -> "Tripadvisor"
            "booking", "booking.com" -> "Booking.com"
            "opentable" -> "OpenTable"
            "foursquare" -> "Foursquare"
            "apple", "apple maps" -> "Apple Maps"
            else -> t
        }
    }

    private fun buildReviewUrl(listingUrl: String?, provider: String?, reviewId: String?): String? {
        val base = listingUrl ?: return null
        if (provider == "Yelp" && !reviewId.isNullOrBlank() && "yelp." in base) {
            val clean = base.substringBefore('?')
            return "$clean?hrid=${URLEncoder.encode(reviewId, "UTF-8")}"
        }
        return base
    }

    internal fun parseHours(hoursObj: JsonObject?): List<String> {
        hoursObj ?: return emptyList()
        var anyDay = false
        val perDay = DAY_KEYS.map { day ->
            val raw = hoursObj[day].str()?.trim().orEmpty()
            if (raw.isEmpty()) {
                emptyList()
            } else {
                anyDay = true
                raw.split(',').mapNotNull { seg -> formatRange(seg.trim()) }
            }
        }
        return if (anyDay) HoursText.lines(perDay) else emptyList()
    }

    private fun formatRange(seg: String): String? {
        if (seg.isEmpty()) return null
        if (seg.equals("closed", ignoreCase = true)) return null
        if (seg.contains("24", ignoreCase = true) && seg.contains("hour", ignoreCase = true)) return HoursText.ALL_DAY
        val parts = RANGE_SPLIT.split(seg)
        if (parts.size != 2) return seg
        val from = parseHmsSeconds(parts[0]) ?: return seg
        val to = parseHmsSeconds(parts[1]) ?: return seg
        if (from == 0 && (to >= 86_340 || to == 0)) return HoursText.ALL_DAY
        return HoursText.range(from, to)
    }

    private fun parseHmsSeconds(t: String): Int? {
        val bits = t.trim().split(':')
        if (bits.size < 2) return null
        val h = bits[0].toIntOrNull() ?: return null
        val m = bits[1].toIntOrNull() ?: return null
        if (h !in 0..24 || m !in 0..59) return null
        return h * 3600 + m * 60
    }

    private fun parseAmenities(obj: JsonObject?): Map<String, Boolean> {
        obj ?: return emptyMap()
        val out = LinkedHashMap<String, Boolean>()
        for ((k, v) in obj) {
            val n = v.num()
            if (n != null) out[k] = n >= 1.0
            else if (v.bool()) out[k] = true
        }
        return out
    }
}
