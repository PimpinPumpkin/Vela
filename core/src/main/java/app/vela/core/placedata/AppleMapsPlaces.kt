package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneOffset

/**
 * Apple Maps on the web (maps.apple.com), without an account or a key in this code. A place is read in one of two ways:
 *
 *  - `/data/search`, one JSON POST that answers with up to a few dozen candidates. It refuses at times (HTTP 500).
 *  - The place's own page, `/place?place-id=`, whose HTML carries the same data. The id comes from Apple's map search,
 *    which wants a token: the one Apple's home page hands every visitor is read from that page when it is needed and
 *    kept in memory for its half hour.
 *
 * Both give a list of typed components per place. Undocumented, so every read is tolerant and a format change makes
 * [parse] return less (or nothing) instead of throwing.
 */
object AppleMapsPlaces {
    const val URL = "https://maps.apple.com/data/search"
    const val HOST = "https://maps.apple.com"
    private const val BOOTSTRAP_HOST = "https://cdn.apple-mapkit.com"
    private const val API_HOST = "https://api.apple-mapkit.com"

    /** The paths, without their hosts, as `Calibration` ships them. */
    const val DEFAULT_BOOTSTRAP_PATH = "/ma/bootstrap?apiVersion=2&mkjsVersion=5.78.120&poi=1"
    const val DEFAULT_SEARCH_PATH = "/v1/search?q={QUERY}&searchLocation={LAT},{LNG}&lang=en-US&includeAddresses=true&includePointsOfInterest=true"
    const val DEFAULT_PLACE_PATH = "/place?place-id={ID}"

    private val SHELL_PROPS = Regex("""<script[^>]*id="shell-props"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
    private val HOME_TOKEN = Regex("""data-token="([^"]+)"""")

    /** A place's reply carries 13 to 20 photos; all of them are kept. */
    const val MAX_PHOTOS = 20

    /** Apple timestamps count seconds from 2001-01-01 UTC. */
    private const val APPLE_EPOCH_OFFSET = 978_307_200L
    private val DAY_INDEX = mapOf(
        "MONDAY" to 0, "TUESDAY" to 1, "WEDNESDAY" to 2, "THURSDAY" to 3, "FRIDAY" to 4, "SATURDAY" to 5, "SUNDAY" to 6,
    )
    private val json = Json { ignoreUnknownKeys = true }

    /** The request body the web app sends (its fixed values are accepted as they are). */
    fun buildBody(query: String, at: LatLng, span: Double = 0.004): String = buildJsonObject {
        put("sll", buildJsonObject { put("lat", at.lat); put("lng", at.lng) })
        put("span", buildJsonObject { put("latitudeDelta", span); put("longitudeDelta", span) })
        put("ull", kotlinx.serialization.json.JsonNull)
        put("dcc", "US")
        put("timeSinceMapViewportChanged", 2)
        put("q", query)
        put("clientTimeInfo", buildJsonObject {
            put("clientRequestTime", 817530253); put("clientTimezoneOffset", 6); put("clientHourOfDay", 21); put("clientDayOfWeek", 5)
        })
        put("analyticMetadata", buildJsonObject {
            put("appIdentifier", "com.apple.MapsWeb"); put("appMajorVersion", "1"); put("appMinorVersion", "1.8.287")
            put("isInternalInstall", false); put("isFromAPI", false)
            put("requestTime", buildJsonObject { put("timeRoundedToHour", 817530253); put("timezoneOffsetFromGmtInHours", 6) })
            put("serviceTag", buildJsonObject { put("tag", "28c9f871-2404-49be-a80d-867a7af871e8") })
            put("hardwareModel", "Windows"); put("osVersion", "Windows NT 10.0"); put("productName", "Windows")
            put("sessionId", buildJsonObject { put("high", 7905332639823852L); put("low", 9031283576533396L) })
            put("relativeTimestamp", 4.299); put("sequenceNumber", 42990.0)
        })
    }.toString()

    fun request(query: String, at: LatLng, span: Double = 0.004) = PlaceRequest(
        URL,
        mapOf("Origin" to HOST, "Referer" to "$HOST/", "Accept" to "*/*",
            "Accept-Language" to "en-US", "User-Agent" to BROWSER_UA),
        buildBody(query, at, span),
    )

    /** Direct SSR place page by Apple `auid` (DuckDuckGo names it in `provider_meta.apple.place_id`): one GET, no token. */
    fun placeRequestByAuid(auid: String) = PlaceRequest(
        "$HOST/place?auid=${java.net.URLEncoder.encode(auid.trim(), "UTF-8")}",
        mapOf(
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9",
            "User-Agent" to BROWSER_UA,
        ),
    )

    /** Direct SSR place page by MapKit `place-id` (e.g. `IA6C2791E402C8955` from `api.apple-mapkit.com/v1/search`). */
    fun placeRequestById(placeId: String) = PlaceRequest(
        HOST + PlaceSources.calibration().applePlacePath.replace("{ID}", java.net.URLEncoder.encode(placeId.trim(), "UTF-8")),
        mapOf(
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9",
            "User-Agent" to BROWSER_UA,
        ),
    )

    /** The token Apple's home page carries for every visitor (`data-token`), or null. */
    fun parseHomeToken(html: String): String? =
        HOME_TOKEN.find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.length >= 40 && it.count { c -> c == '.' } == 2 }

    /**
     * Parses a `maps.apple.com/place` SSR HTML page (`<script id="shell-props">`): `initialState.placeCache` holds
     * the exact same `place` component tree (`COMPONENT_TYPE_*`) that `/data/search` returns (reviews, tips,
     * hours, photos, amenities, time zone).
     */
    fun parsePlaceHtmlWithZones(html: String): List<Pair<ParsedPlace, String?>> {
        val raw = SHELL_PROPS.find(html)?.groupValues?.get(1) ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull().obj() ?: return emptyList()
        val cache = root["initialState"].obj()?.get("placeCache").obj() ?: return emptyList()
        return cache.values.mapNotNull { entry ->
            val node = entry.obj()?.let { o -> if (o["component"] != null) o else o["place"].obj() }
            runCatching { parsePlace(node)?.let { it to placeZone(node) } }.getOrNull()
        }
    }

    fun parsePlaceHtml(html: String): List<ParsedPlace> = parsePlaceHtmlWithZones(html).map { it.first }

    @Volatile private var token: String? = null
    @Volatile private var tokenEndsMs: Long = 0L
    private val tokenLock = Mutex()

    internal fun clearTokenCache() {
        token = null
        tokenEndsMs = 0L
    }

    /**
     * The access token for Apple's map search, kept in memory until two minutes before it ends. Apple's home page gives
     * every visitor a signed pass; that pass is exchanged for the token. One lookup at a time asks, the others wait for it.
     */
    private suspend fun accessToken(http: PlaceHttp, nowMs: Long): String? = tokenLock.withLock {
        token?.takeIf { nowMs + AppleToken.SAFETY_MARGIN_SEC * 1000L < tokenEndsMs }?.let { return it }
        val pass = http.fetch(PlaceRequest("$HOST/", mapOf("User-Agent" to BROWSER_UA, "Accept" to "text/html", "Accept-Language" to "en-US")))
            ?.let(::parseHomeToken) ?: return null
        val boot = http.fetch(
            PlaceRequest(
                BOOTSTRAP_HOST + PlaceSources.calibration().appleBootstrapPath,
                mapOf("User-Agent" to BROWSER_UA, "Authorization" to "Bearer $pass", "Origin" to HOST, "Referer" to "$HOST/"),
            ),
        )?.let { AppleToken.parseBootstrap(it) } ?: return null
        token = boot.accessToken
        tokenEndsMs = nowMs + boot.expiresInSec * 1000L
        boot.accessToken
    }

    /** Apple's map search reply as `(placeId, name, location)`. */
    internal fun parseMapkitSearchIds(body: String): List<Triple<String, String, LatLng?>> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull().obj() ?: return emptyList()
        return root["results"].arr().orEmpty().mapNotNull { el ->
            val o = el.obj() ?: return@mapNotNull null
            val id = o["id"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val name = o["name"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val c = o["center"].obj()
            val loc = c?.let { pt -> pt["lat"].num()?.let { la -> pt["lng"].num()?.let { ln -> LatLng(la, ln) } } }
            Triple(id, name, loc)
        }
    }

    /**
     * The place page on maps.apple.com: by [appleAuidHint] when DuckDuckGo named Apple's id for the place (one GET), else
     * by the id Apple's map search gives for [query] at [at]. Each candidate comes with its place's time zone, for [PlaceMatcher].
     */
    suspend fun searchSsrWithZones(
        http: PlaceHttp,
        query: String,
        at: LatLng,
        appleAuidHint: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): List<Pair<ParsedPlace, String?>> {
        if (!ProviderCircuitBreaker.canTry(ProviderCircuitBreaker.Source.APPLE_SSR, nowMs)) return emptyList()
        if (!appleAuidHint.isNullOrBlank()) {
            val html = http.fetch(placeRequestByAuid(appleAuidHint))
            val parsed = html?.let(::parsePlaceHtmlWithZones).orEmpty()
            if (parsed.isNotEmpty()) {
                ProviderCircuitBreaker.recordSuccess(ProviderCircuitBreaker.Source.APPLE_SSR)
                return parsed
            }
        }
        if (!ProviderCircuitBreaker.canTry(ProviderCircuitBreaker.Source.APPLE_MAPKIT, nowMs)) return emptyList()
        val token = accessToken(http, nowMs)
        if (token == null) {
            ProviderCircuitBreaker.recordFailure(ProviderCircuitBreaker.Source.APPLE_MAPKIT, nowMs)
            return emptyList()
        }
        fun f6(x: Double) = String.format(java.util.Locale.US, "%.6f", x)
        val searchUrl = API_HOST + PlaceSources.calibration().appleSearchPath.replace("{LAT}", f6(at.lat)).replace("{LNG}", f6(at.lng))
            .replace("{QUERY}", java.net.URLEncoder.encode(query.trim(), "UTF-8"))
        val searchBody = http.fetch(
            PlaceRequest(
                searchUrl,
                mapOf(
                    "User-Agent" to BROWSER_UA,
                    "Authorization" to "Bearer $token",
                    "Origin" to HOST,
                    "Referer" to "$HOST/",
                ),
            ),
        )
        if (searchBody == null) {
            ProviderCircuitBreaker.recordFailure(ProviderCircuitBreaker.Source.APPLE_MAPKIT, nowMs)
            return emptyList()
        }
        ProviderCircuitBreaker.recordSuccess(ProviderCircuitBreaker.Source.APPLE_MAPKIT)
        val ids = parseMapkitSearchIds(searchBody)
        if (ids.isEmpty()) return emptyList()
        val bestId = ids.minByOrNull { (_, _, loc) -> loc?.distanceTo(at) ?: Double.MAX_VALUE }?.first ?: ids.first().first
        val html = http.fetch(placeRequestById(bestId))
        if (html == null) {
            ProviderCircuitBreaker.recordFailure(ProviderCircuitBreaker.Source.APPLE_SSR, nowMs)
            return emptyList()
        }
        val parsed = parsePlaceHtmlWithZones(html)
        if (parsed.isNotEmpty()) ProviderCircuitBreaker.recordSuccess(ProviderCircuitBreaker.Source.APPLE_SSR)
        return parsed
    }

    suspend fun search(http: PlaceHttp, query: String, at: LatLng): List<ParsedPlace> =
        http.fetch(request(query, at))?.let { parse(it) } ?: emptyList()

    /** Like [search], each candidate with the IANA zone Apple's reply gives its place (`placeInfo.timezone.identifier`), null when absent. */
    suspend fun searchWithZones(http: PlaceHttp, query: String, at: LatLng): List<Pair<ParsedPlace, String?>> =
        http.fetch(request(query, at))?.let { parseWithZones(it) } ?: emptyList()

    /** Every candidate in the reply, in Apple's order. Empty on anything unreadable. */
    fun parse(body: String): List<ParsedPlace> = parseWithZones(body).map { it.first }

    fun parseWithZones(body: String): List<Pair<ParsedPlace, String?>> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull().obj() ?: return emptyList()
        return root["mapsResult"].arr().orEmpty().mapNotNull { r ->
            val node = r.obj()?.get("place").obj()
            runCatching { parsePlace(node)?.let { it to placeZone(node) } }.getOrNull()
        }
    }

    /** The place's own zone id: the PLACE_INFO component's `timezone.identifier` ("America/Los_Angeles"). */
    internal fun placeZone(place: JsonObject?): String? =
        place?.get("component").arr().orEmpty().asSequence().mapNotNull { it.obj() }.filter { it["type"].str() == "COMPONENT_TYPE_PLACE_INFO" }
            .flatMap { it["value"].arr().orEmpty().asSequence() }
            .mapNotNull { it.obj()?.get("placeInfo").obj()?.get("timezone").obj()?.get("identifier").str() }
            .firstOrNull { it.isNotBlank() }

    private fun parsePlace(place: JsonObject?): ParsedPlace? {
        place ?: return null
        val comps = HashMap<String, JsonObject>()
        place["component"].arr().orEmpty().forEach { c ->
            val o = c.obj() ?: return@forEach
            // `true` in the recorded replies, a count (0, 1, 2) in the raw ones: both mean values are there.
            if (o["valuesAvailable"].bool() || (o["valuesAvailable"].num() ?: 0.0) > 0.0) o["type"].str()?.let { comps[it] = o }
        }
        fun values(type: String): JsonArray = comps[type]?.get("value").arr() ?: JsonArray(emptyList())
        val entity = values("COMPONENT_TYPE_ENTITY").firstOrNull().obj()?.get("entity").obj() ?: return null
        val name = entity["name"].arr()?.firstOrNull().obj()?.get("stringValue").str() ?: return null

        val cats = entity["localizedCategory"].arr().orEmpty().mapNotNull { it.obj() }
        fun catName(o: JsonObject) = o["localizedName"].arr()?.firstOrNull().obj()?.get("stringValue").str()
        val category = cats.firstOrNull { it["level"].num() == 3.0 }?.let(::catName)
            ?: cats.firstOrNull { it["level"].num() == 2.0 }?.let(::catName)

        val addrObj = values("COMPONENT_TYPE_ADDRESS_OBJECT").firstOrNull().obj()?.get("addressObject").obj()
        val country = addrObj?.get("countryName").str()
        val address = addrObj?.get("formattedAddressLines").arr().orEmpty().mapNotNull { it.str() }
            .filter { it != country }.joinToString(", ") { it.replace(Regex("\\s+"), " ").trim() }.ifEmpty { null }
        val center = values("COMPONENT_TYPE_PLACE_INFO").firstOrNull().obj()?.get("placeInfo").obj()?.get("center").obj()
        val location = center?.let { c -> c["lat"].num()?.let { la -> c["lng"].num()?.let { ln -> LatLng(la, ln) } } }

        // Hours: the first NORMAL set is the week, SPECIAL sets are date-bounded, a permanent closure carries no hours.
        var hours = emptyList<String>()
        val special = ArrayList<SpecialHours>()
        var closedByHours = false
        var tempClosedByHours = false
        for (v in values("COMPONENT_TYPE_BUSINESS_HOURS")) {
            val bh = v.obj()?.get("businessHours").obj() ?: continue
            when (val type = bh["hoursType"].str().orEmpty()) {
                "PERMANENT_CLOSURE" -> closedByHours = true
                "NORMAL" -> if (hours.isEmpty()) hours = weekLines(bh)
                "SPECIAL" -> special += SpecialHours(bh["start"].str()?.toLongOrNull()?.plus(APPLE_EPOCH_OFFSET),
                    bh["end"].str()?.toLongOrNull()?.plus(APPLE_EPOCH_OFFSET), weekLines(bh))
                else -> if (type.contains("TEMPORARY")) tempClosedByHours = true
            }
        }

        val ratingComp = comps["COMPONENT_TYPE_RATING"]
        val ratings = values("COMPONENT_TYPE_RATING").mapNotNull { it.obj()?.get("rating").obj() }
            .filter { it["appleRatingCategory"].let { c -> c == null || c is kotlinx.serialization.json.JsonNull } }
        val user = ratings.firstOrNull { it["ratingType"].str() == "USER_RATING" }
        val apple = ratings.firstOrNull { it["ratingType"].str() == "APPLE_RATING" }
        val ratingAttr = ratingComp?.get("attribution").obj()
        val rating = user?.let { r ->
            // Scaled by its own maxScore (Yelp's is 5; another vendor's may be 10), so it stays a 0..5 star value.
            val max = r["maxScore"].num()?.takeIf { it > 0 } ?: 5.0
            r["score"].num()?.let { RatingInfo(it / max * 5.0, r["numRatingsUsedForScore"].num()?.toInt(),
                providerName(ratingAttr) ?: "Apple Maps", true) }
        } ?: apple?.let { r ->
            val max = r["maxScore"].num()?.takeIf { it > 0 } ?: 100.0
            r["score"].num()?.let { RatingInfo(it / max * 5.0, r["numRatingsUsedForScore"].num()?.toInt(), "Apple Maps", false) }
        }

        val reviewAttr = comps["COMPONENT_TYPE_REVIEW"]?.get("attribution").obj()
        val reviews = values("COMPONENT_TYPE_REVIEW").mapNotNull { it.obj()?.get("review").obj() }.mapNotNull { r ->
            val text = r["snippet"].arr()?.firstOrNull().obj()?.get("stringValue").str()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val rAttr = r["attribution"].obj()
            // The per-review attribution may name the vendor without repeating the listing id: fall back
            // to the component's for each field separately, so a branch id there is never shadowed away.
            val attrForProvider = rAttr ?: reviewAttr
            val attrForListing = if (rAttr?.get("externalItemId").str() != null) rAttr else reviewAttr
            val fullUrl = httpUrl(r["viewReviewActionUrl"]) ?: httpUrl(attrForProvider?.get("attributionUrl")) ?: httpUrl(attrForProvider?.get("attributionUrls"))
            // A vendor on another scale (Booking.com's 0..10) reads as 0..5 stars, like the place rating above.
            val rRating = r["rating"].obj()
            val rMax = rRating?.get("maxScore").num()?.takeIf { it > 0 } ?: 5.0
            val rScore = rRating?.get("score").num()?.let { it / rMax * 5.0 }
            ReviewSnippet(
                text, rScore, r["reviewer"].obj()?.get("name").str(),
                // A corrupt timestamp costs the date, not the whole place.
                r["reviewTime"].num()?.let { runCatching { Instant.ofEpochSecond(it.toLong() + APPLE_EPOCH_OFFSET).atZone(ZoneOffset.UTC).toLocalDate().toString() }.getOrNull() },
                // Only the review's own attribution or its review block's names the site; the rating block (another
                // component, maybe another vendor) never does. A review with neither reads as the carrier, Apple Maps.
                provider = providerName(rAttr) ?: providerName(reviewAttr) ?: "Apple Maps",
                reviewId = r["reviewId"].str(),
                fullReviewUrl = fullUrl,
                listingId = attrForListing?.get("externalItemId").str(),
                listingProvider = attrForListing?.let(::providerName),
                authorPhoto = r["reviewer"].obj()?.let { v -> v["avatarUrl"].str() ?: v["photoUrl"].str() ?: v["imageUrl"].str() },
                isPreview = fullUrl != null,
            )
        }
        // Foursquare tips: their own component, text and tipster but no stars. They carry no listing id (a tip
        // belongs to the matched place by construction) and no review page, so the branch check never drops one.
        val tipAttr = comps["COMPONENT_TYPE_TIP"]?.get("attribution").obj()
        val tips = values("COMPONENT_TYPE_TIP").mapNotNull { it.obj()?.get("tip").obj() }.mapNotNull { t ->
            val text = t["snippet"].arr()?.firstOrNull().str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val tipster = t["tipster"].obj()
            ReviewSnippet(
                text, null, tipster?.get("name").str(),
                t["tipTime"].num()?.let { runCatching { Instant.ofEpochSecond(it.toLong() + APPLE_EPOCH_OFFSET).atZone(ZoneOffset.UTC).toLocalDate().toString() }.getOrNull() },
                provider = providerName(tipAttr) ?: "Foursquare",
                reviewId = t["tipId"].str(),
                authorPhoto = tipster?.get("image").obj()?.get("photoVersion").arr()?.firstNotNullOfOrNull { it.obj()?.get("url").str() },
            )
        }
        val ratingLid = ratingAttr?.get("externalItemId").str()
        val listingAttr = if (ratingLid != null) ratingAttr else reviewAttr
        val listingId = ratingLid ?: reviewAttr?.get("externalItemId").str()
        val listingProvider = listingAttr?.let(::providerName)
        val providerTotals = user?.let { r ->
            val max = r["maxScore"].num()?.takeIf { it > 0 } ?: 5.0
            val p = providerName(ratingAttr) ?: return@let emptyList()
            r["score"].num()?.let { listOf(app.vela.core.model.ProviderTotal(p, it / max * 5.0, r["numRatingsUsedForScore"].num()?.toInt())) } ?: emptyList()
        } ?: emptyList()

        // The price range: a RATING component of type PRICE_RANGE, score of maxScore (4) with the currency symbol ("$$$" for 3).
        val priceRating = values("COMPONENT_TYPE_RATING").mapNotNull { it.obj()?.get("rating").obj() }.firstOrNull { it["ratingType"].str() == "PRICE_RANGE" }
        val priceLevel = priceRating?.let { r ->
            val max = r["maxScore"].num()?.takeIf { it > 0 } ?: 4.0
            r["score"].num()?.let { Math.round(it / max * 4.0).toInt() }?.takeIf { it in 1..4 }
        }
        val priceText = priceLevel?.let { lv -> priceRating?.get("currencySymbol").str()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 3 }?.repeat(lv) }

        val pics = gallery(values("COMPONENT_TYPE_CATEGORIZED_PHOTOS"))

        // The restaurant buttons only (the same component also lists a shop's Order, Pickup and Services): the order and
        // reservation partners' own pages and the menu page. Retail ids are ignored.
        val links = ArrayList<PartnerLink>()
        var menuUrl: String? = null
        for (v in values("COMPONENT_TYPE_ACTION_DATA")) {
            val ad = v.obj()?.get("actionData").obj() ?: continue
            val kind = when (ad["categoryId"].str()) {
                "quicklinks.restaurant_order_food" -> PartnerKinds.ORDER
                "quicklinks.restaurant_reservation" -> PartnerKinds.RESERVE
                "quicklinks.hotel_book_room" -> PartnerKinds.BOOK_ROOM
                "quicklinks.buy_tickets" -> PartnerKinds.TICKETS
                "quicklinks.restaurant_view_menu" -> 0
                else -> continue
            }
            val url = actionUrl(ad) ?: continue
            if (kind == 0) { if (menuUrl == null) menuUrl = url } else if (links.none { it.kind == kind }) links += PartnerLink(kind, url)
        }

        // A hotel's own events link is not a ticket button: Tickets stay for a place with no Book a room button.
        if (links.any { it.kind == PartnerKinds.BOOK_ROOM }) links.removeAll { it.kind == PartnerKinds.TICKETS }

        // The amenity list ("Good to Know"): amenityV2 ids with their present flag.
        val amenities = values("COMPONENT_TYPE_AMENITIES").flatMap { v -> v.obj()?.get("amenities").obj()?.get("amenityV2").arr().orEmpty() }
            .mapNotNull { a ->
                val o = a.obj() ?: return@mapNotNull null
                val id = o["amenityId"].str() ?: return@mapNotNull null
                val present = (o["amenityPresent"] as? JsonPrimitive)?.booleanOrNull ?: return@mapNotNull null
                id to present
            }

        return ParsedPlace(
            features = AboutFromSources.fromApple(amenities),
            source = PlaceDataSource.APPLE, name = name, location = location, address = address,
            phone = entity["phoneNumberFormatted"].str() ?: entity["telephone"].str(), website = entity["url"].str(),
            category = category, hours = hours, specialHours = special, rating = rating, reviews = reviews + tips,
            photoUrls = pics.urls, photoCategories = pics.categories, photoDates = pics.dates,
            permanentlyClosed = entity["isPermanentlyClosed"].bool() || closedByHours,
            temporarilyClosed = entity["isTemporarilyClosed"].bool() || tempClosedByHours,
            menuUrl = menuUrl, partnerLinks = links, listingId = listingId, listingProvider = listingProvider, providerTotals = providerTotals,
            priceText = priceText, priceLevel = priceText?.let { priceLevel },
        )
    }

    /** The real author behind an Apple attribution: `com.yelp` is Yelp, never "Apple Maps" for another vendor's reviews. */
    internal fun providerName(attr: JsonObject?): String? {
        attr ?: return null
        val vendor = attr["vendorId"].str()?.lowercase().orEmpty()
        val display = attr["displayName"].str()?.takeIf { it.isNotBlank() }
        return when {
            vendor.endsWith("yelp") -> "Yelp"
            vendor.endsWith("tripadvisor") -> "Tripadvisor"
            vendor.contains("booking") -> "Booking.com"
            vendor.endsWith("opentable") -> "OpenTable"
            vendor.endsWith("foursquare") -> "Foursquare"
            vendor.endsWith("apple") -> "Apple Maps"
            display != null -> display
            vendor.isNotEmpty() -> vendor.substringAfterLast('.').replaceFirstChar { it.uppercase() }
            else -> null
        }
    }

    /** The photos of a place's CATEGORIZED_PHOTOS groups, with the category chip and ISO date of each (empty lists when the reply names none). */
    private class Gallery(val urls: List<String>, val categories: List<String?>, val dates: List<String?>)

    /**
     * The all-photos group (or a group with no category) first, up to [MAX_PHOTOS]; then the photos only a category group holds, up to
     * [MAX_PHOTOS] more. A photo that sits in several groups is kept once, filed under the first category that lists it.
     */
    private fun gallery(groups: JsonArray): Gallery {
        val objs = groups.mapNotNull { it.obj()?.get("categorizedPhotos").obj() }
        val seen = LinkedHashMap<String, Array<String?>>()
        for (all in listOf(true, false)) for (g in objs.filter { (it["categoryId"].str().let { id -> id == null || id == "all_photos" }) == all }) {
            val cat = ApplePhotoCategories.label(g["categoryId"].str(), g["categoryName"].arr()?.firstOrNull().obj()?.get("stringValue").str())
            for (p in g["photo"].arr().orEmpty()) {
                val versions = p.obj()?.get("photo").obj()?.get("photoVersion").arr().orEmpty().mapNotNull { it.obj() }
                val template = versions.firstOrNull { it["urlType"].str() == "URL_TYPE_AMP_TEMPLATE" }?.get("url").str()
                val regular = versions.firstOrNull { it["urlType"].str() == "URL_TYPE_REGULAR" }?.get("url").str()
                // A template with a placeholder left over (or an empty one) is no URL: fall back to the regular one.
                val filled = template?.replace("{w}", "800")?.replace("{h}", "600")?.replace("{f}", "jpg")?.takeIf { it.isNotBlank() && '{' !in it }
                val url = filled ?: regular?.takeIf { it.isNotBlank() } ?: continue
                val e = seen[url] ?: if (seen.size < MAX_PHOTOS * (if (all) 1 else 2)) arrayOfNulls<String>(2).also { seen[url] = it } else continue
                if (e[0] == null) e[0] = cat
                if (e[1] == null) e[1] = ApplePhotoCategories.isoDate(p.obj()?.get("dateAdded").num())
            }
        }
        val rows = seen.values.toList()
        return Gallery(
            seen.keys.toList(),
            rows.map { it[0] }.takeIf { c -> c.any { it != null } } ?: emptyList(),
            rows.map { it[1] }.takeIf { d -> d.any { it != null } } ?: emptyList(),
        )
    }

    /** The page an ACTION_DATA button opens: the first web or quick link; a button with only an app clip (some Order buttons) opens the clip's web address; a restaurant guide's clip is no booking page. */
    private fun actionUrl(ad: JsonObject): String? {
        val links = ad["actionLink"].arr().orEmpty().flatMap { it.obj()?.get("link").arr().orEmpty() }.mapNotNull { it.obj() }
        return links.firstNotNullOfOrNull { o -> (o["webLinkParams"].obj()?.get("url").str() ?: o["quickLinkParams"].obj()?.get("url").str())?.takeIf { it.startsWith("http") } }
            ?: links.firstNotNullOfOrNull { o -> o["appClipParams"].obj()?.get("url").str()?.takeIf { it.startsWith("http") && "guide.michelin.com" !in it } }
    }

    /** The first web (http/https) URL in a string, an array of strings, or an object holding one. */
    internal fun httpUrl(el: kotlinx.serialization.json.JsonElement?): String? {
        el ?: return null
        el.str()?.takeIf { isWebLink(it) }?.let { return it }
        el.arr()?.forEach { httpUrl(it)?.let { u -> return u } }
        val o = el.obj() ?: return null
        return httpUrl(o["url"]) ?: httpUrl(o["actionUrl"]) ?: httpUrl(o["webUrl"])
    }

    private fun weekLines(bh: JsonObject): List<String> {
        val perDay = List(7) { ArrayList<String>() }
        var any = false
        for (g in bh["weeklyHours"].arr().orEmpty()) {
            val o = g.obj() ?: continue
            val ranges = o["timeRange"].arr().orEmpty().mapNotNull { t ->
                val f = t.obj()?.get("from").num()?.toInt(); val to = t.obj()?.get("to").num()?.toInt()
                if (f == null || to == null) null else HoursText.range(f, to)
            }
            for (d in o["day"].arr().orEmpty()) DAY_INDEX[d.str()]?.let { perDay[it] += ranges; any = true }
        }
        return if (any) HoursText.lines(perDay) else emptyList()
    }

    /** The only child places worth a row of their own: the ones a visitor looks up in an emergency. */
    private val EMERGENCY = Regex("(?i)\\b(emergency|urgent care|trauma)\\b")

    /**
     * Child places of [parent] in the same reply that have their own hours and are emergency, urgent
     * care or trauma units: a hospital's emergency room is its own 24 hour place, named either
     * "<parent> - Emergency Room" or just "<parent> Emergency Room". A surgery or cardiac unit of the
     * same hospital is a department, not an emergency row, and is left out.
     */
    fun childHours(parent: ParsedPlace, all: List<ParsedPlace>): List<NamedHours> {
        val prefix = PlaceMatcher.normalizeName(parent.name)
        if (prefix.isEmpty()) return emptyList()
        return all.filter { it !== parent && it.hours.isNotEmpty() }.mapNotNull { c ->
            val label = when {
                c.name.contains(" - ") && PlaceMatcher.normalizeName(c.name.substringBefore(" - ")) == prefix ->
                    c.name.substringAfter(" - ").trim()
                c.name.startsWith(parent.name, ignoreCase = true) && c.name.length > parent.name.length ->
                    c.name.substring(parent.name.length).trim(' ', '-', '–', ':')
                else -> return@mapNotNull null
            }
            val pl = parent.location; val cl = c.location
            val near = pl == null || cl == null || pl.distanceTo(cl) <= 500.0
            if (near && label.isNotEmpty() && EMERGENCY.containsMatchIn(label)) NamedHours(label, c.hours) else null
        }
    }
}
