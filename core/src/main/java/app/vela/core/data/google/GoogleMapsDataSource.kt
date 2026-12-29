package app.vela.core.data.google

import app.vela.core.VelaConfig
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.diag.DiagLog
import app.vela.core.data.CalibrationNeededException
import app.vela.core.data.CategoryFilter
import app.vela.core.data.LowDataMode
import app.vela.core.data.LowRamMode
import app.vela.core.data.MapDataSource
import app.vela.core.data.SuggestResult
import app.vela.core.data.RerouteFallback
import app.vela.core.data.RouteBudget
import app.vela.core.data.RouteEngine
import app.vela.core.data.RouteGeometry
import app.vela.core.data.RoutingPrefs
import app.vela.core.data.ValhallaRouter
import app.vela.core.data.abandonableAsync
import app.vela.core.data.google.BrowserHeaders.browserHeaders
import app.vela.core.data.google.BrowserHeaders.browserXhrHeaders
import app.vela.core.data.google.parse.DirectionsParser
import app.vela.core.data.google.parse.EntityListParser
import app.vela.core.data.google.parse.PhotosParser
import app.vela.core.data.google.parse.RevealParser
import app.vela.core.data.google.parse.ReviewsParser
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Review
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.SearchResult
import app.vela.core.model.TravelMode
import app.vela.core.model.isAreaOrAddress
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import kotlin.math.ln
import kotlin.math.log2
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The real extractor, calibrated against maps.google.com (2026-06-15).
 *
 * Search is `/search?tbm=map&q=…` plus a pb built by [SearchPb] from the calibrated
 * template, which carries the viewport (center + span) and the page offset.
 * Directions needs a pb (built by [DirectionsPb]) but no session token. Both are the same endpoints google.com/maps calls from a browser, so
 * they work without Play Services — good for GrapheneOS.
 */
@Singleton
/**
 * How prominent a place is on the map ≈ how many people know it. Review count dominates (a Safeway has
 * thousands, the sushi counter inside it dozens), log-compressed so a mega-chain doesn't utterly bury
 * everything, and nudged by rating so among similarly-popular places the better-rated wins.
 */
fun ambientProminence(p: Place): Double =
    ln((p.reviewCount ?: 0) + 1.0) * (0.6 + (p.rating ?: 3.5) / 10.0) +
        (categoryPrior(p.category) - NEUTRAL_PRIOR) * PRIOR_WEIGHT

/**
 * What KIND of place it is, on the same 1.0-4.5 scale the open-places bake uses, so the two places
 * sources rank alike (user 2026-09-18: "hospitals, supermarkets, shit like that should be the big
 * POIs in a plaza"). Google returns no ranking of its own - the ambient pool is the merge of ~13
 * per-category searches, each ordered by its own relevance - so review count was the whole story,
 * and a busy taco window could take the label off the hospital behind it.
 *
 * It is applied as a DIFFERENCE from [NEUTRAL_PRIOR] (the everyday-business tier), not as an
 * addition, so an ordinary restaurant's prominence is unchanged and the zoom x prominence label
 * tiers keep meaning what they meant: anchors rise, unknown-category junk sinks, the middle stays.
 *
 * Google's category text arrives in the app's language, and these keywords are English, so a
 * non-English session simply gets the neutral prior - the ranking it had before this existed.
 * Sharing the multilingual keyword tables CategoryFilter already carries is the upgrade path.
 */
internal fun categoryPrior(category: String?): Double {
    val c = category?.lowercase()?.trim() ?: return 1.6 // no category at all: the fan-out's junk tier
    fun any(vararg k: String) = k.any { it in c }
    return when {
        any("hospital", "medical center", "medical centre", "university", "college", "airport",
            "stadium", "arena", "museum", "zoo", "aquarium", "amusement park", "theme park",
            "shopping mall", "shopping center", "shopping centre", "supermarket", "grocery",
            "department store", "convention cent", "casino", "warehouse club") -> 4.5
        any("hotel", "motel", "resort", "pharmacy", "drugstore", "bank", "credit union",
            "movie theater", "cinema", "gym", "fitness", "library", "church", "mosque",
            "synagogue", "temple", "bowling", "hardware", "car dealer", "furniture",
            "electronics", "sporting goods", "home improvement", "discount store") -> 3.2
        any("restaurant", "cafe", "café", "coffee", "bar", "pub", "bakery", "fast food",
            "ice cream", "brewery", "winery", "gas station", "charging station", "auto repair",
            "car wash", "pet store", "book store", "bookstore", "clothing", "shoe store",
            "jewelry", "florist", "liquor", "tobacco", "toy store", "bicycle", "dentist",
            "veterinar", "optometr", "urgent care", "post office", "atm", "laundr",
            "dry clean", "barber", "salon", "spa", "tattoo") -> 2.2
        else -> 1.0
    }
}

/** The tier an ordinary shop or restaurant sits in: the prior shifts prominence around THIS. */
private const val NEUTRAL_PRIOR = 2.2

/** How hard the kind of place pulls, in prominence points per tier step. 0.9 puts an anchor about
 *  two points over a same-sized neighbor, which is roughly a supermarket's review-count edge over
 *  the sushi counter inside it - enough to settle the label, not enough to beat a real landmark. */
private const val PRIOR_WEIGHT = 0.9

/**
 * Order ambient Google POIs for the browse map. Callers treat "first = wins the label slot" (the ambient
 * layer places a lower symbol-sort-key first and drops overlapping dots), so this decides which POI shows
 * when several collide AND which survive the take-N cap. **Prominence-first**, exact distance only as a
 * tiebreak. This is what a map wants — the recognizable landmarks (a Safeway with 1,273 reviews, an
 * Applebee's with 1,192) lead, and the low-signal junk the category fan-out drags in (a 0-review mobile
 * mechanic, an adult-family-home, a road intersection) sinks to the bottom and is dropped/loses its
 * collision. Distance-bucketing was tried and REVERTED: it floated that near-center junk above the
 * landmarks (device-measured). The anchor-beats-tenant case still holds (Safeway's reviews ≫ its in-store
 * sushi counter's, so it wins their shared point).
 */
/** Referer the keyless data endpoints expect — a real in-page RPC comes from the Maps document. */
internal const val MAPS_REFERER = "https://www.google.com/maps/"

internal fun rankAmbientPlaces(places: List<Place>): List<Place> =
    places.sortedWith(
        compareByDescending<Place> { ambientProminence(it) }
            .thenBy { it.distanceMeters ?: Double.MAX_VALUE },
    )

class GoogleMapsDataSource @Inject constructor(
    private val http: OkHttpClient,
    private val session: GoogleSession,
    private val calibration: CalibrationStore,
    private val jsTransforms: JsTransforms,
    private val diag: DiagLog,
    private val routeEngine: RouteEngine,
) : MapDataSource {

    /** ISO 3166 alpha-2 of the region the phone is in (cell-network country, falling back to the
     *  locale's) — set by the app layer at startup; drives the `gl=` rewrite in [regionalized]. */
    @Volatile var glRegion: String? = null

    /** Earlier answers of [reverseGeocode]. The app gives it a file in its cache folder at
     *  startup; null keeps none. */
    @Volatile var pinCache: app.vela.core.data.PinAddressCache? = null

    /** The downloaded address packs, asked by [reverseGeocode] before Nominatim
     *  (`OfflineAddressStore.reverseHit`). Set by the app at startup; null asks none. */
    @Volatile var addressPacks: ((LatLng) -> app.vela.core.data.OfflineAddressStore.ReverseHit?)? = null

    /** Whether a service can be reached now. The app points it at its offline state; while it
     *  answers false, [reverseGeocode] asks only the cache and the packs. */
    @Volatile var online: () -> Boolean = { true }

    /** Caps how many ambient category requests parse AT ONCE. Each response is loaded whole and
     *  built into a JsonElement tree (~tens of MB for a dense area); the ~13-term fan-out fired them
     *  all in parallel, so a fresh launch / fast far pan allocated ~400 MB of transient parse trees
     *  in a burst, filled the 512 MB heap, and stalled every allocation on a blocking GC (measured
     *  on a Pixel 9: 401 MB live, 80-86 ms WaitForGcToComplete storms, 400 ms frames). Bounding the
     *  fan-out to a few at a time caps the peak transient heap (~4x30 MB instead of 13x30 MB) with the
     *  same final pool - the streaming onPartial paint keeps first dots fast. Shared across calls so
     *  a pan mid-load can't double the burst. */
    // Permits fleet-tunable through calibration.json ("ambientFanoutPermits") - CLAUDE.md's own
    // escape hatch ("if a dense area still spikes, lower the permit") without an app release.
    // Read at construction, so a pushed change applies on the next process start.
    /** The nearby pass's window height: a walkable radius, the Google app's own bias. */
    private val NEARBY_SPAN_M = 2500.0

    /** Branches still without an address after the "near me" list, looked up one by one. */
    private val BRANCH_FILL_MAX = 3
    private val BRANCH_SPAN_M = 30_000.0
    /** The window a search over a named town gets at least ("pizza near sacramento"). */
    private val OTHER_PLACE_SPAN_M = 20_000.0

    private val ambientFanout = kotlinx.coroutines.sync.Semaphore(
        calibration.current().tune("ambientFanoutPermits", 4.0).toInt().coerceIn(1, 13),
    )

    /** The open router's routes in the answer that offered a Google alternate, and the road pieces
     *  asked for under the first of them ([edgesFor]), kept by the alternate's line so a picked
     *  alternate is built against them ([pickedOnLine]). */
    private class AltBase(
        val open: List<Route>,
        val edges: kotlinx.coroutines.Deferred<List<app.vela.core.data.ValhallaRouter.Edge>?>?,
        val edgesFor: List<LatLng>?,
    )
    /** Keyed by [lineKey] of the alternate's line, so a kept answer does not hold that line. */
    private val altBases = object : LinkedHashMap<Long, AltBase>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, AltBase>?) = size > ALT_BASES_KEPT
    }

    /** One result page: [offset] rows in, over a [viewport]-centered window [spanMeters] tall. A
     *  parse drift on page 0 is thrown (and recorded) so the caller can surface it; on any later
     *  page it yields an empty list, because a later page drifting must never kill page 0. */
    private suspend fun searchPage(query: String, viewport: LatLng, spanMeters: Double?, rankFrom: LatLng?, offset: Int, cal: app.vela.core.config.Calibration, lang: String? = null, rank: Boolean = true, onMeta: ((SearchResult) -> Unit)? = null): List<Place> {
        val url = "${cal.searchEndpoint}&q=${query.enc()}&pb=${SearchPb.build(query, viewport, cal.searchPb, spanMeters, offset).enc()}".localized(lang)
        val raw = searchGet(url)
        // A remote transforms.js can fully re-parse a reshaped response (searchOverride);
        // otherwise the compiled parser runs. Either way, an optional transformPlaces
        // hook gets the last word. No hook / any error → pure compiled path.
        return try {
            jsTransforms.searchOverride(raw)
                ?: SearchParser.parse(query, GoogleResponse.parse(raw), rankFrom ?: viewport, cal.paths, rank)
                    .also { onMeta?.invoke(it) }.places
        } catch (e: CalibrationNeededException) {
            if (offset == 0) {
                // Capture the exact request that drifted so an opted-in user can hand it
                // to a dev (no-op unless diagnostics are on).
                diag.record("drift", "search parse drift: ${e.message}", url)
                throw e
            }
            emptyList()
        }
    }

    private fun placeKey(p: Place) =
        p.featureId ?: "${p.name.lowercase()}|${(p.location.lat * 2000).toInt()}|${(p.location.lng * 2000).toInt()}"

    /** Without Google (NoGoogle) and while Google refuses search: the OpenStreetMap geocoder,
     *  biased around the user. It knows names and addresses, not categories; the view model adds
     *  Vela's own places data for those. */
    override suspend fun searchOpen(query: String, near: LatLng?, rankFrom: LatLng?): SearchResult = io {
        val bias = rankFrom ?: near
        val lang = java.util.Locale.getDefault().language
        // Photon's own ranking (importance, softly biased to the user) leads, so a city or a
        // landmark across the state is found; the suggest path's hard metro box is appended
        // for the partial-address case. Checked on a device the other way round: the box
        // led with fuzzy address rows two states away and the city itself never showed.
        // The two run side by side (one after the other was most of the wait, issue #647).
        val (ranked, nearby) = coroutineScope {
            // Ranked in English when Photon does not speak the UI language (issue #652): with no
            // language it matched only local names, and "eiffel tower" found a peak in Alberta
            // before the Tour Eiffel, whose English name is the one people type.
            val rankLang = if (lang in app.vela.core.data.PhotonGeocoder.LANGS) lang else "en"
            val r = async(Dispatchers.IO) { app.vela.core.data.PhotonGeocoder.suggest(http, query, bias, rankLang, limit = 20, hardBox = false) }
            val n = async(Dispatchers.IO) { app.vela.core.data.PhotonGeocoder.suggest(http, query, bias, lang, limit = 10) }
            r.await() to n.await()
        }
        SearchResult(query, (ranked + nearby).distinctBy { it.id })
    }

    override suspend fun search(query: String, near: LatLng?, spanMeters: Double?, rankFrom: LatLng?, lang: String?, early: ((SearchResult) -> Unit)?): SearchResult = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io searchOpen(query, near, rankFrom)
        SearchRefusal.check()
        session.ensure()
        searchGoogle(query, near, spanMeters, rankFrom, lang, town = null, early = early)
    }

    /** A town a search runs over: what is wanted in it ("pizza" of "pizza near sacramento") and
     *  the point Google answered the town's name with. */
    private class Town(val what: String, val at: LatLng)

    /** The first result of a search for [place] when Google answers it with a town, a postal code
     *  or an address (`Place.isAreaOrAddress`), else null. A refusal is thrown: the search would be
     *  refused too. */
    private suspend fun lookupTown(place: String, near: LatLng?, spanMeters: Double?, rankFrom: LatLng?, cal: app.vela.core.config.Calibration, lang: String?): Place? =
        runCatching { searchPage(place, near ?: DEFAULT_VIEWPORT, spanMeters, rankFrom, 0, cal, lang, rank = false) }
            .onFailure { if (it is GoogleRefusedException) throw it }
            .getOrNull()?.firstOrNull()?.takeIf { it.isAreaOrAddress() }

    /**
     * "starbucks san francisco" ([app.vela.core.search.TrailingTown]): the town that page one of
     * the whole query says the last words name, looked up, when the user is not in it already.
     * Null keeps the search as asked.
     */
    private suspend fun trailingTown(query: String, page: List<Place>, near: LatLng?, spanMeters: Double?, rankFrom: LatLng?, cal: app.vela.core.config.Calibration, lang: String?): Town? {
        val rows = page.takeIf { app.vela.core.search.TrailingTown.split(query, it, cal) != null }
            ?: if (app.vela.core.search.TrailingTown.suggest(cal) && app.vela.core.search.TrailingTown.mayFollowChain(query, page, cal)) {
                runCatching { suggest(query, near, spanMeters, lang) }.getOrNull()?.places.orEmpty()
            } else emptyList()
        val split = app.vela.core.search.TrailingTown.split(query, rows, cal) ?: return null
        val anchor = rankFrom ?: near ?: DEFAULT_VIEWPORT
        val hereM = app.vela.core.search.TrailingTown.hereKm(cal) * 1000.0
        if (split.hits.any { it.location.distanceTo(anchor) <= hereM }) return null
        val town = lookupTown(split.lookup, near, spanMeters, rankFrom, cal, lang) ?: return null
        val townM = app.vela.core.search.TrailingTown.townKm(cal) * 1000.0
        if (split.hits.none { it.location.distanceTo(town.location) <= townM }) return null
        diag.record("search", "the last ${split.town.split(' ').size} words name the town of ${split.hits.size} results: searched over it")
        return Town(split.what, town.location)
    }

    /** [search] with Google on. [town] set: the search runs over that town (a trailing town). */
    private suspend fun searchGoogle(query: String, near: LatLng?, spanMeters: Double?, rankFrom: LatLng?, lang: String?, town: Town?, early: ((SearchResult) -> Unit)?): SearchResult {
        // Results are viewport-driven, so a location is required; callers
        // normally pass the user's location, with a fallback for the rare null.
        val cal = calibration.current()
        // "pizza near sacramento" (SearchKind.otherPlace): the place is looked up first and the search
        // runs over it, with no nearby page around the user, as Google's site shows Sacramento's
        // pizza from a view over Davis. Only a town, a postal code or an address counts, so a name
        // that holds the words ("Jack in the Box") searches as before.
        val named = if (town == null) app.vela.core.search.SearchKind.otherPlace(query) else null
        val there = town?.at ?: named?.let { (_, place) -> lookupTown(place, near, spanMeters, rankFrom, cal, lang)?.location }
        val what = town?.what ?: named?.first ?: query
        val viewport = there ?: near ?: DEFAULT_VIEWPORT
        val span = if (there != null) maxOf(spanMeters ?: 0.0, OTHER_PLACE_SPAN_M) else spanMeters
        val rankAt = there ?: rankFrom
        val firstUrl = "${cal.searchEndpoint}&q=${query.enc()}&pb=${SearchPb.build(query, viewport, cal.searchPb, span).enc()}".localized(lang)
        // A name keeps Google's order (SearchKind.keepsGoogleOrder); a kind of place or a chain is
        // shown nearest first. Page one and the nearby page are read in Google's order until the
        // first page says which, and the later pages follow it.
        var byName = false
        suspend fun page(offset: Int): List<Place> = searchPage(query, viewport, span, rankAt, offset, cal, lang, rank = !byName)
        // NEARBY PASS (2026-09-13): Google's keyless ranking is prominence-heavy over the WHOLE
        // window, so at town zoom the outlet next to the user loses its slot to better-known
        // places across the visible area and misses all three pages; the ambient merge below
        // only catches it when the category fan-out happened to hold it. A second request over
        // a tight window around the user (the Google app weights distance the same way) leads
        // the list. Only when the user is INSIDE the search window and that window is wider
        // than the nearby one, so a search over another neighborhood or another city keeps
        // Google's order for where the user is looking.
        var focused = false
        var focusPlace: Place? = null
        var stripped = false
        var corrected: String? = null
        var unlocated: List<Place> = emptyList()
        val nearbyWanted = there == null && rankFrom != null &&
            (spanMeters == null || (rankFrom.distanceTo(viewport) <= spanMeters / 2 && spanMeters > NEARBY_SPAN_M * 1.5))
        val pageOne = kotlinx.coroutines.coroutineScope {
            val n = async {
                if (nearbyWanted) runCatching { searchPage(query, rankFrom!!, NEARBY_SPAN_M, rankFrom, 0, cal, lang, rank = false) }.getOrDefault(emptyList())
                else emptyList()
            }
            val f = async { searchPage(query, viewport, span, rankAt, 0, cal, lang, rank = false) { focused = it.focusedSingle; focusPlace = it.focus; stripped = it.strippedFocus; corrected = it.corrected; unlocated = it.unlocated } }
            n.await() to f.await()
        }
        // "starbucks san francisco": a town named last, with no "near", is found on page one and
        // the search runs again over it, as for "near" (TrailingTown, dial `trailingTown`). Not
        // after a single place Google picked, which is its own reading of the words.
        if (there == null && named == null && !focused && app.vela.core.search.TrailingTown.on(cal)) {
            trailingTown(query, pageOne.second, near, spanMeters, rankFrom, cal, lang)?.let {
                return searchGoogle(query, near, spanMeters, rankFrom, lang, it, early)
            }
        }
        val (nearby, first) = pageOne.let { (n, f) ->
            byName = app.vela.core.search.SearchKind.keepsGoogleOrder(what, f)
            if (byName) n to f else SearchParser.rankByDistance(n) to SearchParser.rankByDistance(f)
        }.let { (n, f) ->
            // OTHER BRANCHES (discussion #656). Automatic only with the setting on; otherwise the
            // result carries [SearchResult.focus] and the app offers them on a tap.
            val focus = focusPlace
            if (!focused || focus == null || f.isEmpty()) { focusPlace = null; return@let n to f }
            // An area or an address shows alone, as on Google's site: no other locations, and no
            // nearby page, whose places named like it ("Paris Bistro" for "paris") would lead the city.
            if (focus.isAreaOrAddress()) { focusPlace = null; return@let emptyList<Place>() to f }
            if (!app.vela.core.data.OtherLocations.auto) return@let n to f
            focusPlace = null
            n to branchesOf(query, focus, f, viewport, span, rankAt, cal, lang, stripped)
        }
        // A chain's own branches lead on the first page as well as in the complete list.
        fun ordered(rows: List<Place>): List<Place> {
            val listed = rows.distinctBy(::placeKey)
            return if (byName) listed else app.vela.core.search.BrandFirst.order(what, listed, cal)
        }
        // PAGINATE like the Google app: a page is !7iN results (20 today) and a FULL first page
        // means the viewport holds more. Google's keyless web ranking is prominence-heavy over
        // the whole box, so a modest place sitting right next to the user ranks 21-60 for a
        // category query - one page was exactly why "the restaurant right next to me" never made
        // the list (user 2026-07-18). Pages 2+3 fetch CONCURRENTLY (one extra round trip, not
        // two); either failing quietly leaves page 1 intact. Specific-name queries return
        // partial pages and never paginate, so they cost nothing extra. Page size + offsets are
        // DERIVED from the calibrated template (searchPb is remote-updatable); a recaptured
        // template without a !7i token skips pagination rather than guessing.
        val pageSize = SearchPb.pageSize(cal.searchPb)
        val more = if (pageSize != null && first.size >= pageSize - 2) {
            if (early != null && !focused && app.vela.core.search.SearchKind.early(cal)) {
                val start = CategoryFilter.applyIfEnabled(jsTransforms.refineSearch(ordered(if (byName) first else nearby + first)))
                early(SearchResult(query, start, nameOrder = byName))
            }
            kotlinx.coroutines.coroutineScope {
                val p2 = async { runCatching { page(pageSize) }.getOrDefault(emptyList()) }
                val p3 = async { runCatching { page(pageSize * 2) }.getOrDefault(emptyList()) }
                p2.await() + p3.await()
            }
        } else emptyList()
        // The nearby page leads a kind of place; after a name, its rows follow Google's pages.
        val places = ordered(if (byName) first + more + nearby else nearby + first + more)
        // A misspelled name ("nepture oyster") can come back with no place and the query as Google
        // read it ("neptune oyster"), which Google's site then searches. Once, with the same window.
        corrected?.takeIf { places.isEmpty() && first.isEmpty() && unlocated.isEmpty() }?.let { fixed ->
            diag.record("search", "\"$query\" read as \"$fixed\": asked again", firstUrl)
            return search(fixed, near, spanMeters, rankFrom, lang).copy(corrected = fixed)
        }
        // detail = the exact request URL so an opted-in user's export is replayable.
        diag.record("search", "\"$query\" near ${near?.lat ?: "?"},${near?.lng ?: "?"} → ${places.size} results (page1 ${first.size}, nearby ${if (nearbyWanted) nearby.size.toString() else "off"})", firstUrl)
        // open/closed diagnosis: what status + hours did we actually parse for each result? (compare
        // the status string to the hours to see whether Google's string is wrong or we mis-parse.)
        places.take(6).forEach { p ->
            diag.record(
                "placestatus",
                "${p.name}: openNow=${p.openNow} status=\"${p.statusText}\" permClosed=${p.permanentlyClosed} " +
                    "| hours(${p.hours.size}): ${p.hours.joinToString(" · ").take(180)}",
                "",
            )
        }
        unlocated.forEach(app.vela.core.search.UnlocatedPlaces::note)
        val refined = CategoryFilter.applyIfEnabled(jsTransforms.refineSearch(places))
        return SearchResult(
            query,
            refined,
            focus = focusPlace,
            strippedFocus = stripped,
            focusedSingle = focused && refined.size == 1,
            nameOrder = byName,
            unlocated = unlocated,
        )
    }

    /** Google answers a business NAME with one focused branch wherever the map is, and lists only
     *  some of the others, without addresses, in its related block. The same name plus "near me"
     *  comes back as a LIST with full cards (checked in a real browser from Montreal, New York and
     *  a wide view; a one-location business answers with itself). A branch still without an
     *  address is asked for by name at its own spot. */
    private suspend fun branchesOf(query: String, focus: Place, have: List<Place>, viewport: LatLng, spanMeters: Double?, rankFrom: LatLng?, cal: app.vela.core.config.Calibration, lang: String?, stripped: Boolean): List<Place> {
        // Asked over a fixed window around the focused place when it is inside the searched window:
        // the list is capped (4 for a 5-branch chain) and which ones it holds changes with the
        // window, and a city-wide one around the business holds its neighbors. A focus outside the
        // searched window (issue #1030) is asked around the user instead, or the whole list moves to
        // the far city.
        val anchor = rankFrom ?: viewport
        val center = SearchParser.branchCenter(focus.location, anchor, spanMeters, BRANCH_SPAN_M)
        val listed = runCatching { searchPage("$query near me", center, BRANCH_SPAN_M, rankFrom, 0, cal, lang) }.getOrDefault(emptyList())
            .filter { SearchParser.isBranch(query, focus, it) }
        // A new session's first seconds answer with the focused place and none of its related
        // block (seen on the 4a: the same request carries it seconds later). Only then is the
        // plain search asked again, and after the "near me" one so the session is that much older.
        val again = if (!stripped) emptyList()
        else runCatching { searchPage(query, viewport, spanMeters, rankFrom, 0, cal, lang) }.getOrDefault(emptyList())
            .filter { SearchParser.isBranch(query, focus, it) }
        // Nearest first from the user (or the view), so the branches with an address filled in
        // below are the near ones and a far focus goes to the end of the list.
        var merged = SearchParser.rankNearest(SearchParser.mergeBranches(have + listed + again), anchor)
        val bare = merged.filter { it.address.isNullOrBlank() && SearchParser.isBranch(query, focus, it) }.take(BRANCH_FILL_MAX)
        if (bare.isNotEmpty()) {
            val filled = coroutineScope {
                bare.map { b ->
                    async {
                        b to runCatching { searchOnce(b.name, b.location, lang) }.getOrDefault(emptyList())
                            .filter { it.location.distanceTo(b.location) < 60.0 && SearchParser.isBranch(query, focus, it) }
                            .minByOrNull { it.location.distanceTo(b.location) }
                    }
                }.awaitAll()
            }.toMap()
            merged = SearchParser.rankNearest(merged.map { p -> filled[p] ?: p }, anchor)
        }
        // A chain with a branch near the user stays nearest first (#1030). Otherwise Google's pick is
        // what was typed and leads, as on Google's site: "neptune oyster" from Atlanta is the Boston
        // restaurant first, whatever else carries the words, and "golden gate bridge" the bridge.
        if (!SearchParser.hasBranchNear(focus, merged, anchor, SearchParser.searchReach(spanMeters, BRANCH_SPAN_M))) {
            merged = SearchParser.focusFirst(focus, merged)
        }
        val around = if (center == focus.location) "focus" else "search"
        diag.record("search", "branches of \"$query\": had ${have.size}, near me ${listed.size} (around $around), now ${merged.size}, with address ${merged.count { !it.address.isNullOrBlank() }}")
        return merged
    }

    override suspend fun searchBranches(query: String, focus: Place, current: List<Place>, near: LatLng?, spanMeters: Double?, rankFrom: LatLng?, lang: String?, stripped: Boolean): List<Place> = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io current
        SearchRefusal.check()
        session.ensure()
        CategoryFilter.applyIfEnabled(branchesOf(query, focus, current, near ?: DEFAULT_VIEWPORT, spanMeters, rankFrom, calibration.current(), lang, stripped))
    }

    /** The tap resolve's search: page one only. A chain's name fills the page, and [search] then
     *  fetched pages two and three too, a second round trip that could only add branches farther
     *  from the tap than the ones already on page one (measured 2026-09-22 on the 4a: 4.3 s of a
     *  4.7 s tap). Without Google, the OSM geocoder answers as [search] does. */
    override suspend fun searchOnce(query: String, near: LatLng, lang: String?): List<Place> = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io search(query, near, null, null, lang).places
        SearchRefusal.check()
        session.ensure()
        val cal = calibration.current()
        val places = searchPage(query, near, null, null, 0, cal, lang)
        CategoryFilter.applyIfEnabled(jsTransforms.refineSearch(places))
    }

    /** The open router prices the places (see [app.vela.core.data.AlongRouteDetour]). It does not
     *  need Google, so "Use Vela without Google" keeps it. */
    override suspend fun detourAlongRoute(route: List<LatLng>, places: List<Place>): List<Place>? = io {
        app.vela.core.data.AlongRouteDetour.fetch(http, route, places)
    }

    /**
     * Google's own autocomplete (see [SuggestParser]) for the typed suggestions. Not the
     * calibrated search endpoint: that one ranks a partial address by prominence over the
     * window and answered a bare five-digit house number with a same-looking ZIP code in
     * another state while houses with that number sat a mile away. The bias is the viewport center and span, the same window the
     * search uses; hl/gl follow the app language and the phone's region like every other
     * request. Without Google the OSM geocoder answers as before (the view model's path).
     */
    override suspend fun suggest(query: String, near: LatLng?, spanMeters: Double?, lang: String?): SuggestResult = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io SuggestResult(emptyList(), emptyList())
        SearchRefusal.check()
        session.ensure()
        val at = near ?: DEFAULT_VIEWPORT
        val spanM = (spanMeters ?: SUGGEST_SPAN_M).coerceIn(2_000.0, 500_000.0)
        val span = RequestShape.span(spanM)
        val cal = calibration.current()
        val pb = SuggestPb.build(cal.suggestPb, query, at, span, BrowserViewport.width, BrowserViewport.height)
        val url = "${cal.suggestEndpoint}&pb=${pb.enc()}&q=${query.enc()}&tch=1&ech=${RequestShape.nextEch()}".localized(lang)
        val raw = try { searchGet(url, heal = "suggestions") } catch (e: Exception) {
            android.util.Log.w("VelaSuggest", "${query.length} chars: ${e.javaClass.simpleName} ${e.message}")
            throw e
        }
        val parsed = SuggestParser.parse(raw, cal.suggestPaths)
        // One line per keystroke pause, like VelaUpdate/VelaWeb: what the autocomplete answered,
        // and the head of the body when it answered nothing (a consent page, a block, a reshape).
        // The typed text itself stays out of the system log.
        android.util.Log.i("VelaSuggest", "${query.length} chars, span $span → ${parsed.places.size} places, ${parsed.queries.size} queries" +
            if (parsed.places.isEmpty() && parsed.queries.isEmpty()) " body[${raw.length}]=${raw.take(120).replace('\n', ' ')}" else "")
        diag.record("suggest", "\"$query\" near ${at.lat},${at.lng} span $span → ${parsed.places.size} places, ${parsed.queries.size} queries", url)
        // A chain's branches near the view lead its far ones, which Google fills from around the
        // requesting address (SuggestNearFirst).
        val places = if (SuggestNearFirst.on(cal)) SuggestNearFirst.order(query, parsed.places, at, SuggestNearFirst.radiusM(spanM, cal), cal) else parsed.places
        SuggestResult(places, parsed.queries)
    }

    /** Pages [fromPage] onward of the same query, for the results list's "More results" row
     *  (2026-09-13). Same window, same ranking point; the pages fetch concurrently and a
     *  failing one is just missing. Dedupe against what is already shown is the caller's. */
    override suspend fun searchMore(query: String, near: LatLng?, spanMeters: Double?, rankFrom: LatLng?, fromPage: Int, pages: Int): List<Place> = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io emptyList()
        SearchRefusal.check()
        session.ensure()
        val viewport = near ?: DEFAULT_VIEWPORT
        val cal = calibration.current()
        val pageSize = SearchPb.pageSize(cal.searchPb) ?: return@io emptyList()
        val asked = kotlinx.coroutines.coroutineScope {
            (fromPage until fromPage + pages).map { pg ->
                async { runCatching { searchPage(query, viewport, spanMeters, rankFrom, pg * pageSize, cal) } }
            }.map { it.await() }
        }
        val got = asked.flatMap { it.getOrDefault(emptyList()) }.distinctBy(::placeKey)
        // Refused with nothing to show: the caller says so instead of ending the list quietly.
        asked.firstNotNullOfOrNull { it.exceptionOrNull() as? GoogleRefusedException }?.takeIf { got.isEmpty() }?.let { throw it }
        diag.record("search", "\"$query\" pages $fromPage..${fromPage + pages - 1} → ${got.size} more results")
        got
    }

    override suspend fun nearbyPlaces(center: LatLng, spanMeters: Double, onPartial: ((List<Place>) -> Unit)?): List<Place> = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io emptyList()
        session.ensure()
        val cal = calibration.current()
        // The wide default search (!1d≈25229, !4f13.1) returns the ~20 most prominent places over a
        // big area, so a strip mall shows almost none. Tighten the viewport (and match the !4f zoom)
        // + ask for more (!7i40). Calibrated live: span 25229↔zoom 13.1; span ~3.5–4 km returns
        // ~25 places within 700 m vs 1 at the default.
        val zoom = (13.1 + log2(25229.0 / spanMeters)).coerceIn(13.0, 17.5)
        // FAN OUT across category terms + merge: one "places" query is biased to prominent food/
        // shops, so it misses whole tiers (a strip mall's plumber, nail salon, IT shop). A handful
        // of category queries roughly DOUBLES local coverage (live: 22→52 unique within 600 m).
        val allTerms = listOf(
            "places", "restaurants", "coffee", "stores", "shopping", "services", "beauty salon", "fast food",
            // High-traffic everyday categories the food/shop-biased set above under-returns, so the map
            // shows a Google-like MIX (a gas station, a gym, a grocer) rather than mostly restaurants.
            // Low-signal extras are fine — the prominence sort keeps them from displacing real businesses.
            "grocery store", "gas station", "gym", "bar", "pharmacy",
            // Civic/green POIs (schools, parks) — these render as edu/park icons (PoiIcons.groupForCategory
            // maps "…school"→edu, "…park"→park) but were never in the fan-out, so at z14+ browse (ambient
            // active → the OSM poi layers are hidden) they showed from NEITHER source. Their few reviews keep
            // their prominence low, so they surface in quiet/residential views without crowding businesses.
            "school", "park",
        )
        // LOW-RAM: the fan-out is the app's single largest allocation burst. Each term buffers a
        // full response String, a scan buffer, and a JsonElement DOM (GoogleResponse.parse), and
        // 15 of those run 4-at-a-time per pan - the documented ~180 MB/12 s churn. Constrained
        // devices fetch an 8-term subset instead (ported from vela-dpad, 2026-07-23).
        //
        // The subset is NOT just the first N. "school" and "park" are retained DELIBERATELY: while
        // the ambient layer is active at z14+ the basemap's OSM poi layers are filter-hidden, so
        // those categories have NO second source - dropping them makes parks and schools vanish
        // from the map entirely (the fork lost every park/school pin on a first 6-term attempt,
        // caught by A/B screenshot). What goes instead are terms whose places still surface via
        // "places"/"stores" or degrade gracefully: shopping, services, beauty salon, fast food,
        // gym, bar, pharmacy. Fewer ambient POIs is a visible trade, and the right one on a phone
        // that otherwise OOMs. Roomier devices are unaffected.
        // Lean fan-out on a constrained heap OR a constrained LINK (issue #235): fewer terms,
        // smaller page - the satellite case wants bytes back, not just heap.
        // Either set is cut to the `ambientTerms` dial (FanoutDials), school and park kept first.
        val terms = FanoutDials.terms(
            if (LowRamMode.enabled || LowDataMode.enabled) {
                listOf("places", "restaurants", "coffee", "stores", "grocery store", "gas station", "school", "park")
            } else {
                allTerms
            },
            cal,
        )
        suspend fun fetchTerm(term: String): List<Place> = ambientFanout.withPermit {
            runCatching {
                val pb = SearchPb.build(term, center, cal.searchPb)
                    .replaceFirst(Regex("!1d[0-9.]+"), "!1d${spanMeters.toInt()}")
                    .replaceFirst(Regex("!4f[0-9.]+"), "!4f${String.format(java.util.Locale.US, "%.1f", zoom)}")
                    .replaceFirst(
                        Regex("!7i\\d+"),
                        // Deep pool per term, so zooming in can go down the rank. Halved on low-RAM:
                        // the pool size drives the RESPONSE BODY size, and the body is what gets
                        // buffered and DOM-parsed per term.
                        if (LowRamMode.enabled || LowDataMode.enabled) "!7i30" else "!7i60",
                    )
                val url = "${cal.searchEndpoint}&q=${term.enc()}&pb=${pb.enc()}".localized()
                val body = get(url, kind = "nearby places", heal = "nearby places")
                // Stopped while the request was out (the view moved, a page hid the map): the
                // blocking call ran on, but its parse, the fan-out's big allocation, is skipped.
                currentCoroutineContext().ensureActive()
                SearchParser.parse(term, GoogleResponse.parse(body), center, cal.paths).places
            }.getOrDefault(emptyList())
        }
        // Dedup by feature id (same place returned under several terms); fall back to name+coords,
        // then rank for the map (locality + prominence — see rankAmbientPlaces).
        fun finish(pool: List<Place>): List<Place> = rankAmbientPlaces(
            CategoryFilter.applyIfEnabled(
                pool.distinctBy {
                    it.featureId ?: "${it.name}@${(it.location.lat * 1e4).toInt()},${(it.location.lng * 1e4).toInt()}"
                },
            ),
        )
        var all = coroutineScope {
            if (onPartial == null) {
                terms.map { term -> async { fetchTerm(term) } }.awaitAll().flatten()
            } else {
                // STREAM the fan-out: paint the accumulated pool as terms land (growth- and
                // time-throttled so the map isn't re-tessellating on every landing) instead of
                // gating the first dots on the SLOWEST of ~13 requests - the tail was most of
                // the perceived wait. The final return below still carries the complete pool.
                val pool = mutableListOf<Place>()
                val mutex = Mutex()
                var landed = 0
                var paintedCount = 0
                var lastPaintNs = 0L
                terms.map { term ->
                    launch {
                        val places = fetchTerm(term)
                        if (!isActive) return@launch // stopped: nothing to merge or paint
                        mutex.withLock {
                            pool += places
                            landed++
                            val now = System.nanoTime()
                            // Escalating batch size: the FIRST dots should land fast (10 places is
                            // enough to make the map feel alive), but each partial re-runs symbol
                            // placement for the WHOLE layer, and in a dense downtown 6-8 repaints in
                            // the first seconds were most of the cold-load frame drops (user
                            // 2026-07-14). Once the map is already populated, wait for bigger
                            // batches - the user can't tell 60 dots from 85 mid-stream, but they can
                            // feel the placement passes.
                            // Bigger batches = FEWER whole-layer symbol-collision passes during the
                            // cold load, which is where a weak GPU (4a) stutters (each onPartial
                            // re-places the entire ambient layer). First paint at 25 keeps the map
                            // feeling alive fast; after that wait for +50 so a dense area re-collides
                            // ~2-3 times instead of ~8 (user 2026-07-17). The final return still carries
                            // the complete pool.
                            // Third rung (user 2026-07-17): once 100+ places are painted the map
                            // already reads "full" - later mid-stream repaints are invisible to the
                            // eye but each one re-places every symbol, so demand a bigger batch and
                            // a longer quiet gap before paying for another pass. Dense downtowns go
                            // from ~3-4 passes to ~2-3; sparse areas never reach this rung.
                            val minGrowth = when {
                                paintedCount == 0 -> 25
                                paintedCount >= 100 -> 80
                                else -> 50
                            }
                            val grown = pool.size - paintedCount >= minGrowth
                            val due = now - lastPaintNs > (if (paintedCount >= 100) 800_000_000L else 500_000_000L)
                            if (landed < terms.size && pool.isNotEmpty() && grown && (paintedCount == 0 || due)) {
                                paintedCount = pool.size
                                lastPaintNs = now
                                onPartial(finish(pool.toList()))
                            }
                        }
                    }
                }.joinAll()
                pool
            }
        }
        // SLIM-FLAVOR HEAL (live-bisected 2026-07-14): for the first ~3 s of a fresh session Google
        // serves a stripped per-place block - rating present, review count ABSENT (same query + pb
        // returns the full block seconds later). A cold-start fan-out lands entirely inside that
        // window, so the whole ambient pool parsed with reviewCount=null, which zeroed
        // ambientProminence and silently broke everything keyed on it: prominence ranking, dot
        // sizing, label tiers - all flat. Detect the flavor (rated places but not one count) and
        // refetch ONCE; by then the session is warm and the rich pool overwrites the slim one
        // (and the disk cache stores real counts). Doubles the request burst only on a cold start.
        // Majority (not all-slim): the session can warm MID-burst, leaving a mixed pool.
        // The `ambientSlimRefetch` dial (FanoutDials) turns the refetch off.
        val rated = all.count { it.rating != null }
        if (FanoutDials.slimRefetch(cal) && rated >= 3 && all.count { it.rating != null && it.reviewCount == null } > rated / 2) {
            delay(app.vela.core.util.Jitter.around(1200))
            val healed = coroutineScope { terms.map { term -> async { fetchTerm(term) } }.awaitAll().flatten() }
            if (healed.any { it.reviewCount != null }) {
                diag.record("ambient", "slim cold-start pool healed: ${all.size} -> ${healed.size} places with counts")
                // Healed first so distinctBy keeps the rich copy when a term partially failed.
                all = healed + all
            }
        }
        finish(all)
    }

    override suspend fun placeDetails(id: String): Place = io {
        // CALIBRATE: the dedicated place-detail RPC (reviews, hours, popular
        // times) under /maps/preview/place is not yet mapped. Search already
        // returns name/rating/reviews/address/category, so the UI uses the
        // Place from the search result directly until this is calibrated.
        throw CalibrationNeededException("placeDetails RPC not yet mapped")
    }

    /**
     * The address at a point: a dropped pin, a tapped house number, building or unnamed icon, the
     * crosshair pick, a link's bare coordinate. Each source is asked only when the ones before it
     * have no answer:
     *  1. earlier answers kept on the phone ([pinCache]);
     *  2. Google, with the request its own dropped-pin card makes ([googleReverse]), unless Google
     *     or "Look up dropped pins on Google" is off;
     *  3. the downloaded address packs ([addressPacks]); a house-number answer ends the search;
     *  4. OpenStreetMap's Nominatim ([nominatimReverse]).
     * Offline ([online] false) only the cache and the packs are asked. A pack answer that names
     * only the street is used when Nominatim is not asked or has nothing. A pack's number
     * estimated between two houses stands unless Nominatim names a house within
     * `OfflineAddressStore.REV_ADDR_M` of the point. An answer chosen once Nominatim answered, and
     * every earlier one, is kept in [pinCache]; a failure never is, nor a pack answer used for want
     * of Nominatim. [packs] false skips the packs, for a caller that has just asked them.
     */
    override suspend fun reverseGeocode(location: LatLng, packs: Boolean): Place? = io {
        val cache = pinCache
        runCatching { cache?.get(location) }.getOrNull()?.let { kept ->
            diag.record("reverse", "answered from the phone's cache")
            return@io kept.copy(addressAt = kept.addressAt?.takeIf { it.distanceTo(location) in ADDRESS_AT_MIN_M..ADDRESS_AT_MAX_M })
        }
        fun keep(p: Place): Place = p.also { runCatching { cache?.put(location, it) } }
        val online = runCatching { online() }.getOrDefault(true)
        if (online && !app.vela.core.data.NoGoogle.enabled && app.vela.core.data.GooglePinAddresses.on) {
            googleReverse(location)?.let { return@io keep(it) }
        }
        val hit = if (packs) addressPacks?.let { ask -> runCatching { ask(location) }.getOrNull() } else null
        if (hit != null && hit.house) {
            diag.record("reverse", "answered from the address packs")
            return@io keep(packPin(location, hit))
        }
        if (online) nominatimReverse(location)?.let { n ->
            if (hit != null && hit.estimate && !n.houseNear(location)) {
                diag.record("reverse", "the address packs' estimate, Nominatim named no house nearer")
                return@io keep(packPin(location, hit))
            }
            return@io keep(n.pin)
        }
        hit?.let {
            diag.record("reverse", if (it.estimate) "the address packs' estimate, not kept" else "the address packs' street, not kept")
            packPin(location, it)
        }
    }

    /** Nominatim's answer: the [pin], and [house] when it named a house number, matched at [at]. */
    private class NominatimAnswer(val pin: Place, val house: Boolean, val at: LatLng?) {
        /** A house number standing within `REV_ADDR_M` of [location], or with no point to tell. */
        fun houseNear(location: LatLng): Boolean =
            house && (at == null || at.distanceTo(location) <= app.vela.core.data.OfflineAddressStore.REV_ADDR_M)
    }

    /** A pack answer as a pin, the shape [nominatimReverse] builds. The matched house's own point
     *  is [Place.addressAt] under the same distance rule. */
    private fun packPin(location: LatLng, hit: app.vela.core.data.OfflineAddressStore.ReverseHit): Place = Place(
        id = "pin:${location.lat},${location.lng}",
        name = hit.street,
        location = location,
        address = hit.address,
        addressAt = hit.at?.takeIf { hit.house && it.distanceTo(location) in ADDRESS_AT_MIN_M..ADDRESS_AT_MAX_M },
    )

    /** Google's answer for [location] as a pin ([RevealParser]); null on any failure. At most
     *  [REVEAL_AT_ONCE] at a time, so a trip link with many bare points does not fire them all. */
    private suspend fun googleReverse(location: LatLng): Place? = REVEAL_LINE.withPermit { io {
        try {
            session.ensure()
            val cal = calibration.current()
            val url = "${cal.revealEndpoint}&pb=${RevealPb.build(cal.revealPb, location).enc()}".localized()
            RevealParser.parse(get(url, heal = "dropped pin"), location, ADDRESS_AT_MIN_M..ADDRESS_AT_MAX_M, cal.revealPaths)
                ?: run { diag.record("reverse", "Google named nothing"); null }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            diag.record("reverse", "Google failed (${e.javaClass.simpleName})")
            null
        }
    } }

    private suspend fun nominatimReverse(location: LatLng): NominatimAnswer? = NOMINATIM.pass { io {
        // OpenStreetMap's Nominatim — keyless, on-ethos (open data), and a stable
        // documented API, so unlike the Google endpoints it needs no recalibration.
        // Best-effort: any failure (network, rate-limit, no match) → null. Lookups start at
        // least a second apart app-wide, and `nominatimOff` makes one a failed lookup (NOMINATIM).
        runCatching {
            val url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&addressdetails=1&zoom=18" +
                "&lat=${location.lat}&lon=${location.lng}"
            val root = Json.parseToJsonElement(getNominatim(url)).jsonObject
            val addr = root["address"]?.jsonObject ?: return@runCatching null
            fun str(k: String): String? = (addr[k] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
            val street = listOfNotNull(str("house_number"), str("road")).joinToString(" ").ifBlank { null }
            val city = str("city") ?: str("town") ?: str("village") ?: str("hamlet") ?: str("suburb")
            val regionPost = listOfNotNull(str("state"), str("postcode")).joinToString(" ").ifBlank { null }
            val addressLine = listOfNotNull(street, city, regionPost).joinToString(", ")
                .ifBlank { (root["display_name"] as? JsonPrimitive)?.content }
            // The house the lookup matched, for the arrival's side when the point is on the road.
            val matched = runCatching {
                LatLng((root["lat"] as JsonPrimitive).content.toDouble(), (root["lon"] as JsonPrimitive).content.toDouble())
            }.getOrNull()
            val house = str("house_number") != null
            val pin = Place(
                id = "pin:${location.lat},${location.lng}",
                name = street ?: city ?: "Dropped pin",
                location = location,
                address = addressLine,
                addressAt = matched?.takeIf { house && it.distanceTo(location) in ADDRESS_AT_MIN_M..ADDRESS_AT_MAX_M },
            )
            NominatimAnswer(pin, house, matched)
        }.getOrNull()
    } }

    override suspend fun reviews(featureId: String): List<Review> = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io emptyList()
        // /maps/preview/review/listentitiesreviews — a keyless GET. The feature id
        // "0xHIGH:0xLOW" splits into two unsigned-64 decimals (1y/2y); 2i/3i page,
        // 3e1 sorts by most-relevant. The 1s session token can be any string.
        // (Calibrated live 2026-06-16.)
        val parts = featureId.split(":")
        if (parts.size != 2) return@io emptyList()
        val high = runCatching { java.math.BigInteger(parts[0].removePrefix("0x"), 16) }.getOrNull() ?: return@io emptyList()
        val low = runCatching { java.math.BigInteger(parts[1].removePrefix("0x"), 16) }.getOrNull() ?: return@io emptyList()
        val cal = calibration.current()
        val pb = cal.reviewsPb.replace("{HIGH}", high.toString()).replace("{LOW}", low.toString())
        val url = "${cal.reviewsEndpoint}&pb=${pb.enc()}"
        runCatching { ReviewsParser.parse(GoogleResponse.parse(get(url))) }.getOrDefault(emptyList())
    }

    override suspend fun reviewFeed(featureId: String, hl: String?, pageToken: String): app.vela.core.data.google.parse.ReviewFeed? = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io null
        if (!featureId.contains(":")) return@io null
        session.ensure()
        val cal = calibration.current()
        // Google Search's review pages (calibration `searchReviews`, default 0): Maps serves
        // signed-out sessions its limited view (a handful of reviews and no next page), while Search
        // pages 20 at a time to the end. Search's next-page token carries SearchReviewParser's
        // prefix and goes back to Search only.
        val searchPage = app.vela.core.data.google.parse.SearchReviewParser.isSearchToken(pageToken)
        if (searchPage || (pageToken.isEmpty() && cal.tune("searchReviews", 0.0) >= 0.5)) {
            val (feed, stop) = searchReviewFeed(featureId, hl, pageToken, cal)
            // A refusal or a hold covers the whole address, and Maps cannot read Search's token.
            if (stop || searchPage || feed?.reviews?.isNotEmpty() == true) return@io feed
            // An empty or failed first page falls through to Maps' feed only when that is on too.
            if (cal.tune("nativeReviewFeed", 0.0) < 0.5) return@io feed
        }
        // The token rides inside a JSON string inside the proto: keep it to the base64url alphabet.
        val token = pageToken.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '=' }
        val inner = cal.reviewFeedProto.replace("{FID}", featureId).replace("{TOKEN}", token)
        val freq = "[[[\"qv9Egd\",${JsonPrimitive(inner)},null,\"generic\"]]]"
        val url = RequestShape.batchUrl(cal.reviewFeedEndpoint)
        runCatching {
            val raw = post(url.localized(hl), "f.req=${freq.enc()}&", aged = true)
            ReviewFeedDebug.sink?.let { sink -> runCatching { sink(raw) } }
            app.vela.core.data.google.parse.ReviewFeedParser.parse(raw)
        }
            .onFailure { diag.record("reviews", "feed failed: ${it.javaClass.simpleName} ${it.message}") }
            .getOrNull()
            ?.also { diag.record("reviews", "feed${if (token.isNotEmpty()) " page" else ""}: ${it.reviews.size} review(s)${if (it.end) ", end of list" else ""}${if (it.nextToken != null) ", more to come" else ""}") }
    }

    override suspend fun placeDetails(place: app.vela.core.model.Place): app.vela.core.model.PlaceDetails? = io {
        if (app.vela.core.data.NoGoogle.enabled || place.name.isBlank()) return@io null
        session.ensure()
        val cal = calibration.current()
        // Same query the WebView details fetch builds (WebPopularTimesFetcher.specificQuery): name +
        // comma-less address, so the reply is the single focused result that carries [84].
        val addr = place.address?.replace(',', ' ')?.replace(Regex("\\s+"), " ")?.trim()
        val query = if (addr.isNullOrBlank()) place.name else "${place.name} $addr"
        val url = "${cal.searchEndpoint}&q=${query.enc()}&pb=${SearchPb.build(query, place.location, cal.searchPb).enc()}".localized()
        runCatching { app.vela.core.data.google.parse.PopularTimesParser.parse(get(url, aged = true, kind = "place details", heal = "place details"), place.featureId, cal.paths, at = place.location) }.getOrNull()
    }

    override suspend fun placePhotoPage(featureId: String, pageToken: String): app.vela.core.data.google.parse.PhotoPage? = io {
        if (app.vela.core.data.NoGoogle.enabled || !featureId.contains(":")) return@io null
        session.ensure()
        val cal = calibration.current()
        var inner = cal.photosProto.replace("{FID}", featureId).replace("{COUNT}", PHOTO_COUNT.toString())
            .replace("[1200,1000]", "[${BrowserViewport.width},${BrowserViewport.height}]")
        if (pageToken.isNotEmpty()) {
            // The cursor goes at [4][2][2], beside the page size (found by trying each slot against a
            // live reply, 2026-09-23). A template of another shape gets no paging rather than a
            // malformed request.
            inner = runCatching {
                val root = app.vela.core.util.PlainJson.parse(inner).jsonArray
                val paging = root[4].jsonArray[2].jsonArray
                val newPaging = kotlinx.serialization.json.JsonArray(paging.toMutableList().also { it[2] = JsonPrimitive(pageToken) })
                val new4 = kotlinx.serialization.json.JsonArray(root[4].jsonArray.toMutableList().also { it[2] = newPaging })
                kotlinx.serialization.json.JsonArray(root.toMutableList().also { it[4] = new4 }).toString()
            }.getOrNull() ?: return@io null
        }
        val freq = "[[[\"hspqX\",${JsonPrimitive(inner)},null,\"generic\"]]]"
        runCatching { app.vela.core.data.google.parse.PhotosParser.parsePage(post(RequestShape.batchUrl(cal.photosEndpoint).localized(), "f.req=${freq.enc()}&", aged = true)) }
            .onFailure { diag.record("photos", "gallery page failed: ${it.javaClass.simpleName}") }
            .getOrNull()
    }

    override suspend fun menuGallery(featureId: String, dishes: Boolean) = gallery(featureId, dishes)

    override suspend fun placePhotos(featureId: String) = gallery(featureId, null)

    private suspend fun gallery(featureId: String, dishes: Boolean?): List<app.vela.core.model.Photo> = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io emptyList()
        // batchexecute `hspqX` (/MapsPhotoService.ListEntityPhotos) — a keyless POST
        // (no `at` token, just the warmed session cookies). The feature id goes in
        // the proto verbatim ([2][0]); the response carries the full gallery, URL at
        // each entry's [6][0]. (Calibrated live 2026-06-17.) Best-effort: any failure
        // returns empty so the caller keeps the search-preview photos.
        if (!featureId.contains(":")) return@io emptyList()
        session.ensure()
        val cal = calibration.current()
        val inner = cal.photosProto.replace("{FID}", featureId).replace("{COUNT}", PHOTO_COUNT.toString())
            .replace("[1200,1000]", "[${BrowserViewport.width},${BrowserViewport.height}]") // this install's window, not one shared size
        val request = if (dishes == null) inner else runCatching {
            PhotosParser.menuRequest(inner, dishes)
        }.getOrNull() ?: return@io emptyList()
        val freq = "[[[\"hspqX\",${JsonPrimitive(request)},null,\"generic\"]]]"
        runCatching {
            val raw = post(RequestShape.batchUrl(cal.photosEndpoint).localized(), "f.req=${freq.enc()}&", aged = true)
            if (dishes == null) PhotosParser.parse(raw) else PhotosParser.parseMenu(raw, dishes)
        }.getOrDefault(emptyList())
    }

    /** The last settled answers of [streetView] by point and street (a reopened place, or its sheet
     *  and the viewer asking for the same spot, costs no lookup). Misses and fallbacks are asked again. */
    private val streetViewAnswers = object : LinkedHashMap<String, app.vela.core.model.StreetViewPano>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, app.vela.core.model.StreetViewPano>?) = size > 24
    }

    override suspend fun streetView(location: LatLng, preferStreet: String?): app.vela.core.model.StreetViewPano? = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io null
        val key = "%.6f,%.6f|%s".format(java.util.Locale.US, location.lat, location.lng, preferStreet.orEmpty())
        synchronized(streetViewAnswers) { streetViewAnswers[key] }?.let { return@io it }
        val (pano, keep) = streetViewLookup(location, preferStreet) ?: return@io null
        if (keep) synchronized(streetViewAnswers) { streetViewAnswers[key] = pano }
        pano
    }

    /** The pano for [location], and whether it is a settled answer worth keeping (a fallback to the
     *  nearest pano after the street probes found nothing may be a probe that failed, so it is not). */
    private suspend fun streetViewLookup(location: LatLng, preferStreet: String?): Pair<app.vela.core.model.StreetViewPano, Boolean>? {
        // Keyless nearest-pano lookup, authorized by referer. The parser returns null with no imagery
        // near the point.
        val nearest = streetViewNearest(location.lat, location.lng) ?: return null

        // Address-street preference (Google-like). Google's address geocode can sit SET-BACK from the
        // street - a mid-block building has the frontage on the avenue and a service alley behind, and
        // the geocode lands nearer the alley. The alley pano is then not just the nearest, its whole
        // connectivity graph is the back cluster, so the real frontage pano is unreachable by walking.
        // When the nearest pano isn't on the address's own street, PROBE toward the street: the nearest
        // pano's heading is the (parallel) street axis, so the frontage sits perpendicular to it. Query
        // a few points out along both perpendiculars and adopt the nearest pano that IS on the address's
        // street. No-regression: no street given / already matches / nothing labeled found → keep the
        // nearest pano, and the probes only fire in the mismatch case.
        if (preferStreet.isNullOrBlank() ||
            StreetViewParser.streetOf(preferStreet) == null ||
            StreetViewParser.streetMatches(nearest.addressLabel, preferStreet)
        ) {
            return nearest to true
        }
        val perpA = (nearest.headingDeg + 90.0) % 360.0
        val perpB = (nearest.headingDeg + 270.0) % 360.0
        // Near ring first (both sides at once); the farther ring is asked only when the near one
        // found no pano on the street within STREET_PROBE_SETTLE_M, so a close frontage costs two
        // lookups instead of four, and a far near-ring answer still meets the farther ring's.
        val found = ArrayList<app.vela.core.model.StreetViewPano>()
        for (radius in STREET_PROBE_RADII_M) {
            val ring = listOf(location.destinationPoint(radius, perpA), location.destinationPoint(radius, perpB))
            found += coroutineScope {
                ring.map { pt -> async { streetViewNearest(pt.lat, pt.lng) } }.awaitAll()
            }.filterNotNull().filter { StreetViewParser.streetMatches(it.addressLabel, preferStreet) }
            val best = found.minByOrNull { location.distanceTo(LatLng(it.lat, it.lng)) }
            if (best != null && location.distanceTo(LatLng(best.lat, best.lng)) <= STREET_PROBE_SETTLE_M) break
        }
        val match = found.minByOrNull { location.distanceTo(LatLng(it.lat, it.lng)) }
        return if (match != null) match to true else nearest to false
    }

    private val STREETVIEW_RADII_M = listOf(50, 200)

    /** The nearest pano to a point: the POST Google's own web library makes. */
    private suspend fun streetViewNearest(lat: Double, lng: Double): app.vela.core.model.StreetViewPano? {
        val cal = calibration.current()
        // 50 m first (the pano on the place's own frontage), then wider: a store set back behind its
        // lot, or a point whose only close image is a user's photo sphere, has Google's imagery
        // within a couple of hundred meters.
        for (radius in STREETVIEW_RADII_M) {
            val body = cal.streetViewSearchBody
                .replace("{LAT}", "%.7f".format(java.util.Locale.US, lat))
                .replace("{LNG}", "%.7f".format(java.util.Locale.US, lng))
                .replace("{RADIUS}", radius.toString())
            runCatching {
                val req = Request.Builder()
                    .url(cal.streetViewSearchUrl)
                    .post(body.toRequestBody("application/json+protobuf".toMediaType()))
                    .browserXhrHeaders(cal.userAgent, cal.secChUa, MAPS_REFERER)
                    .header("x-user-agent", "grpc-web-javascript/0.1")
                    .build()
                http.newCall(req).execute().use { resp -> if (resp.isSuccessful) StreetViewParser.parse(resp.body?.string().orEmpty(), lat, lng) else null }
            }.getOrNull()?.let { return it }
        }
        return null
    }

    override suspend fun streetViewByPano(panoId: String): app.vela.core.model.StreetViewPano? = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io null
        // Epoch-exact pano fetch (walking): photometa/v1 by id, keyless. Same parser - it handles
        // the )]}' guard and the extra nesting. Lat/lng fall back to the response's own position.
        val cal = calibration.current()
        val url = cal.streetViewPanoUrl.replace("{PANOID}", panoId)
        runCatching { StreetViewParser.parse(get(url), 0.0, 0.0) }.getOrNull()?.takeIf { it.lat != 0.0 || it.lng != 0.0 }
    }

    override suspend fun streetViewTile(panoId: String, x: Int, y: Int, zoom: Int): ByteArray? = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io null
        // The consumer equirect tile endpoint (what maps.google.com renders) - keyless, JPEG,
        // needs only the Google referer. The panoid + x/y/zoom address a tile in the SV pyramid.
        val url = calibration.current().streetViewTile(panoId, x, y, zoom)
        runCatching { getBytes(url) }.getOrNull()
    }

    override suspend fun directions(
        origin: LatLng,
        destination: LatLng,
        mode: TravelMode,
        waypoints: List<LatLng>,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        avoidFerries: Boolean,
        urgent: Boolean,
        departBearingDeg: Double?,
        budgetMs: Long?,
        behind: List<LatLng>,
        turnRound: app.vela.core.data.TurnRoundVerdict?,
        googleSaid: MutableList<Route>?,
        early: ((List<Route>) -> Unit)?,
    ): List<Route> {
        // A GPX track being ridden answers bicycle trips to its end, reroutes included (TrackRide).
        if (mode == TravelMode.BICYCLE) app.vela.core.data.TrackRide.routeFor(http, destination, waypoints)?.let { return it }
        // A departure that names no road says which way to set off ("Head west"), on foot above all.
        if (mode != TravelMode.DRIVE) return directionsPlain(origin, destination, mode, waypoints, avoidTolls, avoidHighways, avoidFerries, urgent, departBearingDeg, budgetMs)
            .map(app.vela.core.nav.Heading::bareDeparture)
        // The map's roads round the destination are asked for while the routes are fetched, so
        // the word on the last turn (withLotTurn) is a read from memory by the time they are built.
        if (!app.vela.core.data.LowDataMode.enabled) kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            runCatching { app.vela.core.data.naming.RoadNameTiles.roadsAlong(listOf(destination)) }
        }
        val laps = Laps()
        val shown = early?.takeIf { !urgent && budgetMs == null && DirectionsDials.earlyRoute() }?.let { show ->
            { found: List<Route> ->
                val offer = earlyRoutes(found)
                if (offer.isNotEmpty()) { app.vela.core.nav.DrawnLines.warm(offer); laps.note("shown"); show(offer) }
            }
        }
        val routes = directionsPlain(origin, destination, mode, waypoints, avoidTolls, avoidHighways, avoidFerries, urgent, departBearingDeg, budgetMs, behind, turnRound, googleSaid, laps, shown)
        // Off the caller's thread (the view model calls from Main): the tiles' protobuf is
        // decoded here. Every route at once, so a tile host that does not answer costs one wait.
        return io { coroutineScope { routes.map { r -> async { app.vela.core.nav.Heading.bareDeparture(withLotTurn(onLine(r), urgent)).also { app.vela.core.nav.DrawnLines.of(it) } } }.awaitAll() } }.also { rs ->
            laps.lap("last turn")
            runCatching {
                android.util.Log.i("VelaDirections", "waited: $laps")
                android.util.Log.i("VelaDirections", "ends: ${rs.joinToString { "${it.source} ${it.polyline.lastOrNull()?.distanceTo(destination)?.toInt()} m" }} from the pin")
            }
        }
    }

    override suspend fun openRoutes(
        origin: LatLng,
        destination: LatLng,
        mode: TravelMode,
        departBearingDeg: Double?,
        timeoutMs: Long,
    ): List<Route> = io {
        if (mode != TravelMode.DRIVE || app.vela.core.data.OpenServiceDials.openRouterOff()) return@io emptyList()
        val budget = RouteBudget.of(timeoutMs)
        val raw = RouteGeometry.route(
            http, origin, app.vela.core.data.DestinationPlaces.driveEnd(destination) ?: destination, mode, tries = 1, departBearingDeg = departBearingDeg,
            callTimeoutMs = timeoutMs, budget = budget,
        )
        val tookMs = budget.elapsedMs()
        // Into the recorded drive as a reroute's answers are, stage `bridge`.
        if (app.vela.core.diag.TripLines.sink != null) {
            app.vela.core.diag.TripLines.add("K", "route answers (bridge): open router ${raw.size} in $tookMs ms, heading ${departBearingDeg?.toInt() ?: "none"}")
            raw.forEach { app.vela.core.diag.TripLines.add("RC", app.vela.core.replay.TripLog.candidatePayload("bridge", "open", emptyList(), it)) }
        }
        raw.map { app.vela.core.nav.Heading.bareDeparture(onLine(it)) }
    }

    /** Where a fetch's time went, for its log line: how long each step kept the next one waiting. */
    internal class Laps(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
        private val t0 = now()
        private var last = t0
        private val said = StringBuilder()

        fun lap(step: String, note: String = "") {
            val t = now()
            if (said.isNotEmpty()) said.append(", ")
            said.append(step).append(' ').append(t - last).append(note)
            last = t
        }

        /** Something that happened on the way, by its time since the start, from any thread. */
        @Volatile private var noted = ""
        fun note(what: String) { noted = ", $what at ${now() - t0}" }

        override fun toString() = "$said, ${last - t0} ms in all$noted"
    }

    /** Match the final list's order and deduplication while turns are still being named. */
    private fun earlyRoutes(found: List<Route>): List<Route> =
        dedupeRoutes(found.filter { it.polyline.size >= 5 }.sortedBy { it.durationInTrafficSeconds ?: it.durationSeconds })
            .take(MAX_ROUTES).map { it.copy(provisional = true, early = true, source = if (it.source == RouteSource.OSRM) it.source else RouteSource.GOOGLE_PROVISIONAL) }

    /** The routers' answers for one fetch as trip lines ([app.vela.core.diag.TripLines]): a `K`
     *  summary and an `RC` line per route. [googleMs] is -1 when Google was not back in time.
     *  A route that turns the car round is flagged `back`, and `later` too when it does so
     *  further on rather than where the car is ([turnsNow] false). */
    private fun recordAnswers(
        stage: String, open: List<Route>, openMs: Long, googleAll: List<Route>, googleKept: List<Route>, googleMs: Long, heading: Double?,
        turnsBack: ((Route) -> Boolean)?, turnsNow: (Route) -> Boolean,
    ) {
        if (app.vela.core.diag.TripLines.sink == null) return
        val back = { r: Route -> turnsBack?.invoke(r) == true }
        fun turnFlags(r: Route) = if (!back(r)) emptyList() else if (turnsNow(r)) listOf("back") else listOf("back", "later")
        val aside = googleAll.count { r -> googleKept.none { it === r } }
        app.vela.core.diag.TripLines.add(
            "K",
            "route answers ($stage): open router ${open.size} (${open.count(back)} turn round) in $openMs ms, google " +
                (if (googleMs < 0) "not back" else "${googleAll.size} (${googleAll.count(back)} turn round) in $googleMs ms") +
                ", heading ${heading?.toInt() ?: "none"}" + (if (aside > 0) ", $aside set aside" else ""),
        )
        open.forEach { r ->
            app.vela.core.diag.TripLines.add("RC", app.vela.core.replay.TripLog.candidatePayload(stage, "open", turnFlags(r), r))
        }
        googleAll.forEach { r ->
            val flags = turnFlags(r) + listOfNotNull("aside".takeIf { googleKept.none { it === r } })
            app.vela.core.diag.TripLines.add("RC", app.vela.core.replay.TripLog.candidatePayload(stage, "google", flags, r))
        }
    }

    /**
     * [route] with its last turn worded "into the parking lot" when the map shows it entering the
     * destination's own lot (ParkingLotTurn.wordDestination). A route that cannot be driven as it
     * is, or whose steps are Google's short ones, is left alone; so is one the map does not answer
     * for inside the wait.
     */
    /** [route] with its turns where its line turns ([app.vela.core.nav.StepFit]), before the
     *  last turn's parking-lot word, so the word lands on the turn that enters the lot. A step
     *  dropped or moved there can change which fork comes next, so the lanes kept for it are
     *  worked out again ([RouteGeometry.lanesToNextFork]). */
    private fun onLine(route: Route): Route {
        if (!route.drivable || !route.hasRealSteps || app.vela.core.data.TrackRide.isTrack(route)) return route
        val f = runCatching { app.vela.core.nav.StepFit.fit(route) }.getOrNull() ?: return route
        if (f.changed) runCatching { android.util.Log.i("VelaDirections", "steps on the line: moved ${f.moved}, dropped ${f.dropped}, jogs ${f.jogs}, onto ${f.onto}, flipped ${f.flipped}") }
        return if (f.changed) RouteGeometry.lanesToNextFork(f.route) else f.route
    }

    private suspend fun withLotTurn(route: Route, urgent: Boolean): Route {
        if (!route.drivable || !route.hasRealSteps) return route
        return kotlinx.coroutines.withTimeoutOrNull(if (urgent) LOT_WORD_WAIT_URGENT_MS else LOT_WORD_WAIT_MS) {
            runCatching {
                app.vela.core.nav.ParkingLotTurn.wordDestination(route) { left -> app.vela.core.i18n.NavStringsRegistry.current().intoLot(left) }
            }.getOrNull()
        } ?: route
    }

    private suspend fun directionsPlain(
        origin: LatLng,
        destination: LatLng,
        mode: TravelMode,
        waypoints: List<LatLng>,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        avoidFerries: Boolean,
        urgent: Boolean,
        departBearingDeg: Double?,
        budgetMs: Long?,
        behind: List<LatLng> = emptyList(),
        turnRound: app.vela.core.data.TurnRoundVerdict? = null,
        googleSaid: MutableList<Route>? = null,
        laps: Laps = Laps(),
        early: ((List<Route>) -> Unit)? = null,
    ): List<Route> = io {
        // Mid-drive reroutes are URGENT: one shot per source, no divergence snap, no alternates
        // polish. The retry ladders below (3x OSRM + 3x Google with backoff) are right for a
        // planning fetch but can hold a reroute past NavSession's hard deadline on a flaky cell
        // link, so the fetch gets canceled mid-flight and the driver waits on the next attempt
        // (issues #185/#236). The recheck loop upgrades the lean result minutes later anyway.
        // Google's own tries are dials (`DirectionsDials`), with the same 1 and 3 as defaults.
        val tries = if (urgent) 1 else 3
        val googleTries = DirectionsDials.tries(urgent, calibration.current())
        // BOUNDED fetches (issue #557): a reroute carries its deadline in. A diagnostics export
        // showed FOSSGIS's car router hanging while its foot router answered: each urgent attempt
        // sat 20 s on the open router (the shared client's timeouts) and never consulted Google or
        // the downloaded region, and the escalated attempt could not even finish its three OSRM
        // tries inside its own deadline. Now the open router gets a short call timeout and only a
        // share of the budget, and the fallbacks get the rest. A planning fetch (no budget, not
        // urgent) takes none of these branches.
        val budget = RouteBudget.of(budgetMs ?: if (urgent) URGENT_DEFAULT_BUDGET_MS else null)
        val bounded = budget.bounded
        val osrmTryMs: Long? = when {
            urgent -> URGENT_OSRM_TIMEOUT_MS
            bounded -> LADDER_OSRM_TRY_MS
            else -> null
        }
        val osrmBudget = when {
            !bounded -> RouteBudget.NONE
            urgent -> budget.slice(URGENT_OSRM_TIMEOUT_MS)
            else -> budget.slice(((budget.remainingMs() ?: 0L) * LADDER_OSRM_SHARE).toLong())
        }
        val osrmWhy = java.util.concurrent.atomic.AtomicReference("empty reply")
        val onOsrmFail: (String) -> Unit = { osrmWhy.set(it) }
        val stage = if (urgent) "urgent" else "ladder"
        // A DEAD LINK on a plan (NetHealth.linkDown: Vela's own requests failing, nothing answering
        // since, while the system says online, as behind a firewall that drops its packets) takes
        // the reroute's phone-first path, so a trip over a downloaded region is not held for three
        // open-router tries of the call timeout each (about 35 s) before the phone is asked.
        val deadLink = !urgent && app.vela.core.net.NetHealth.linkDown() &&
            calibration.current().tune("deadLinkPhoneFirst", 1.0) >= 0.5
        // The same, as a drive's record of route answers names it.
        val answerStage = when { urgent -> "reroute"; bounded -> "ladder"; else -> "plan" }
        // Bike mode routes for safety over speed (issue #401, default on): the offline engine's
        // bicycle profile where a region is downloaded, else the open Valhalla router told to stay
        // off busy roads. Null = neither answered, so the fastest-route chain below takes over.
        if (mode == TravelMode.BICYCLE && RoutingPrefs.bikeSafe) {
            bikeSafeRoutes(origin, destination, waypoints, avoidTolls, avoidHighways, avoidFerries, urgent)?.let { return@io it }
        }
        if (mode == TravelMode.WALK && waypoints.isEmpty()) {
            walkRoutes(origin, destination, tries, osrmTryMs, osrmBudget, onOsrmFail, urgent)?.let { return@io it }
        }
        // A preview must respect the same avoidances as the final route.
        val hasAvoids = avoidTolls || avoidHighways || avoidFerries
        val avoidWanted = hasAvoids && mode == TravelMode.DRIVE
        fun canPreviewGoogle() = mode == TravelMode.DRIVE &&
            (waypoints.isEmpty() || DirectionsDials.stopsGoogleLine()) &&
            (!hasAvoids || DirectionsPb.avoidSupported(calibration.current().directionsPb))

        // Multi-stop (issue #600): Google is asked for the trip THROUGH the stops
        // (DirectionsPb.withWaypoints) and the open router is routed through them too. A drive
        // whose Google reply passes every stop follows Google's line leg by leg, built the way a
        // single-destination route is (stopsOnGoogleLine, dial `stopsGoogleLine`). Otherwise, same
        // course = the open route with Google's real through-the-stops time and spans; Google left
        // the course (traffic, an avoid, an out-and-back the open router makes) = the open router is
        // snapped along Google's line leg by leg, with the stops as vias between the samples.
        // A waypointed trip is a single path: neither router returns alternates for one.
        // Does a route turn the car round where it is ([RouteGeometry.turnRank]): judged on a
        // fetch with a heading or a track, a reroute.
        val turnsNow: (Route) -> Boolean = { r ->
            departBearingDeg != null && (RouteGeometry.startsAgainst(r.polyline, departBearingDeg) || RouteGeometry.startsBehind(r.polyline, departBearingDeg))
        }
        // On a drive to a place, the open router and the phone's are asked for the point Google's
        // route ends at (the terminal's curb, the store's door), not for the pin.
        val openEnd = app.vela.core.data.DestinationPlaces.driveEnd(destination) ?: destination
        val judged = departBearingDeg != null || behind.size >= 2
        if (waypoints.isNotEmpty()) {
            return@io coroutineScope {
                val phoneFirst = (urgent || deadLink) && routeEngine.isReady(mode) && routeEngine.covers(origin, destination, mode)
                val viaCall = {
                    if (app.vela.core.data.OpenServiceDials.openRouterOff()) emptyList() else RouteGeometry.routeVia(
                        http, listOf(origin) + waypoints + openEnd, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg,
                        tries = tries, callTimeoutMs = osrmTryMs, budget = osrmBudget, onFailure = onOsrmFail,
                    )
                }
                // Outside the scope when phone first can return ahead of it: a scope waits for its
                // children, and as one this blocking call would hold the phone's route for the
                // rest of URGENT_OSRM_TIMEOUT_MS.
                val viaD = if (phoneFirst) abandonableAsync { viaCall() } else async { viaCall() }
                // Same urgent grace as the single-destination path below (issue #397).
                val gAskedMs = budget.elapsedMs()
                val gTookMs = java.util.concurrent.atomic.AtomicLong(-1L)
                val gD = if (bounded || phoneFirst) kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                    googleDirectionsRetried(origin, destination, mode, googleTries, avoidTolls, avoidHighways, avoidFerries, waypoints).also { gTookMs.set(budget.elapsedMs() - gAskedMs) }
                } else async { googleDirectionsRetried(origin, destination, mode, googleTries, avoidTolls, avoidHighways, avoidFerries, waypoints).also { gTookMs.set(budget.elapsedMs() - gAskedMs) } }
                if (early != null && canPreviewGoogle()) launch {
                    runCatching { gD.await() }.getOrNull()?.firstOrNull()?.takeIf { it.polyline.size >= 5 && RouteGeometry.stopsOnLine(it.polyline, waypoints) }?.let { early(listOf(it)) }
                }
                // PHONE FIRST for a trip with stops: the legs chained on the downloaded region.
                val phoneD = if (phoneFirst) {
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                        runCatching { chainOnDevice(listOf(origin) + waypoints + openEnd, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg, maxMs = PHONE_FIRST_ONLINE_WAIT_MS + PHONE_FIRST_ONDEVICE_WAIT_MS) }.getOrNull()
                    }
                } else null
                val via = if (phoneD == null) viaD.await().firstOrNull() else {
                    val early = kotlinx.coroutines.withTimeoutOrNull(PHONE_FIRST_ONLINE_WAIT_MS) { viaD.await() }
                    if (!early.isNullOrEmpty()) early.first()
                    // A dead link that answered meanwhile is back: the plan waits for the open router as usual.
                    else if (early == null && deadLink && !app.vela.core.net.NetHealth.linkDown()) viaD.await().firstOrNull()
                    else {
                        val wait = minOf(PHONE_FIRST_ONDEVICE_WAIT_MS, budget.remainingMs() ?: PHONE_FIRST_ONDEVICE_WAIT_MS).coerceAtLeast(0L)
                        val onDevice = kotlinx.coroutines.withTimeoutOrNull(wait) { phoneD.await() }
                        if (onDevice != null) {
                            diag.record(
                                "directions",
                                "${if (urgent) "urgent" else "dead link"}: phone first, on-device legs ×${waypoints.size} after ${budget.elapsedMs()} ms while the open router was " +
                                    (if (early == null) "still out" else "empty") + "; the recheck heals traffic",
                                "",
                            )
                            return@coroutineScope listOf(onDevice)
                        }
                        (early ?: viaD.await()).firstOrNull()
                    }
                }
                val viaTookMs = budget.elapsedMs()
                // The road pieces under the open route, for checking its turn names on the legs of
                // Google's line (stopsOnGoogleLine), asked beside Google's reply.
                val viaEdgesD = if (mode == TravelMode.DRIVE && via?.source == RouteSource.OSRM && DirectionsDials.stopsGoogleLine())
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                        runCatching { app.vela.core.data.ValhallaRouter.edges(http, via.polyline, timeoutMs = if (urgent) 1_000 else 2_500) }.getOrNull()
                    } else null
                if (bounded && via == null) {
                    // Bounded + open router empty (issue #557): Google's direct route if it is back,
                    // else the on-device legs, else nothing; never past the budget.
                    val osrmMs = budget.elapsedMs()
                    val fb = RerouteFallback.pick(
                        gD,
                        onDevice = if (routeEngine.isReady(mode)) {
                            { listOfNotNull(chainOnDevice(listOf(origin) + waypoints + openEnd, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg, maxMs = budget.remainingMs())) }
                        } else null,
                        budgetMs = budget.remainingMs() ?: 0L,
                    )
                    diag.record(
                        "directions",
                        "$stage: $mode multi-stop ×${waypoints.size} open router gave nothing after $osrmMs ms (${osrmWhy.get()}); " +
                            "fallback ${fb.source.name.lowercase()} ${fb.routes.size} route(s) after ${fb.waitedMs} ms more (on-device tried=${fb.onDeviceTried})",
                        "",
                    )
                    return@coroutineScope when (fb.source) {
                        RerouteFallback.Source.GOOGLE_READY, RerouteFallback.Source.GOOGLE ->
                            fb.routes.take(1).map { r ->
                                if (mode == TravelMode.DRIVE) googleAlone(r, minOf(budget.remainingMs() ?: 0L, LINE_NAME_WAIT_URGENT_MS), reroute = true)
                                else r.copy(abbreviatedSteps = true, source = RouteSource.GOOGLE_ABBREVIATED)
                            }
                        RerouteFallback.Source.ON_DEVICE -> fb.routes
                        RerouteFallback.Source.NONE -> emptyList()
                    }
                }
                suspend fun googleOrGrace(): List<Route> =
                    if (urgent && via != null) kotlinx.coroutines.withTimeoutOrNull(URGENT_GOOGLE_GRACE_MS) { gD.await() } ?: emptyList()
                    else if (bounded) kotlinx.coroutines.withTimeoutOrNull(budget.remainingMs() ?: 0L) { gD.await() } ?: emptyList()
                    else gD.await()
                // OSRM unreachable → route the legs on-device (origin→w1→…→dest chained), like the
                // single-destination path's offline fallback; only then fall to Google's DIRECT route
                // (which reaches the destination but loses the stops).
                val onDevice = if (via == null && routeEngine.isReady(mode))
                    chainOnDevice(listOf(origin) + waypoints + openEnd, mode, avoidTolls, avoidHighways, avoidFerries) else null
                // Google is awaited only on the branches that read it (the on-device fallback with no
                // open route never waited for it, and still does not).
                val g: Route? = if (via != null || onDevice == null) googleOrGrace().firstOrNull() else null
                // THE GUARD: Google's line has to pass every stop, or the reply is the direct trip
                // (a template without the waypoint groups, or a drift) and gets the old direct-trip
                // handling, never adopted as if it called at the stops.
                val gHonors = g?.takeIf { it.polyline.size >= 5 && RouteGeometry.stopsOnLine(it.polyline, waypoints) }
                // A REROUTE THROUGH STOPS GOES THE WAY THE CAR IS GOING, as one without does: Google
                // is asked with no heading, so its route through the stops can begin back the way the
                // car came. Judged up to the first stop (a stop off the road is driven to and back
                // from), it is set aside for the open router's, asked with the heading, when that one
                // turns the car round less and costs little more (RouteGeometry.forwardChoice); its
                // clock still times the open route.
                val toFirstStop = { r: Route -> app.vela.core.nav.NavEngine.stopMarks(r, waypoints.take(1))[0] ?: r.distanceMeters }
                val stopsBack: (Route) -> Boolean = { r ->
                    val m = toFirstStop(r)
                    turnsNow(r) || RouteGeometry.goesBack(r.polyline, behind) || RouteGeometry.doublesBack(r.polyline, m) || RouteGeometry.loopsBack(r, m)
                }
                val stopsRank = { r: Route -> RouteGeometry.turnRank(r, stopsBack, turnsNow) }
                val stopsJudged = judged && mode == TravelMode.DRIVE && DirectionsDials.stopsTurnRound()
                val gStops = if (stopsJudged && gHonors != null && via != null) {
                    RouteGeometry.forwardChoice(listOf(gHonors), stopsRank, stopsRank(via), via.durationSeconds, via.distanceMeters).firstOrNull()
                } else gHonors
                if (stopsJudged && gHonors != null && via != null) {
                    val lead = gStops ?: via
                    turnRound?.lessCostsMore = stopsRank(lead) > 0 && listOf(gHonors, via).any { stopsRank(it) < stopsRank(lead) }
                    if (gStops == null) diag.record("directions", "$stage: google's route through the stops turns the car round, set aside for the open router's, on google's clock")
                }
                // What each router said, into the recorded drive, as the single-destination path does.
                if (mode == TravelMode.DRIVE) recordAnswers(answerStage, listOfNotNull(via), viaTookMs, listOfNotNull(g), listOfNotNull(gStops), gTookMs.get(), departBearingDeg, stopsBack.takeIf { stopsJudged }, turnsNow)
                var divergentStops = false
                var snapKeptStops = false
                var honoredByGoogle = false
                // GOOGLE'S LINE, LEG BY LEG: the route the single-destination path builds, for each
                // leg between stops. Null keeps the open router's route through the stops below.
                val onGoogleLine = if (mode == TravelMode.DRIVE && via != null && gStops != null && DirectionsDials.stopsGoogleLine())
                    stopsOnGoogleLine(gStops, via, waypoints, mode, urgent, departBearingDeg, viaEdgesD) else null
                var result = when {
                    onGoogleLine != null -> { honoredByGoogle = true; listOf(onGoogleLine) }
                    via != null && gStops != null -> {
                        divergentStops = offGoogle(via, gStops)
                        var snapped: Route? = null
                        if (divergentStops && (!urgent || avoidWanted)) {
                            val pts = RouteGeometry.sampleViasThrough(gStops.polyline, waypoints)
                            if (pts != null) {
                                val all = listOf(origin) + pts + app.vela.core.data.DestinationPlaces.routeEnd(gStops.polyline, destination)
                                // The real stops' positions in the via list: exempt from the strict
                                // snap-distance refusal (a stop in a lot is a stop, not an appendix).
                                val loose = all.indices.filter { i -> i in 1 until all.lastIndex && waypoints.any { it == all[i] } }.toSet()
                                snapped = RouteGeometry.routeVia(
                                    http, all, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg,
                                    strictVias = true, looseVias = loose, tries = tries, callTimeoutMs = osrmTryMs, budget = budget,
                                ).firstOrNull()?.copy(source = RouteSource.OSRM_VIA_SNAP)?.takeIf { r ->
                                    app.vela.core.data.DestinationPlaces.reaches(r.polyline.lastOrNull(), gStops.polyline, destination, SNAP_REACH_M) &&
                                        r.distanceMeters <= gStops.distanceMeters * SNAP_LENGTH_SLACK + SNAP_LENGTH_SLACK_M &&
                                        !spurWithTurn(r, gStops.polyline)
                                }
                            }
                        }
                        // One calibration from whichever open route follows Google's course, the
                        // single-destination rule: both now cover the same trip through the same stops.
                        val basis = if (!divergentStops) via else snapped
                        val cal = basis?.takeIf { it.durationSeconds > 0 && gStops.durationSeconds > 0 }?.let { b ->
                            val dScale = if (gStops.distanceMeters > 0) b.distanceMeters / gStops.distanceMeters else 1.0
                            ((gStops.durationSeconds * dScale) / b.durationSeconds).coerceIn(0.5, 3.0)
                        }
                        val gEta = gStops.durationInTrafficSeconds ?: gStops.durationSeconds
                        snapKeptStops = snapped != null &&
                            (avoidWanted || gEta <= via.durationSeconds * (cal ?: 1.0) * SNAP_ETA_MARGIN)
                        when {
                            !divergentStops -> { honoredByGoogle = true; listOf(applyTraffic(via, gStops, freeFlowCal = cal)) }
                            snapKeptStops -> { honoredByGoogle = true; listOf(applyTraffic(snapped!!, gStops, freeFlowCal = cal)) }
                            // Avoid on and the open router could not be led along Google's avoiding
                            // course: Google's own (abbreviated) route through the stops beats a
                            // plain one that ignores the avoid, the single-destination rule.
                            avoidWanted -> { honoredByGoogle = true; listOf(gStops.copy(abbreviatedSteps = true, source = RouteSource.GOOGLE_ABBREVIATED)) }
                            // Google's detour was not worth it: the open route, its speed rebased on
                            // Google's through-the-stops time, spans transferred where the roads overlap.
                            else -> listOf(applyTraffic(via, gStops, freeFlowCal = speedCal(via, gStops)))
                        }
                    }
                    // Google answered with the direct trip (or not at all), or its route through the
                    // stops was set aside: the old calibration, a speed ratio so the distance
                    // difference cancels, spans kept off other roads.
                    via != null -> listOf(applyTraffic(via, g, freeFlowCal = speedCal(via, g)))
                    onDevice != null -> listOf(onDevice)
                    else -> listOfNotNull(g).map { r ->
                        if (mode == TravelMode.DRIVE) googleAlone(r, if (urgent) LINE_NAME_WAIT_URGENT_MS else LINE_NAME_WAIT_MS, reroute = urgent || departBearingDeg != null)
                        else r.copy(abbreviatedSteps = true, source = RouteSource.GOOGLE_ABBREVIATED)
                    }
                }
                // The open router cannot exclude; only a result that left Google's avoiding course
                // (or never had one) gets the note.
                if (avoidWanted && via != null && !honoredByGoogle) {
                    result = result.map { it.copy(avoidNotHonored = true) }
                }
                // A reroute's open route through the stops in place of Google's line stands in for it
                // (Route.standIn), as on a trip without stops: Google was not back in time, or its
                // line through the stops was not built in time. One taken because Google's turned
                // the car round is not, unless it loops.
                if (bounded && mode == TravelMode.DRIVE && !avoidWanted && via != null && result.firstOrNull()?.polyline === via.polyline &&
                    app.vela.core.nav.RouteHeal.reroutesStandIn(
                        via, googleBack = g != null,
                        googleElsewhere = gStops != null && onGoogleLine == null && DirectionsDials.stopsGoogleLine(),
                    )
                ) result = result.map { it.copy(standIn = true) }
                // The plain trip's farm-track check, for a trip through stops: when the line
                // offered is the open router's own and it cuts through a track, the other
                // service's car route through the same points takes its place.
                if (mode == TravelMode.DRIVE && via != null && result.firstOrNull()?.polyline === via.polyline) {
                    offTrackRoute(via, listOf(origin) + waypoints + openEnd, avoidTolls, avoidHighways, avoidFerries, urgent, departBearingDeg)?.let { other ->
                        val timed = applyTraffic(other, g, freeFlowCal = speedCal(other, g), withSpans = false).copy(standIn = result.firstOrNull()?.standIn == true)
                        result = listOf(if (avoidWanted && !honoredByGoogle) timed.copy(avoidNotHonored = true) else timed)
                    }
                }
                val line = "$mode multi-stop ×${waypoints.size} → via=${via != null} onDevice=${onDevice != null} " +
                    "googleStops=${when { g == null -> "none"; gStops != null -> "honored"; else -> "IGNORED" }} googleLine=${onGoogleLine != null} " +
                    "divergent=$divergentStops snapKept=$snapKeptStops " +
                    "googleDirect=${result.isNotEmpty() && via == null && onDevice == null}" +
                    if (via == null && onDevice == null && gStops == null) " (STOPS DROPPED if google won)" else ""
                diag.record("directions", line, "")
                // Mirrored to logcat (no coordinates in it): the diag ring needs an opt-in and an
                // export, and whether Google took the stops is the first thing to check in the field.
                runCatching { android.util.Log.d("VelaDirections", line) }
                result
            }
        }
        var avoidHonored = false
        var openEdgesD: kotlinx.coroutines.Deferred<List<app.vela.core.data.ValhallaRouter.Edge>?>? = null
        var openLine: List<LatLng>? = null
        // ...or further on along its own track.
        val turnsBack: (Route) -> Boolean = { r ->
            val firstLegM = r.legs.firstOrNull()?.distanceMeters ?: Double.MAX_VALUE
            turnsNow(r) || RouteGeometry.goesBack(r.polyline, behind) ||
                RouteGeometry.doublesBack(r.polyline, firstLegM) || RouteGeometry.loopsBack(r, firstLegM)
        }
        val turnRank = { r: Route -> RouteGeometry.turnRank(r, turnsBack, turnsNow) }
        val keepsLead = judged && mode == TravelMode.DRIVE && calibration.current().tune("rerouteKeepsLead", 1.0) >= 0.5
        fun turnFlags(r: Route): List<String> = when (if (judged) turnRank(r) else 0) { 0 -> emptyList(); 2 -> listOf("back"); else -> listOf("back", "later") }
        // One router's answers alone (Google's with the open router out, the phone's): the one
        // that turns the car round least leads while it costs little more (RouteGeometry.leastTurning).
        fun alone(routes: List<Route>): List<Route> {
            if (!judged || mode != TravelMode.DRIVE || routes.isEmpty()) return routes
            val out = RouteGeometry.leastTurning(routes, turnRank)
            val lead = out.first()
            turnRound?.lessCostsMore = turnRank(lead) > 0 && routes.any { turnRank(it) < turnRank(lead) }
            if (lead !== routes.first()) diag.record("directions", "$stage: the router's best turns the car round, an alternate that turns round less leads")
            return out
        }
        val fetched = coroutineScope {
            val phoneFirst = (urgent || deadLink) && routeEngine.isReady(mode) && routeEngine.covers(origin, destination, mode)
            // PRIMARY: the open router (OSRM) — complete, street-named turn-by-turn + real geometry.
            // Google's keyless directions endpoint hands back ABBREVIATED steps for longer routes
            // (a 6-mi route came back with 2 of ~10 turns), so Google is only the FALLBACK + the
            // live-traffic source. Fetch both in parallel so the traffic round-trip is free.
            val openCall = {
                if (app.vela.core.data.OpenServiceDials.openRouterOff()) emptyList() else RouteGeometry.route(
                    http, origin, openEnd, mode, avoidTolls, avoidHighways, avoidFerries, tries, departBearingDeg,
                    callTimeoutMs = osrmTryMs, budget = osrmBudget, onFailure = onOsrmFail,
                )
            }
            // Outside the scope when phone first can return ahead of it: a scope waits for its
            // children, and as one this blocking call would hold the phone's route for the rest
            // of URGENT_OSRM_TIMEOUT_MS. The scope's end, or its cancellation, cancels it.
            val openD = if (phoneFirst) abandonableAsync { openCall() } else async { openCall() }
            // URGENT (a mid-drive reroute): Google runs on an unstructured scope so a dead or slow
            // Google endpoint cannot hold the reroute. A diagnostics export (issue #397, 2026-09-15)
            // showed reroutes taking 18 to 40 s while OSRM had answered in seconds, because the
            // fetch waited for Google's empty replies and their backoff. Once the open router has
            // a route, Google gets URGENT_GOOGLE_GRACE_MS more; past that the route goes out
            // trafficless and the recheck's trafficUpgrade heals it minutes later. (A structured
            // child would keep this scope open until the blocking HTTP call returned, which is the
            // wait this exists to remove; the orphan finishes into the void, like the avoid compute.)
            // How long each router took, for the drive's record of what it was told (TripLines).
            val gAskedMs = budget.elapsedMs()
            val gTookMs = java.util.concurrent.atomic.AtomicLong(-1L)
            // Unstructured on a phone-first plan too: the scope would otherwise wait out Google's tries.
            val googleD = if (bounded || phoneFirst) kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                googleDirectionsRetried(origin, destination, mode, googleTries, avoidTolls, avoidHighways, avoidFerries).also { gTookMs.set(budget.elapsedMs() - gAskedMs) }
            } else async { googleDirectionsRetried(origin, destination, mode, googleTries, avoidTolls, avoidHighways, avoidFerries).also { gTookMs.set(budget.elapsedMs() - gAskedMs) } }
            if (early != null && canPreviewGoogle()) launch {
                runCatching { googleD.await() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let(early)
            }
            // PHONE FIRST: an urgent reroute over a downloaded region computes the on-device route
            // in parallel and takes it when the open router is not back inside the short wait.
            val phoneD = if (phoneFirst) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                    runCatching {
                        routeEngine.route(origin, openEnd, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg, maxMs = PHONE_FIRST_ONLINE_WAIT_MS + PHONE_FIRST_ONDEVICE_WAIT_MS)
                            .map { it.copy(offline = true) }
                    }.getOrDefault(emptyList())
                }
            } else null
            val openRaw = if (phoneD == null) openD.await() else {
                val early = kotlinx.coroutines.withTimeoutOrNull(PHONE_FIRST_ONLINE_WAIT_MS) { openD.await() }
                if (!early.isNullOrEmpty()) early
                // A dead link that answered meanwhile is back: the plan waits for the open router as usual.
                else if (early == null && deadLink && !app.vela.core.net.NetHealth.linkDown()) openD.await()
                else {
                    val wait = minOf(PHONE_FIRST_ONDEVICE_WAIT_MS, budget.remainingMs() ?: PHONE_FIRST_ONDEVICE_WAIT_MS).coerceAtLeast(0L)
                    val onDevice = kotlinx.coroutines.withTimeoutOrNull(wait) { phoneD.await() }.orEmpty()
                    if (onDevice.isNotEmpty()) {
                        avoidHonored = true // the obf engine applies the avoid parameters itself
                        diag.record(
                            "directions",
                            "${if (urgent) "urgent" else "dead link"}: phone first, on-device route after ${budget.elapsedMs()} ms while the open router was " +
                                (if (early == null) "still out" else "empty") + "; the recheck heals traffic",
                            "",
                        )
                        app.vela.core.diag.TripLines.add(
                            "K",
                            "route answers ($answerStage): on-device ${onDevice.size} after ${budget.elapsedMs()} ms, open router " +
                                (if (early == null) "still out" else "empty") + ", heading ${departBearingDeg?.toInt() ?: "none"}",
                        )
                        onDevice.forEach { app.vela.core.diag.TripLines.add("RC", app.vela.core.replay.TripLog.candidatePayload(answerStage, "phone", turnFlags(it), it)) }
                        return@coroutineScope alone(onDevice)
                    }
                    early ?: openD.await()
                }
            }
            // THE OPEN ROUTER'S TURN NAMES ARE CHECKED TOO (2026-10-02): the road pieces under its
            // own line are asked for here and read once the routes are built (after this block), so
            // the request runs beside Google's and the stretch matching instead of ahead of them.
            val openTookMs = budget.elapsedMs()
            laps.lap("open router")
            // Without Google the open router's own line is the answer.
            if (early != null && !googleAsked(mode) && !hasAvoids) openRaw.takeIf { it.isNotEmpty() }?.let(early)
            openLine = openRaw.firstOrNull()?.polyline
            openEdgesD = if (mode == TravelMode.DRIVE && openRaw.firstOrNull()?.source == RouteSource.OSRM)
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                    // A reply in a shape the parser does not know is no answer, not a failed route.
                    runCatching { app.vela.core.data.ValhallaRouter.edges(http, openRaw.first().polyline, timeoutMs = if (urgent) 1_000 else 2_500) }.getOrNull()
                } else null
            if (bounded && openRaw.isEmpty()) {
                // Bounded + open router empty or hung (issue #557): (a) Google's route from this
                // same fetch if it is already back, (b) the downloaded region, (c) nothing. Google
                // routes go out tagged abbreviated, so the recheck heal upgrades them to full
                // steps once the open router answers again. Every decision is logged so an
                // export shows which source answered and how long each stage took.
                val osrmMs = budget.elapsedMs()
                val fb = RerouteFallback.pick(
                    googleD,
                    onDevice = if (routeEngine.isReady(mode)) {
                        {
                            routeEngine.route(origin, openEnd, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg, maxMs = budget.remainingMs())
                                .map { it.copy(offline = true) }
                        }
                    } else null,
                    budgetMs = budget.remainingMs() ?: 0L,
                )
                diag.record(
                    "directions",
                    "$stage: $mode open router gave nothing after $osrmMs ms (${osrmWhy.get()}); " +
                        "fallback ${fb.source.name.lowercase()} ${fb.routes.size} route(s) after ${fb.waitedMs} ms more " +
                        "(on-device tried=${fb.onDeviceTried}, heading=${departBearingDeg?.toInt()})",
                    "",
                )
                app.vela.core.diag.TripLines.add(
                    "K",
                    "route answers ($answerStage): open router none after $osrmMs ms, ${fb.source.name.lowercase().replace('_', ' ')} " +
                        "${fb.routes.size} after ${fb.waitedMs} ms more, heading ${departBearingDeg?.toInt() ?: "none"}",
                )
                fb.routes.forEach { app.vela.core.diag.TripLines.add("RC", app.vela.core.replay.TripLog.candidatePayload(answerStage, fb.source.name.lowercase(), turnFlags(it), it)) }
                return@coroutineScope when (fb.source) {
                    RerouteFallback.Source.GOOGLE_READY, RerouteFallback.Source.GOOGLE -> {
                        if (avoidWanted && DirectionsPb.avoidSupported(calibration.current().directionsPb)) avoidHonored = true
                        // The lead is named from the tiles inside what is left of the budget.
                        alone(fb.routes).mapIndexed { i, r ->
                            if (i == 0 && mode == TravelMode.DRIVE) googleAlone(r, minOf(budget.remainingMs() ?: 0L, LINE_NAME_WAIT_URGENT_MS), reroute = true)
                            else r.copy(abbreviatedSteps = true, source = RouteSource.GOOGLE_ABBREVIATED)
                        }
                    }
                    RerouteFallback.Source.ON_DEVICE -> {
                        avoidHonored = true // the obf engine applies the avoid parameters itself
                        alone(fb.routes)
                    }
                    RerouteFallback.Source.NONE -> emptyList()
                }
            }
            val googleAll = when {
                urgent && openRaw.isNotEmpty() ->
                    kotlinx.coroutines.withTimeoutOrNull(URGENT_GOOGLE_GRACE_MS) { googleD.await() } ?: run {
                        diag.record("directions", "urgent: google not back ${URGENT_GOOGLE_GRACE_MS} ms after OSRM, rerouting trafficless")
                        emptyList()
                    }
                // The escalated reroute: the open router answered, Google gets what is left
                // minus room for the traffic snap, then the route goes out trafficless.
                bounded -> {
                    val wait = ((budget.remainingMs() ?: 0L) - LADDER_SNAP_RESERVE_MS).coerceAtLeast(0L)
                    kotlinx.coroutines.withTimeoutOrNull(wait) { googleD.await() } ?: run {
                        diag.record("directions", "ladder: google not back after ${budget.elapsedMs()} ms, rerouting trafficless")
                        emptyList()
                    }
                }
                else -> googleD.await()
            }
            googleSaid?.addAll(googleAll)
            laps.lap("google", " (asked ${gTookMs.get()})")
            // A REROUTE GOES THE WAY THE CAR IS GOING. Google's request has no heading, so from a
            // car that has just passed a turn its route often starts back the way the car came,
            // and since the driven line is Google's wherever it differs, the reroute said "turn
            // around", the driver carried on, and the next reroute said it again (a real drive,
            // three reroutes in thirty seconds). The open router was asked with the car's heading;
            // a Google route that starts against it is set aside when the open router answered,
            // unless going on costs minutes more than turning around (RouteGeometry.forwardChoice).
            // ...AND DOES NOT GO BACK THE WAY IT CAME (2026-11-11, a recorded wrong turn): with
            // the car's own track, a route that runs back along it turns the car round however it
            // starts. The open router's best did that too, round a block back to the missed turn,
            // and was taken because only Google's routes were tested. Now both routers' are, and a
            // route that goes on leads while it costs little more (RouteGeometry.forwardPick),
            // then one that turns round further on (round a block), then one that turns round
            // where the car is. With no open route, Google's alternates are weighed the same way.
            val (google, open) = if (judged) {
                val (kept, ordered) = RouteGeometry.forwardPick(googleAll, openRaw, turnsBack, turnsNow)
                val lead = kept.firstOrNull() ?: ordered.firstOrNull()
                val lessCostsMore = lead != null && turnRank(lead) > 0 && (googleAll + openRaw).any { turnRank(it) < turnRank(lead) }
                turnRound?.lessCostsMore = lessCostsMore
                val against = googleAll.count(turnsBack)
                if (against > 0 || ordered.firstOrNull() !== openRaw.firstOrNull()) diag.record(
                    "directions",
                    "reroute: $against of ${googleAll.size} google route(s) turn the car round, " +
                        when {
                            kept.isEmpty() && googleAll.isNotEmpty() -> "set aside for the open router's, on google's clock"
                            kept.firstOrNull()?.let(turnsBack) == true && lessCostsMore -> "kept: turning round less costs too much"
                            kept.firstOrNull()?.let(turnsBack) == true -> "kept: no route turns round less"
                            else -> "set aside"
                        } + if (ordered.firstOrNull() !== openRaw.firstOrNull()) "; the open router's best turns round, an alternate leads" else "",
                )
                kept to ordered
            } else googleAll to openRaw
            val gTop = google.firstOrNull()
            // WHAT EACH ROUTER SAID, into the recorded drive: every route the open router and
            // Google answered, which way each starts against the car, and which Google ones were
            // set aside. Without it a file showed the route a reroute switched to, never why.
            if (mode == TravelMode.DRIVE) recordAnswers(answerStage, open, openTookMs, googleAll, google, gTookMs.get(), departBearingDeg, turnsBack.takeIf { judged }, turnsNow)
            if (gTop != null && mode == TravelMode.DRIVE && app.vela.core.data.DestinationPlaces.at(destination) != null) runCatching {
                android.util.Log.i("VelaDirections", "place: Google's line ends ${gTop.polyline.lastOrNull()?.distanceTo(destination)?.toInt()} m from the pin")
            }
            // Every Google route set aside: the open router's route still takes Google's clock and
            // traffic, as a trip through stops does when Google's detour is not taken. On its own
            // clock it runs fast, and the ETA stayed short until the recheck healed it.
            val setAside = if (gTop == null) googleAll.minByOrNull { it.durationInTrafficSeconds ?: it.durationSeconds } else null
            // AVOID toggles: the public FOSSGIS OSRM rejects `exclude=` outright (probed
            // 2026-07-11 and again 2026-08-24: InvalidValue, its profiles were not built with
            // excludable classes). Google's keyless directions DO honor avoid (DirectionsPb.withAvoid, 2026-09-06), so
            // online the avoiding route IS gTop: the open router cannot exclude, so its plain route
            // diverges and the snap below follows Google's course with named turns, and Google's
            // own in-traffic time is the ETA. The on-device engine is the avoid router only when
            // Google is unreachable. (Until today avoid was on-device-or-nothing, with the plain
            // route and a note otherwise; #325's broken ETA came from that branch.)
            // Honored only when the request could actually carry the flags: a recalibrated pb
            // template without the feature block makes withAvoid a no-op (review 2026-09-06).
            if (avoidWanted && gTop != null && DirectionsPb.avoidSupported(calibration.current().directionsPb)) avoidHonored = true
            if (avoidWanted && gTop == null && routeEngine.isReady(mode)) {
                // BOUNDED: the obf engine can spend many seconds on a long route, and this branch
                // used to wait for it unconditionally - with an offline region installed an
                // avoid-toggled plan just sat there (the Reddit report). The compute runs on an
                // UNSTRUCTURED scope on purpose: a structured child would keep this coroutineScope
                // from returning until the non-cancellable native compute finished, which would
                // defeat the timeout entirely. Past the deadline the online chain answers (tagged
                // not-honored below) and the orphaned compute finishes and is discarded.
                val avoidWait = budget.remainingMs()?.let { minOf(it, AVOID_ONDEVICE_TIMEOUT_MS) } ?: AVOID_ONDEVICE_TIMEOUT_MS
                val avoidD = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                    runCatching { routeEngine.route(origin, openEnd, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg, maxMs = avoidWait).map { it.copy(offline = true) } }.getOrDefault(emptyList())
                }
                val avoidRoutes = kotlinx.coroutines.withTimeoutOrNull(avoidWait) { avoidD.await() } ?: emptyList()
                if (avoidRoutes.isNotEmpty()) {
                    avoidHonored = true
                    // Offline (no Google answer): the engine's own time is all there is. Online,
                    // this branch never runs; Google's avoiding route carries the traffic ETA.
                    return@coroutineScope avoidRoutes
                }
            }
            // No Google route and no region on the phone, or none in time: the other open
            // service's car route, which keeps off highways, tolls and ferries where another way
            // reaches (#878). Kept only when its summary says it did.
            if (avoidWanted && gTop == null && !avoidHonored) {
                val wait = budget.remainingMs()?.let { minOf(it, AVOID_ONDEVICE_TIMEOUT_MS) } ?: AVOID_ONDEVICE_TIMEOUT_MS
                val other = if (wait <= 0) null else withContext(Dispatchers.IO) {
                    runCatching {
                        app.vela.core.data.ValhallaRouter.driveRouteAvoiding(http, listOf(origin, openEnd), avoidTolls, avoidHighways, avoidFerries, timeoutMs = wait, headingDeg = departBearingDeg)
                    }.getOrNull()
                }
                val note = "DRIVE avoid, no google: valhalla ${if (other != null) "kept off, ${other.maneuvers.size} steps" else "no route that keeps off"}"
                diag.record("directions", note, "")
                runCatching { android.util.Log.i("VelaDirections", note) }
                if (other != null) {
                    avoidHonored = true
                    // Weighed as any one router's answer alone on a reroute (alone).
                    return@coroutineScope alone(listOf(other))
                }
            }
            // TRAFFIC-AWARE routing (option 3): if Google's live-traffic route took a DIFFERENT path
            // than OSRM's free-flow one — i.e. Google rerouted around a jam — re-run OSRM forced
            // through Google's path so we follow the traffic-smart route WITH full street-named steps.
            // (Only on real divergence, so the normal case stays the fast single OSRM call.)
            val topDivergent = open.isNotEmpty() && gTop != null && gTop.polyline.size >= 5 &&
                offGoogle(open.first(), gTop)
            // GOOGLE'S LINE, ALWAYS (2026-10-02, a real drive: Google routed around a closed road,
            // Vela drove into it twice). The open router knows nothing of closures, and the test
            // above samples five points and asks for 700 m, so a detour of a few blocks read as
            // "same course" and the open route was kept with Google's time painted on it. Now,
            // for DRIVE, wherever Google's line leaves the open route at all the result is
            // Google's line itself (HybridRoute): the open router's maneuvers where the two share
            // the road, turns named from the map tiles on the stretches where they do not. Nothing
            // is routed through sampled points, so it cannot loop. Only the tiles under the
            // differing stretches are read. When a stretch cannot be named (tiles unreachable,
            // too little of it on a named street) the older via-snap and plain paths stand.
            // CAPTURE for the replay tests: Google's own line for this trip, to logcat, only when a
            // developer asks (adb shell setprop log.tag.VelaCapture DEBUG). Lines from real trips are
            // what NamingStudyTest.replayCapturedLines builds the route from on a desk, where
            // Google's directions cannot be fetched.
            if (mode == TravelMode.DRIVE && gTop != null && android.util.Log.isLoggable("VelaCapture", android.util.Log.DEBUG)) runCatching {
                val id = System.currentTimeMillis().toString(36)
                val enc = PolylineCodec.encode(gTop.polyline)
                android.util.Log.d("VelaCapture", "BEGIN $id ${gTop.distanceMeters.toInt()} ${gTop.durationSeconds.toInt()} ${enc.length}")
                enc.chunked(3000).forEachIndexed { i, c -> android.util.Log.d("VelaCapture", "P $id $i $c") }
                android.util.Log.d("VelaCapture", "END $id")
            }
            // A turn on Google's line that OpenStreetMap forbids, at a junction the open route reaches
            // and leaves another way (TurnBans, issue #947): both open routers are asked to drive
            // just that turn, and when both go round and the way round is cheap, it replaces that
            // piece of Google's line. Everything below is built on the result. A replan during a drive
            // (urgent, or with the car's heading) replaces a ban already found at any sane cost, so a
            // driver who obeyed the sign is not sent back to it.
            val banCheck = if (mode == TravelMode.DRIVE && open.isNotEmpty() && gTop != null && gTop.polyline.size >= 5) {
                try {
                    app.vela.core.data.naming.TurnBans.check(
                        http, gTop, open.first(),
                        if (urgent) app.vela.core.data.naming.TurnBans.PROBE_TIMEOUT_URGENT_MS else app.vela.core.data.naming.TurnBans.PROBE_TIMEOUT_MS,
                        reroute = urgent || departBearingDeg != null,
                    )
                } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (t: Throwable) { null }
            } else null
            laps.lap("turn check")
            val gHyb = banCheck?.first ?: gTop
            banCheck?.second?.let { o -> runCatching { android.util.Log.i("VelaDirections", "turn bans: ${o.banned} of ${o.candidates} asked (${o.known} known), ${o.spliced} replaced (+${o.extraM.toInt()} m), ${o.kept.size} kept and marked" + (if (o.late) ", routers late" else "")) } }
            // Google's own exits and turns go in too: one the open route has no step for gets a
            // stretch, so it is named and said (hybridOn).
            val built = if (mode == TravelMode.DRIVE && open.isNotEmpty() && gHyb != null && gHyb.polyline.size >= 5) hybridOn(
                gHyb, open.first(), mode, urgent,
                // The open router's steps that are carried over get their names checked first, at
                // their own positions (the stitch moves them onto Google's line). The request has
                // been running since the open router answered.
                // The edges were asked for the open router's own best; an alternate that leads
                // instead (forwardPick) is not checked against them.
                openChecked = {
                    val ed = openEdgesD?.takeIf { open.firstOrNull()?.polyline === openLine }
                    val tally = IntArray(4)
                    (if (ed != null) kotlinx.coroutines.withTimeoutOrNull(if (urgent) OPEN_NAMES_WAIT_URGENT_MS else OPEN_NAMES_WAIT_MS) { ed.await() } else null)
                        ?.let { app.vela.core.data.ValhallaRouter.recheck(open.first(), it, keepUnplaced = true, tally = tally) }
                        ?.also { runCatching { android.util.Log.i("VelaDirections", "open names (hybrid): kept ${tally[0]} renamed ${tally[1]} bare ${tally[2]} unplaced ${tally[3]}") } }
                },
                bans = banCheck?.second, statedM = gTop?.distanceMeters,
            ) else null
            laps.lap("steps")
            val hybridStretches = built?.stretches.orEmpty()
            val hybrid = built?.route
            val stretchSource = intArrayOf(built?.matched ?: 0, built?.tiled ?: 0, built?.bare ?: 0)
            val viaRoute = when {
                hybrid != null -> hybrid
                (!urgent || avoidWanted) && topDivergent -> RouteGeometry.routeVia(
                    http, listOf(origin) + RouteGeometry.sampleVias(gTop!!.polyline) + app.vela.core.data.DestinationPlaces.routeEnd(gTop.polyline, destination), mode,
                    avoidTolls, avoidHighways, avoidFerries, departBearingDeg, strictVias = true,
                    tries = tries, callTimeoutMs = osrmTryMs, budget = budget,
                ).firstOrNull()?.copy(source = RouteSource.OSRM_VIA_SNAP) // a trip log can tell a jam snap from a plain route
                else -> null
            }
            // Cheap checks first, the shape test last (it walks the whole route): the via route
            // must reach the destination and not be markedly LONGER than the course it followed
            // (a via that snapped to a side road adds a detour).
            // The hybrid is measured against the line it was built on: with a banned turn replaced
            // by the way round (TurnBans) that is longer than Google's and loops where Google's does not.
            val gRef = if (hybrid != null) gHyb else gTop
            val viaReaches = viaRoute != null && gRef != null &&
                app.vela.core.data.DestinationPlaces.reaches(viaRoute.polyline.lastOrNull(), gRef.polyline, destination, SNAP_REACH_M) &&
                viaRoute.distanceMeters <= gRef.distanceMeters * SNAP_LENGTH_SLACK + SNAP_LENGTH_SLACK_M
            // The "appendix": a stretch that travels without progressing along Google's line,
            // then comes back. Refused only when a TURN or U-TURN sits on it - a loop ramp that
            // OSM draws in full and Google's line chords is the same shape without one (review
            // 2026-09-06), and a loop ramp is a MERGE/RAMP, never a U-turn.
            val trafficRoute = viaRoute?.takeIf { r ->
                viaReaches && !spurWithTurn(r, gRef!!.polyline)
            }
            // OFFLINE fallback: OSRM (and Google) need the network. When OSRM came back empty — no
            // connectivity, or the FOSSGIS server is down — route fully ON-DEVICE from a downloaded
            // obf region file, if one covers this area. No traffic offline, but complete named turns.
            // (Planning only: a bounded fetch with an empty open router returned above.)
            val onDevice = if (open.isEmpty() && trafficRoute == null && routeEngine.isReady(mode))
                routeEngine.route(origin, openEnd, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg).map { it.copy(offline = true) } else emptyList()
            // Lead with Google's jam-avoiding path (option 3) only when it EARNS it: its live in-traffic
            // ETA is within a small margin of OSRM's FREE-FLOW best, so even Google's detour is time-
            // competitive → the jam is real. The old code led with the snap on ANY >700 m divergence, so a
            // longer/wonky snapped path could win even when it wasn't faster (the "fucky reroute"); now such
            // a snap steps aside for OSRM's clean route. (A true per-alternate re-rank isn't possible: Google
            // hands back ONE live-traffic figure, so applyTraffic scales every route by the same ratio and
            // can't reorder the OSRM alternates — this ETA gate is the meaningful lever.)
            val avoidTag = when {
                !avoidWanted -> ""
                gTop != null -> " avoid=google"
                else -> " avoid=none"
            }
            val googleEtaS = gTop?.durationInTrafficSeconds ?: gTop?.durationSeconds
            // The snapped via-route must actually REACH the destination — a truncated one ending at an
            // intermediate via (short ETA, wrong last step) is the "10 min away" nav bug — AND be time-
            // competitive with OSRM's free-flow best.
            val snapReaches = trafficRoute != null
            // One calibration for the whole response (issue #227): OSRM's free-flow model has no
            // signal timing, so on an arterial it runs far under Google's TYPICAL for the same
            // road. Taken from the route that FOLLOWS Google's course: the top OSRM route when it
            // does, else the via-snap, which follows Google's course by construction. Before the
            // 2026-09-12 review the divergent case (Google routing around a jam, exactly when it
            // matters) got no calibration at all, so the plain OSRM route kept its fiction of an
            // ETA and sorted ahead of Google's honest alternates as "Fastest". Alternates share
            // the same optimiztic speed model, so rebasing them all by one factor keeps the
            // picker's ranking fair.
            val freeFlowCal = gTop?.takeIf { it.durationSeconds > 0 && it.polyline.size >= 5 }?.let { g ->
                // Never the hybrid: its times ARE Google's, so it says nothing about the open
                // router's speed model, which is what this factor corrects.
                val basis = open.firstOrNull()?.takeIf { !offGoogle(it, g) }
                    ?: trafficRoute?.takeIf { it.source != RouteSource.GOOGLE_HYBRID && !offGoogle(it, g) }
                basis?.takeIf { it.durationSeconds > 0 }?.let { b ->
                    val dScale = if (g.distanceMeters > 0) b.distanceMeters / g.distanceMeters else 1.0
                    ((g.durationSeconds * dScale) / b.durationSeconds).coerceIn(0.5, 3.0)
                }
            }
            // With avoid on, the snap is the point (Google's avoiding course is slower than the
            // open router's unrestricted one by construction), so the ETA margin test is skipped.
            // The margin compares Google's live ETA against OSRM's CALIBRATED free-flow: the raw
            // free-flow is the very number the calibration exists to correct, and judged against
            // it a jam-avoiding snap lost to the fiction every time.
            // The hybrid is Google's own line, the route Google would drive: it leads without the
            // margin test, which exists to keep a wonky SNAPPED path from winning.
            val snapWorthIt = trafficRoute != null && snapReaches && open.isNotEmpty() && googleEtaS != null &&
                (avoidWanted || hybrid != null || googleEtaS <= open.first().durationSeconds * (freeFlowCal ?: 1.0) * SNAP_ETA_MARGIN)
            // Avoid on, Google answered, but the open router could not be led along its course:
            // Google's own (abbreviated) steps beat a plain route that ignores the avoid.
            // Only when the open route actually left Google's avoiding course; when it already
            // follows it (no toll or motorway on the way anyway), the open route with its full
            // named turns IS the avoiding route (review 2026-09-06: this used to throw it away).
            val avoidFallbackToGoogle = avoidWanted && gTop != null && !snapWorthIt && topDivergent
            diag.record(
                "directions",
                "$mode → OSRM ${open.size} routes / ${open.firstOrNull()?.maneuvers?.size ?: 0} steps; " +
                    "google ${google.size} (typ=${gTop?.durationSeconds?.toInt()}s traf=${gTop?.durationInTrafficSeconds?.toInt()}s spans=${gTop?.trafficSpans?.size} " +
                    "ratio=${gTop?.durationInTrafficSeconds?.let { t -> gTop?.durationSeconds?.takeIf { it > 0 }?.let { String.format(java.util.Locale.US, "%.2f", t / it) } }}); " +
                    "rerouted=${trafficRoute != null} hybrid=${hybrid != null} stretches=${hybridStretches.size} (matched ${stretchSource[0]} tiles ${stretchSource[1]} bare ${stretchSource[2]}) snapKept=$snapWorthIt snapReaches=$snapReaches " +
                    "(gEta=${googleEtaS?.toInt()}s osrmFF=${open.firstOrNull()?.durationSeconds?.toInt()}s " +
                    "sameCourse=${open.firstOrNull()?.let { t -> gTop?.takeIf { it.polyline.size >= 5 }?.let { !offGoogle(t, it) } }} " +
                    "cal=${freeFlowCal?.let { String.format(java.util.Locale.US, "%.2f", it) }}); " +
                    "onDevice=${onDevice.size}$avoidTag",
                "",
            )
            if (open.isEmpty()) {
                // OSRM unreachable → the on-device offline route, or Google's own. Google's top route
                // has its turns named from the tiles (googleAlone), the rest go out abbreviated; both
                // are TAGGED (short of names, abbreviated) so an adopted one is silently upgraded to
                // full steps by the nav recheck once the open router recovers.
                if (onDevice.isNotEmpty()) onDevice else google.mapIndexed { i, r ->
                    if (i == 0 && mode == TravelMode.DRIVE) googleAlone(r, if (urgent) LINE_NAME_WAIT_URGENT_MS else LINE_NAME_WAIT_MS, reroute = urgent || departBearingDeg != null)
                    else r.copy(abbreviatedSteps = true, source = RouteSource.GOOGLE_ABBREVIATED)
                }
            } else {
                if (avoidFallbackToGoogle) return@coroutineScope google.map { it.copy(abbreviatedSteps = true, source = RouteSource.GOOGLE_ABBREVIATED) }
                // With avoid on, the open router's unrestricted routes are not offered as alternates.
                // With the hybrid leading, which of the open router's routes are still offered:
                // none of them when Google went a genuinely different way (their times are the
                // open router's uncalibrated free-flow, which would sort ahead of honest ones), and
                // not its top route otherwise (that is the way Google chose not to go, a closure
                // as far as anyone can tell, and on time it would tie and lead again).
                val openOffered = when {
                    avoidWanted -> emptyList()
                    hybrid != null -> if (topDivergent) emptyList() else open.drop(1)
                    else -> open
                }
                // A REROUTE'S ANSWER ON THE OPEN ROUTER'S LINE IN PLACE OF GOOGLE'S STANDS IN FOR IT
                // (Route.standIn): Google was not back in time, or its best route goes another way
                // that was not named within the reroute's wait, or the open route loops off its
                // road and back (RouteGeometry.loopsBack). The re-check's Google line replaces it
                // at once (RouteHeal.standIn), not only for a ten percent saving: the reroute would
                // have led with that line had it been ready.
                fun standInFor(r: Route): Route =
                    if (bounded && mode == TravelMode.DRIVE && !avoidWanted && !snapWorthIt &&
                        app.vela.core.nav.RouteHeal.reroutesStandIn(r, googleBack = googleAll.isNotEmpty(), googleElsewhere = gTop != null && hybridStretches.isNotEmpty())
                    ) r.copy(standIn = true) else r
                // One factor for every open route when Google's were all set aside, the lead's: each
                // route's own put them all at Google's average speed, so the shortest read as the
                // fastest and a short way round led over the road ahead.
                val asideCal = setAside?.let { speedCal(open.first(), it) }
                val primary = if (snapWorthIt) (listOf(applyTraffic(trafficRoute!!, gRef, if (hybrid != null) 1.0 else freeFlowCal)) + openOffered.map { applyTraffic(it, gTop, freeFlowCal) })
                    // Avoid on and the open router's top route already follows Google's avoiding
                    // course: that one route IS the avoiding route, but the open router's OTHER
                    // routes were computed with no avoid at all (it cannot exclude), so they are
                    // not offered, the same rule as the snapped branch. Before this they were, and
                    // with Google having honored the avoid, without the "may still use" note.
                    else (if (avoidWanted && gTop != null) open.take(1) else open).map {
                        standInFor(if (setAside != null) applyTraffic(it, setAside, freeFlowCal = if (keepsLead) asideCal else speedCal(it, setAside)) else applyTraffic(it, gTop, freeFlowCal))
                    }
                // ALTERNATES to choose from = Google's OWN alternate routes (the real, traffic-aware ones you
                // miss). Kept PROVISIONAL: their polyline + live ETA are shown now, but turn-by-turn is named
                // only when you PICK one to drive ([nameRoute]) — so the picker loads fast and we never snap a
                // route you don't take. Google's routes already carry duration_in_traffic + congestion spans.
                val googleAlts = google.drop(1).filter { it.polyline.size >= 5 }.map { it.copy(provisional = true, source = RouteSource.GOOGLE_PROVISIONAL) }
                // Picked, each is built on its own line against this answer's open routes (pickedOnLine).
                if (mode == TravelMode.DRIVE && googleAlts.isNotEmpty()) synchronized(altBases) {
                    val base = AltBase(open, openEdgesD, openLine)
                    googleAlts.forEach { altBases[lineKey(it.polyline)] = base }
                }
                // Rank by live in-traffic ETA so the FASTEST-right-now route leads (Google-style), sorting by
                // the EXACT value the picker shows (`durationInTrafficSeconds ?: durationSeconds`, RouteOption)
                // so the top/selected route is always the one the picker tags "Fastest" — otherwise the sort
                // and the displayed times disagree and the fastest-shown route isn't at the top (the bug).
                // The traffic axis is already fair without a fudge factor: PRIMARY routes are run through
                // applyTraffic above (their durationInTrafficSeconds = free-flow × the top Google route's
                // in-traffic ratio), and Google's own alternates carry their real per-route duration_in_traffic
                // — so a route only falls back to raw durationSeconds when there's genuinely no traffic signal
                // for it, and then showing/sorting that free-flow time is the honest, self-consistent fallback.
                // A reroute's answer keeps the lead forwardPick chose over a faster route that turns
                // the car round more (RouteGeometry.leadFirst).
                // Dedupe by path (keeps the fastest of look-alikes) + cap so the picker stays short.
                val sorted = (listOf(primary.first()) + googleAlts + primary.drop(1))
                    .sortedWith(
                        compareBy(
                            { it.durationInTrafficSeconds ?: it.durationSeconds },
                            { it.provisional }, // stable tie-break: a fully-named route leads over a provisional look-alike
                        ),
                    )
                dedupeRoutes(if (keepsLead) RouteGeometry.leadFirst(sorted, primary.first(), turnRank) else sorted).take(MAX_ROUTES)
            }
        }
        laps.lap("choice")
        // The open router's turn names, checked against the road pieces under its line: a turn
        // whose street is not the one the line is on right after it is renamed or goes out bare
        // (ValhallaRouter.recheck). Only the route on that very line; the hybrid's carried-over
        // steps were checked before the stitch. No answer in time = the names stand.
        val planned = openEdgesD?.let { d ->
            val t0 = System.currentTimeMillis()
            val edges = kotlinx.coroutines.withTimeoutOrNull(if (urgent) OPEN_NAMES_WAIT_URGENT_MS else OPEN_NAMES_WAIT_MS) { d.await() }
                ?: return@let null
            // The open router drove through a farm track: its route goes, and the other
            // service's car route takes its place (ValhallaRouter.driveRoute). Only when that
            // route answers in time and is no great detour; otherwise the open route stands.
            val trackM = app.vela.core.data.ValhallaRouter.throughTrackM(edges)
            val onOpenLine = fetched.firstOrNull { it.polyline === openLine }
            val offTrack = if (trackM >= THROUGH_TRACK_MIN_M && onOpenLine != null) withContext(Dispatchers.IO) {
                app.vela.core.data.ValhallaRouter.driveRoute(
                    http, listOf(origin, openEnd), avoidTolls, avoidHighways, avoidFerries, timeoutMs = if (urgent) OFF_TRACK_WAIT_URGENT_MS else OFF_TRACK_WAIT_MS,
                    headingDeg = departBearingDeg,
                )
            }?.takeIf { it.distanceMeters <= onOpenLine.distanceMeters * OFF_TRACK_MAX_RATIO + OFF_TRACK_MAX_EXTRA_M } else null
            if (trackM >= THROUGH_TRACK_MIN_M) runCatching {
                android.util.Log.i("VelaDirections", "open route drives ${trackM.toInt()} m of track: " +
                    (if (offTrack != null) "replaced, ${offTrack.distanceMeters.toInt()} m for ${onOpenLine?.distanceMeters?.toInt()} m" else if (onOpenLine == null) "not offered" else "kept, no other route in time"))
            }
            // A stand-in's replacement stands in too: it is still not Google's line.
            if (offTrack != null) return@let dedupeRoutes(fetched.map { r -> if (r === onOpenLine) offTrack.copy(durationInTrafficSeconds = null, standIn = r.standIn) else r })
            val tally = IntArray(4)
            fetched.map { r ->
                if (r.polyline === openLine)
                    app.vela.core.data.ValhallaRouter.recheck(r, edges, keepUnplaced = true, tally = tally)
                        .let { it.copy(made = "openNames=kept${tally[0]}renamed${tally[1]}bare${tally[2]}unplaced${tally[3]}") } else r
            }.also {
                runCatching { android.util.Log.i("VelaDirections", "open names: kept ${tally[0]} renamed ${tally[1]} bare ${tally[2]} unplaced ${tally[3]}, waited ${System.currentTimeMillis() - t0} ms more") }
            }
        } ?: fetched
        laps.lap("names")
        if ((avoidTolls || avoidHighways || avoidFerries) && mode == TravelMode.DRIVE && !avoidHonored) {
            planned.map { it.copy(avoidNotHonored = true) }
        } else planned
    }

    /**
     * [g], Google's route, built by [build] with the turn bans found earlier in the session applied
     * first ([TurnBans.check] with no open route: no request is made) and the dear ones marked on
     * what [build] gives. For a route made with no open route to check Google's turns against: the
     * open router gave nothing, or [nameRoute] named Google's line from the tiles.
     */
    private suspend fun withKnownBans(g: Route, reroute: Boolean, build: suspend (Route) -> Route?): Route? {
        val checked = if (g.polyline.size >= 5) try {
            app.vela.core.data.naming.TurnBans.check(http, g, null, app.vela.core.data.naming.TurnBans.PROBE_TIMEOUT_URGENT_MS, reroute)
        } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (t: Throwable) { null } else null
        checked?.second?.let { o -> if (o.candidates > 0) runCatching { android.util.Log.i("VelaDirections", "turn bans (no open route): ${o.known} known, ${o.spliced} replaced, ${o.kept.size} marked") } }
        val built = build(checked?.first ?: g) ?: return null
        return checked?.second?.kept?.let { app.vela.core.data.naming.TurnBans.mark(built, it) } ?: built
    }

    /** Google's [g] as driven with no open route: its turns named from the map tiles (LineNamer,
     *  `GOOGLE_LINE_NAMED`), marked short of names so the drive's re-check takes the full route
     *  once the open router answers, else its own abbreviated steps. Known bans first. */
    private suspend fun googleAlone(g: Route, waitMs: Long, reroute: Boolean): Route =
        withKnownBans(g, reroute) { gb ->
            (if (DirectionsDials.lineNamedFallback() && gb.polyline.size >= 5 && waitMs > 0) kotlinx.coroutines.withTimeoutOrNull(waitMs) {
                app.vela.core.data.naming.RoadNameTiles.linesAlong(gb.polyline)
                    ?.let { app.vela.core.data.naming.LineNamer.name(gb, it, TravelMode.DRIVE) }
            }?.copy(namesShort = true) else null)
                ?: gb.copy(abbreviatedSteps = true, source = RouteSource.GOOGLE_ABBREVIATED)
        } ?: g.copy(abbreviatedSteps = true, source = RouteSource.GOOGLE_ABBREVIATED)

    /** A route on Google's line ([HybridRoute]) and how it was made, for the logs. */
    private class HybridBuild(
        val route: Route?,
        val stretches: List<app.vela.core.data.naming.HybridRoute.Stretch>,
        val matched: Int, val tiled: Int, val bare: Int,
    )

    /**
     * Google's line [g] with the open router's steps from [open] where the two share the road, and
     * each stretch where they part named by the best source that answers (HybridRoute,
     * StretchNamer). The single-destination route is built here, and so is each leg of a trip
     * with stops ([StopLegs]). [openChecked] gives [open] with its names checked against the road
     * pieces under it, or null when that answer is not in. [whole]: put the open router's steps
     * on Google's line even where the line never leaves the open route (a leg of a trip with
     * stops, whose legs are all on Google's line). [bans] is what the turn-ban check did to [g].
     * The route is null when nothing needed building or a stretch could not be placed.
     */
    private suspend fun hybridOn(
        g: Route, open: Route, mode: TravelMode, urgent: Boolean,
        openChecked: (suspend () -> Route?)?, whole: Boolean = false,
        bans: app.vela.core.data.naming.TurnBans.Outcome? = null, statedM: Double? = g.distanceMeters, logAs: String = "google line",
    ): HybridBuild {
        // Google's own exits and turns go in too: one the open route has no step for gets a
        // stretch, so it is named and said.
        val hybridStretches = if (mode == TravelMode.DRIVE && g.polyline.size >= 5)
            app.vela.core.data.naming.HybridRoute.stretchesFor(g.polyline, open, g.exitSigns, g.stepNames) else emptyList()
        // Which stretch ends the trip is read off the line's own length: stretches are meters
        // along the line, and Google's stated distance is not.
        val gLineM = if (hybridStretches.isEmpty()) 0.0 else app.vela.core.data.naming.HybridRoute.lengthOf(g.polyline)
        val tHybrid = System.currentTimeMillis()
        // Each stretch where Google leaves the open route gets its steps from the best source
        // that answers, in this order (how many took each is logged):
        //  1. a MAP MATCH of the stretch (ValhallaRouter.match): the road network's own steps
        //     for the roads the line is on, so a name is never a guess. Checked against the
        //     line before it is trusted.
        //  2. the map tiles, strictly (LineNamer): a name only where the map is sure. A study
        //     of 90 routes put this at 1.4% wrong names, which is why it is second.
        //  3. the line's bends alone: bare "Turn right".
        // It is always Google's line. A missing street name costs nothing; a wrong one, or the
        // open router's own route through whatever Google went around, sends the driver wrong
        // (the owner's rule, 2026-10-02).
        val untrusted = java.util.Collections.synchronizedList(ArrayList<app.vela.core.data.naming.HybridRoute.Stretch>()) // where a kept match is off Google's line
        val stretchNames = IntArray(4) // on matched stretches: turn names kept, renamed, bare; stretches whose edges did not come back
        val stretchSource = IntArray(4) // matched, from tiles, bare, and of the matched: with the open router's lane detail
        // The matched road shape per stretch (OpenStreetMap geometry), for the line to DRAW.
        val matchedShapes = java.util.concurrent.ConcurrentHashMap<app.vela.core.data.naming.HybridRoute.Stretch, List<LatLng>>()
        // Each stretch's steps from the best source in hand when the route has to go out
        // (StretchNamer). The tiles are read beside the matcher, so a slow matcher costs no
        // names; and what a stretch has when the deadline passes is kept, so one slow stretch
        // does not strip the others, and a matched stretch keeps its road shape for the line.
        val matches = java.util.concurrent.ConcurrentHashMap<app.vela.core.data.naming.HybridRoute.Stretch, app.vela.core.data.ValhallaRouter.Match>()
        val nudgedM = java.util.concurrent.atomic.AtomicInteger(0) // meters of the drawn line moved onto the roads' middle
        fun pieceOf(st: app.vela.core.data.naming.HybridRoute.Stretch) = app.vela.core.data.naming.HybridRoute.slice(g.polyline, st.fromM, st.toM)
        val namer = app.vela.core.data.naming.StretchNamer(
            match = { st ->
                val (startSlack, endSlack) = app.vela.core.data.naming.HybridRoute.tripEndSlack(st, gLineM, MATCH_TRIP_END_SLACK_M)
                val m = if (st.toM - st.fromM <= MATCH_MAX_M && !app.vela.core.data.ValhallaRouter.matchOff)
                    app.vela.core.data.ValhallaRouter.matchWithEdges(
                        http, pieceOf(st), timeoutMs = if (urgent) 1_200 else 2_500,
                        startSlackM = startSlack, endSlackM = endSlack,
                        // Only a stretch that starts the trip has its first step said.
                        departSaid = st.fromM <= 0.0,
                    ) else null
                m?.let {
                    matches[st] = it
                    it.off.forEach { o -> untrusted += app.vela.core.data.naming.HybridRoute.Stretch(st.fromM + o.first, st.fromM + o.second) }
                    if (it.off.isEmpty()) matchedShapes[st] = it.route.polyline
                    app.vela.core.data.naming.StretchNamer.Named(
                        it.route.maneuvers, app.vela.core.data.naming.StretchNamer.Source.MATCHED,
                        names = it.names.copyOf(3), noEdges = it.edges == null,
                    )
                }
            },
            // LANES: the matcher gives names, exit numbers and signs but no lane arrows; only
            // the open router has those. The matched path is on the road network exactly, so
            // the open router can be led along it with a point in the middle of each step
            // (never at a turn, which a via swallows), each with the path's heading. Its steps
            // are used only when its path is the matched path (8 m); else the matcher's stand.
            // Those steps carry the open router's names, so they pass the same check against
            // the matched edges; borrowed lanes sit on the matcher's steps, whose names are
            // already checked. Without edges the matcher's stand.
            lanes = { st, plain ->
                val m = matches[st]
                val edges = m?.edges
                if (urgent || m == null || edges == null) null else {
                    val (startSlack, endSlack) = app.vela.core.data.naming.HybridRoute.tripEndSlack(st, gLineM, MATCH_TRIP_END_SLACK_M)
                    laneDetail(m.route, LANE_TRY_MS, trimStartM = startSlack, trimEndM = endSlack)?.let { (ms, replaced) ->
                        val dt = IntArray(4)
                        val steps = if (replaced) app.vela.core.data.ValhallaRouter.recheck(ms, edges, keepUnplaced = false, tally = dt) else ms
                        app.vela.core.data.naming.StretchNamer.Named(
                            steps, app.vela.core.data.naming.StretchNamer.Source.MATCHED, lanes = true,
                            names = if (replaced) intArrayOf(dt[0], dt[1], dt[2] + dt[3]) else plain.names,
                        )
                    }
                }
            },
            tiles = { st, fetch ->
                val piece = pieceOf(st)
                val len = st.toM - st.fromM
                val sub = g.copy(
                    polyline = piece, distanceMeters = len, legs = emptyList(), trafficSpans = emptyList(),
                    durationSeconds = if (g.distanceMeters > 0) g.durationSeconds * len / g.distanceMeters else 0.0,
                )
                val lines = app.vela.core.data.naming.RoadNameTiles.linesAlong(piece, fetchMissing = fetch).orEmpty()
                app.vela.core.data.naming.LineNamer.name(sub, lines, mode, strict = true)?.maneuvers?.let {
                    app.vela.core.data.naming.StretchNamer.Named(
                        it, if (lines.isEmpty()) app.vela.core.data.naming.StretchNamer.Source.BARE else app.vela.core.data.naming.StretchNamer.Source.TILES,
                    )
                }
            },
            // On a link where bytes are precious the tiles wait for the matcher to fail.
            hedgeAfterMs = when {
                app.vela.core.data.LowDataMode.enabled -> TILE_HEDGE_NEVER_MS
                urgent -> TILE_HEDGE_URGENT_MS
                else -> TILE_HEDGE_MS
            },
        )
        suspend fun hybridOf(online: Boolean): Route? = coroutineScope {
            val named = hybridStretches.map { st ->
                async(Dispatchers.IO) { st to (if (online) namer.name(st) else namer.inHand(st))?.steps }
            }.awaitAll()
            if (named.any { it.second == null }) return@coroutineScope null
            // The open router's steps that are carried over get their names checked first, at
            // their own positions (the stitch moves them onto Google's line).
            val openUsed = (if (online) openChecked?.invoke() else null) ?: open
            // THE DRAWN LINE ON THE ROADS' MIDDLE: a stretch with no matched shape would be
            // drawn on Google's own line, which runs in the driving lane and hangs off a
            // street drawn from OpenStreetMap. Its points are moved onto the map's roads
            // where one is within RoadCenter.MAX_OFF_M, from the tiles the naming already
            // read (nothing is requested for this), and left alone past that.
            val unshaped = hybridStretches.filter { matchedShapes[it] == null }
            val roads = unshaped.flatMap { app.vela.core.data.naming.RoadNameTiles.roadsAlong(pieceOf(it), fetchMissing = false, maxTiles = DRAW_ROADS_MAX_TILES).orEmpty() }
            nudgedM.set(0)
            val nudge: ((List<LatLng>) -> List<LatLng>)? = if (roads.isEmpty()) null else { piece ->
                app.vela.core.data.naming.RoadCenter.nudgeCounted(piece, roads).let { (line, movedM) -> nudgedM.addAndGet(movedM); line }
            }
            app.vela.core.data.naming.HybridRoute.stitch(g, openUsed, named.map { it.first to it.second!! }, untrusted.toList())
                ?.let { r -> r.copy(drawPolyline = app.vela.core.data.naming.HybridRoute.drawLine(g.polyline, openUsed.polyline, hybridStretches, matchedShapes, nudge)) }
        }
        // Anything the matching or the stitch throws costs the hybrid, never the route: the
        // paths below it still answer. (A cancellation is the deadline or the caller, and passes.)
        suspend fun hybridOrNull(online: Boolean): Route? = try { hybridOf(online) } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (t: Throwable) {
            runCatching { android.util.Log.w("VelaDirections", "hybrid failed: ${t.javaClass.simpleName}") }
            null
        }
        var namedInTime = false
        val keepFill = (if (hybridStretches.isEmpty() && !whole) null else
            kotlinx.coroutines.withTimeoutOrNull(if (urgent) HYBRID_WAIT_URGENT_MS else HYBRID_WAIT_MS) { hybridOrNull(online = true).also { namedInTime = true } }
                ?: hybridOrNull(online = false))
            // A street the map names in a script other than Latin takes Google's Latin name for a
            // reader who cannot read it (GoogleLatinNames).
            ?.let { app.vela.core.data.naming.GoogleLatinNames.add(it, g) }
            // A keep of Google's that no stretch's naming gave a step (a freeway split the map
            // draws as ramps off a main line that runs straight on) goes in at Google's point.
            // Anything it throws costs the keeps, never the route.
            ?.let { h ->
                if (mode != TravelMode.DRIVE) app.vela.core.data.naming.GoogleKeepFill.Filled(h, 0)
                else try { app.vela.core.data.naming.GoogleKeepFill.fill(h, g) } catch (t: Throwable) {
                    runCatching { android.util.Log.w("VelaDirections", "keep fill failed: ${t.javaClass.simpleName}") }
                    app.vela.core.data.naming.GoogleKeepFill.Filled(h, 0)
                }
            }
        val hybridBuilt = keepFill?.route
        val keepsFilled = keepFill?.added ?: 0
        for (st in hybridStretches) {
            val r = namer.result(st) ?: continue
            when (r.source) {
                app.vela.core.data.naming.StretchNamer.Source.MATCHED -> {
                    stretchSource[0]++
                    if (r.lanes) stretchSource[3]++
                    for (k in 0..2) stretchNames[k] += r.names[k]
                    if (r.noEdges) stretchNames[3]++
                }
                app.vela.core.data.naming.StretchNamer.Source.TILES -> stretchSource[1]++
                app.vela.core.data.naming.StretchNamer.Source.BARE -> stretchSource[2]++
            }
        }
        // Google's own exits and turns that still have no step in the hybrid (a stretch whose
        // naming did not give one, and no keep went in), counted for the trip file.
        val googleUnsaid = hybridBuilt?.let { h ->
            var at = 0.0
            app.vela.core.data.naming.HybridRoute.googleStepsWithout(
                h.maneuvers.map { m -> app.vela.core.data.naming.HybridRoute.StepAt(at, m.type, app.vela.core.nav.ExitLabel.of(m.instruction)).also { at += m.distanceMeters } },
                g.polyline, g.exitSigns, g.stepNames,
            ).size
        } ?: 0
        // Streets in another script that took Google's Latin name (GoogleLatinNames).
        val latinN = hybridBuilt?.roadNamesLatin?.size ?: 0
        // How the steps were made rides on the route into the trip file (Route.made): which
        // source named each stretch, how long it took, and whether the deadline passed first.
        val hybrid = hybridBuilt?.copy(
            made = listOfNotNull(
                "open=${open.source.name.lowercase()}${open.maneuvers.size}",
                "stretches=${hybridStretches.size}",
                "stretchM=${hybridStretches.sumOf { it.toM - it.fromM }.toInt()}",
                "matched=${stretchSource[0]}", "tiled=${stretchSource[1]}", "bare=${stretchSource[2]}", "lanes=${stretchSource[3]}",
                "unchecked=${stretchNames[3]}".takeIf { stretchNames[3] > 0 },
                "gUnsaid=$googleUnsaid".takeIf { googleUnsaid > 0 },
                "keepFill=$keepsFilled".takeIf { keepsFilled > 0 },
                "latin=$latinN".takeIf { latinN > 0 },
                "naming=${System.currentTimeMillis() - tHybrid}ms",
                "nudged=${nudgedM.get()}m".takeIf { nudgedM.get() > 0 },
                "namingLate".takeIf { !namedInTime },
                "urgent".takeIf { urgent },
                bans?.note(),
            ).joinToString(";"),
            // A stretch that went out bare is asked for again during the drive (RouteHeal), and
            // so is a match whose road pieces did not come: its turns carry no names either.
            namesShort = !namedInTime || stretchSource[2] > 0 || stretchNames[3] > 0,
            // A matched stretch on an urgent build asked for no lanes (`lanes` above).
            lanesShort = urgent && stretchSource[0] > 0,
        )?.let { h -> bans?.kept?.let { app.vela.core.data.naming.TurnBans.mark(h, it) } ?: h }
        if (hybridStretches.isNotEmpty() || (whole && hybrid != null)) runCatching {
            android.util.Log.i("VelaDirections", "$logAs: ${hybridStretches.size} stretch(es) off the open route, " +
                "${hybridStretches.sumOf { it.toM - it.fromM }.toInt()} m of ${gLineM.toInt()} m (Google states ${statedM?.toInt()} m), " +
                (if (hybrid != null) "hybrid ${hybrid.maneuvers.size} steps (open ${open.maneuvers.size}); stretches matched ${stretchSource[0]} (${stretchSource[3]} with lane detail), from tiles ${stretchSource[1]}, bare ${stretchSource[2]}; their turn names kept ${stretchNames[0]} renamed ${stretchNames[1]} dropped ${stretchNames[2]}, no edges for ${stretchNames[3]}, off the line in ${untrusted.size} place(s), ${nudgedM.get()} m drawn on the roads' middle, Google's exits and turns with no step $googleUnsaid, Google's keeps put in $keepsFilled, Latin names from Google's steps $latinN" else "NOT placed, older path") +
                " in ${System.currentTimeMillis() - tHybrid} ms")
            // Do the steps describe Google's line? Counts only (StepAudit).
            if (hybrid != null) {
                val audit = app.vela.core.nav.StepAudit.check(hybrid)
                android.util.Log.i("VelaDirections", audit.summary())
                // The whole list with where each step came from, for reading a trip by hand:
                // adb shell setprop log.tag.VelaSteps DEBUG. Distances along the route only.
                if (android.util.Log.isLoggable("VelaSteps", android.util.Log.DEBUG)) {
                    var at = 0.0
                    hybrid.maneuvers.forEach { m ->
                        val from = if (hybridStretches.any { at >= it.fromM && at <= it.toM }) "stretch" else "open"
                        android.util.Log.d("VelaSteps", "${at.toInt()} m [$from] ${m.type} len=${m.distanceMeters.toInt()} lanes=${m.lanes.size} | ${m.instruction}")
                        at += m.distanceMeters
                    }
                    hybridStretches.forEach { android.util.Log.d("VelaSteps", "stretch ${it.fromM.toInt()}..${it.toM.toInt()} m") }
                    hybrid.roadNamesLatin.forEach { (local, latin) -> android.util.Log.d("VelaSteps", "latin: $local -> $latin") }
                    audit.findings.forEach { android.util.Log.d("VelaSteps", "audit ${it.atM.toInt()} m: ${it.what}") }
                }
            }
        }
        return HybridBuild(hybrid, hybridStretches, stretchSource[0], stretchSource[1], stretchSource[2])
    }

    /**
     * A trip with stops on Google's line ([app.vela.core.data.naming.StopLegs]): [g], Google's
     * route through [stops], and [via], the open router's through the same stops, are cut at each
     * stop; each leg is built as a single-destination route is ([hybridOn], with the turn-ban
     * check first), all legs at once; and the legs are joined with one RouteLeg each. Null when a
     * stop cannot be found on either line or a leg cannot be built: the open router's route
     * through the stops stands.
     */
    private suspend fun stopsOnGoogleLine(
        g: Route, via: Route, stops: List<LatLng>, mode: TravelMode, urgent: Boolean, departBearingDeg: Double?,
        viaEdgesD: kotlinx.coroutines.Deferred<List<app.vela.core.data.ValhallaRouter.Edge>?>?,
    ): Route? = coroutineScope {
        val t0 = System.currentTimeMillis()
        val legsOf = app.vela.core.data.naming.StopLegs
        fun no(why: String): Route? {
            runCatching { android.util.Log.i("VelaDirections", "stops on google line: no, $why") }
            return null
        }
        val gCuts = legsOf.cuts(g.polyline, stops, g.legTimes.map { it.distanceMeters }) ?: return@coroutineScope no("a stop is not on google's line")
        val oCuts = legsOf.cuts(via.polyline, stops) ?: return@coroutineScope no("a stop is not on the open route")
        val gLegs = legsOf.googleLegs(g, gCuts)
        val oLegs = legsOf.openLegs(via, oCuts, gLegs) ?: return@coroutineScope no("the open route's steps do not fit its line")
        // The open router's names, checked once against the road pieces under its whole line and
        // cut the same way: the request has been running since the open router answered.
        val checked = viaEdgesD?.let { d ->
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async {
                val tally = IntArray(4)
                kotlinx.coroutines.withTimeoutOrNull(if (urgent) OPEN_NAMES_WAIT_URGENT_MS else OPEN_NAMES_WAIT_MS) { d.await() }
                    ?.let { app.vela.core.data.ValhallaRouter.recheck(via, it, keepUnplaced = true, tally = tally) }
                    ?.also { runCatching { android.util.Log.i("VelaDirections", "open names (stops): kept ${tally[0]} renamed ${tally[1]} bare ${tally[2]} unplaced ${tally[3]}") } }
                    ?.let { legsOf.openLegs(it, oCuts, gLegs) }
            }
        }
        val built = gLegs.indices.map { j ->
            async {
                val bans = if (gLegs[j].polyline.size >= 5) try {
                    app.vela.core.data.naming.TurnBans.check(
                        http, gLegs[j], oLegs[j],
                        if (urgent) app.vela.core.data.naming.TurnBans.PROBE_TIMEOUT_URGENT_MS else app.vela.core.data.naming.TurnBans.PROBE_TIMEOUT_MS,
                        reroute = urgent || departBearingDeg != null,
                    )
                } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (t: Throwable) { null } else null
                val gl = bans?.first ?: gLegs[j]
                hybridOn(
                    gl, oLegs[j], mode, urgent, openChecked = { checked?.await()?.getOrNull(j) }, whole = true,
                    bans = bans?.second, statedM = gl.distanceMeters, logAs = "google line, leg ${j + 1} of ${gLegs.size}",
                )
            }
        }.awaitAll()
        if (built.any { it.route == null }) return@coroutineScope no("leg ${built.indexOfFirst { it.route == null } + 1} of ${built.size} could not be built")
        val routes = built.map { it.route!! }
        // How the steps were made, summed over the legs (Route.made: counts and milliseconds only).
        val made = listOfNotNull(
            "stopLegs=${built.size}",
            "open=${via.source.name.lowercase()}${via.maneuvers.size}",
            "stretches=${built.sumOf { it.stretches.size }}",
            "stretchM=${built.sumOf { b -> b.stretches.sumOf { it.toM - it.fromM } }.toInt()}",
            "matched=${built.sumOf { it.matched }}", "tiled=${built.sumOf { it.tiled }}", "bare=${built.sumOf { it.bare }}",
            "naming=${System.currentTimeMillis() - t0}ms",
            "namingLate".takeIf { routes.any { "namingLate" in it.made } },
            "urgent".takeIf { urgent },
        ).joinToString(";")
        val joined = legsOf.join(g, routes, made) ?: return@coroutineScope no("the legs could not be joined")
        runCatching {
            android.util.Log.i("VelaDirections", "stops on google line: ${built.size} legs, ${joined.maneuvers.size} steps (open ${via.maneuvers.size}), " +
                "stretches ${built.joinToString("/") { it.stretches.size.toString() }} in ${System.currentTimeMillis() - t0} ms")
            android.util.Log.i("VelaDirections", app.vela.core.nav.StepAudit.check(joined).summary())
        }
        joined
    }

    /**
     * The other open service's car route through [points] when [open], the open router's own
     * line, drives through a farm track; null when it does not, or when nothing better answers
     * in time. Two requests at most, both bounded. A line past the matcher's 200 km is not
     * checked: the edge request fails and the open route stands.
     */
    private fun offTrackRoute(
        open: Route, points: List<LatLng>, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, urgent: Boolean,
        headingDeg: Double? = null,
    ): Route? {
        if (open.source != RouteSource.OSRM) return null
        val edges = runCatching { ValhallaRouter.edges(http, open.polyline, timeoutMs = if (urgent) 1_000 else 2_500) }.getOrNull() ?: return null
        val trackM = ValhallaRouter.throughTrackM(edges)
        if (trackM < THROUGH_TRACK_MIN_M) return null
        val other = ValhallaRouter.driveRoute(
            http, points, avoidTolls, avoidHighways, avoidFerries, timeoutMs = if (urgent) OFF_TRACK_WAIT_URGENT_MS else OFF_TRACK_WAIT_MS,
            headingDeg = headingDeg,
        )?.takeIf { it.distanceMeters <= open.distanceMeters * OFF_TRACK_MAX_RATIO + OFF_TRACK_MAX_EXTRA_M }
        runCatching {
            android.util.Log.i("VelaDirections", "open route through ${points.size - 2} stop(s) drives ${trackM.toInt()} m of track: " +
                if (other != null) "replaced, ${other.distanceMeters.toInt()} m for ${open.distanceMeters.toInt()} m" else "kept, no other route in time")
        }
        return other
    }

    /**
     * Safety-weighted bike routes (issue #401). The on-device bicycle profile prefers signed cycle
     * routes and lanes and needs no network, so where a downloaded region covers the trip it is the
     * router, consistently, for planning and for every reroute; it is BOUNDED like the avoid branch
     * (the obf engine can spend seconds on a long route and the chooser must not hang), and past
     * the deadline the online router answers. Online that is FOSSGIS Valhalla with low `use_roads`
     * ([ValhallaRouter]); alternates only for a plain trip. No Google traffic overlay: bikes do not
     * sit in car traffic and Google's bike ETA models a different route. Null when nothing answered.
     */
    /**
     * Walking (issue #478): the open router's foot routes, plus Google's walk only when it is at least
     * [WALK_GOOGLE_SHORTER] shorter (OSM missing a crossing or a path), and then with its own line
     * kept and its steps named from the map tiles ([LineNamer]), never snapped. Null = the open
     * router gave nothing and Google's walk could not be named, so the general chain below runs.
     */
    private suspend fun walkRoutes(
        origin: LatLng, destination: LatLng, tries: Int, osrmTryMs: Long?, osrmBudget: RouteBudget,
        onOsrmFail: (String) -> Unit, urgent: Boolean,
    ): List<Route>? = coroutineScope {
        val openD = async {
            RouteGeometry.route(http, origin, destination, TravelMode.WALK, tries = tries, callTimeoutMs = osrmTryMs, budget = osrmBudget, onFailure = onOsrmFail)
        }
        val googleD = async {
            if (urgent || !app.vela.core.data.RoutingPrefs.googleTraffic) emptyList()
            else kotlinx.coroutines.withTimeoutOrNull(WALK_GOOGLE_WAIT_MS) {
                runCatching { googleDirections(origin, destination, TravelMode.WALK, walkCompare = true) }.getOrNull().orEmpty()
            }.orEmpty()
        }
        val open = openD.await()
        val gTop = googleD.await().firstOrNull()
        val openTop = open.firstOrNull()
        val shorter = gTop != null && gTop.polyline.size >= 2 &&
            (openTop == null || gTop.distanceMeters <= openTop.distanceMeters * (1.0 - WALK_GOOGLE_SHORTER))
        val t0 = System.currentTimeMillis()
        var tilesMs = 0L
        var tileLines = 0
        val named = if (shorter) {
            kotlinx.coroutines.withTimeoutOrNull(WALK_NAME_WAIT_MS) {
                val lines = app.vela.core.data.naming.RoadNameTiles.linesAlong(gTop!!.polyline)
                tilesMs = System.currentTimeMillis() - t0
                tileLines = lines?.size ?: -1
                lines?.let { app.vela.core.data.naming.LineNamer.name(gTop, it, TravelMode.WALK) }
            }
        } else null
        // The open walk named from the tiles, and each crossing between two sidewalks one movement.
        val tidied = openTop?.let { tidyWalk(it, urgent) }
        val openOut = if (tidied != null && tidied !== openTop) listOf(tidied) + open.drop(1) else open
        val line = "walk: open ${openTop?.distanceMeters?.toInt()} m, google ${gTop?.distanceMeters?.toInt()} m" +
            (if (shorter) (if (named != null) ", google named (${named.maneuvers.size} steps)" else ", google shorter but not named") else "") +
            (if (shorter) " tiles ${tilesMs} ms ($tileLines lines), named share ${"%.2f".format(app.vela.core.data.naming.LineNamer.lastNamedShare)}, total ${System.currentTimeMillis() - t0} ms" else "") +
            (if (tidied != null && tidied !== openTop) ", open steps ${openTop?.maneuvers?.size} to ${tidied.maneuvers.size}" + (if ("walkNamed" in tidied.made) " named" else "") else "")
        diag.record("directions", line)
        android.util.Log.d("VelaWalk", line)
        // The drive's record too: lengths and counts only, no position.
        app.vela.core.diag.TripLines.add("K", line)
        when {
            named != null -> listOf(named) + openOut
            openOut.isNotEmpty() -> openOut
            else -> null
        }
    }

    /** The open walk [r] named from the map tiles and its sidewalk crossings folded
     *  ([app.vela.core.data.WalkSteps.tidy]), as the switches allow (`walkOpenNamed`, `walkJogs`).
     *  The tiles get [app.vela.core.nav.WalkDials.openNameMs]; past it the walk keeps the router's
     *  names. The fetch runs on an unstructured scope so the deadline can leave it. */
    private suspend fun tidyWalk(r: Route, urgent: Boolean): Route {
        val lines = if (app.vela.core.nav.WalkDials.openNamed() && app.vela.core.data.WalkSteps.nameable(r)) {
            val d = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async {
                runCatching { app.vela.core.data.naming.RoadNameTiles.linesAlong(r.polyline) }.getOrNull()
            }
            kotlinx.coroutines.withTimeoutOrNull(app.vela.core.nav.WalkDials.openNameMs(urgent)) { d.await() }
        } else null
        val jogM = if (app.vela.core.nav.WalkDials.jogs()) app.vela.core.nav.WalkDials.jogM() else null
        return app.vela.core.data.WalkSteps.tidy(r, lines, jogM)
    }

    private suspend fun bikeSafeRoutes(
        origin: LatLng,
        destination: LatLng,
        waypoints: List<LatLng>,
        avoidTolls: Boolean,
        avoidHighways: Boolean,
        avoidFerries: Boolean,
        urgent: Boolean,
    ): List<Route>? {
        val mode = TravelMode.BICYCLE
        val points = listOf(origin) + waypoints + destination
        if (routeEngine.isReady(mode)) {
            val budget = if (urgent) BIKE_ONDEVICE_URGENT_MS else BIKE_ONDEVICE_TIMEOUT_MS
            val onDeviceD = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                runCatching {
                    if (waypoints.isEmpty()) routeEngine.route(origin, destination, mode, avoidTolls, avoidHighways, avoidFerries, maxMs = budget).map { it.copy(offline = true) }
                    else listOfNotNull(chainOnDevice(points, mode, avoidTolls, avoidHighways, avoidFerries, maxMs = budget))
                }.getOrDefault(emptyList())
            }
            val onDevice = kotlinx.coroutines.withTimeoutOrNull(budget) { onDeviceD.await() } ?: emptyList()
            if (onDevice.isNotEmpty()) {
                diag.record("directions", "BICYCLE safe → on-device ${onDevice.size} routes / ${onDevice.first().maneuvers.size} steps", "")
                return onDevice
            }
        }
        val online = ValhallaRouter.route(http, points, alternates = waypoints.isEmpty(), tries = if (urgent) 1 else app.vela.core.data.OpenServiceDials.valhallaTries())
        if (online.isNotEmpty()) {
            diag.record("directions", "BICYCLE safe → valhalla ${online.size} routes / ${online.first().maneuvers.size} steps", "")
            return online
        }
        diag.record("directions", "BICYCLE safe → nothing answered, falling to the fastest chain", "")
        return null
    }

    /** True when [RouteGeometry.spurAt] finds a spur on [route] AND one of the route's own
     *  maneuvers within [SPUR_TURN_NEAR_M] of it is a turn or U-turn. */
    /**
     * The open router's own steps (lane arrows, exits, renames) for a path the map matcher
     * returned, or null when the open router cannot be shown to drive that same path. Vias sit
     * mid-step on the matched line, at most [LANE_VIAS_MAX], each with the line's heading.
     */
    private fun laneDetail(matched: Route, tryMs: Long?, trimStartM: Double = 0.0, trimEndM: Double = 0.0): Pair<List<app.vela.core.model.Maneuver>, Boolean>? {
        val whole = matched.polyline
        if (whole.size < 2) return null
        val wholeCum = app.vela.core.nav.RouteProjection.cumulative(whole)
        val total = wholeCum.last()
        val from = trimStartM.coerceAtMost(total / 3); val to = total - trimEndM.coerceAtMost(total / 3)
        val trimmed = from > 0.0 || to < total
        // At a trip's ends the matched path runs through a parking lot the open router will not
        // drive, and one refused point used to cost the whole stretch its lanes: the open router
        // is asked only for the part past the lot.
        val line = if (trimmed) app.vela.core.data.naming.HybridRoute.slice(whole, from, to) else whole
        if (line.size < 2) return null
        val cum = app.vela.core.nav.RouteProjection.cumulative(line)
        var at = 0.0
        val mids = ArrayList<Double>()
        for (m in matched.maneuvers) {
            val mid = at + m.distanceMeters / 2
            if (m.distanceMeters >= LANE_VIA_MIN_STEP_M && mid > from + 20.0 && mid < to - 20.0) mids += mid - from
            at += m.distanceMeters
        }
        val picked = if (mids.size <= LANE_VIAS_MAX) mids else (0 until LANE_VIAS_MAX).map { mids[it * (mids.size - 1) / (LANE_VIAS_MAX - 1)] }
        val vias = picked.map { app.vela.core.nav.RouteProjection.pointAt(line, cum, it) }
        val pts = listOf(line.first()) + vias + line.last()
        val bearings = listOf(RouteGeometry.headingOnLine(line, line.first())) + vias.map { RouteGeometry.headingOnLine(line, it) } + listOf<Double?>(null)
        val r = RouteGeometry.routeVia(
            http, pts, TravelMode.DRIVE, strictVias = true, tries = 1, callTimeoutMs = tryMs ?: 3_000, waypointBearings = bearings,
        ).firstOrNull() ?: return null
        if (!trimmed && ValhallaRouter.followsLine(r.polyline, line, LANE_SAME_PATH_M)) return r.maneuvers to true
        // Not the same path end to end (or only part of it was asked for): take the open router's
        // LANES step by step, wherever it makes the same turn at the same junction and its path
        // through that junction is the matched path.
        val grid = RouteGeometry.SegmentGrid(whole, wholeCum)
        val rCum = app.vela.core.nav.RouteProjection.cumulative(r.polyline)
        fun side(t: app.vela.core.model.ManeuverType) = when { t.name.endsWith("LEFT") -> -1; t.name.endsWith("RIGHT") -> 1; else -> 0 }
        var rAt = 0.0
        val laned = r.maneuvers.mapNotNull { o ->
            val here = rAt; rAt += o.distanceMeters
            if (o.lanes.isEmpty()) return@mapNotNull null
            val through = listOf(-60.0, -30.0, 30.0, 60.0).all { d ->
                val x = here + d
                x < 0.0 || x > rCum.last() || grid.along(app.vela.core.nav.RouteProjection.pointAt(r.polyline, rCum, x), LANE_BORROW_PATH_M) != null
            }
            if (through) o else null
        }
        if (laned.isEmpty()) return null
        var any = false
        val out = matched.maneuvers.map { m ->
            val o = laned.filter { it.location.distanceTo(m.location) <= LANE_BORROW_AT_M && side(it.type) == side(m.type) }
                .minByOrNull { it.location.distanceTo(m.location) } ?: return@map m
            any = true
            m.copy(lanes = o.lanes, laneHint = o.laneHint ?: m.laneHint)
        }
        return if (any) out to false else null
    }

    private fun spurWithTurn(route: Route, course: List<LatLng>): Boolean {
        val at = RouteGeometry.spurAt(route.polyline, course) ?: return false
        val cum = app.vela.core.nav.RouteProjection.cumulative(route.polyline)
        val idx = cum.indexOfFirst { it >= at }.let { if (it < 0) route.polyline.lastIndex else it }
        val here = route.polyline[idx]
        return route.maneuvers.any { m ->
            (m.type == app.vela.core.model.ManeuverType.UTURN || m.type.name.startsWith("TURN")) &&
                m.location.distanceTo(here) <= SPUR_TURN_NEAR_M
        }
    }

    /** Drop routes that follow ~the same path as an earlier one (keeps the picker to genuinely distinct
     *  choices). Order is preserved, so the primary stays first. */
    private fun dedupeRoutes(routes: List<Route>): List<Route> {
        val kept = mutableListOf<Route>()
        for (r in routes) if (kept.none { routesSimilar(it, r) }) kept += r
        return kept
    }

    /** Two routes are "the same" if a handful of points sampled along one all sit within ~150 m of the
     *  other's line — i.e. they trace essentially the same roads. */
    private fun routesSimilar(a: Route, b: Route): Boolean {
        if (a.polyline.size < 2 || b.polyline.size < 2) return false
        return (1..4).all { k ->
            val p = b.polyline[(b.polyline.size * k / 5).coerceIn(0, b.polyline.size - 1)]
            // Farther off by latitude alone needs no distance.
            a.polyline.any { kotlin.math.abs(it.lat - p.lat) < SAME_WAY_LAT_DEG && p.distanceTo(it) < 150.0 }
        }
    }

    /** Overlay Google's live-traffic ETA + congestion onto an open-router [route] (best-effort):
     *  scale the route's free-flow duration by Google's in-traffic/typical ratio, and map its
     *  congestion spans onto the open geometry by fraction. No Google traffic → keep free-flow. */
    private fun applyTraffic(route: Route, g: Route?, freeFlowCal: Double? = null, withSpans: Boolean = true): Route {
        val typical = g?.durationSeconds?.takeIf { it > 0 } ?: return route
        val inTraffic = g.durationInTrafficSeconds ?: return route
        val factor = (inTraffic / typical).coerceIn(0.5, 4.0)
        val scale = if (g.distanceMeters > 0) route.distanceMeters / g.distanceMeters else 1.0
        // FREE-FLOW CALIBRATION (issue #227): OSRM's speed model has no signal timing, so on
        // signalized arterials its free-flow time can run far below Google's TYPICAL for the very
        // same road (a reporter's diag: OSRM 16 min where Google's typical was 30 with a traffic
        // ratio of ~0.97 — the shown ETA was the ratio applied to the wrong baseline). When this
        // route follows Google's course, rebase it onto Google's typical: step/leg/route durations
        // scale up to the typical time (so nav's remaining-time sums agree), the live ETA becomes
        // Google's actual in-traffic figure, and trafficRatio stays traffic-vs-typical (colors
        // don't turn red just because OSRM was optimiztic). A divergent route (a genuinely
        // different path) can inherit the caller's calibration (the bias is the road network's,
        // not one route's); with none it keeps the old ratio-only overlay.
        val sameCourse = route.durationSeconds > 0 && route.polyline.size >= 2 &&
            g.polyline.size >= 5 && !offGoogle(route, g)
        val cal = freeFlowCal ?: if (sameCourse) ((typical * scale) / route.durationSeconds).coerceIn(0.5, 3.0) else 1.0
        val calibrated = if (cal == 1.0) route else route.copy(
            durationSeconds = route.durationSeconds * cal,
            legs = route.legs.map { leg ->
                leg.copy(
                    durationSeconds = leg.durationSeconds * cal,
                    maneuvers = leg.maneuvers.map { m -> m.copy(durationSeconds = m.durationSeconds * cal) },
                )
            },
        )
        // Google's steps sign the route numbers with their direction ("Turn left onto CA-1 N"),
        // which the open router's steps lack: a step on the same road takes it (HybridRoute.headRoute).
        // And an exit step with no number takes Google's at the same place (numberRoute), as it
        // does on a hybrid: the same exit said its number on one route and not on the other.
        val signed = app.vela.core.data.naming.HybridRoute.numberRoute(calibrated, g.exitSigns)
        // And a street the map names in a script other than Latin takes Google's Latin name for
        // a reader who cannot read it (GoogleLatinNames).
        val headed = app.vela.core.data.naming.GoogleLatinNames.add(app.vela.core.data.naming.HybridRoute.headRoute(signed, g.stepNames), g)
        return headed.copy(
            durationInTrafficSeconds = calibrated.durationSeconds * factor,
            // Google's per-leg times belong to its course too, stretched like its typical.
            legTimes = if (sameCourse && g.legTimes.isNotEmpty()) g.legTimes.map {
                it.copy(distanceMeters = it.distanceMeters * scale, typicalSeconds = it.typicalSeconds * scale, trafficSeconds = it.trafficSeconds?.times(scale))
            } else route.legTimes,
            // Google's "usually X-Y" typical range belongs to its course; on a same-course route the
            // primary's durationSeconds IS Google's typical now, so the range applies to it too and
            // the depart-time chooser can show it (before, only provisional alternates had one).
            typicalLowSeconds = if (sameCourse) g.typicalLowSeconds?.times(scale) else route.typicalLowSeconds,
            typicalHighSeconds = if (sameCourse) g.typicalHighSeconds?.times(scale) else route.typicalHighSeconds,
            // Google's congestion spans belong to Google's course: mapped by fraction onto a route
            // that takes different roads they painted red segments on roads Google never reported
            // on (review 2026-09-06).
            // Same course: Google's spans map by fraction. Any other geometry (a divergent open
            // route, an alternate, a trip with stops): carry the spans over wherever the two
            // share the road (issue #403); the stretches Google did not drive stay uncolored.
            trafficSpans = when {
                !withSpans -> emptyList()
                sameCourse -> g.trafficSpans.map { it.copy(startMeters = it.startMeters * scale, lengthMeters = it.lengthMeters * scale) }
                else -> RouteGeometry.transferSpans(g, route)
            },
        )
    }

    /** Offline multi-stop: route each leg (origin→w1, w1→w2, …, wn→dest) on the on-device engine and
     *  stitch them into ONE continuous route — polylines joined (dropping each leg's duplicated joint
     *  point), each non-final leg's ARRIVE and non-first leg's DEPART dropped (mirroring what routeVia's
     *  parser does for via boundaries), distances/durations summed. Null if any leg can't be routed
     *  (cross-region or off-graph), so the caller can fall through. */
    private fun chainOnDevice(
        points: List<LatLng>,
        mode: TravelMode,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        avoidFerries: Boolean = false,
        departBearingDeg: Double? = null,
        maxMs: Long? = null,
    ): Route? {
        val startMs = System.currentTimeMillis()
        val legs = points.zipWithNext().mapIndexed { i, (a, b) ->
            // Only the first leg starts where the car is pointing; a stop is just a place.
            val bearing = if (i == 0) departBearingDeg else null
            // One limit for the whole chain: each leg gets what is left of it.
            val left = maxMs?.let { it - (System.currentTimeMillis() - startMs) }
            runCatching { routeEngine.route(a, b, mode, avoidTolls, avoidHighways, avoidFerries, bearing, maxMs = left).firstOrNull()?.copy(offline = true) }.getOrNull() ?: return null
        }
        val polyline = legs.flatMapIndexed { i, leg -> if (i == 0) leg.polyline else leg.polyline.drop(1) }
        // Boundary DEPART/ARRIVE steps are dropped, but their step distance is FOLDED into the
        // last kept maneuver so step lengths keep TILING the stitched polyline — NavEngine locates
        // each maneuver by a prefix-sum of them (same fold as parseOsrmRoute's via filter).
        val maneuvers = mutableListOf<app.vela.core.model.Maneuver>()
        legs.forEachIndexed { i, leg ->
            leg.maneuvers.forEach { m ->
                val boundary = (m.type == app.vela.core.model.ManeuverType.ARRIVE && i != legs.lastIndex) ||
                    (m.type == app.vela.core.model.ManeuverType.DEPART && i != 0)
                if (!boundary) {
                    maneuvers += m
                } else if (maneuvers.isNotEmpty() && (m.distanceMeters > 0.0 || m.durationSeconds > 0.0)) {
                    val prev = maneuvers.removeAt(maneuvers.lastIndex)
                    maneuvers += RouteGeometry.foldVia(prev, m)
                }
            }
        }
        if (polyline.size < 2 || maneuvers.size < 2) return null
        val dist = legs.sumOf { it.distanceMeters }
        val dur = legs.sumOf { it.durationSeconds }
        // Each leg's limits, moved along by the line length of the legs before it.
        var legStartM = 0.0
        val limitSpans = legs.flatMap { leg ->
            val at = legStartM
            legStartM += app.vela.core.nav.RouteProjection.cumulative(leg.polyline).lastOrNull() ?: 0.0
            leg.limitSpans.map { it.copy(startMeters = it.startMeters + at) }
        }
        return Route(
            polyline = polyline,
            legs = listOf(app.vela.core.model.RouteLeg(dist, dur, null, maneuvers)),
            distanceMeters = dist,
            durationSeconds = dur,
            durationInTrafficSeconds = null, // offline: no live traffic
            legTimes = legs.map { app.vela.core.model.LegTime(it.distanceMeters, it.durationSeconds, null) },
            summary = legs.firstOrNull()?.summary,
            offline = true,
            source = legs.firstOrNull()?.source ?: RouteSource.UNKNOWN,
            limitSpans = limitSpans,
        )
    }

    /** True when the open router's [open] and Google's [g] go different ways: a point of Google's
     *  line far from the open route ([RouteGeometry.divergent]), or, with the `divergeBack` dial
     *  on, a point of the open route far from Google's ([RouteGeometry.strays]). */
    private fun offGoogle(open: Route, g: Route): Boolean =
        RouteGeometry.divergent(open, g) ||
            (DirectionsDials.divergeBack() && RouteGeometry.strays(open.polyline, g.polyline, DirectionsDials.divergeBackM(), DirectionsDials.divergeBackStepM()))

    /** Free-flow calibration for a route that does NOT follow Google's course (a stops trip is
     *  routed through its stops while Google's keyless answer is the direct trip): compare average
     *  SPEEDS instead of times, so the distance difference cancels and what is left is the speed
     *  model's bias for that network. Null when either side lacks a duration or a distance. */
    private fun speedCal(route: Route, g: Route?): Double? {
        if (g == null || g.durationSeconds <= 0 || g.distanceMeters <= 0 || route.durationSeconds <= 0 || route.distanceMeters <= 0) return null
        val gSpeed = g.distanceMeters / g.durationSeconds
        val rSpeed = route.distanceMeters / route.durationSeconds
        return (rSpeed / gSpeed).coerceIn(0.5, 3.0)
    }

    /** A Drive chip's time from Google's reply alone: the fastest of its routes, as the tab's first
     *  row shows (its routes carry Google's own in-traffic times, and the open router's route on
     *  Google's course takes Google's), through the stops when Google's line passes them all.
     *  Google silent, or a reply that misses a stop: the whole chain, as the tab asks. The
     *  matcher, the tiles, the turn-ban probes and the lane detail are not asked for one number. */
    override suspend fun driveEta(
        origin: LatLng, destination: LatLng, waypoints: List<LatLng>,
        avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean,
    ): Double? {
        val google = io {
            runCatching {
                googleDirectionsRetried(origin, destination, TravelMode.DRIVE, DirectionsDials.tries(false, calibration.current()), avoidTolls, avoidHighways, avoidFerries, waypoints)
            }.getOrDefault(emptyList())
        }.filter { waypoints.isEmpty() || (it.polyline.size >= 5 && RouteGeometry.stopsOnLine(it.polyline, waypoints)) }
        google.minOfOrNull { it.durationInTrafficSeconds ?: it.durationSeconds }?.let { return it }
        return directions(
            origin, destination, TravelMode.DRIVE, waypoints, avoidTolls, avoidHighways, avoidFerries,
            urgent = false, departBearingDeg = null, budgetMs = null, behind = emptyList(), turnRound = null,
        ).minOfOrNull { it.durationInTrafficSeconds ?: it.durationSeconds }
    }

    /** Name a provisional alternate the moment the user picks it to drive, or when it leads a
     *  drive's own answer: built on its own line the way the top route is ([pickedOnLine]), else
     *  its turns named from the map tiles (LineNamer), else the open router snapped through it,
     *  else Google's abbreviated steps so nav still works. */
    override suspend fun nameRoute(route: Route, origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, urgent: Boolean): Route {
        val named = nameRoutePlain(route, origin, destination, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg, urgent)
        return io { (if (mode == TravelMode.DRIVE) withLotTurn(onLine(named), urgent) else named).also { app.vela.core.nav.DrawnLines.of(it) } }
    }

    private suspend fun nameRoutePlain(route: Route, origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, urgent: Boolean): Route = io {
        if (!route.provisional || route.polyline.size < 3) return@io route.copy(provisional = false)
        // A car's pick is built as the reply's top route is: its own line, the open router's steps
        // where the two share the road, the rest named by the matcher or the tiles, turn bans
        // checked. The open router's snap through sampled points goes its own way between them,
        // round what Google went round, so it comes last.
        val onLine = mode == TravelMode.DRIVE && route.polyline.size >= 5 && DirectionsDials.pickedOnLine()
        if (onLine) pickedOnLine(route, origin, destination, avoidTolls, avoidHighways, avoidFerries, departBearingDeg, urgent)?.let { return@io it }
        // A reroute's heading pins where the snap starts, and the samples on Google's own unheaded
        // start are left out (RouteGeometry.snapVias).
        // The avoid flags ride along on the snap, but they add nothing on the public server:
        // OSRM_SUPPORTS_EXCLUDE is off, so no `exclude=` is sent and the vias alone hold the
        // snap to Google's chosen path.
        // The traffic snap's guards (issue #478): a sampled point that lands on a flyover deck, the
        // far carriageway or a dead-end lane forces an out-and-back or a loop, so the snap must reach
        // the destination, stay within SNAP_LENGTH_SLACK of the route it names, and carry no spur.
        // Keep the route's OWN time figures through the snap. The picker sorted and displayed this
        // route by its Google per-route ETA; applyTraffic here would swap in a recomputed one
        // (OSRM free-flow x the ratio) IN PLACE, which can leapfrog a neighboring row and leave
        // the "Fastest" tag sitting below a slower first row. Naming is for geometry + named
        // turn-by-turn (and the congestion spans remapped onto that geometry), not a new ETA.
        suspend fun snapped(): Route? {
            val vias = listOf(origin) + RouteGeometry.snapVias(route.polyline, origin, departBearingDeg) + app.vela.core.data.DestinationPlaces.routeEnd(route.polyline, destination)
            val named = RouteGeometry.routeVia(
                http, vias, mode, avoidTolls, avoidHighways, avoidFerries, departBearingDeg = departBearingDeg, strictVias = true,
                tries = if (urgent) 1 else RouteGeometry.OSRM_TRIES, callTimeoutMs = if (urgent) URGENT_OSRM_TIMEOUT_MS else null,
            ).firstOrNull()
                ?.takeIf { app.vela.core.data.DestinationPlaces.reaches(it.polyline.lastOrNull(), route.polyline, destination, SNAP_REACH_M) }
                ?.takeIf { it.distanceMeters <= route.distanceMeters * SNAP_LENGTH_SLACK + SNAP_LENGTH_SLACK_M }
                ?.takeIf { !spurWithTurn(it, route.polyline) }
                ?: return null
            return applyTraffic(named, route).copy(
                provisional = false,
                source = RouteSource.OSRM_VIA_SNAP,
                durationSeconds = route.durationSeconds,
                durationInTrafficSeconds = route.durationInTrafficSeconds,
            )
        }
        // Google's line kept, its turns named from the map tiles (LineNamer). In a car, the turn
        // bans found earlier in the drive apply first: no open route checks this line.
        suspend fun tileNamed(): Route? {
            suspend fun named(line: Route): Route? = kotlinx.coroutines.withTimeoutOrNull(WALK_NAME_WAIT_MS) {
                app.vela.core.data.naming.RoadNameTiles.linesAlong(line.polyline)
                    ?.let { app.vela.core.data.naming.LineNamer.name(line, it, mode) }
            }
            return if (mode == TravelMode.DRIVE) withKnownBans(route, urgent || departBearingDeg != null) { named(it) } else named(route)
        }
        // Only when every way fails does nav run on Google's abbreviated steps, tagged so the
        // in-drive recheck can silently upgrade to full steps once the open router answers.
        (if (onLine) tileNamed() ?: snapped() else snapped() ?: tileNamed())
            ?: route.copy(provisional = false, abbreviatedSteps = true, source = RouteSource.GOOGLE_ABBREVIATED)
    }

    /**
     * Google's route [g], one of its other routes, built on its own line as the reply's top route
     * is ([hybridOn], with the turn-ban check first): against the open routes of the answer that
     * offered it ([altBases]), or, when that answer is gone, the open router asked again from
     * [origin]. Of those, the one that keeps to [g] the furthest is the base. Null when the open
     * router gives nothing or the line cannot be built. Its own Google times are kept, as the
     * list showed them.
     */
    private suspend fun pickedOnLine(
        g: Route, origin: LatLng, destination: LatLng, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean,
        departBearingDeg: Double?, urgent: Boolean,
    ): Route? {
        val kept = synchronized(altBases) { altBases[lineKey(g.polyline)] }
        val open = kept?.open?.takeIf { it.isNotEmpty() } ?: runCatching {
            if (app.vela.core.data.OpenServiceDials.openRouterOff()) emptyList() else RouteGeometry.route(
                http, origin, app.vela.core.data.DestinationPlaces.routeEnd(g.polyline, destination), TravelMode.DRIVE, avoidTolls, avoidHighways, avoidFerries,
                tries = if (urgent) 1 else RouteGeometry.OSRM_TRIES, departBearingDeg = departBearingDeg,
                callTimeoutMs = if (urgent) URGENT_OSRM_TIMEOUT_MS else null,
            )
        }.getOrDefault(emptyList())
        if (open.isEmpty()) return null
        val base = open.minByOrNull { o ->
            app.vela.core.data.naming.HybridRoute.stretchesFor(g.polyline, o, g.exitSigns, g.stepNames).sumOf { it.toM - it.fromM }
        } ?: return null
        val bans = try {
            app.vela.core.data.naming.TurnBans.check(
                http, g, base,
                if (urgent) app.vela.core.data.naming.TurnBans.PROBE_TIMEOUT_URGENT_MS else app.vela.core.data.naming.TurnBans.PROBE_TIMEOUT_MS,
                reroute = urgent || departBearingDeg != null,
            )
        } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (t: Throwable) { null }
        bans?.second?.let { o -> runCatching { android.util.Log.i("VelaDirections", "turn bans (picked route): ${o.banned} of ${o.candidates} asked (${o.known} known), ${o.spliced} replaced") } }
        val gl = bans?.first ?: g
        // The road pieces were asked for under the answer's first open route only.
        val edges = kept?.let { k -> k.edges?.takeIf { k.edgesFor != null && base.polyline === k.edgesFor } }
        val checked: (suspend () -> Route?)? = if (edges == null) null else suspend {
            val tally = IntArray(4)
            kotlinx.coroutines.withTimeoutOrNull(if (urgent) OPEN_NAMES_WAIT_URGENT_MS else OPEN_NAMES_WAIT_MS) { edges.await() }
                ?.let { app.vela.core.data.ValhallaRouter.recheck(base, it, keepUnplaced = true, tally = tally) }
        }
        val built = hybridOn(
            gl, base, TravelMode.DRIVE, urgent,
            openChecked = checked,
            // On the open route all the way, its steps still go on Google's line.
            whole = true,
            bans = bans?.second, statedM = g.distanceMeters, logAs = "picked google route",
        )
        val r = built.route ?: return null
        return r.copy(
            made = listOf(r.made, "picked").filter { it.isNotEmpty() }.joinToString(";"),
            provisional = false,
            durationSeconds = g.durationSeconds,
            durationInTrafficSeconds = g.durationInTrafficSeconds,
        )
    }

    /** Is Google asked for a [mode] route at all, as the settings stand? */
    private fun googleAsked(mode: TravelMode): Boolean =
        !app.vela.core.data.NoGoogle.enabled && app.vela.core.data.RoutingPrefs.googleTraffic && mode != TravelMode.WALK

    override suspend fun tollFreeLine(origin: LatLng, destination: LatLng, waypoints: List<LatLng>, avoidHighways: Boolean, avoidFerries: Boolean): Route? = io {
        if (!googleAsked(TravelMode.DRIVE) || !DirectionsPb.avoidSupported(calibration.current().directionsPb)) return@io null
        runCatching {
            googleDirectionsRetried(origin, destination, TravelMode.DRIVE, 1, avoidTolls = true, avoidHighways = avoidHighways, avoidFerries = avoidFerries, waypoints = waypoints)
        }.getOrDefault(emptyList()).firstOrNull()
            ?.takeIf { it.polyline.size >= 5 && (waypoints.isEmpty() || RouteGeometry.stopsOnLine(it.polyline, waypoints)) }
            ?.copy(provisional = true, source = RouteSource.GOOGLE_PROVISIONAL)
    }

    /** [googleDirections] with the same transient-blip retry the OSRM path has (routeOsrm goes
     *  3x with backoff; Google got ONE shot). The keyless endpoint intermittently hands back a
     *  degraded or empty reply — worst right after a burst of requests, e.g. ending a route and
     *  restarting it — and a single miss used to cost the whole fetch its traffic ratio, its
     *  jam-avoiding snap AND Google's alternates: the picker then led with free-flow OSRM routes
     *  whose white, trafficless ETAs read minutes faster than anything traffic-aware and varied
     *  drastically between restarts (user real-drive report 2026-07-14). Two short backoff
     *  retries recover the routine blips; a genuinely unreachable Google still degrades to
     *  free-flow exactly as before, just honestly rarer. Tries and backoff are dials
     *  ([DirectionsDials]). A refusal (HTTP 429, the sorry page, the consent wall) is not retried:
     *  the next try gets the same answer and adds to the count that caused it. */
    private suspend fun googleDirectionsRetried(origin: LatLng, destination: LatLng, mode: TravelMode, tries: Int, avoidTolls: Boolean = false, avoidHighways: Boolean = false, avoidFerries: Boolean = false, waypoints: List<LatLng> = emptyList()): List<Route> {
        if (!app.vela.core.data.RoutingPrefs.googleTraffic) return emptyList()
        val asked = DirectionsDials.retried(tries, DirectionsDials.retryMs(calibration.current())) {
            googleDirections(origin, destination, mode, avoidTolls, avoidHighways, avoidFerries, waypoints)
        }
        if (asked.refused) diag.record("directions", "google refused directions (429, sorry or consent page) on try ${asked.tries}, not retried: trafficless fetch")
        else if (asked.answer.isEmpty()) diag.record("directions", "google directions empty after $tries attempt(s): trafficless fetch")
        return asked.answer
    }

    /** Google's keyless directions — now the FALLBACK router (OSRM unreachable) and the
     *  live-traffic source (ETA / duration-in-traffic / congestion spans). Its step list is
     *  abbreviated for long routes, which is exactly why OSRM is primary. */
    private suspend fun googleDirections(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean = false, avoidHighways: Boolean = false, avoidFerries: Boolean = false, waypoints: List<LatLng> = emptyList(), walkCompare: Boolean = false): List<Route> {
        // Without Google the open router's answer stands alone: no traffic, no Google alternates,
        // no abbreviated fallback. Every caller already handles an empty reply as "Google did not
        // answer", which is exactly the state this is.
        if (app.vela.core.data.NoGoogle.enabled || !app.vela.core.data.RoutingPrefs.googleTraffic) return emptyList()
        // Walking is the open router's (issue #478): Google adds no traffic on foot, its keyless
        // walking steps are abbreviated, and snapping a foot route through points on its line forces
        // crossings and double-backs (measured +20-110% on Davis, Sacramento and Dhaka walks). Only
        // the walking branch of directions() asks, to see whether Google's walk is much shorter.
        if (mode == TravelMode.WALK && !walkCompare) return emptyList()
        session.ensure()
        val cal = calibration.current()
        val pb = DirectionsPb.build(
            origin, destination, mode, cal.directionsPb, avoidTolls, avoidHighways, avoidFerries, waypoints,
            place = app.vela.core.data.DestinationPlaces.at(destination), placeGroup = cal.directionsPlaceGroup,
        )
        val url = "${cal.directionsEndpoint}&pb=${pb.enc()}"
        val routes = try {
            DirectionsParser.parse(GoogleResponse.parse(get(url, refusals = true, heal = "directions")), cal.directionsPaths)
        } catch (e: CalibrationNeededException) {
            diag.record("drift", "directions parse drift: ${e.message}", url)
            throw e
        }
        // Counts only: whether this reply carries the step parts the tiles' naming reads.
        runCatching { android.util.Log.i("VelaDirections", "google steps: ${routes.joinToString { "${it.stepNames.size} named, ${it.exitSigns.size} exits" }}") }
        return if (routes.all { it.polyline.size > 2 }) routes
        else {
            val geoms = RouteGeometry.fetchAll(http, origin, destination, mode)
            routes.mapIndexed { i, r ->
                if (r.polyline.size > 2) r
                else RouteGeometry.reposition(r, geoms.getOrNull(i) ?: listOf(origin, destination))
            }
        }
    }

    /** Google Maps shared-list import (issue #1), fully keyless. The share link resolves
     *  logged-out to the list page, whose HTML embeds a READY-MADE prefetch URL for the
     *  `/maps/preview/entitylist/getlist` RPC (list id + page session token included) —
     *  lift it verbatim, call it, parse. No pb construction, so a Google-side pb change
     *  can't break the URL builder (only the parser paths, which are documented in
     *  [EntityListParser]). Calibrated live 2026-07-08. */
    override suspend fun importList(shareUrl: String): app.vela.core.model.ImportedList? = io {
        // The link resolves on Google's own servers, so "Use Vela without Google" refuses it.
        if (app.vela.core.data.NoGoogle.enabled) return@io null
        runCatching {
            session.ensure()
            // The endpoint answers from the list id alone, with no token from the page (971 of
            // 971, 2026-10-12). The share page used to carry the request as a link; since
            // 2026-10 the shortener lands on a page that holds only the id, so the request is
            // built here, and the page is read only for a link whose form carries no id.
            val id = app.vela.core.data.ShortLinks.listId(shareUrl)
            val href = if (id != null) {
                "/maps/preview/entitylist/getlist?authuser=0&hl=en&gl=us&pb=" +
                    "!1m4!1s${id.enc()}!2e1!3m1!1e1!2e2!3e2!4i$LIST_PAGE_SIZE!28e2!16b1"
            } else {
                val html = get(shareUrl.trim(), kind = "shared list")
                Regex("""(/maps/preview/entitylist/getlist\?[^"'\s]+)""")
                    .find(html)?.groupValues?.get(1)
                    ?.replace("&amp;", "&")
                    // The page asks for the first 500 (`!4i500` in the pb); the endpoint answers a
                    // bigger count as asked (issue #755).
                    ?.replace("%214i500", "%214i$LIST_PAGE_SIZE")?.replace("!4i500", "!4i$LIST_PAGE_SIZE")
                    ?: return@runCatching null
            }
            EntityListParser.parse(get("https://www.google.com$href", kind = "shared list", client = largeReplyHttp))
        }.getOrNull()
    }

    /** A My Maps custom map (issue #669): Google serves any map shared by link as KML at a fixed
     *  URL, with no key and no session (checked from a plain client, 2026-10-04). */
    override suspend fun importMyMap(mid: String): app.vela.core.model.ImportedList? = io {
        if (app.vela.core.data.NoGoogle.enabled) return@io null
        runCatching {
            val cal = calibration.current()
            val kml = get(cal.myMapsKml(mid.enc()), kind = "my map", client = largeReplyHttp)
            // The viewer page names the map's marker icons; without it the pins keep their colors.
            val viewer = if (kml.contains("#icon-")) runCatching { get(cal.myMapsViewer(mid.enc()), kind = "my map", client = largeReplyHttp) }.getOrNull() else null
            app.vela.core.data.MyMapKml.parse(kml, mid, viewer)
        }.getOrNull()
    }

    // --- plumbing -----------------------------------------------------------

    /** For a reply that runs to megabytes (a custom map's KML and its viewer page): the shared
     *  client's 12 s call timeout cuts such a body off, and the failure is swallowed. Derived from
     *  the shared client, so the request is still counted and still goes out through Cronet. The
     *  deadline is set rather than removed: the Cronet transport reads `callTimeout(0)` as 30 s. */
    private val largeReplyHttp by lazy {
        http.newBuilder()
            .callTimeout(LARGE_REPLY_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /** [aged]: a per-place request (details, photos, the review feed) that rides the WebView's aged
     *  Google session when calibration `agedSession` is on (default 1), see [AgedSession]. */
    private fun agedTag(b: Request.Builder, aged: Boolean): Request.Builder =
        if (aged && calibration.current().tune("agedSession", 1.0) >= 0.5) b.tag(app.vela.core.net.AgedSession::class.java, app.vela.core.net.AgedSession) else b

    /** A search request (a results page, the autocomplete): nothing is sent while
     *  [SearchRefusal.held], and a refused reply starts the hold (switch `searchRefusals`). */
    private fun searchGet(url: String, heal: String = "search"): String {
        SearchRefusal.check()
        return try {
            get(url, refusals = SearchRefusal.on(), heal = heal)
        } catch (e: GoogleRefusedException) {
            SearchRefusal.refused()
            android.util.Log.i("VelaSearch", "Google refused search (${e.message}); open search for ${SearchRefusal.holdMs() / 1000} s")
            diag.record("search", "refused: ${e.message}")
            throw e
        }
    }

    /** [refusals]: throw [GoogleRefusedException] when Google refused the request
     *  ([GoogleRefusal]), so the caller can stop retrying. Off, a refusal is drift like any other
     *  failed reply. [heal]: a request the session serves, named for the notes; HTTP 400 starts a
     *  new session and asks once more ([SessionHeal]). */
    private fun get(url: String, aged: Boolean = false, kind: String? = null, client: OkHttpClient = http, refusals: Boolean = false, heal: String? = null): String {
        val cal = calibration.current()
        val req = Request.Builder()
            .url(url)
            .apply { kind?.let { tag(app.vela.core.net.GoogleUsage.Kind::class.java, app.vela.core.net.GoogleUsage.Kind(it)) } }
            .browserXhrHeaders(cal.userAgent, cal.secChUa, MAPS_REFERER)
            .let { agedTag(it, aged) }
            .build()
        val sentOn = SessionHeal.epoch()
        client.newCall(req).execute().use { resp ->
            if (refusals && GoogleRefusal.refused(resp.code, resp.request.url)) {
                throw GoogleRefusedException("HTTP ${resp.code} from ${req.url.encodedPath}")
            }
            val again = resp.code == 400 && heal != null && healed(heal, sentOn, req, client)
            if (!again) {
                if (!resp.isSuccessful) throw CalibrationNeededException("HTTP ${resp.code} from ${req.url.encodedPath}")
                return resp.body?.string().orEmpty()
            }
        }
        // Once more, on the new session, with the 400 closed. A 400 now is a failed reply.
        session.warm()
        return get(url, aged, kind, client, refusals, heal = null)
    }

    /** A request the session serves ([heal] names it) got HTTP 400: whether to ask once more,
     *  because a new session began after it was sent or this 400 started one ([SessionHeal]).
     *  The notes name the request's kind and the old session's cookies by count and bytes, never
     *  the URL, the query or a cookie's value. */
    private fun healed(heal: String, sentOn: Int, req: Request, client: OkHttpClient): Boolean {
        // What the refused request carried, read before a new session empties the jar. An aged
        // request carried the WebView's cookies, which `:core` cannot read.
        val carried = if (req.tag(app.vela.core.net.AgedSession::class.java) != null) null
        else runCatching { client.cookieJar.loadForRequest(req.url) }.getOrNull()
        val step = SessionHeal.after400(sentOn, renew = { session.emptyJar() })
        if (step == SessionHeal.Step.RENEWED) {
            val sent = carried?.let { c -> "${c.size} cookies, ${cookieBytes(c)} bytes" } ?: "the WebView's cookies"
            val n = SessionHeal.count.get()
            android.util.Log.i("VelaSession", "new Google session after HTTP 400 on $heal ($n this run; the old one sent $sent)")
            diag.record("session", "new Google session after HTTP 400 on $heal, $n this run; the old one sent $sent")
            app.vela.core.diag.TripLines.add("K", "google: new session after HTTP 400 ($heal)")
        }
        return step != SessionHeal.Step.NONE
    }

    /** The length of the Cookie header [c] makes. */
    private fun cookieBytes(c: List<okhttp3.Cookie>): Int =
        c.sumOf { it.name.length + it.value.length + 1 } + 2 * (c.size - 1).coerceAtLeast(0)

    /** One page of Google Search's review feed, and whether to stop there: Search refused the
     *  request, or search is held after a refusal ([SearchRefusal]). */
    private fun searchReviewFeed(featureId: String, hl: String?, pageToken: String, cal: app.vela.core.config.Calibration): Pair<app.vela.core.data.google.parse.ReviewFeed?, Boolean> {
        if (SearchRefusal.held()) {
            diag.record("reviews", "search reviews held after a refusal")
            return null to true
        }
        val parser = app.vela.core.data.google.parse.SearchReviewParser
        return try {
            val payload = parser.requestPayload(
                featureId = featureId,
                token = parser.bareToken(pageToken),
                template = cal.searchReviewsPayload,
            )
            val url = cal.searchReviews((hl ?: "en").enc(), payload.enc())
            val feed = parser.parse(getSearch(url, kind = "reviews"))?.let { f -> f.copy(nextToken = f.nextToken?.let(parser::searchToken)) }
            diag.record("reviews", "search${if (pageToken.isNotEmpty()) " page" else ""}: ${feed?.reviews?.size ?: -1} review(s)${if (feed?.nextToken != null) ", more to come" else ", end of list"}")
            feed to false
        } catch (e: GoogleRefusedException) {
            SearchRefusal.refused()
            android.util.Log.i("VelaSearch", "Google refused search reviews (${e.message}); open search for ${SearchRefusal.holdMs() / 1000} s")
            diag.record("reviews", "search reviews refused: ${e.message}")
            null to true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            diag.record("reviews", "search reviews failed: ${e.javaClass.simpleName} ${e.message}")
            null to false
        }
    }

    /** A GET as Google Search's own page script sends it (same-origin XHR from www.google.com/,
     *  the session's cookies): Search's place-sheet RPCs. */
    private fun getSearch(url: String, kind: String? = null): String {
        val cal = calibration.current()
        val req = Request.Builder()
            .url(url)
            .apply { kind?.let { tag(app.vela.core.net.GoogleUsage.Kind::class.java, app.vela.core.net.GoogleUsage.Kind(it)) } }
            .browserXhrHeaders(cal.userAgent, cal.secChUa, "https://www.google.com/")
            .let { agedTag(it, true) }
            .build()
        http.newCall(req).execute().use { resp ->
            if (SearchRefusal.on() && GoogleRefusal.refused(resp.code, resp.request.url)) {
                throw GoogleRefusedException("HTTP ${resp.code} from ${req.url.encodedPath}")
            }
            if (!resp.isSuccessful) throw CalibrationNeededException("HTTP ${resp.code} from ${req.url.encodedPath}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun post(url: String, body: String, aged: Boolean = false): String {
        val cal = calibration.current()
        val media = "application/x-www-form-urlencoded;charset=UTF-8".toMediaType()
        val req = Request.Builder()
            .url(url)
            .post(body.toRequestBody(media))
            .browserXhrHeaders(cal.userAgent, cal.secChUa, MAPS_REFERER)
            .header("X-Same-Domain", "1") // batchexecute expects this from a same-origin caller
            .apply { if (cal.rpcContext.isNotBlank()) header("x-maps-diversion-context-bin", cal.rpcContext) } // the gate; see Calibration.rpcContext
            .let { agedTag(it, aged) }
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw CalibrationNeededException("HTTP ${resp.code} from ${req.url.encodedPath}")
            }
            return resp.body?.string().orEmpty()
        }
    }

    /** GET raw bytes (Street View tiles) with the Google referer the tile host requires. An
     *  image subresource, not a navigation — so the Sec-Fetch triple says so. */
    private fun getBytes(url: String): ByteArray? {
        val cal = calibration.current()
        val req = Request.Builder()
            .url(url)
            .browserHeaders(
                ua = cal.userAgent,
                secChUa = cal.secChUa,
                referer = "https://www.google.com/",
                accept = "image/avif,image/webp,image/apng,*/*;q=0.8",
                fetchDest = "image",
                fetchMode = "no-cors",
                fetchSite = "cross-site",
                networkHints = false,
            )
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return resp.body?.bytes()
        }
    }

    /** Nominatim is a COMMUNITY service: it gets the honest, contactable identifier its usage
     *  policy asks for, never the browser UA. Was a hardcoded "VelaMaps/0.1" that drifted from
     *  the app's real version; [VelaConfig.VELA_UA] is now the single source. */
    private fun getNominatim(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", VelaConfig.VELA_UA)
            .header("Accept-Language", "en")
            .build()
        http.newCall(req).execute().use { resp -> return resp.body?.string().orEmpty() }
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun String.enc(): String = URLEncoder.encode(this, "UTF-8")

    /** Rewrite the endpoint's `hl=en` to the app/system language so Google returns categories, hours
     *  and open/closed status IN THE USER'S LANGUAGE (Google-Maps-style). The open/closed BOOLEAN is
     *  parsed from that localized status text against the same language's keyword table
     *  (`SearchParser.parseOpenNow` reads the same `Locale.getDefault()` this rewrite does), so text
     *  and boolean can't disagree. `Locale.getDefault()` reflects the in-app language override
     *  (AppLocale sets it) or the system locale. **No-op for English → English users are
     *  byte-for-byte unchanged.** */
    private fun String.localized(force: String? = null): String {
        val out = regionalized()
        // A caller's own language (the tap resolve, for a label in another script) wins outright;
        // its status text is parsed against that language's table where there is one.
        if (force != null) return out.replace("hl=en", "hl=$force")
        val locale = java.util.Locale.getDefault()
        val lang = locale.language.lowercase()
        // Only rewrite to a language the STATUS parser can read (SearchParser.STATUS_LANGS). For any
        // other locale, keep hl=en: an unparseable status string leaves openNow null forever and the
        // UI can't color open/closed — English status text the English table handles is the safer
        // fallback than localized-but-unparseable (audit 2026-07-06).
        if (lang == "en" || lang !in SearchParser.STATUS_LANGS) return out
        // Chinese needs the SCRIPT in the hl tag: hl=zh-TW answers Traditional, hl=zh-CN Simplified
        // (bare hl=zh is treated as Simplified). parseOpenNow keys on the bare "zh" either way —
        // its keyword table carries both scripts.
        val hl = if (lang == "zh") {
            val hant = locale.script.equals("Hant", ignoreCase = true) ||
                locale.country.uppercase() in setOf("TW", "HK", "MO")
            if (hant) "zh-TW" else "zh-CN"
        } else lang
        return out.replace("hl=en", "hl=$hl")
    }

    /** Rewrite `gl=us` to the REGION the phone is actually in ([glRegion], set by the app layer
     *  from the cell network's country, falling back to the locale's) so results are biased to
     *  where the user is, not to the US — the "US-shaped results in Jerusalem" half of issue #71.
     *  Region only tunes ranking/bias, not the response SHAPE (hl already varies per language and
     *  the parsers are shape-searched), so this is safe for any 2-letter code; anything else is
     *  ignored and gl=us stays. No-op for US users: byte-for-byte unchanged. */
    private fun String.regionalized(): String {
        val region = glRegion?.lowercase()?.takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } }
            ?: return this
        if (region == "us") return this
        return replace("gl=us", "gl=$region")
    }

    private companion object {
        /** Every Nominatim lookup of the process waits its turn here (Nominatim's usage policy). */
        val NOMINATIM = app.vela.core.data.NominatimGate()
        /** Google pin lookups at once ([googleReverse]). */
        private const val REVEAL_AT_ONCE = 3
        private val REVEAL_LINE = kotlinx.coroutines.sync.Semaphore(REVEAL_AT_ONCE)
        // Cap on waiting for the on-device avoid route: the obf engine can take many seconds on a
        // long route, and the route chooser must not hang.
        /** The autocomplete window when the caller has no viewport: a town, like the web page's default. */
        const val SUGGEST_SPAN_M = 20_000.0
        /** The whole call for a reply of megabytes ([largeReplyHttp]). */
        const val LARGE_REPLY_TIMEOUT_S = 90L
        /** How many places a shared list is asked for in one reply; the page itself asks for 500. */
        const val LIST_PAGE_SIZE = 5000
        const val AVOID_ONDEVICE_TIMEOUT_MS = 4_000L
        /** A mid-drive reroute waits this long for Google's traffic once the open router has answered. */
        const val URGENT_GOOGLE_GRACE_MS = 2_500L
        /** PHONE FIRST (2026-09-28): with a downloaded region under the whole trip, a mid-drive
         *  reroute starts the on-device route at once and takes it when the open router has not
         *  answered inside this wait; a healthy open router answers in 1 to 3 s, a hung one used to
         *  hold the driver on "Re-routing" for the attempt's whole deadline (issues #557, #258).
         *  The on-device route is trafficless, so the degraded recheck (20 s) swaps in the online
         *  route on the same course, or offers it as a faster route on another. */
        const val PHONE_FIRST_ONLINE_WAIT_MS = 2_500L
        /** How long past that the on-device compute may still take before the attempt goes back
         *  to waiting on the open router; a city reroute finishes well inside it. */
        const val PHONE_FIRST_ONDEVICE_WAIT_MS = 4_000L
        /** Issue #557: the urgent reroute's one open-router call, connect + read included. FOSSGIS
         *  answers a healthy reroute in 1-3 s; a hung call used to hold the attempt for the shared
         *  client's 12 s call timeout (and 15 s connect, 20 s read) before any fallback was asked. */
        const val URGENT_OSRM_TIMEOUT_MS = 6_000L
        /** An urgent fetch with no budget from the caller gets this much in total. */
        const val URGENT_DEFAULT_BUDGET_MS = 16_000L
        /** The escalated reroute's per-try open-router timeout, and the share of its budget the
         *  open router may use before the fallbacks get the rest. */
        const val LADDER_OSRM_TRY_MS = 8_000L
        const val LADDER_OSRM_SHARE = 0.55
        /** Room the escalated reroute keeps for the traffic snap after waiting on Google. */
        const val LADDER_SNAP_RESERVE_MS = 6_000L
        /** The bike-safe branch's on-device budgets (issue #401): a bike trip is short, so the obf
         *  engine usually answers well inside these; past them the online router takes over. */
        const val BIKE_ONDEVICE_TIMEOUT_MS = 6_000L
        const val BIKE_ONDEVICE_URGENT_MS = 3_000L
        // Fallback viewport when no user location is available — search is
        // viewport-driven and needs one. Callers normally pass the real location.
        val DEFAULT_VIEWPORT = LatLng(37.7749, -122.4194)
        const val PHOTO_COUNT = 50 // gallery page size for the hspqX request
        // Follow Google's jam-avoiding reroute only if its live ETA is within this ×OSRM-free-flow-best
        // (its detour is time-competitive with OSRM's ideal → the jam justifies the reroute). Tunable from
        // real side-by-side data — the `directions` diag logs gEta/osrmFF so the threshold can be pinned.
        const val SNAP_ETA_MARGIN = 1.2
        /** How long naming the stretches where Google leaves the open route may take (tile
         *  fetches, usually cached and under a second) before the older paths are used. */
        /** The map-matching service refuses a line over 200 km; a stretch that long is rare
         *  (two routes that differ for hours) and goes to the tiles. */
        const val MATCH_MAX_M = 180_000.0
        /** Lane detail for a matched stretch: a via in the middle of every step at least this
         *  long, at most this many, and the open router's path within this of the matched one. */
        const val LANE_VIA_MIN_STEP_M = 80.0
        const val LANE_VIAS_MAX = 20
        const val LANE_SAME_PATH_M = 8.0
        /** How long the route waits, after Google is back, for the road pieces that check the
         *  open router's turn names. They were asked for when the open router answered. */
        /** How much of Google's line at the very start or end of the trip may sit off the matched
         *  path (the loop out of a parking lot, the last turn into a driveway). */
        const val MATCH_TRIP_END_SLACK_M = 150.0
        const val OPEN_NAMES_WAIT_MS = 1_500L
        /** A farm track driven through for less than this is matching noise, not a route choice. */
        const val THROUGH_TRACK_MIN_M = 30.0
        /** How long the car route that keeps off tracks may take to answer. */
        const val OFF_TRACK_WAIT_MS = 4_000L
        const val OFF_TRACK_WAIT_URGENT_MS = 1_500L
        /** It replaces the open route only up to this much longer: past it the track is the road. */
        const val OFF_TRACK_MAX_RATIO = 1.3
        const val OFF_TRACK_MAX_EXTRA_M = 2_000.0
        const val OPEN_NAMES_WAIT_URGENT_MS = 300L
        const val HYBRID_WAIT_MS = 5_500L // a match (2.5 s) and its lane detail (1.8 s) at their slowest
        /** How long a stretch's match may run before the map tiles under it are read as well, so
         *  the names are in hand if the match is late. The matcher answers a town stretch in 0.35
         *  to 1.2 s (replayed captured lines, 2026-10-09), so a healthy one costs no tile request. */
        const val TILE_HEDGE_MS = 1_000L
        /** How long a built route waits for the map's word on whether its last turn enters the
         *  destination's parking lot. The tiles are asked for when the fetch starts, so this is
         *  normally no wait at all. */
        const val LOT_WORD_WAIT_MS = 1_200L
        /** The most tiles whose roads are read to draw a stretch on the roads' middle (the same
         *  bound the street names have). */
        const val DRAW_ROADS_MAX_TILES = 48
        const val LOT_WORD_WAIT_URGENT_MS = 300L
        const val TILE_HEDGE_URGENT_MS = 300L
        /** Longer than any deadline: the tiles are read only once the match has failed. */
        const val TILE_HEDGE_NEVER_MS = 60_000L
        const val LANE_TRY_MS = 1_800L
        /** Borrowing lanes step by step: the open router's step within this of the matcher's, and
         *  its path within [LANE_BORROW_PATH_M] of the matched path 60 m either side. */
        const val LANE_BORROW_AT_M = 20.0
        const val LANE_BORROW_PATH_M = 12.0
        const val HYBRID_WAIT_URGENT_MS = 1_500L
        /** Google's walk is offered only this much shorter than the open router's (issue #478). */
        const val WALK_GOOGLE_SHORTER = 0.15
        private const val WALK_GOOGLE_WAIT_MS = 6_000L
        private const val WALK_NAME_WAIT_MS = 8_000L
        private const val SPUR_TURN_NEAR_M = 150.0
    private const val SNAP_LENGTH_SLACK = 1.05
        private const val SNAP_LENGTH_SLACK_M = 400.0
        /** A looked-up house counts as where an address stands from this far off the point... */
        const val ADDRESS_AT_MIN_M = 5.0
        /** ...to this far: further, the lookup matched another house. */
        const val ADDRESS_AT_MAX_M = 150.0
        const val SNAP_REACH_M = 500.0 // the snapped route's last point must be within this of the destination
        /** How long Google's line may take to be named from the tiles when the open router gave
         *  nothing (googleAlone): a planning fetch, and a reroute within what is left of its budget. */
        const val LINE_NAME_WAIT_MS = 4_000L
        const val LINE_NAME_WAIT_URGENT_MS = 1_500L
        /** Answers whose open routes are kept for building a picked Google alternate (pickedOnLine):
         *  a plan and its no-toll answer, or a drive's latest re-checks. Each holds the answer's
         *  open routes and road pieces, a few MB on a long trip; an older answer is asked again. */
        const val ALT_BASES_KEPT = 4
        const val MAX_ROUTES = 4       // primary + up to 3 alternates in the picker
        /** 150 m in degrees of latitude, a little over ([routesSimilar]). */
        const val SAME_WAY_LAT_DEG = 0.00135
        // Radii (m) to probe out toward the street when the geocode is set-back from it. Two rings
        // cover the usual sidewalk+setback distance; each ring probes both perpendiculars.
        val STREET_PROBE_RADII_M = doubleArrayOf(24.0, 40.0)
        /** A street probe answer this close to the place ends the probing (no farther ring asked). */
        const val STREET_PROBE_SETTLE_M = 30.0
    }
}

/** [line]'s points folded into 64 bits, the key a kept answer is found by
 *  (`GoogleMapsDataSource.altBases`): the same line gives the same key. */
internal fun lineKey(line: List<LatLng>): Long {
    var h = 1125899906842597L
    for (p in line) {
        h = 31 * h + java.lang.Double.doubleToLongBits(p.lat)
        h = 31 * h + java.lang.Double.doubleToLongBits(p.lng)
    }
    return 31 * h + line.size
}
