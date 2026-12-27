package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.OpeningHours
import app.vela.core.util.PlaceZones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Search rows under "Use Vela without Google" (SPEC 5.9): Vela's own data has name, kind and address but no rating, price,
 * hours line or photo. One Apple Maps search per results page (the same words over the same view) answers up to 25 places
 * with all of them, and each row takes its own match's fields. Never a Google request.
 *
 * The span is held at [MIN_SPAN_DEG] or more: under that Apple may answer with places around the requester instead of the view.
 */
object AppleListEnrich {
    const val MIN_SPAN_DEG = 0.02
    const val MAX_SPAN_DEG = 0.1

    /** One answer's time budget; the rows are already on screen, so a slow answer costs nothing but the fields. */
    const val BUDGET_MS = 10_000L
    private const val TTL_MS = 10 * 60_000L
    private const val MAX_CACHED = 6

    /** A list reply is 3 to 6 MB of JSON, over the 6 MB cap of the one-place transport. */
    private const val MAX_BODY_BYTES = 16L * 1024 * 1024

    val listHttp: PlaceHttp by lazy {
        OkHttpPlaceHttp(
            OkHttpClient.Builder().connectTimeout(3000, TimeUnit.MILLISECONDS).readTimeout(8, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false).build(),
            MAX_BODY_BYTES,
        )
    }

    private class Cached(val atMs: Long, val places: List<ParsedPlace>)

    private val cache = object : LinkedHashMap<String, Cached>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > MAX_CACHED
    }

    /** A row Apple's answer may fill: a named listing, not a dropped pin and not an area. */
    internal fun eligible(p: Place): Boolean =
        p.name.isNotBlank() && !p.id.startsWith("pin:") && !FallbackGate.isArea(p)

    private fun needsFields(p: Place): Boolean =
        p.rating == null || p.priceText.isNullOrBlank() || p.hours.size < 2 || p.photoUrls.isEmpty()

    /**
     * Whether to ask at all: never offline, under Low data or on a low-RAM phone (the reply is a few MB of text parsed
     * into a tree), and only when some row can gain a field.
     */
    fun allowed(offline: Boolean, lowData: Boolean, lowRam: Boolean, query: String, rows: List<Place>): Boolean =
        allowed(offline, lowData, lowRam, query) && rows.any { eligible(it) && needsFields(it) }

    /** The same gates before any row is known: the request can start while Vela's own rows are still being found. */
    fun allowed(offline: Boolean, lowData: Boolean, lowRam: Boolean, query: String): Boolean =
        !offline && !lowData && !lowRam && query.isNotBlank()

    /** The span for the request: the view's, kept within [MIN_SPAN_DEG]..[MAX_SPAN_DEG] degrees. */
    fun spanDegrees(spanM: Double?): Double = ((spanM ?: 0.0) / 111_000.0).coerceIn(MIN_SPAN_DEG, MAX_SPAN_DEG)

    internal fun cacheKey(query: String, at: LatLng, span: Double): String =
        "${query.trim().lowercase()}|${Math.round(at.lat * 100)}|${Math.round(at.lng * 100)}|${Math.round(span * 100)}"

    /**
     * The candidates of one search, cached per search for [TTL_MS]. An unanswered request (timeout, failure) is not cached
     * and gives an empty list. Parsing runs off the caller's thread.
     */
    suspend fun candidates(
        http: PlaceHttp, query: String, at: LatLng, spanM: Double?, nowMs: Long = System.currentTimeMillis(),
        sources: Set<PlaceDataSource> = PlaceSources.now(),
    ): List<ParsedPlace> {
        val span = spanDegrees(spanM)
        val key = cacheKey(query, at, span)
        synchronized(cache) { cache[key]?.takeIf { nowMs - it.atMs < TTL_MS }?.let { return it.places } }
        val isLive = (http === listHttp)
        val parsed = withTimeoutOrNull(BUDGET_MS) {
            val tryApple = PlaceDataSource.APPLE in sources && (!isLive || ProviderCircuitBreaker.canTry(ProviderCircuitBreaker.Source.APPLE_SEARCH, nowMs))
            // A skipped request records nothing, so an open breaker is not re-armed by every list.
            val appleHttp = if (isLive) ProviderCircuitBreaker.appleSearch(http, nowMs) else http
            val appleBody = if (tryApple) appleHttp.fetch(AppleMapsPlaces.request(query, at, span)) else null
            if (appleBody != null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    AppleMapsPlaces.parseWithZones(appleBody).map { (p, z) ->
                        p.location?.let { PlaceZones.learn(null, it.lat, it.lng, z) }
                        p
                    }
                }
            } else if (isLive && PlaceDataSource.DUCKDUCKGO in sources && ProviderCircuitBreaker.canTry(ProviderCircuitBreaker.Source.DUCKDUCKGO, nowMs)) {
                // Apple's search refused or is off: DuckDuckGo's list for the view, topped up without the view's limits when it holds fewer than ten.
                val ddgBody = http.fetch(DuckDuckGoPlaces.listRequest(query, at, span))
                val listEntries = ddgBody?.let(DuckDuckGoPlaces::parseEntries).orEmpty()
                val entries = if (listEntries.size >= 10) listEntries
                else {
                    val broad = http.fetch(DuckDuckGoPlaces.request(query, at))?.let(DuckDuckGoPlaces::parseEntries).orEmpty()
                    if (listEntries.isEmpty()) broad
                    else {
                        val merged = ArrayList(listEntries)
                        for (b in broad) {
                            val bLoc = b.place.location
                            val dup = merged.any { e ->
                                e.place.name.equals(b.place.name, ignoreCase = true) &&
                                    (bLoc == null || e.place.location == null || e.place.location.distanceTo(bLoc) < 120.0)
                            }
                            if (!dup) merged += b
                        }
                        merged
                    }
                }
                if (ddgBody == null && entries.isEmpty()) {
                    ProviderCircuitBreaker.recordFailure(ProviderCircuitBreaker.Source.DUCKDUCKGO, nowMs)
                    null
                } else {
                    ProviderCircuitBreaker.recordSuccess(ProviderCircuitBreaker.Source.DUCKDUCKGO)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        entries.map { e ->
                            e.place.location?.let { PlaceZones.learn(null, it.lat, it.lng, e.timezone) }
                            e.place
                        }
                    }
                }
            } else null
        } ?: return emptyList()
        synchronized(cache) { cache[key] = Cached(nowMs, parsed) }
        return parsed
    }

    /** Forgets every cached search (tests). */
    fun clearCache() { synchronized(cache) { cache.clear() }; synchronized(rowCache) { rowCache.clear() } }

    /**
     * Each eligible row takes the fields its own Apple match carries and the row lacks (rating with its count, price,
     * a week of hours, photos). The match is strict: the same normalized name and either the same street address or
     * within [PlaceMatcher.MAX_DISTANCE_M] ([PlaceMatcher.best], shortened names refused). A row Apple lists as closed
     * for good is left alone. Filled fields are named in [Place.fallbackSources] like [PlaceFallbackMerge] does, so the
     * place sheet's own lookup refreshes them later. Returns [rows] itself when nothing changed.
     */
    fun merge(rows: List<Place>, candidates: List<ParsedPlace>, withPhotos: Boolean): List<Place> {
        if (candidates.isEmpty()) return rows
        var changed = false
        val out = rows.map { r ->
            val e = if (eligible(r) && needsFields(r)) enrich(r, candidates, withPhotos) else r
            if (e !== r) changed = true
            e
        }
        return if (changed) out else rows
    }

    internal fun enrich(row: Place, candidates: List<ParsedPlace>, withPhotos: Boolean): Place {
        val m = rowMatch(row, candidates)?.first ?: return row
        if (m.permanentlyClosed) return row
        val label = m.source.label
        val src = row.fallbackSources.toMutableMap()
        var p = row
        m.rating?.takeIf { it.isStars && it.value > 0.0 && row.rating == null }?.let {
            p = p.copy(rating = it.value, reviewCount = it.count); src["rating"] = label
        }
        if (row.priceText.isNullOrBlank() && !m.priceText.isNullOrBlank()) p = p.copy(priceText = m.priceText, priceLevel = row.priceLevel ?: m.priceLevel)
        if (row.hours.size < 2 && m.hours.size >= 2) { p = p.copy(hours = m.hours); src["hours"] = label }
        if (row.menuUrl.isNullOrBlank() && !m.menuUrl.isNullOrBlank()) p = p.copy(menuUrl = m.menuUrl)
        if (withPhotos && row.photoUrls.isEmpty() && m.photoUrls.isNotEmpty()) {
            p = p.copy(photoUrls = m.photoUrls, photoDates = emptyList(), photoCategories = emptyList()); src["photoUrls"] = label
        }
        return if (p === row) row else p.copy(fallbackSources = src)
    }

    /**
     * The first page of a category search under No Google: [rows] enriched as [merge] does, Apple's own places that match no row added as
     * rows (matched with [rowMatch], so one place is never listed twice), then ordered rich-first by [richFirst]. Never drops a row. Built once,
     * before the page shows; later lookups fill fields in place and never reorder.
     */
    fun firstPage(rows: List<Place>, candidates: List<ParsedPlace>, withPhotos: Boolean, near: LatLng?): List<Place> {
        if (candidates.isEmpty()) return rows
        val merged = dropClosed(merge(rows, candidates, withPhotos), candidates)
        val used = HashSet<ParsedPlace>()
        for (r in rows) if (eligible(r)) rowMatch(r, candidates)?.first?.let { used += it }
        val have = merged.mapTo(HashSet()) { it.id }
        val extras = candidates.filter { it !in used }.mapNotNull { placeOf(it, near, withPhotos) }.filter { have.add(it.id) }
        return richFirst(dedupe(merged + extras))
    }

    /**
     * Rows of one business listed twice by two sources ("Papito" from Apple and "Papito Hayes" from Overture) become one row: the same phone line,
     * or the same street address with one name leading the other, or the shared same-business rule ([PlaceNames.match]) within [SAME_PLACE_M],
     * and never farther apart than [RowReach.MAX_M]. The richer row stays, in the first one's place, with the other's missing fields merged in.
     * Returns [rows] itself when nothing merged.
     */
    fun dedupe(rows: List<Place>): List<Place> {
        val out = ArrayList<Place>(rows.size)
        for (r in rows) {
            val i = if (eligible(r)) out.indexOfFirst { eligible(it) && sameBusiness(it, r) } else -1
            if (i < 0) { out += r; continue }
            val a = out[i]
            out[i] = if (richness(r) > richness(a)) mergeTwins(r, a) else mergeTwins(a, r)
        }
        return if (out.size == rows.size) rows else out
    }

    private fun richness(p: Place): Int = listOf(
        p.rating != null, p.photoUrls.isNotEmpty(), p.hours.size >= 2, !p.priceText.isNullOrBlank(), !p.phone.isNullOrBlank(), !p.website.isNullOrBlank(),
    ).count { it }

    internal fun sameBusiness(a: Place, b: Place): Boolean {
        if (!RowReach.within(a.location, b.location)) return false
        if (PlaceMatcher.samePhone(a.phone, b.phone)) return true
        val na = app.vela.core.util.PlaceNames.trading(a.name); val nb = app.vela.core.util.PlaceNames.trading(b.name)
        val related = app.vela.core.util.PlaceNames.match(na, nb) != app.vela.core.util.PlaceNames.Match.NONE
        if (related && a.location.distanceTo(b.location) <= SAME_PLACE_M) return true
        return PlaceMatcher.sameStreet(a.address, b.address) && (related || PlaceMatcher.nameScore(na, nb) > 0.0 || nameLeads(na, nb))
    }

    /** One normalized name begins with the whole other ("Papito" and "Papito Hayes"), the shorter at least four letters. */
    private fun nameLeads(a: String, b: String): Boolean {
        val ta = PlaceMatcher.normalizeName(a).split(' ').filter { it.isNotEmpty() }
        val tb = PlaceMatcher.normalizeName(b).split(' ').filter { it.isNotEmpty() }
        val (s, l) = if (ta.size <= tb.size) ta to tb else tb to ta
        return s.isNotEmpty() && s.joinToString("").length >= 4 && l.take(s.size) == s
    }

    /** [keep] with the fields it lacks taken from [other], their sources named like [enrich] does. */
    internal fun mergeTwins(keep: Place, other: Place): Place {
        val src = keep.fallbackSources.toMutableMap()
        var p = keep
        if (p.rating == null && other.rating != null) { p = p.copy(rating = other.rating, reviewCount = other.reviewCount); other.fallbackSources["rating"]?.let { src["rating"] = it } }
        if (p.priceText.isNullOrBlank() && !other.priceText.isNullOrBlank()) p = p.copy(priceText = other.priceText, priceLevel = p.priceLevel ?: other.priceLevel)
        if (p.hours.size < 2 && other.hours.size >= 2) { p = p.copy(hours = other.hours); other.fallbackSources["hours"]?.let { src["hours"] = it } }
        if (p.photoUrls.isEmpty() && other.photoUrls.isNotEmpty()) {
            p = p.copy(photoUrls = other.photoUrls, photoDates = emptyList(), photoCategories = emptyList()); other.fallbackSources["photoUrls"]?.let { src["photoUrls"] = it }
        }
        if (p.phone.isNullOrBlank() && !other.phone.isNullOrBlank()) p = p.copy(phone = other.phone)
        if (p.website.isNullOrBlank() && !other.website.isNullOrBlank()) p = p.copy(website = other.website)
        if (p.address.isNullOrBlank() && !other.address.isNullOrBlank()) p = p.copy(address = other.address)
        if (p.category.isNullOrBlank() && !other.category.isNullOrBlank()) p = p.copy(category = other.category)
        return if (p === keep) keep else p.copy(fallbackSources = src)
    }

    /** Rows that are a permanently closed place by their own flag or by the Apple candidate that is their place; Google lists none. Other rows keep their order. */
    fun dropClosed(rows: List<Place>, candidates: List<ParsedPlace>): List<Place> {
        val closed = rows.filter { it.permanentlyClosed || (eligible(it) && rowMatch(it, candidates)?.first?.permanentlyClosed == true) }
        return if (closed.isEmpty()) rows else rows.filterNot { r -> closed.any { it === r } }
    }

    private val OFFICE_WORDS = setOf("office", "offices", "consulting", "realty", "insurance", "attorney", "attorneys", "law", "accounting", "dba")

    private val FOOD = Regex(
        """restaurant|caf[eé]|coffee|tea house|\bbar\b|\bpub\b|brewery|bakery|pastry|bistro|diner|pizz|burger|sandwich|\bdeli\b|grocery|supermarket|food|ice cream|dessert|sushi|ramen|grill|cuisine|eatery|taqueria|steak""",
        RegexOption.IGNORE_CASE,
    )

    /** A bare row with no sign of a restaurant: a legal-entity name (a closing LLC, Inc, Dba...) or an office, in a category that is not food. */
    internal fun looksLikeJunk(p: Place): Boolean =
        !FOOD.containsMatchIn(p.category.orEmpty()) &&
            (app.vela.core.util.PlaceNames.trading(p.name) != app.vela.core.util.PlaceNames.unescapeEntities(p.name).trim() ||
                PlaceMatcher.normalizeName(p.name).split(' ').any { it in OFFICE_WORDS })

    /**
     * Rows with a star rating and a photo, then those with one of the two, then the bare ones, then bare rows that look like no restaurant
     * ([looksLikeJunk]: they sink, none is deleted); the incoming order holds inside each group.
     */
    fun richFirst(rows: List<Place>): List<Place> {
        fun rank(p: Place) = when {
            p.rating != null && p.photoUrls.isNotEmpty() -> 0
            p.rating != null || p.photoUrls.isNotEmpty() -> 1
            looksLikeJunk(p) -> 3
            else -> 2
        }
        return rows.withIndex().sortedWith(compareBy({ rank(it.value) }, { it.index })).map { it.value }
    }

    /** An Apple place as a result row, its fields named in [Place.fallbackSources]; null for a closed place, an address point or one with no position. */
    internal fun placeOf(c: ParsedPlace, near: LatLng?, withPhotos: Boolean): Place? {
        val at = c.location ?: return null
        if (c.name.isBlank() || c.permanentlyClosed || isAddressPoint(c)) return null
        val label = c.source.label
        val star = c.rating?.takeIf { it.isStars && it.value > 0.0 }
        val hours = c.hours.takeIf { it.size >= 2 }.orEmpty()
        val photos = if (withPhotos) c.photoUrls else emptyList()
        val src = buildMap {
            if (star != null) put("rating", label)
            if (hours.isNotEmpty()) put("hours", label)
            if (photos.isNotEmpty()) put("photoUrls", label)
        }
        val idPrefix = if (c.source == PlaceDataSource.DUCKDUCKGO) "ddg:" else "apple:"
        return Place(
            id = idPrefix + Integer.toHexString((c.name + at.lat + at.lng).hashCode()), name = c.name, location = at,
            category = c.category, address = c.address, rating = star?.value, reviewCount = star?.count,
            priceText = c.priceText, priceLevel = c.priceLevel, phone = c.phone, website = c.website, menuUrl = c.menuUrl, hours = hours,
            photoUrls = photos, temporarilyClosed = c.temporarilyClosed, distanceMeters = near?.distanceTo(at), fallbackSources = src,
        )
    }

    /**
     * A row that the list answer left without a rating or (with photos on) a photo: it asks Apple by name and street itself
     * ([lookupRow]). Never a dropped pin or an area.
     */
    fun needsRowLookup(p: Place, withPhotos: Boolean): Boolean = eligible(p) && (p.rating == null || (withPhotos && p.photoUrls.isEmpty()))

    /**
     * One row's own lookup, the place-details fallback's own query form ([appleQuery]): Apple first, Bing only when Apple has
     * no match for the place ([PlaceMatcher]). Four seconds each, no OpenStreetMap request. Null when neither knows the place.
     * Apple's own zone for the place is learned, so the card's status reads the place's clock.
     */
    suspend fun lookupRow(place: Place, http: PlaceHttp = defaultPlaceHttp, timeoutMs: Long = ROW_TIMEOUT_MS): FallbackDetails? =
        lookupRowChecked(place, http, timeoutMs).details

    /** A row lookup's answer; [failed] is true when a source did not answer (timeout, no connection, an error) and nothing was found, so it says nothing about the place. */
    class RowLookup(val details: FallbackDetails?, val failed: Boolean)

    const val ROW_TIMEOUT_MS = 6000L

    suspend fun lookupRowChecked(place: Place, http: PlaceHttp = defaultPlaceHttp, timeoutMs: Long = ROW_TIMEOUT_MS, sources: Set<PlaceDataSource> = PlaceSources.now()): RowLookup {
        var failed = false
        val counted = PlaceHttp { req ->
            val r = try { http.fetch(req) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (r == null) failed = true
            r
        }
        suspend fun <T> tried(block: suspend () -> T?): T? {
            var done = false
            val r = try {
                withTimeoutOrNull(timeoutMs) { withContext(Dispatchers.Default) { block().also { done = true } } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (!done) failed = true
            return r
        }
        val isLive = (http === defaultPlaceHttp)
        val ddgEntry = if (isLive && PlaceDataSource.DUCKDUCKGO in sources && ProviderCircuitBreaker.canTry(ProviderCircuitBreaker.Source.DUCKDUCKGO)) {
            tried {
                val entries = DuckDuckGoPlaces.searchEntries(counted, rowBingQuery(place), place.location).filterNot { isAddressPoint(it.place) }
                if (entries.isNotEmpty()) ProviderCircuitBreaker.recordSuccess(ProviderCircuitBreaker.Source.DUCKDUCKGO)
                val all = entries.map { it.place }
                rowMatch(place, all)?.let { (m, confidence) ->
                    val e = entries.firstOrNull { it.place === m }
                    e?.timezone?.let { z -> PlaceZones.learn(null, place.location.lat, place.location.lng, z) }
                    Accepted(m, confidence) to e?.appleAuid
                }
            }
        } else null
        val ddg = ddgEntry?.first
        val apple = if (PlaceDataSource.APPLE !in sources) null else tried {
            val tryLegacy = !isLive || ProviderCircuitBreaker.canTry(ProviderCircuitBreaker.Source.APPLE_SEARCH)
            val legacy = if (tryLegacy) {
                val apple = if (isLive) ProviderCircuitBreaker.appleSearch(counted) else counted
                AppleMapsPlaces.searchWithZones(apple, rowAppleQuery(place), place.location).filterNot { isAddressPoint(it.first) }
            } else emptyList()
            val zoned = if (legacy.isNotEmpty() || !isLive) legacy
            else AppleMapsPlaces.searchSsrWithZones(counted, rowAppleQuery(place), place.location, appleAuidHint = ddgEntry?.second).filterNot { isAddressPoint(it.first) }
            val all = zoned.map { it.first }
            rowMatch(place, all)?.let { (m, confidence) ->
                zoned.firstOrNull { it.first === m }?.second?.let { z -> PlaceZones.learn(null, place.location.lat, place.location.lng, z) }
                Accepted(m, confidence, AppleMapsPlaces.childHours(m, all))
            }
        }
        val bing = if (PlaceDataSource.BING !in sources || apple != null || (ddg != null && ddg.place.rating != null && ddg.place.photoUrls.isNotEmpty())) null else tried {
            val offsetMin = PlaceZones.zoneFor(place)?.offsetSec(System.currentTimeMillis() / 1000L)?.div(60)
            rowMatch(place, BingPlaceCard.search(counted, rowBingQuery(place), place.location, offsetMin).filterNot(::isAddressPoint))?.let { (m, confidence) -> Accepted(m, confidence) }
        }
        val details = FallbackMerge.merge(apple, bing, ddg = ddg).takeUnless { it.isEmpty }
        return RowLookup(details, failed && details == null)
    }

    private val COUNTRIES = setOf("usa", "us", "united states", "united states of america", "canada", "uk", "united kingdom", "france", "japan", "england")

    /** The town or city part of an address line list ("Powell St, San Francisco, CA 94102, USA" gives "San Francisco"); null when there is none. */
    internal fun locality(address: String?): String? {
        val parts = address?.split(',')?.map { it.trim() }.orEmpty()
            .filter { it.length > 2 && it.none(Char::isDigit) && it.lowercase() !in COUNTRIES }
        return if (parts.size >= 2) parts[1] else parts.firstOrNull()
    }

    private fun streetLine(place: Place): String? =
        place.address?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() && it[0].isDigit() }

    /**
     * What Apple's search box gets for a row: the trading name ([PlaceNames.trading]: entities read, "Dba" and a closing "LLC" set aside)
     * and the street line when it has a house number; with none, the town or city instead, so a chain is asked about near the row and a
     * bare street name does not stand in for an address.
     */
    internal fun rowAppleQuery(place: Place): String {
        val name = app.vela.core.util.PlaceNames.trading(place.name)
        return streetLine(place)?.let { "$name $it" } ?: locality(place.address)?.let { "$name $it" } ?: name
    }

    /** What Bing's search box gets for a row: name and address with a house number, else the name alone (the request carries the row's coordinates). */
    internal fun rowBingQuery(place: Place): String {
        val name = app.vela.core.util.PlaceNames.trading(place.name)
        return if (streetLine(place) != null) bingQuery(place.copy(name = name)) else name
    }

    /** A candidate this close, whose name is the row's plus or minus generic words, is the row's own place ("Ula" and "Ula Restaurant & Tapas Bar"). */
    const val SAME_PLACE_M = 60.0

    /**
     * The candidate that is the row's place: [PlaceMatcher.best] first (same name, and the same street or within 75 m), else the nearest one within
     * [SAME_PLACE_M] that the project's shared twin rule reads as the same business ([PlaceNames.match]: equal, one name the other plus
     * generic words such as "restaurant", "bar", "midtown", or the same identifying words; its OVERLAP kind is meant for two points within
     * tens of meters). Confidence 0.5 for the second kind.
     */
    internal fun rowMatch(place: Place, candidates: List<ParsedPlace>): Pair<ParsedPlace, Double>? {
        PlaceMatcher.best(place, candidates)?.let { (m, r) -> return m to r.confidence }
        return candidates.filter { c ->
            c.location != null && place.location.distanceTo(c.location) <= SAME_PLACE_M &&
                app.vela.core.util.PlaceNames.match(app.vela.core.util.PlaceNames.trading(place.name), app.vela.core.util.PlaceNames.trading(c.name))
                    .let { it != app.vela.core.util.PlaceNames.Match.NONE }
        }.minByOrNull { place.location.distanceTo(it.location!!) }?.let { it to 0.5 }
    }

    /** A reply entry that is only the address itself ("175 Maiden Ln" listed under its own street line): never a place to match. */
    internal fun isAddressPoint(c: ParsedPlace): Boolean = PlaceMatcher.sameAddress(c.name, c.address)

    /** What the per-row lookups learned, per place key, for 24 hours; a place nobody knows is remembered for [MISS_TTL_MS]. */
    class RowAnswer(val details: FallbackDetails?, val atMs: Long, val failed: Boolean = false, val at: LatLng? = null)

    const val ROW_TTL_MS = 24 * 3_600_000L
    const val MISS_TTL_MS = 5 * 60_000L

    /** A source that did not answer says nothing about the place: asked again after this. */
    const val FAILED_TTL_MS = 30_000L
    private const val MAX_ROWS_CACHED = 400
    private val rowCache = object : LinkedHashMap<String, RowAnswer>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RowAnswer>?) = size > MAX_ROWS_CACHED
    }

    /** The answer kept for [key]; with [row] given, one kept for a row farther than [RowReach.MAX_M] from it is another place's and is not returned. */
    fun cachedRow(key: String, nowMs: Long = System.currentTimeMillis(), row: LatLng? = null): RowAnswer? = synchronized(rowCache) {
        rowCache[key]?.takeIf { nowMs - it.atMs < if (it.failed) FAILED_TTL_MS else if (it.details == null) MISS_TTL_MS else ROW_TTL_MS }
            ?.takeIf { row == null || it.at == null || RowReach.within(row, it.at) }
    }

    fun rememberRow(key: String, details: FallbackDetails?, nowMs: Long = System.currentTimeMillis(), failed: Boolean = false, row: LatLng? = null) {
        synchronized(rowCache) { rowCache[key] = RowAnswer(details, nowMs, failed, row) }
    }

    /** Within this of the place the phone's clock is taken for the place's. */
    const val NEAR_CLOCK_M = 200_000.0

    /**
     * The status line of a result card from the place's own hours ("Open · Closes 9 PM"), for a row with no ready-made
     * status text; null with one (the caller shows that), with a closure flag, with no parseable hours, or when no clock
     * is trustworthy. The clock is the place's own zone when known ([PlaceZones]); with none known the phone's, and only
     * while the row's distance is within [NEAR_CLOCK_M]: a far place with an unknown zone shows no status
     * instead of a wrong one.
     */
    fun resultStatus(place: Place, nowMs: Long = System.currentTimeMillis()): Pair<String, Boolean>? {
        if (!place.statusText.isNullOrBlank() || place.permanentlyClosed || place.temporarilyClosed || place.hours.isEmpty()) return null
        val now: LocalDateTime = PlaceZones.localDateTime(place, nowMs)
            ?: if ((place.distanceMeters ?: Double.MAX_VALUE) <= NEAR_CLOCK_M) LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZoneId.systemDefault()) else return null
        val s = OpeningHours.statusAt(place.hours, now) ?: return null
        return ((if (s.open) "Open" else "Closed") + " · " + s.detail) to s.open
    }
}
