package app.vela.core.placedata

import app.vela.core.model.Place
import app.vela.core.model.PlaceDetails
import app.vela.core.util.PlaceZones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Place details from Apple Maps, Bing and DuckDuckGo, merged field by field, each field naming its source. */
data class FallbackDetails(
    val category: Sourced<String>? = null,
    val address: Sourced<String>? = null,
    val phone: Sourced<String>? = null,
    val website: Sourced<String>? = null,
    /** Per-day lines, Monday first, the shape of Place.hours. */
    val hours: Sourced<List<String>>? = null,
    val specialHours: Sourced<List<SpecialHours>>? = null,
    /** Hours of a child place, such as a hospital's emergency room. */
    val relatedHours: Sourced<List<NamedHours>>? = null,
    val statusText: Sourced<String>? = null,
    val rating: Sourced<RatingInfo>? = null,
    val reviews: Sourced<List<ReviewSnippet>>? = null,
    val photoUrls: Sourced<List<String>>? = null,
    /** The photos' categories and ISO dates, lined up with [photoUrls] (empty when that source gave none). */
    val photoCategories: List<String?> = emptyList(),
    val photoDates: List<String?> = emptyList(),
    /** Apple's price range as currency symbols ("$$") with its 1..4 level. */
    val price: Sourced<Pair<String, Int?>>? = null,
    val description: Sourced<String>? = null,
    /** A page with the menu (Apple's and Bing's Menu button). */
    val menuUrl: Sourced<String>? = null,
    /** The reservation and order partners' own pages, at most one per kind, the first source to have a kind winning. */
    val partners: Sourced<List<PartnerLink>>? = null,
    /** Set only when a source says so; the value is the source that said it. */
    val permanentlyClosedBy: PlaceDataSource? = null,
    val temporarilyClosedBy: PlaceDataSource? = null,
    /** Matcher confidence of each source that was accepted; a source missing here was rejected, timed out or failed. */
    val confidence: Map<PlaceDataSource, Double> = emptyMap(),
    /** Each review provider's own totals, merged across the two sources by provider name. */
    val providerTotals: List<app.vela.core.model.ProviderTotal> = emptyList(),
    /** Each source's stated features by source label ("Apple Maps", "Bing", "OpenStreetMap"), for [AboutFromSources]. */
    val features: Map<String, Map<AboutFeature, Boolean>> = emptyMap(),
) {
    val isEmpty: Boolean get() = confidence.isEmpty() && features.isEmpty()

    /** The part of this that the existing details type can hold. Only star ratings map to `rating`
     *  (Apple's own 0..100 score is not stars); the photos, reviews and extra hours need new UI. */
    fun toPlaceDetails() = PlaceDetails(
        rating = rating?.value?.takeIf { it.isStars }?.value,
        reviewCount = rating?.value?.takeIf { it.isStars }?.count,
        hours = hours?.value.orEmpty(),
        address = address?.value, phone = phone?.value, website = website?.value,
        statusText = statusText?.value, category = category?.value,
        temporarilyClosed = temporarilyClosedBy != null,
    )
}

/** What the review merge did with one source's cards, for [FallbackMerge.reviewLine]. */
class ReviewStat {
    var kept = 0
    var noStars = 0
    var otherBranch = 0
    var duplicate = 0
}

/** A candidate that passed [PlaceMatcher], with what its source adds beside it. */
internal data class Accepted(val place: ParsedPlace, val confidence: Double, val related: List<NamedHours> = emptyList())

internal object FallbackMerge {
    /** [sel]'s per-photo list of the source whose photo links are used, or empty when it holds no value or does not line up with them. */
    private fun photoMeta(sources: List<Pair<PlaceDataSource, Accepted>>, sel: (ParsedPlace) -> List<String?>): List<String?> {
        val p = sources.firstOrNull { (_, a) -> a.place.photoUrls.isNotEmpty() }?.second?.place ?: return emptyList()
        return sel(p).takeIf { it.size == p.photoUrls.size && it.any { v -> v != null } } ?: emptyList()
    }

    /**
     * Rules: Apple first for contact fields, hours, special hours and emergency-room rows (its hours
     * matched Google where both were checked); Bing and DuckDuckGo fill what Apple lacks, Bing supplies
     * the status line and description; photos come from Apple, else Bing, else DuckDuckGo; a star rating
     * (Apple's, Bing's or DuckDuckGo's) beats Apple's own 0..100 score; all three contribute reviews,
     * each once, the sites' totals, and what the place offers.
     */
    fun merge(
        apple: Accepted?,
        bing: Accepted?,
        stats: MutableMap<PlaceDataSource, ReviewStat>? = null,
        ddg: Accepted? = null,
    ): FallbackDetails {
        val sources = listOfNotNull(
            apple?.let { PlaceDataSource.APPLE to it },
            bing?.let { PlaceDataSource.BING to it },
            ddg?.let { PlaceDataSource.DUCKDUCKGO to it },
        )
        fun <T> first(sel: (ParsedPlace) -> T?): Sourced<T>? =
            sources.firstNotNullOfOrNull { (s, a) -> sel(a.place)?.let { Sourced(it, s) } }
        val stars = first { p -> p.rating?.takeIf { it.isStars } }
        val links = PartnerKinds.ALL.mapNotNull { k -> sources.firstNotNullOfOrNull { (_, a) -> a.place.partnerLinks.firstOrNull { it.kind == k } } }
        return FallbackDetails(
            category = first { it.category }, address = first { it.address }, phone = first { it.phone }, website = first { it.website },
            hours = first { it.hours.takeIf { h -> h.isNotEmpty() } },
            specialHours = first { it.specialHours.takeIf { h -> h.isNotEmpty() } },
            relatedHours = apple?.related?.takeIf { it.isNotEmpty() }?.let { Sourced(it, PlaceDataSource.APPLE) },
            statusText = bing?.place?.statusText?.let { Sourced(it, PlaceDataSource.BING) },
            rating = stars ?: first { it.rating },
            reviews = mergedReviews(sources, stats),
            providerTotals = mergedTotals(sources),
            photoUrls = first { it.photoUrls.takeIf { p -> p.isNotEmpty() } },
            photoCategories = photoMeta(sources) { it.photoCategories }, photoDates = photoMeta(sources) { it.photoDates },
            price = first { p -> p.priceText?.takeIf { it.isNotBlank() }?.let { it to p.priceLevel } },
            description = bing?.place?.description?.let { Sourced(it, PlaceDataSource.BING) },
            menuUrl = first { it.menuUrl },
            partners = links.takeIf { it.isNotEmpty() }?.let { l -> Sourced(l, sources.first { (_, a) -> a.place.partnerLinks.isNotEmpty() }.first) },
            permanentlyClosedBy = sources.firstOrNull { it.second.place.permanentlyClosed }?.first,
            temporarilyClosedBy = sources.firstOrNull { it.second.place.temporarilyClosed }?.first,
            confidence = sources.associate { (s, a) -> s to a.confidence },
            features = sources.filter { (_, a) -> a.place.features.isNotEmpty() }.associate { (s, a) -> s.label to a.place.features },
        )
    }

    /**
     * Both sources' reviews, kept together: a review whose own listing id differs from its source's
     * matched listing id belongs to another branch and is dropped, but only when both ids come from
     * the same vendor (a Yelp review id is never compared with a Tripadvisor listing id). Duplicates go
     * by provider + review id or provider + author + the same opening text (the same review seen
     * through both carriers, its date a day apart between UTC and local rendering); a review with no
     * known id additionally matches provider + author + date, and one with neither id nor author the
     * same opening text alone. Two different ids stay two reviews even with the same author and date. A duplicate never costs what the
     * kept copy lacks: a missing rating, link or photo is backfilled from it. Newest first; a date
     * neither format reads keeps its source order at the end. The [Sourced] source is the first source
     * that actually contributed a kept review, for the missing-author fallback.
     */
    fun mergedReviews(
        sources: List<Pair<PlaceDataSource, Accepted>>,
        /** Per source, for the diagnostics line: what was dropped and why, and what was kept. */
        stats: MutableMap<PlaceDataSource, ReviewStat>? = null,
    ): Sourced<List<ReviewSnippet>>? {
        val kept = ArrayList<ReviewSnippet>()
        val indexById = HashMap<String, Int>()
        val indexByRest = HashMap<String, Int>()
        var firstSrc: PlaceDataSource? = null
        val keptSrc = ArrayList<PlaceDataSource>()
        fun restKeys(r: ReviewSnippet, p: String, author: String?): List<String> {
            if (author == null) return listOf("t:$p:${r.text.take(60).lowercase()}")
            return listOfNotNull(
                r.dateText?.let { "ad:$p:${author.lowercase()}:${reviewDateKey(it) ?: it}" },
                "at:$p:${author.lowercase()}:${r.text.take(60).lowercase()}",
            )
        }
        for ((s, a) in sources) for (r in a.place.reviews) {
            val st = stats?.getOrPut(s) { ReviewStat() }
            val lid = r.listingId; val own = a.place.listingId
            if (lid != null && own != null && lid != own &&
                !isOtherVendor(r.listingProvider, a.place.listingProvider)
            ) { st?.let { it.otherBranch++ }; continue }
            val p = r.provider?.lowercase().orEmpty()
            val author = r.author?.trim()?.takeIf { it.isNotEmpty() }
            val idKey = r.reviewId?.takeIf { it.isNotBlank() }?.let { "id:$p:$it" }
            val rest = restKeys(r, p, author)
            // A review that carries its own id is only ever a duplicate of the same id or the same
            // text: two different ids stay two reviews even with the same author and date. Without
            // an id the documented chain applies, so author + date still catches a carrier echo.
            val textKeys = rest.filter { it.startsWith("at:") || it.startsWith("t:") }
            val dup = if (idKey != null) {
                indexById[idKey] ?: textKeys.firstNotNullOfOrNull { indexByRest[it] }
            } else {
                rest.firstNotNullOfOrNull { indexByRest[it] }
            }
            if (dup != null) {
                val old = kept[dup]
                val preferNew = (old.isPreview && !r.isPreview) || (old.isPreview == r.isPreview && r.text.length > old.text.length)
                kept[dup] = old.copy(
                    text = if (preferNew) r.text else old.text,
                    rating = old.rating ?: r.rating,
                    reviewId = old.reviewId?.takeIf { it.isNotBlank() } ?: r.reviewId,
                    fullReviewUrl = old.fullReviewUrl ?: r.fullReviewUrl,
                    authorPhoto = old.authorPhoto ?: r.authorPhoto,
                    isPreview = if (preferNew) r.isPreview else old.isPreview,
                )
                if (idKey != null) indexById.putIfAbsent(idKey, dup)
                rest.forEach { indexByRest.putIfAbsent(it, dup) }
                st?.let { it.duplicate++ }
                continue
            }
            val idx = kept.size
            kept += r
            keptSrc += s
            st?.let { it.kept++ }
            if (firstSrc == null) firstSrc = s
            if (idKey != null) indexById[idKey] = idx
            rest.forEach { indexByRest.putIfAbsent(it, idx) }
        }
        // A kept card with no star rating (even after a duplicate's backfill) is left out of the review list by reviewsOf.
        if (stats != null) kept.forEachIndexed { i, r -> if (r.rating?.takeIf { it.isFinite() && it > 0.0 } == null && !PlaceFallbackMerge.isTip(r)) stats[keptSrc[i]]?.let { it.noStars++ } }
        if (kept.isEmpty()) return null
        val sorted =kept.sortedWith(compareByDescending<ReviewSnippet> { reviewDateKey(it.dateText) ?: Long.MIN_VALUE })
        return Sourced(sorted, firstSrc!!)
    }

    /**
     * One diagnostics line per matched source: the review providers it carried with their rating and total, the cards it
     * parsed, and how many were kept or dropped and why. "0 cards" with only Apple's own score means the listing has no
     * partner feeding reviews (Apple sends an empty review block then), not a lost source.
     */
    fun reviewLine(source: PlaceDataSource, a: Accepted, st: ReviewStat?): String {
        val p = a.place
        val totals = p.providerTotals.joinToString { t ->
            t.provider + (t.rating?.let { " " + String.format(java.util.Locale.US, "%.1f", it) } ?: "") + (t.count?.let { " ($it)" } ?: "")
        }.ifEmpty {
            p.rating?.let { r -> "${r.provider ?: source.label} " + String.format(java.util.Locale.US, "%.1f", r.value) + (r.count?.let { " ($it)" } ?: "") + if (r.isStars) "" else " own score" } ?: "no rating"
        }
        val providers = p.reviews.mapNotNull { it.provider }.distinct().joinToString("+").ifEmpty { "-" }
        val s = st ?: ReviewStat()
        return "fallback reviews: ${source.label}: $totals; ${p.reviews.size} cards by $providers; listed ${s.kept - s.noStars}; " +
            "dropped no-stars ${s.noStars}, other-branch ${s.otherBranch}, duplicate ${s.duplicate}"
    }

    /** True only when both listing vendors are known and differ: ids from different vendors are never compared. */
    internal fun isOtherVendor(reviewVendor: String?, placeVendor: String?): Boolean =
        reviewVendor != null && placeVendor != null && !reviewVendor.equals(placeVendor, ignoreCase = true)

    /** Provider totals merged by name: the larger count wins, the first rating stands. */
    fun mergedTotals(sources: List<Pair<PlaceDataSource, Accepted>>): List<app.vela.core.model.ProviderTotal> {
        val by = LinkedHashMap<String, app.vela.core.model.ProviderTotal>()
        for ((_, a) in sources) for (t in a.place.providerTotals) {
            val cur = by[t.provider.lowercase()]
            by[t.provider.lowercase()] = when {
                cur == null -> t
                (t.count ?: 0) > (cur.count ?: 0) -> cur.copy(count = t.count, rating = cur.rating ?: t.rating)
                else -> cur.copy(rating = cur.rating ?: t.rating)
            }
        }
        return by.values.toList()
    }

    /** A sortable day key from Apple's ISO date ("2026-11-16") or Bing's text ("Nov 7, 2026"); null when neither reads. */
    internal fun reviewDateKey(dateText: String?): Long? {
        val t = dateText?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        runCatching { return java.time.LocalDate.parse(t).toEpochDay() }
        return runCatching {
            java.time.LocalDate.parse(t, java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", java.util.Locale.US)).toEpochDay()
        }.getOrNull()
    }
}

/** The app's shared transport: mobile-friendly timeouts, no retries (a source that is slow is skipped, not waited for). */
val defaultPlaceHttp: PlaceHttp by lazy {
    OkHttpPlaceHttp(
        OkHttpClient.Builder().connectTimeout(4000, TimeUnit.MILLISECONDS).readTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).build(),
    )
}

/**
 * What Apple's search box gets: the name and the street line (the part before the first comma, only when it starts with a house number).
 * A big chain asked by name alone comes back ranked around the requester, not around the place.
 */
internal fun appleQuery(place: Place): String {
    val street = place.address?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() && it[0].isDigit() }
    return if (street == null) place.name else "${place.name} $street"
}

/** What Bing's search box gets: the name and the street address without zip code and country. */
internal fun bingQuery(place: Place): String {
    // A ZIP is a 5 digit group that ends a comma part ("CA 90049, USA"); the 5 digit house number of
    // "12345 Sunset Blvd" and the longer numbers of other countries stay.
    val addr = place.address?.replace(Regex(",?\\s*(?<!\\d)\\d{5}(-\\d{4})?(?=\\s*(,|$))"), "")?.replace(Regex(",?\\s*(USA|United States)$"), "")
    return if (addr.isNullOrBlank()) place.name else "${place.name} $addr"
}

/**
 * Asks [sources] at the same time, each with its own [timeoutMs] and its own pause after failures
 * ([ProviderCircuitBreaker]), keeps only a candidate that [PlaceMatcher] takes for the place, and merges them
 * ([FallbackMerge.merge]). On the app's own transport Apple is read from the place's page whenever its search refuses.
 * A source that fails, is slow or answers with another place contributes nothing.
 */
suspend fun fetchFallbackDetails(
    place: Place,
    http: PlaceHttp = defaultPlaceHttp,
    timeoutMs: Long = 7000,
    /** The sources whose switch is on ([PlaceSources]). */
    sources: Set<PlaceDataSource> = PlaceSources.now(),
    /** OpenStreetMap's tags for the place, on the app's own transport only: a test with a fake [http] stays offline. */
    osm: (suspend (Place) -> Map<AboutFeature, Boolean>?)? =
        if (http === defaultPlaceHttp) { p -> OsmPlaceFeatures.fetch(p) } else null,
    /** DuckDuckGo's answer, on the app's own transport or given by a test. */
    ddgFetch: (suspend (Place) -> List<DuckDuckGoPlaces.Entry>)? =
        if (http === defaultPlaceHttp) { p ->
            if (!ProviderCircuitBreaker.canTry(ProviderCircuitBreaker.Source.DUCKDUCKGO)) emptyList()
            else {
                val raw = http.fetch(DuckDuckGoPlaces.request(bingQuery(p), p.location))
                if (raw == null) {
                    ProviderCircuitBreaker.recordFailure(ProviderCircuitBreaker.Source.DUCKDUCKGO)
                    emptyList()
                } else {
                    ProviderCircuitBreaker.recordSuccess(ProviderCircuitBreaker.Source.DUCKDUCKGO)
                    DuckDuckGoPlaces.parseEntries(raw)
                }
            }
        } else null,
    /** Apple's own page for the place ([AppleMapsPlaces.searchSsrWithZones]), on the app's own transport or given by a test. */
    appleSsrFetch: (suspend (Place, String?) -> List<Pair<ParsedPlace, String?>>)? =
        if (http === defaultPlaceHttp) { p, auid ->
            AppleMapsPlaces.searchSsrWithZones(http, appleQuery(p), p.location, appleAuidHint = auid)
        } else null,
): FallbackDetails = coroutineScope {
    val appleStat = SourceStat(); val bingStat = SourceStat(); val ddgStat = SourceStat()
    val ddgDeferred = ddgFetch?.takeIf { PlaceDataSource.DUCKDUCKGO in sources }?.let { ask ->
        async {
            guarded(timeoutMs) {
                ddgStat.started = true
                val t0 = System.nanoTime()
                val entries = ask(place)
                ddgStat.ms = (System.nanoTime() - t0) / 1_000_000
                ddgStat.chars = entries.size
                val all = entries.map { it.place }
                PlaceMatcher.best(place, all)?.let { (m, r) ->
                    val entry = entries.firstOrNull { it.place === m }
                    entry?.timezone?.let { z -> PlaceZones.learn(null, place.location.lat, place.location.lng, z) }
                    Accepted(m, r.confidence) to entry?.appleAuid
                }
            }
        }
    }
    val apple = async {
        guarded(timeoutMs) {
            if (PlaceDataSource.APPLE !in sources) return@guarded null
            val tryLegacySearch = appleSsrFetch == null || ProviderCircuitBreaker.canTry(ProviderCircuitBreaker.Source.APPLE_SEARCH)
            val legacyZoned = if (tryLegacySearch) {
                val measured = appleStat.measure(http)
                val counted = if (appleSsrFetch != null) ProviderCircuitBreaker.appleSearch(measured) else measured
                AppleMapsPlaces.searchWithZones(counted, appleQuery(place), place.location)
            } else emptyList()
            val zoned = if (legacyZoned.isNotEmpty() || appleSsrFetch == null) legacyZoned
            else {
                // DuckDuckGo may name Apple's id for the place, which saves the search: waited for briefly.
                val auid = runCatching { withTimeoutOrNull(2500L) { ddgDeferred?.await()?.second } }.getOrNull()
                appleStat.started = true
                val t0 = System.nanoTime()
                val ssr = appleSsrFetch(place, auid)
                appleStat.ms = (System.nanoTime() - t0) / 1_000_000
                appleStat.chars = ssr.size
                ssr
            }
            val all = zoned.map { it.first }
            PlaceMatcher.best(place, all)?.let { (m, r) ->
                // The matched place's own zone, so the sheet can read its clock with no Google reply at all.
                zoned.firstOrNull { it.first === m }?.second?.let { z -> PlaceZones.learn(null, place.location.lat, place.location.lng, z) }
                Accepted(m, r.confidence, AppleMapsPlaces.childHours(m, all))
            }
        }
    }
    val bing = async {
        guarded(timeoutMs) {
            if (PlaceDataSource.BING !in sources) return@guarded null
            if (http === defaultPlaceHttp && !ProviderCircuitBreaker.canTry(ProviderCircuitBreaker.Source.BING)) return@guarded null
            // Bing judges "Closed now, opens at" on the clock this cookie names: the place's own offset when known, else none.
            val offsetMin = PlaceZones.zoneFor(place)?.offsetSec(System.currentTimeMillis() / 1000L)?.div(60)
            val cards = BingPlaceCard.search(bingStat.measure(http), bingQuery(place), place.location, offsetMin)
            if (http === defaultPlaceHttp) {
                if (bingStat.chars == 0) ProviderCircuitBreaker.recordFailure(ProviderCircuitBreaker.Source.BING)
                else ProviderCircuitBreaker.recordSuccess(ProviderCircuitBreaker.Source.BING)
            }
            PlaceMatcher.best(place, cards)?.let { (m, r) -> Accepted(m, r.confidence) }
        }
    }
    // One Overpass request, only while Google gave no feature group besides Accessibility (a place with Google's groups needs none).
    val osmAsk = osm?.takeIf { !AboutFromSources.hasFullGroups(place.about) }
    val osmFeatures = osmAsk?.let { ask -> async { guarded(OSM_BUDGET_MS) { ask(place) } } }
    val a = apple.await(); val b = bing.await(); val d = ddgDeferred?.await()?.first
    // One line per fallback: which source answered, how long it took and how much it sent, so a source
    // that is missing from "fallback: Bing" can be told apart (timeout, failed, answered but not this place).
    runCatching { android.util.Log.i("VelaPlaceLoad", "fallback sources: apple ${appleStat.describe(a != null)}; bing ${bingStat.describe(b != null)}; ddg ${ddgStat.describe(d != null)}; budget ${timeoutMs} ms") }
    val stats = HashMap<PlaceDataSource, ReviewStat>()
    val merged = FallbackMerge.merge(a, b, stats, ddg = d)
    for ((src, acc) in listOf(PlaceDataSource.APPLE to a, PlaceDataSource.BING to b, PlaceDataSource.DUCKDUCKGO to d)) {
        if (acc != null) runCatching { android.util.Log.i("VelaPlaceLoad", FallbackMerge.reviewLine(src, acc, stats[src])) }
    }
    val fromOsm = osmFeatures?.await()?.takeIf { it.isNotEmpty() }
    if (fromOsm == null) merged else merged.copy(features = merged.features + (AboutFromSources.OSM_LABEL to fromOsm))
}

/** Overpass's own budget: it answers in 1 to 3 s when healthy, and a slow mirror is canceled at that mark, so it holds the rest of the details for 2.5 s at most. */
private const val OSM_BUDGET_MS = 3500L

/** What one source did in a fallback call: for the diagnostics line only. */
private class SourceStat {
    @Volatile var started = false
    @Volatile var ms = -1L
    @Volatile var chars = -1
    fun measure(inner: PlaceHttp) = PlaceHttp { req ->
        started = true
        val t = System.nanoTime()
        val r = inner.fetch(req)
        ms = (System.nanoTime() - t) / 1_000_000
        chars = r?.length ?: 0
        r
    }
    fun describe(matched: Boolean): String = when {
        !started -> "not asked"
        ms < 0 -> "timeout or error"
        chars == 0 -> "no reply ${ms} ms"
        matched -> "matched ${ms} ms $chars chars"
        else -> "no match ${ms} ms $chars chars"
    }
}

private suspend fun <T> guarded(timeoutMs: Long, block: suspend () -> T?): T? = try {
    withTimeoutOrNull(timeoutMs) { withContext(Dispatchers.Default) { block() } }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}
