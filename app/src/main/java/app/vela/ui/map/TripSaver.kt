package app.vela.ui.map

import android.content.Context
import android.util.Log
import app.vela.core.data.MapDataSource
import app.vela.core.data.PlaceCache
import app.vela.core.data.StreetViewCache
import app.vela.core.data.TripBundleStore
import app.vela.core.data.TripBundles
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Review
import app.vela.core.model.Route
import app.vela.core.model.StreetViewPano
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TravelMode
import app.vela.core.model.TripBundle
import app.vela.core.model.TripPiece
import app.vela.core.model.TripPieceKind
import app.vela.core.model.TripPieceReason
import app.vela.core.model.TripPieceStatus
import app.vela.core.model.distanceTo
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Builds one saved trip ([TripBundle]): the destination's place sheet, the drive routes, the
 * walking route, the transit board with its departures, the Street View panoramas at the
 * destination and the offline map along the way. Every piece is bounded in time and reports what
 * it got through [onPieces], so the card shows each piece's state and the saved trip never claims
 * a piece it does not have. Every step is logged under `VelaTrip` (what was asked, how many came
 * back, how long it took, why it failed), which is how a save that comes back empty on one phone
 * is diagnosed from `adb logcat -s VelaTrip`.
 *
 * The view model owns the UI state and supplies what only it can do through [Host].
 */
internal class TripSaver(
    private val context: Context,
    private val dataSource: MapDataSource,
    private val host: Host,
) {
    interface Host {
        /** The destination with its details, reviews and photos loaded as far as the sheet can,
         *  waiting a bounded time for the lazy parts. */
        suspend fun fullPlace(dest: Place): Pair<Place, List<Review>>

        /** One transit slice: the itineraries and a line saying where they came from. */
        suspend fun transitSlice(origin: LatLng, dest: LatLng, timeMode: Int, epochSec: Long?): Pair<List<TransitItinerary>, String>

        /** The street picture the place sheet shows for [dest], as JPEG bytes, or null. */
        suspend fun destPicture(dest: Place): ByteArray?

        fun styleUri(): String
        fun svCacheDir(): File
        fun placeCacheDir(): File
        fun isMetered(): Boolean
        fun googleOff(): Boolean

        /** "Load photos" is off or Low data is on: no street picture and no panoramas are fetched. */
        fun photosOff(): Boolean = false
    }

    data class Request(
        val dest: Place,
        val waypoints: List<Place>,
        val originPlace: Place?,
        val origin: LatLng?,
        val originName: String,
        val mode: TravelMode,
        val tripTimeMs: Long?,
        /** Transit already on screen when the save was asked for: it rides along. */
        val transitSeen: List<TransitItinerary>,
        val avoidTolls: Boolean,
        val avoidHighways: Boolean,
        val avoidFerries: Boolean,
        /** The trip this one refreshes; its files are replaced only once this save finishes. */
        val replacesId: String? = null,
    )

    /** The MapLibre region currently downloading, so a cancel can stop and delete it. */
    @Volatile var region: org.maplibre.android.offline.OfflineRegion? = null
        private set

    private var pieces = TripBundles.initialPieces()
    private var hasPicture = false

    private fun set(p: TripPiece, onPieces: (List<TripPiece>) -> Unit) {
        synchronized(this) { pieces = TripBundles.withPiece(pieces, p) }
        onPieces(pieces)
    }

    suspend fun save(root: File, id: String, name: String, req: Request, onPieces: (List<TripPiece>) -> Unit): TripBundle = coroutineScope {
        val started = System.currentTimeMillis()
        val dir = TripBundleStore.bundleDir(root, id)
        val dest = req.dest
        val origin = req.origin
        log("start id=$id mode=${req.mode} origin=${origin?.let { "set" } ?: "none"} dest=${dest.name} " +
            "distM=${origin?.distanceTo(dest.location)?.toInt()} metered=${host.isMetered()} googleOff=${host.googleOff()}")
        pieces = TripBundles.initialPieces()
        hasPicture = false
        onPieces(pieces)
        var bundle = TripBundle(
            version = TripBundle.FORMAT_VERSION,
            id = id, name = name, createdAtMs = started, tripTimeMs = req.tripTimeMs,
            originName = req.originName, originLat = origin?.lat, originLng = origin?.lng,
            originPlace = req.originPlace, destPlace = dest, waypoints = req.waypoints,
            travelMode = req.mode, regionName = regionNameFor(id),
        )
        TripBundleStore.save(root, bundle)

        // Routes first (the map corridor is drawn around them); the place sheet, transit and
        // Street View run beside them, each on its own resource (sheet WebViews, the directions
        // WebView, plain HTTP tiles).
        val placeJob = async { savePlace(dir, req, onPieces) }
        val transitJob = async { saveTransit(req, started, onPieces) }
        val drives = saveDrive(req, onPieces)
        val back = saveWayBack(req, drives, onPieces)
        val walk = saveWalk(req, onPieces)
        val svJob = async { saveStreetView(dir, req, drives.firstOrNull(), onPieces) }
        val mapPiece = saveMap(id, req, drives + back, walk, onPieces)

        val (destFull, placeFile) = placeJob.await()
        val transit = transitJob.await()
        val panos = svJob.await()
        bundle = bundle.copy(
            destPlace = destFull,
            route = drives.firstOrNull(),
            driveRoutes = drives,
            returnRoutes = back,
            picture = if (hasPicture) PICTURE_FILE else null,
            walkRoute = walk,
            transit = transit,
            transitAsOfMs = started,
            placeFiles = listOfNotNull(placeFile),
            svPanoIds = panos,
            pieces = pieces,
            complete = true,
        )
        TripBundleStore.save(root, bundle)
        log("done id=$id in ${(System.currentTimeMillis() - started) / 1000}s map=${mapPiece.status} " +
            "bytes=${TripBundleStore.dirSizeBytes(root, id)} pieces=" +
            pieces.joinToString(" ") { "${it.kind}:${it.status}:${it.count}${it.reason?.let { r -> ":$r" } ?: ""}" })
        bundle
    }

    // ---- Place sheet ----------------------------------------------------------------------------

    private suspend fun savePlace(dir: File, req: Request, onPieces: (List<TripPiece>) -> Unit): Pair<Place, String?> {
        set(TripPiece(TripPieceKind.PLACE, TripPieceStatus.RUNNING), onPieces)
        val t0 = System.currentTimeMillis()
        return try {
            val (place, reviews) = withTimeoutOrNull(40_000) { host.fullPlace(req.dest) } ?: (req.dest to emptyList())
            val placesDir = File(dir, "places")
            val file = withContext(Dispatchers.IO) {
                // The bundle's own copy (never pruned with the viewed-places cache) and the viewed
                // copy the ordinary offline open reads.
                PlaceCache.save(placesDir, place, reviews)
                PlaceCache.save(host.placeCacheDir(), place, reviews)
                for (p in req.waypoints + listOfNotNull(req.originPlace)) {
                    val rec = PlaceCache.load(host.placeCacheDir(), p, Long.MAX_VALUE)
                    PlaceCache.save(placesDir, rec?.place ?: p, rec?.reviews.orEmpty())
                }
                PlaceCache.keyOf(place) + ".json"
            }
            // Photos ride Coil's disk cache, as for any viewed place: fetch them now and count the
            // ones that actually landed.
            val urls = place.photoUrls.take(MAX_PHOTOS)
            var photos = 0
            val loader = coil.Coil.imageLoader(context)
            for (u in urls) {
                val ok = withTimeoutOrNull(15_000) {
                    loader.execute(
                        coil.request.ImageRequest.Builder(context).data(u)
                            .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
                            .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                            .build(),
                    ) is coil.request.SuccessResult
                } == true
                if (ok) photos++
            }
            val hasDetails = place.hours.isNotEmpty() || place.phone != null || place.website != null || place.address != null || reviews.isNotEmpty()
            log("place: details=${hasDetails} reviews=${reviews.size} photos=$photos/${urls.size} in ${System.currentTimeMillis() - t0}ms")
            set(
                TripPiece(TripPieceKind.PLACE, if (hasDetails) TripPieceStatus.SAVED else TripPieceStatus.NO_DATA, count = photos, count2 = reviews.size),
                onPieces,
            )
            place to file
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log("place: FAILED $e")
            set(TripPiece(TripPieceKind.PLACE, TripPieceStatus.FAILED, reason = TripPieceReason.ERROR, detail = e.toString()), onPieces)
            req.dest to null
        }
    }

    // ---- Drive and walk ---------------------------------------------------------------------------

    private suspend fun saveDrive(req: Request, onPieces: (List<TripPiece>) -> Unit): List<Route> {
        val origin = req.origin ?: run {
            log("drive: SKIPPED no origin (no location fix)")
            set(TripPiece(TripPieceKind.DRIVE, TripPieceStatus.SKIPPED, reason = TripPieceReason.NO_ORIGIN), onPieces)
            return emptyList()
        }
        set(TripPiece(TripPieceKind.DRIVE, TripPieceStatus.RUNNING), onPieces)
        val t0 = System.currentTimeMillis()
        return try {
            val raw = withTimeout(60_000) {
                dataSource.directions(origin, req.dest.location, TravelMode.DRIVE, req.waypoints.map { it.location }, req.avoidTolls, req.avoidHighways, req.avoidFerries)
            }
            // A provisional Google alternate carries placeholder steps until it is named; name
            // every one now, while there is a network, so each saved route drives offline.
            val named = raw.take(MAX_DRIVES).map { r ->
                if (!r.provisional) r
                else withTimeoutOrNull(30_000) {
                    runCatching { dataSource.nameRoute(r, origin, req.dest.location, TravelMode.DRIVE, req.avoidTolls, req.avoidHighways, req.avoidFerries) }.getOrNull()
                } ?: r.copy(provisional = false)
            }
            log("drive: ${named.size} routes (${raw.count { it.provisional }} named now) steps=${named.map { r -> r.legs.sumOf { it.maneuvers.size } }} sources=${named.map { it.source }} in ${System.currentTimeMillis() - t0}ms")
            set(TripPiece(TripPieceKind.DRIVE, if (named.isEmpty()) TripPieceStatus.NO_DATA else TripPieceStatus.SAVED, count = named.size), onPieces)
            named
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) {
                log("drive: FAILED timeout")
                set(TripPiece(TripPieceKind.DRIVE, TripPieceStatus.FAILED, reason = TripPieceReason.TIMEOUT), onPieces)
                emptyList()
            } else throw e
        } catch (e: Throwable) {
            log("drive: FAILED $e")
            set(TripPiece(TripPieceKind.DRIVE, TripPieceStatus.FAILED, reason = TripPieceReason.ERROR, detail = e.toString()), onPieces)
            emptyList()
        }
    }

    /**
     * The way back: the same trip from the destination to the origin (stops reversed), named like
     * the outbound routes so each drives with no network. At most [TripBundles.MAX_RETURNS] routes,
     * one directions request plus one per route still provisional. A failure leaves the outbound
     * trip intact; the DRIVE piece's second count says how many return routes were kept.
     */
    private suspend fun saveWayBack(req: Request, drives: List<Route>, onPieces: (List<TripPiece>) -> Unit): List<Route> {
        val origin = req.origin ?: return emptyList()
        if (drives.isEmpty()) return emptyList()
        val t0 = System.currentTimeMillis()
        val from = req.dest.location
        return try {
            val raw = withTimeout(60_000) {
                dataSource.directions(from, origin, TravelMode.DRIVE, req.waypoints.reversed().map { it.location }, req.avoidTolls, req.avoidHighways, req.avoidFerries)
            }
            val named = raw.take(TripBundles.MAX_RETURNS).map { r ->
                if (!r.provisional) r
                else withTimeoutOrNull(30_000) {
                    runCatching { dataSource.nameRoute(r, from, origin, TravelMode.DRIVE, req.avoidTolls, req.avoidHighways, req.avoidFerries) }.getOrNull()
                } ?: r.copy(provisional = false)
            }
            log("wayback: ${named.size} routes (${raw.count { it.provisional }} provisional named) steps=${named.map { r -> r.legs.sumOf { it.maneuvers.size } }} in ${System.currentTimeMillis() - t0}ms")
            val d = pieces.firstOrNull { it.kind == TripPieceKind.DRIVE }
            if (d != null) set(d.copy(count2 = named.size), onPieces)
            named
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) { log("wayback: FAILED timeout"); emptyList() } else throw e
        } catch (e: Throwable) {
            log("wayback: FAILED $e")
            emptyList()
        }
    }

    private suspend fun saveWalk(req: Request, onPieces: (List<TripPiece>) -> Unit): Route? {
        val origin = req.origin ?: run {
            log("walk: SKIPPED no origin")
            set(TripPiece(TripPieceKind.WALK, TripPieceStatus.SKIPPED, reason = TripPieceReason.NO_ORIGIN), onPieces)
            return null
        }
        val dist = origin.distanceTo(req.dest.location)
        if (dist > TripBundles.MAX_WALK_M) {
            log("walk: SKIPPED ${dist.toInt()} m straight line is over ${TripBundles.MAX_WALK_M.toInt()}")
            set(TripPiece(TripPieceKind.WALK, TripPieceStatus.SKIPPED, reason = TripPieceReason.TOO_FAR), onPieces)
            return null
        }
        set(TripPiece(TripPieceKind.WALK, TripPieceStatus.RUNNING), onPieces)
        val t0 = System.currentTimeMillis()
        return try {
            val r = withTimeout(45_000) {
                dataSource.directions(origin, req.dest.location, TravelMode.WALK, req.waypoints.map { it.location })
            }.firstOrNull()
            log("walk: ${if (r == null) "none" else "1 route ${r.distanceMeters.toInt()} m ${r.legs.sumOf { it.maneuvers.size }} steps"} in ${System.currentTimeMillis() - t0}ms")
            set(TripPiece(TripPieceKind.WALK, if (r == null) TripPieceStatus.NO_DATA else TripPieceStatus.SAVED, count = if (r == null) 0 else 1), onPieces)
            r
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) {
                log("walk: FAILED timeout")
                set(TripPiece(TripPieceKind.WALK, TripPieceStatus.FAILED, reason = TripPieceReason.TIMEOUT), onPieces)
                null
            } else throw e
        } catch (e: Throwable) {
            log("walk: FAILED $e")
            set(TripPiece(TripPieceKind.WALK, TripPieceStatus.FAILED, reason = TripPieceReason.ERROR, detail = e.toString()), onPieces)
            null
        }
    }

    // ---- Transit ----------------------------------------------------------------------------------

    /**
     * The board at several departure slices: now, two and five hours on, and the last service of
     * the day, so the saved trip still has departures later on. Slices run one after another (the
     * directions page is one WebView, serialized), each bounded. "No data" means every slice was
     * answered with no itinerary; "failed" means no slice was answered at all.
     */
    private suspend fun saveTransit(req: Request, started: Long, onPieces: (List<TripPiece>) -> Unit): List<TransitItinerary> {
        val origin = req.origin ?: run {
            log("transit: SKIPPED no origin")
            set(TripPiece(TripPieceKind.TRANSIT, TripPieceStatus.SKIPPED, reason = TripPieceReason.NO_ORIGIN), onPieces)
            return req.transitSeen
        }
        set(TripPiece(TripPieceKind.TRANSIT, TripPieceStatus.RUNNING, pct = 0), onPieces)
        val base = (req.tripTimeMs ?: started) / 1000
        // The rest of the day: now, every two hours until local midnight (at most DAY_MAX_LATER of
        // them), and the last service. That is at most DAY_MAX_LATER + 2 requests per save.
        val dayEnd = TripBundles.dayEndSec(base * 1000, app.vela.core.util.PlaceZones.zoneFor(req.dest))
        val slices = ArrayList<Pair<String, Pair<Int, Long?>>>()
        // A pinned clock (the test dial) or a planned time makes "now" that time, like the chooser's own fetches.
        slices += "now" to (if (req.tripTimeMs != null) 1 to base else 0 to null)
        TripBundles.daySlices(base, dayEnd).forEach { slices += "+${(it - base) / 3600}h" to (1 to it) }
        slices += "last" to (3 to base)
        val got = ArrayList<List<TransitItinerary>>()
        got += req.transitSeen
        var answered = 0
        var timedOut = 0
        for ((i, s) in slices.withIndex()) {
            val (label, spec) = s
            val t0 = System.currentTimeMillis()
            val r = withTimeoutOrNull(SLICE_TIMEOUT_MS) { host.transitSlice(origin, req.dest.location, spec.first, spec.second) }
            if (r == null) {
                timedOut++
                log("transit slice $label: TIMEOUT after ${System.currentTimeMillis() - t0}ms")
            } else {
                val (list, how) = r
                if (!how.startsWith("failed")) answered++
                got += list
                log("transit slice $label: ${list.size} itineraries ($how) first=${list.firstOrNull()?.departureText} in ${System.currentTimeMillis() - t0}ms")
            }
            set(TripPiece(TripPieceKind.TRANSIT, TripPieceStatus.RUNNING, count = TripBundles.mergeTransit(got).size, pct = (i + 1) * 100 / slices.size), onPieces)
        }
        val merged = TripBundles.mergeTransit(got)
        val status = when {
            merged.isNotEmpty() -> TripPieceStatus.SAVED
            answered > 0 -> TripPieceStatus.NO_DATA
            host.googleOff() -> TripPieceStatus.NO_DATA
            else -> TripPieceStatus.FAILED
        }
        log("transit: ${merged.size} itineraries, ${TripBundles.departures(merged)} departures, answered=$answered timedOut=$timedOut -> $status")
        set(
            TripPiece(
                TripPieceKind.TRANSIT, status, count = merged.size, count2 = TripBundles.departures(merged),
                reason = if (status == TripPieceStatus.FAILED) (if (timedOut == slices.size) TripPieceReason.TIMEOUT else TripPieceReason.ERROR) else null,
            ),
            onPieces,
        )
        return merged
    }

    // ---- Street View ------------------------------------------------------------------------------

    /** The panorama at the destination (and at each stop), plus the last turns of the drive when
     *  room is left, so the arrival can be looked at offline. */
    private suspend fun saveStreetView(dir: File, req: Request, drive: Route?, onPieces: (List<TripPiece>) -> Unit): List<String> {
        if (host.photosOff()) {
            // "Load photos" off or Low data: the panoramas are pictures too (each is 32 tile requests).
            log("streetview: SKIPPED photos are off")
            set(TripPiece(TripPieceKind.STREET_VIEW, TripPieceStatus.SKIPPED, reason = TripPieceReason.PHOTOS_OFF), onPieces)
            return emptyList()
        }
        if (host.googleOff()) {
            log("streetview: SKIPPED without Google")
            set(TripPiece(TripPieceKind.STREET_VIEW, TripPieceStatus.SKIPPED, reason = TripPieceReason.GOOGLE_OFF), onPieces)
            return emptyList()
        }
        set(TripPiece(TripPieceKind.STREET_VIEW, TripPieceStatus.RUNNING), onPieces)
        val svDir = File(dir, "sv")
        // Targets: the destination first (by Google's own pano id when the place has one), then
        // the stops, then the last two turns before arriving.
        data class Target(val label: String, val at: LatLng, val panoId: String?, val street: String?)
        val targets = ArrayList<Target>()
        fun streetOf(p: Place) = listOfNotNull(p.address, p.name).firstOrNull { app.vela.core.data.google.StreetViewParser.streetOf(it) != null }
        targets += Target("dest", req.dest.location, req.dest.svPanoId, streetOf(req.dest))
        // Where the route meets the street at the destination: the lookup's 50 m radius misses a
        // place set back from the road (a store behind its parking lot), and this point is on it.
        drive?.polyline?.lastOrNull()?.takeIf { it.distanceTo(req.dest.location) > 25 }?.let { targets += Target("arrive", it, null, null) }
        req.waypoints.forEach { targets += Target("stop", it.location, it.svPanoId, streetOf(it)) }
        drive?.legs?.lastOrNull()?.maneuvers
            ?.filter { it.type != app.vela.core.model.ManeuverType.ARRIVE && it.type != app.vela.core.model.ManeuverType.DEPART }
            ?.takeLast(2)?.reversed()
            ?.forEach { m -> if (m.location.distanceTo(req.dest.location) > 60) targets += Target("turn", m.location, null, null) }
        val ids = ArrayList<String>()
        var noCoverage = 0
        var failed = 0
        // The bundle's copy and the viewed-panorama cache, which the viewer reads.
        fun keep(pano: StreetViewPano, jpeg: ByteArray) {
            StreetViewCache.saveMeta(svDir, pano)
            StreetViewCache.saveImage(svDir, pano.panoId, jpeg)
            StreetViewCache.saveMeta(host.svCacheDir(), pano)
            StreetViewCache.saveImage(host.svCacheDir(), pano.panoId, jpeg)
        }
        // A panorama the viewer already kept (a look at the place) is copied, never fetched again.
        fun reuse(panoId: String): Boolean = run {
            val meta = StreetViewCache.loadMeta(host.svCacheDir(), panoId) ?: return@run false
            val jpeg = StreetViewCache.loadImage(host.svCacheDir(), panoId) ?: return@run false
            StreetViewCache.saveMeta(svDir, meta)
            StreetViewCache.saveImage(svDir, panoId, jpeg)
            true
        }
        for (t in targets.take(TripBundles.MAX_PANOS)) {
            val t0 = System.currentTimeMillis()
            try {
                if (t.panoId != null && withContext(Dispatchers.IO) { reuse(t.panoId) } && t.panoId !in ids) {
                    ids += t.panoId
                    log("streetview ${t.label}: pano ${t.panoId.take(8)} reused from the viewed cache")
                    continue
                }
                val pano = withTimeout(30_000) {
                    t.panoId?.let { dataSource.streetViewByPano(it) } ?: dataSource.streetView(t.at, preferStreet = t.street)
                }
                if (pano == null) {
                    noCoverage++
                    log("streetview ${t.label}: no coverage in ${System.currentTimeMillis() - t0}ms")
                    continue
                }
                if (pano.panoId in ids) continue
                if (withContext(Dispatchers.IO) { reuse(pano.panoId) }) {
                    ids += pano.panoId
                    log("streetview ${t.label}: pano ${pano.panoId.take(8)} reused from the viewed cache")
                    continue
                }
                val bmp = withTimeout(90_000) { app.vela.streetview.StreetViewTiles.load(dataSource, pano) }
                if (bmp == null) {
                    failed++
                    log("streetview ${t.label}: tiles failed for ${pano.panoId.take(8)}")
                    continue
                }
                val bytes = withContext(Dispatchers.IO) {
                    val out = java.io.ByteArrayOutputStream()
                    val ok = bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
                    runCatching { bmp.recycle() }
                    if (!ok) return@withContext 0
                    val jpeg = out.toByteArray()
                    keep(pano, jpeg)
                    jpeg.size
                }
                if (bytes > 0) ids += pano.panoId else failed++
                log("streetview ${t.label}: pano ${pano.panoId.take(8)} ${bytes / 1024} KB in ${System.currentTimeMillis() - t0}ms")
                set(TripPiece(TripPieceKind.STREET_VIEW, TripPieceStatus.RUNNING, count = ids.size), onPieces)
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    failed++
                    log("streetview ${t.label}: TIMEOUT after ${System.currentTimeMillis() - t0}ms")
                } else throw e
            } catch (e: Throwable) {
                failed++
                log("streetview ${t.label}: FAILED $e")
            }
        }
        val pic = savePicture(dir, req)
        val status = when {
            ids.isNotEmpty() || pic -> TripPieceStatus.SAVED
            failed == 0 -> TripPieceStatus.NO_DATA
            else -> TripPieceStatus.FAILED
        }
        log("streetview: ${ids.size} saved, $noCoverage without coverage, $failed failed, picture=$pic -> $status")
        set(TripPiece(TripPieceKind.STREET_VIEW, status, count = ids.size, count2 = if (pic) 1 else 0, reason = if (status == TripPieceStatus.FAILED) TripPieceReason.ERROR else null), onPieces)
        return ids
    }

    /** The destination's one street picture, saved as [PICTURE_FILE]
     *  in the bundle folder; the saved trip's place sheet shows it offline. False when none was cut. */
    private suspend fun savePicture(dir: File, req: Request): Boolean {
        val t0 = System.currentTimeMillis()
        val got = try {
            withTimeoutOrNull(45_000) { host.destPicture(req.dest) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log("picture: FAILED $e"); null
        }
        if (got == null) { log("picture: none in ${System.currentTimeMillis() - t0}ms"); return false }
        withContext(Dispatchers.IO) { dir.mkdirs(); File(dir, PICTURE_FILE).writeBytes(got) }
        hasPicture = true
        log("picture: ${got.size / 1024} KB in ${System.currentTimeMillis() - t0}ms")
        return true
    }

    // ---- Map --------------------------------------------------------------------------------------

    /**
     * The offline map: a band along every saved route (boxes every few hundred meters, so a
     * diagonal trip does not pull the whole rectangle) plus the destination's neighborhood, at
     * street zooms, and the whole trip's rectangle at overview zooms, in one MapLibre region
     * through the same store the "download this area" save uses. Capped at [TripBundles.MAX_TILES]
     * by lowering the deepest zoom; on a metered link a corridor over [TripBundles.METERED_MAX_MB]
     * waits for Wi-Fi (every other piece is still saved).
     */
    private suspend fun saveMap(id: String, req: Request, drives: List<Route>, walk: Route?, onPieces: (List<TripPiece>) -> Unit): TripPiece {
        val plan = mapPlan(drives.map { it.polyline } + listOfNotNull(walk?.polyline), req.dest.location, req.origin)
        val (corridor, overview, maxZ, tiles) = plan
        val estMb = plan.estMb
        val ovMax = OVERVIEW_MAX_Z
        log("map: ${corridor.size} corridor boxes, z${OVERVIEW_MIN_Z}-$ovMax overview + z${ovMax + 1}-$maxZ corridor = $tiles tiles (~${estMb.toInt()} MB est)")
        if (tiles > TripBundles.MAX_TILES) {
            val p = TripPiece(TripPieceKind.MAP, TripPieceStatus.SKIPPED, count = tiles, reason = TripPieceReason.TOO_LARGE)
            set(p, onPieces); return p
        }
        if (host.isMetered() && estMb > TripBundles.METERED_MAX_MB) {
            log("map: SKIPPED metered link, ~${estMb.toInt()} MB")
            val p = TripPiece(TripPieceKind.MAP, TripPieceStatus.SKIPPED, count = tiles, reason = TripPieceReason.WIFI_ONLY)
            set(p, onPieces); return p
        }
        set(TripPiece(TripPieceKind.MAP, TripPieceStatus.RUNNING, pct = 0), onPieces)
        val t0 = System.currentTimeMillis()
        val name = regionNameFor(id)
        // Two definitions in one region are not possible, so the overview is its own small region
        // under the same name prefix; both are deleted with the trip.
        val ovResult = app.vela.offline.OfflineMaps.awaitDownload(
            context, host.styleUri(), app.vela.offline.OfflineMaps.boxesGeometry(overview),
            OVERVIEW_MIN_Z.toDouble(), ovMax.toDouble(), "$name:overview",
            onCreated = { region = it }, onProgress = { _ -> },
        )
        log("map overview: ${ovResult.reason} ${ovResult.tiles} tiles ${ovResult.bytes / 1024} KB")
        val result = app.vela.offline.OfflineMaps.awaitDownload(
            context, host.styleUri(), app.vela.offline.OfflineMaps.boxesGeometry(corridor), (ovMax + 1).toDouble(), maxZ.toDouble(), name,
            onCreated = { region = it },
            onProgress = { pct -> set(TripPiece(TripPieceKind.MAP, TripPieceStatus.RUNNING, pct = pct), onPieces) },
        )
        region = null
        val totalTiles = result.tiles + ovResult.tiles
        // The overview shares the corridor's style, sprite and glyphs (stored once), so only its
        // tiles add to what the trip takes.
        val totalBytes = result.bytes + ovResult.tileBytes
        log("map: ${result.reason} ${totalTiles} tiles ${totalBytes / 1024} KB errors=${result.errors} in ${(System.currentTimeMillis() - t0) / 1000}s")
        val p = when (result.reason) {
            app.vela.offline.OfflineMaps.DoneReason.SAVED -> TripPiece(TripPieceKind.MAP, TripPieceStatus.SAVED, count = totalTiles, bytes = totalBytes)
            app.vela.offline.OfflineMaps.DoneReason.TOO_LARGE -> TripPiece(TripPieceKind.MAP, TripPieceStatus.SKIPPED, count = totalTiles, reason = TripPieceReason.TOO_LARGE)
            app.vela.offline.OfflineMaps.DoneReason.FAILED -> TripPiece(
                TripPieceKind.MAP, TripPieceStatus.FAILED, count = totalTiles, bytes = totalBytes,
                reason = if (result.stalled) TripPieceReason.TIMEOUT else TripPieceReason.ERROR, detail = result.error,
            )
        }
        set(p, onPieces)
        return p
    }

    companion object {
        const val TAG = "VelaTrip"
        const val MAX_DRIVES = 3
        const val MAX_PHOTOS = 12
        const val PICTURE_FILE = "pic.jpg"
        const val SLICE_TIMEOUT_MS = 45_000L
        const val CORRIDOR_HALF_M = 700.0
        const val CORRIDOR_STEP_M = 500.0
        const val DEST_HALF_M = 1_500.0
        const val OVERVIEW_MIN_Z = 5
        const val OVERVIEW_MAX_Z = 11
        /** OpenFreeMap's vector tiles stop at z14 (the map overzooms them), so a deeper zoom adds no
         *  tile and only inflated the estimate (a 100 km trip: 1,845 tiles estimated, 276 stored). */
        const val STREET_MAX_Z = 14
        /** Average vector tile with its share of style, glyph and sprite resources, for the estimate. */
        const val TILE_KB = 45.0

        fun regionNameFor(id: String) = "trip:$id"

        /** The street-zoom map area of a trip: a band along its routes and the destination's
         *  neighborhood (also what the offline map pick tests a view against). */
        fun corridorOf(lines: List<List<LatLng>>, dest: LatLng): List<DoubleArray> {
            // The boxes may touch but not part. With at most 400 for all lines together a 565 km drive (5 lines with its alternates and way back)
            // had one 1.4 km box every 7 km, and half of the road had no street map offline.
            val touching = kotlin.math.ceil(lines.sumOf { TripBundles.pathLength(it) } / (2 * CORRIDOR_HALF_M)).toInt()
            return TripBundles.corridorBoxes(lines, CORRIDOR_HALF_M, CORRIDOR_STEP_M, maxBoxes = maxOf(400, touching)) + listOf(TripBundles.boxAround(dest, DEST_HALF_M))
        }

        /** What a trip's map would take: the tiles along [lines] and of the whole trip's rectangle, and about how many MB they are. */
        data class MapPlan(val corridor: List<DoubleArray>, val overview: List<DoubleArray>, val maxZ: Int, val tiles: Int) {
            val estMb: Double get() = tiles * TILE_KB / 1024.0
        }

        fun mapPlan(lines: List<List<LatLng>>, dest: LatLng, origin: LatLng?): MapPlan {
            val corridor = corridorOf(lines, dest)
            val all = lines.flatten() + dest + listOfNotNull(origin)
            val overview = listOf(doubleArrayOf(all.minOf { it.lat }, all.minOf { it.lng }, all.maxOf { it.lat }, all.maxOf { it.lng }))
            val ovTiles = TripBundles.tiles(overview, OVERVIEW_MIN_Z, OVERVIEW_MAX_Z)
            val maxZ = TripBundles.fitMaxZoom(corridor, OVERVIEW_MAX_Z + 1, STREET_MAX_Z, TripBundles.MAX_TILES - ovTiles)
            return MapPlan(corridor, overview, maxZ, ovTiles + TripBundles.tiles(corridor, OVERVIEW_MAX_Z + 1, maxZ))
        }

        fun corridorOf(b: TripBundle): List<DoubleArray> =
            corridorOf((b.drives + b.returnRoutes).map { it.polyline } + listOfNotNull(b.walkRoute?.polyline), b.destPlace.location)

        fun log(msg: String) { Log.i(TAG, msg) }
    }
}

/** The save card's state: one row per piece, and whether the save has finished. */
data class TripSaveUi(
    val id: String,
    val name: String,
    val pieces: List<TripPiece>,
    val done: Boolean = false,
    val canceled: Boolean = false,
) {
    val pct: Int get() = TripBundles.overallPct(pieces)
}

/** One row of the saved-trips list. */
data class SavedTripRow(
    val id: String,
    val name: String,
    val destName: String,
    val sizeBytes: Long,
    val tileBytes: Long,
    val createdAtMs: Long,
    val pieces: List<TripPiece>,
    val complete: Boolean,
)
