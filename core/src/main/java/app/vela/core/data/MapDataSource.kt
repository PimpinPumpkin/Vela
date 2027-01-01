package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Review
import app.vela.core.model.Route
import app.vela.core.model.SearchResult
import app.vela.core.model.TravelMode

/**
 * The single seam every screen talks to. Two implementations exist:
 *  - [MockMapDataSource] — canned data, the default, lets the UI run with no
 *    network and no calibration.
 *  - [app.vela.core.data.google.GoogleMapsDataSource] — the real scraper.
 *
 * Which one is live is chosen in [app.vela.core.di.CoreModule] off
 * [app.vela.core.VelaConfig.USE_GOOGLE_SOURCE]. Keeping this interface thin
 * also means a future Overture/OSM source, or a self-hosted backend (the
 * Piped-for-Vela idea), is a drop-in.
 */
data class SuggestResult(val places: List<Place>, val queries: List<String>)

/** What a reroute's routers offered beside the route the answer leads with
 *  ([MapDataSource.directions], [RouteGeometry.forwardPick]). */
class TurnRoundVerdict {
    /** The route that leads turns the car round, and a route that turned it round less (went
     *  on, or turned round further on rather than where the car is) was offered but cost too
     *  much more. Turning round is then the way, and asking again a moment later does not
     *  change that. */
    @Volatile var lessCostsMore: Boolean = false
}

interface MapDataSource {
    /** [spanMeters]: the caller's visible viewport height — widens Google's result window to
     *  match how far out the map is zoomed (the pb template's baked span is ~25 km). */
    // rankFrom (issue from the search-bias report): the point result ORDER and shown distances
    // are computed from - your real location when you are searching where you are, so the list
    // doesn't reshuffle around wherever the viewport happens to be centered. Null = rank from
    // `near` (the viewport), which stays the SEARCH AREA either way.
    /** [lang] (an `hl` code) asks the source for its answer in that language instead of the app's;
     *  the tap resolve uses it for a label written in another script. Null = the app's. */
    suspend fun search(
        query: String, near: LatLng? = null, spanMeters: Double? = null, rankFrom: LatLng? = null, lang: String? = null,
        // Called at most once, from any thread, with a preview. Later pages can change the ranking.
        early: ((SearchResult) -> Unit)? = null,
    ): SearchResult

    /** The open search: what [search] answers with Google off, and what the app asks while Google
     *  refuses search ([app.vela.core.data.google.SearchRefusal]). Empty when the source has none. */
    suspend fun searchOpen(query: String, near: LatLng? = null, rankFrom: LatLng? = null): SearchResult = SearchResult(query, emptyList())

    /** The NEXT [pages] result pages of the same query, starting at page [fromPage] (zero-based;
     *  [search] itself covers pages 0..2). Empty when the source cannot page. */
    /** The other branches of the business a name search focused ([SearchResult.focus]), merged
     *  into [current]: one "near me" list request plus up to three address lookups. */
    suspend fun searchBranches(query: String, focus: Place, current: List<Place>, near: LatLng? = null, spanMeters: Double? = null, rankFrom: LatLng? = null, lang: String? = null, stripped: Boolean = false): List<Place> = current

    suspend fun searchMore(query: String, near: LatLng? = null, spanMeters: Double? = null, rankFrom: LatLng? = null, fromPage: Int, pages: Int = 3): List<Place> = emptyList()

    /** One page of results for [query] around [near], no pagination and no nearby pass: what a
     *  tapped map label needs to find its own listing, which is always among the nearest few.
     *  The full [search] is the fallback for a provider without a cheaper path. */
    suspend fun searchOnce(query: String, near: LatLng, lang: String? = null): List<Place> =
        search(query, near, lang = lang).places

    /** [places] from a search along [route] (the road ahead, its first point the car), each priced
     *  with the drive time it adds to the trip and the road distance from the car, least detour
     *  first. Null when there is no router to ask or it did not answer: the caller keeps its own
     *  list. */
    suspend fun detourAlongRoute(route: List<LatLng>, places: List<Place>): List<Place>? = null

    /** Search-as-you-type: the provider's own autocomplete for a partial [query], biased to
     *  [near] over a window [spanMeters] wide. Places carry a location; [SuggestResult.queries]
     *  are bare query rows to run as a search. Empty when the provider has no such thing. */
    suspend fun suggest(query: String, near: LatLng? = null, spanMeters: Double? = null, lang: String? = null): SuggestResult = SuggestResult(emptyList(), emptyList())

    /** Prominent places in the viewport, for the ambient map-POI overlay. [spanMeters] is the
     *  viewport's height — a SMALLER span (zoomed in) returns DENSER, more local results than the
     *  wide default search, so a strip mall fills with its own businesses. Default falls back to a
     *  normal "places" search. */
    /** [onPartial] (optional) streams the accumulated, ranked pool as category terms land, so
     *  the map paints its first dots ~1 s in instead of waiting for the slowest of the fan-out
     *  (the perceived "POIs take forever" - most of the wait was the tail). The final return is
     *  always the complete set. */
    suspend fun nearbyPlaces(center: LatLng, spanMeters: Double, onPartial: ((List<Place>) -> Unit)? = null): List<Place> =
        search("places", center).places

    suspend fun placeDetails(id: String): Place

    /** The nearest Street View panorama to [location] (within ~50 m), or null when there's no
     *  imagery there. Keyless via the JS-API `GeoPhotoService.SingleImageSearch`. Best-effort.
     *
     *  [preferStreet] is the address's own street (e.g. "5th Ave"): when the geometrically nearest
     *  pano is on a DIFFERENT street (a mid-block address whose geocode sits between the avenue and
     *  a parallel alley snaps to the alley pano), we hop to a nearby pano that IS on that street, the
     *  way Google resolves an address. No-regression: only overrides on a confident match. */
    suspend fun streetView(location: LatLng, preferStreet: String? = null): app.vela.core.model.StreetViewPano? = null

    /** A specific panorama BY ID (walking to a neighbor, so it's epoch-exact - a nearest-location
     *  lookup can snap to a different-year capture). Keyless via photometa/v1. Best-effort. */
    suspend fun streetViewByPano(panoId: String): app.vela.core.model.StreetViewPano? = null

    /** One equirectangular tile of a panorama, as raw JPEG bytes, or null on failure. The
     *  in-app sphere viewer stitches a zoom level's grid of these. Keyless
     *  (`streetviewpixels-pa.googleapis.com/v1/tile`, referer-gated). */
    suspend fun streetViewTile(panoId: String, x: Int, y: Int, zoom: Int): ByteArray? = null

    /** Reverse-geocode a tapped point to an address (drop-a-pin / tap-a-building): earlier answers
     *  kept on the phone, Google's dropped-pin lookup, the downloaded address packs, then
     *  Nominatim. [packs] false skips the packs, for a caller that has just asked them.
     *  Best-effort: null if nothing is found. */
    suspend fun reverseGeocode(location: LatLng, packs: Boolean = true): Place? = null

    /** Full user reviews for a place, by Google feature id ("0x..:0x..").
     *  Best-effort — returns empty if unavailable. */
    suspend fun reviews(featureId: String): List<Review> = emptyList()

    /** The first page of the place's review feed in ONE request (the RPC the Reviews tab of Google's
     *  own place page makes), in [hl]'s language. Null on failure; `limited` when Google is serving
     *  its limited view. */
    suspend fun reviewFeed(featureId: String, hl: String? = null, pageToken: String = ""): app.vela.core.data.google.parse.ReviewFeed? = null

    /** Imports a Google Maps SHARED LIST from its share link (maps.app.goo.gl/…):
     *  title, description and every place with the owner's note (issue #1).
     *  Best-effort — null when the link isn't a list or the fetch/parse fails. */
    suspend fun importList(shareUrl: String): app.vela.core.model.ImportedList? = null

    /** A Google My Maps custom map shared by link, by its `mid` (issue #669). */
    suspend fun importMyMap(mid: String): app.vela.core.model.ImportedList? = null

    /** The full place photo gallery (~40+), by Google feature id, each with its
     *  posted date when the response carried one. The search response only holds a
     *  ~10-photo preview; this pulls the rest via the keyless `hspqX` RPC. The app's
     *  primary gallery source is the WebView page walk (which has category tags but
     *  NO dates), so this doubles as the DATE side of that join. Best-effort —
     *  empty (→ keep the preview) on failure. */
    /** Google-tagged menu pages or visitor food photos, requested only from Menu. */
    suspend fun menuGallery(featureId: String, dishes: Boolean): List<app.vela.core.model.Photo> = emptyList()

    suspend fun placePhotos(featureId: String): List<app.vela.core.model.Photo> = emptyList()

    /** One gallery page (10 photos) and the cursor for the next; [pageToken] "" = the first page. */
    /** The place's full details in ONE plain request: the focused "name address" search the details
     *  page runs inside a WebView, parsed the same way. Null on failure. */
    suspend fun placeDetails(place: app.vela.core.model.Place): app.vela.core.model.PlaceDetails? = null

    suspend fun placePhotoPage(featureId: String, pageToken: String = ""): app.vela.core.data.google.parse.PhotoPage? = null

    suspend fun directions(
        origin: LatLng,
        destination: LatLng,
        mode: TravelMode = TravelMode.DRIVE,
        // Intermediate stops the route must pass through, in order (multi-stop trips). Empty = direct
        // origin→destination. A waypointed route is a single path through the stops (no alternates).
        waypoints: List<LatLng> = emptyList(),
        // Route preference toggles (drive only). Honored by the OSRM paths via `exclude=`;
        // Google-fallback routes and offline graphs baked before the avoid profiles cannot
        // honor them (the fallback still routes rather than failing).
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        avoidFerries: Boolean = false,
        // Mid-drive reroute: single-shot fetches, no divergence snap — a fast usable route now
        // beats a polished one after the reroute deadline (the recheck loop upgrades it later).
        urgent: Boolean = false,
        // The direction the car is ACTUALLY pointing, for a mid-drive reroute (real-drive report
        // 2026-08-17). Without it a reroute a few tens of meters down a wrong road is free to
        // answer "U-turn and rejoin" - which is often genuinely the fastest path, so the driver is
        // told to turn around, carries on anyway, and is told to turn around again. Null on a
        // planning fetch: which way a parked car happens to face is not a routing constraint.
        departBearingDeg: Double? = null,
        // How long the caller will wait (issue #557). Null = a planning fetch, unbounded as before.
        // A mid-drive reroute passes what is left of its deadline so every stage (open router,
        // Google, the on-device engine) takes its share instead of the first one eating it all.
        budgetMs: Long? = null,
        // The road the car just drove, oldest first, ending where it is (a mid-drive reroute
        // only): a route that takes the car back along it turns it round
        // (RouteGeometry.goesBack), and one that goes on is preferred while it costs little more.
        behind: List<LatLng> = emptyList(),
        // Filled in when the routes were judged against [departBearingDeg] or [behind].
        turnRound: TurnRoundVerdict? = null,
        // Filled with every route Google gave, before the look-alikes of a faster one go: a drive's
        // re-check reads the time of the road being driven from it.
        googleSaid: MutableList<Route>? = null,
        // A planning fetch only: called at most once, on a worker thread, with routes that can be
        // drawn and timed while their turns are still being put together ([Route.early]). The
        // returned list replaces them. Never called once the fetch has returned.
        early: ((List<Route>) -> Unit)? = null,
    ): List<Route>

    /** The open router's own routes from [origin] to [destination], best first, for a reroute's
     *  bridge (`NavSession`, `app.vela.core.nav.RouteBridge`): no Google request and no on-device
     *  route. Empty when the open router is off, answers nothing, or is not back within [timeoutMs].
     *  Default: none. */
    suspend fun openRoutes(
        origin: LatLng,
        destination: LatLng,
        mode: TravelMode,
        departBearingDeg: Double?,
        timeoutMs: Long,
    ): List<Route> = emptyList()

    /** The first route Google gives with tolls avoided, its line and times only
     *  ([Route.provisional]), or null when Google was not asked, did not answer or cannot be told
     *  to avoid them. One request: enough to say whether the fastest route has tolls. */
    suspend fun tollFreeLine(origin: LatLng, destination: LatLng, waypoints: List<LatLng>, avoidHighways: Boolean, avoidFerries: Boolean): Route? = null

    /** The time the chooser's Drive tab would show for a trip (the fastest route's, in traffic
     *  when known), for a travel-mode chip: one Google request when Google answers, the whole
     *  route chain only when it does not. Null when nothing answered. Default: the whole chain. */
    suspend fun driveEta(
        origin: LatLng, destination: LatLng, waypoints: List<LatLng> = emptyList(),
        avoidTolls: Boolean = false, avoidHighways: Boolean = false, avoidFerries: Boolean = false,
    ): Double? = directions(origin, destination, TravelMode.DRIVE, waypoints, avoidTolls, avoidHighways, avoidFerries)
        .minOfOrNull { it.durationInTrafficSeconds ?: it.durationSeconds }

    /** Name a PROVISIONAL alternate ([Route.provisional]): the user picked it to drive, or it leads
     *  a drive's own answer, so its line gets real named turn-by-turn, built the way the top route
     *  is. Returns the named route, or the input unchanged if it's already named / can't be named.
     *  Default: no-op (Mock). */
    suspend fun nameRoute(
        route: Route,
        origin: LatLng,
        destination: LatLng,
        mode: TravelMode = TravelMode.DRIVE,
        avoidTolls: Boolean = false,
        avoidHighways: Boolean = false,
        avoidFerries: Boolean = false,
        // A reroute's departure heading: the snap starts the way the car points, as every other
        // reroute fetch does. Null for a pick made while planning.
        departBearingDeg: Double? = null,
        // A reroute naming inside its deadline: the shorter waits an urgent fetch has.
        urgent: Boolean = false,
    ): Route = route
}

/**
 * Thrown when a response no longer matches the calibrated shape — i.e. Google
 * reshuffled their positional arrays. The UI catches this and shows a "needs
 * update" state rather than crashing. This is the *expected* periodic failure
 * mode of the whole NewPipe-style approach; treat it as routine.
 */
class CalibrationNeededException(where: String, cause: Throwable? = null) :
    Exception("Google response shape changed or not yet calibrated at: $where", cause)
