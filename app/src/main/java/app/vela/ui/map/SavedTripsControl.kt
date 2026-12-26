package app.vela.ui.map

import android.content.Context
import app.vela.R
import app.vela.core.data.CachedPlace
import app.vela.core.data.MapDataSource
import app.vela.core.data.PlaceCache
import app.vela.core.data.StreetViewCache
import app.vela.core.data.TripBundleStore
import app.vela.core.data.TripBundles
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.StreetViewPano
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TravelMode
import app.vela.core.model.TripBundle
import app.vela.core.model.TripPieceKind
import app.vela.core.model.TripPieceStatus
import app.vela.core.model.distanceTo
import app.vela.ui.formatDuration
import app.vela.ui.place.LongDriveOffer
import app.vela.ui.place.TripOffer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Saved trips (SPEC 5.14): one tap keeps a place, the ways there, its departures, Street View and the map along the way.
 * Offline the ordinary place sheet, route chooser and Street View read the saved copies back. [TripSaver] does the saving.
 */
internal class SavedTripsControl(
    private val context: Context,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MapUiState>,
    private val dataSource: MapDataSource,
    private val host: TripSaver.Host,
    private val env: Env,
) {
    /** What only the view model can do. */
    interface Env {
        fun offline(): Boolean
        fun showStatus(text: String)
        fun flashStatus(text: String)
        fun stickyAvoid(): Triple<Boolean, Boolean, Boolean>
        fun stickyTravelMode(): TravelMode
        fun publishModeEta(key: String, mode: TravelMode, text: String)
        fun dropRouteFetch()
        /** Opens [dest] with its directions in [mode]. */
        fun openTrip(dest: Place, mode: TravelMode)
        fun route(mode: TravelMode)
        fun swapDirections()
    }

    private fun root(): File = File(context.filesDir, "tripbundles")
    @Volatile private var trips: List<TripBundle> = emptyList()
    @Volatile private var mapBoxes: List<DoubleArray> = emptyList()
    private var saveJob: Job? = null
    /** The trip opened from the list: its data serves the chooser while offline. */
    private var opened: TripBundle? = null

    private val download: () -> Unit = ::saveFromChooser
    private val stop: () -> Unit = ::cancel
    private val seen: () -> Unit = { dismiss() }

    init {
        // The open directions' trip, for the "Download offline maps" card of a long drive.
        scope.launch { state.map(::offerOf).distinctUntilChanged().collect { LongDriveOffer.offer.value = it } }
    }

    private fun offerOf(st: MapUiState): TripOffer? {
        if (!st.directionsOpen) return null
        // Reversed directions end where they began: the same end [saveTo] takes.
        val name = if (st.directionsReversed) st.directionsOrigin?.name ?: context.getString(R.string.mapscreen_your_location) else st.selected?.name ?: return null
        val at = if (st.directionsReversed) st.directionsOrigin?.location ?: st.myLocation else st.selected?.location
        return TripOffer(
            destName = name, dest = at?.let { LatLng(Math.round(it.lat * 1000) / 1000.0, Math.round(it.lng * 1000) / 1000.0) },
            tripSaved = st.savedTrips.any { it.complete && it.destName == name }, offline = st.offline, save = st.tripSave,
            onDownload = download, onCancel = stop, onSeen = seen,
        )
    }

    fun mapCovers(p: LatLng?): Boolean = p != null && mapBoxes.any { b -> p.lat in b[0]..b[2] && p.lng in b[1]..b[3] }

    /** The chooser was left: an opened trip no longer answers for the next one. */
    fun leave() { opened = null }

    /** Where the saved trips go, for the search page. */
    fun places(): List<Place> = trips.map { it.destPlace }

    /** The saved copy of [p] in any trip. */
    fun placeRecord(p: Place): CachedPlace? =
        trips.firstNotNullOfOrNull { PlaceCache.load(File(TripBundleStore.bundleDir(root(), it.id), "places"), p, Long.MAX_VALUE) }

    private fun panoDirs() = trips.map { File(TripBundleStore.bundleDir(root(), it.id), "sv") }

    /** A saved panorama, by its id or the nearest to [near]. */
    fun pano(panoId: String?, near: LatLng?): StreetViewPano? = panoDirs().let { dirs ->
        panoId?.let { id -> dirs.firstNotNullOfOrNull { StreetViewCache.loadMeta(it, id) } } ?: near?.let { at -> dirs.firstNotNullOfOrNull { StreetViewCache.nearest(it, at) } }
    }

    fun panoImage(panoId: String): ByteArray? = panoDirs().firstNotNullOfOrNull { StreetViewCache.loadImage(it, panoId) }

    /** The street picture saved with a trip to [at]. */
    fun picture(at: LatLng): File? = trips.firstOrNull { it.picture != null && it.destPlace.location.distanceTo(at) <= TripBundles.DEST_MATCH_M }
        ?.let { File(TripBundleStore.bundleDir(root(), it.id), it.picture!!) }?.takeIf { it.exists() }

    fun deleteAll() {
        trips.forEach { deleteFiles(it.id) }
        LongDriveOffer.setHidden(context, false)
        opened = null
        refresh()
    }

    fun refresh() {
        scope.launch(Dispatchers.IO) {
            val root = root()
            val list = TripBundleStore.list(root)
            trips = list
            mapBoxes = list.filter { it.piece(TripPieceKind.MAP)?.status == TripPieceStatus.SAVED }
                .flatMap { TripSaver.corridorOf(it) }
            val rows = list.map { b ->
                SavedTripRow(
                    id = b.id, name = b.name, destName = b.destPlace.name,
                    sizeBytes = TripBundleStore.dirSizeBytes(root, b.id),
                    tileBytes = b.piece(TripPieceKind.MAP)?.bytes ?: 0L,
                    createdAtMs = b.createdAtMs, pieces = b.pieces, complete = b.complete,
                )
            }
            state.update { it.copy(savedTrips = rows) }
        }
    }

    /** Place sheet "Save trip": the trip from where you are (or the chooser's start) to [place]. */
    fun saveTo(place: Place) {
        LongDriveOffer.setHidden(context, false) // a Save trip brings a dismissed card back
        val st = state.value
        val chooser = st.directionsOpen && st.selected?.id == place.id
        if (chooser && st.directionsReversed) {
            // Reversed chooser: the selected place is where the trip STARTS; the picked origin (null = your location) is where it ends.
            val end = st.directionsOrigin
                ?: st.myLocation?.let { Place(id = "me", name = context.getString(R.string.mapscreen_your_location), location = it) }
                ?: return
            start(
                dest = end, waypoints = st.directionsWaypoints, originPlace = st.selected, origin = st.selected?.location,
                mode = st.travelMode,
                transitSeen = if (st.travelMode == TravelMode.TRANSIT) st.transit else emptyList(),
                replacesId = null,
            )
            return
        }
        start(
            dest = if (st.selected?.id == place.id) st.selected ?: place else place,
            waypoints = if (chooser) st.directionsWaypoints else emptyList(),
            originPlace = if (chooser) st.directionsOrigin else null,
            origin = (if (chooser) st.directionsOrigin?.location else null) ?: st.myLocation,
            mode = if (chooser) st.travelMode else env.stickyTravelMode(),
            transitSeen = if (chooser && st.travelMode == TravelMode.TRANSIT) st.transit else emptyList(),
            replacesId = null,
        )
    }

    /** Route chooser "Save trip": what the chooser shows. */
    fun saveFromChooser() {
        val sel = state.value.selected ?: return
        saveTo(sel)
    }

    /** Saved trips list "Update": save the same trip again; the old copy goes once the new one is in. */
    fun saveAgain(id: String) {
        scope.launch {
            val b = withContext(Dispatchers.IO) { TripBundleStore.load(root(), id) } ?: return@launch
            start(
                dest = b.destPlace, waypoints = b.waypoints, originPlace = b.originPlace,
                origin = b.origin ?: state.value.myLocation, mode = b.travelMode,
                transitSeen = emptyList(), replacesId = id,
            )
        }
    }

    private fun start(
        dest: Place,
        waypoints: List<Place>,
        originPlace: Place?,
        origin: LatLng?,
        mode: TravelMode,
        transitSeen: List<TransitItinerary>,
        replacesId: String?,
    ) {
        if (env.offline()) { env.showStatus(context.getString(R.string.trip_need_online)); return }
        if (saveJob?.isActive == true) { env.showStatus(context.getString(R.string.trip_busy)); return }
        val root = root()
        val used = TripBundleStore.totalSizeBytes(root)
        if (used > TripBundleStore.MAX_TOTAL_BYTES) {
            env.showStatus(context.getString(R.string.trip_storage_full, fmtBytes(used)))
            return
        }
        val now = System.currentTimeMillis()
        val originName = originPlace?.name ?: context.getString(R.string.mapscreen_your_location)
        val id = TripBundles.idFor(now, originName, dest.name)
        val name = context.getString(R.string.trip_name, originName, dest.name)
        val (avTolls, avHighways, avFerries) = env.stickyAvoid()
        val req = TripSaver.Request(
            dest = dest, waypoints = waypoints, originPlace = originPlace, origin = origin,
            originName = originName, mode = mode, tripTimeMs = app.vela.ui.DemoClock.epochSec()?.times(1000L), transitSeen = transitSeen,
            avoidTolls = avTolls, avoidHighways = avHighways, avoidFerries = avFerries, replacesId = replacesId,
        )
        val saver = TripSaver(context, dataSource, host)
        state.update { it.copy(tripSave = TripSaveUi(id, dest.name, TripBundles.initialPieces())) }
        val label = context.getString(R.string.trip_save)
        saveJob = app.vela.download.DownloadWork.scope.launch {
            app.vela.download.DownloadService.begin(context, label)
            try {
                val bundle = saver.save(root, id, name, req) { pieces ->
                    state.update { st -> st.tripSave?.takeIf { it.id == id }?.let { st.copy(tripSave = it.copy(pieces = pieces)) } ?: st }
                }
                if (replacesId != null && replacesId != id) withContext(Dispatchers.Main) { deleteFiles(replacesId) }
                state.update { st -> st.copy(tripSave = st.tripSave?.takeIf { it.id == id }?.copy(pieces = bundle.pieces, done = true) ?: st.tripSave) }
                refresh()
            } catch (e: kotlinx.coroutines.CancellationException) {
                TripSaver.log("canceled id=$id")
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { deleteFiles(id) }
                state.update { st -> if (st.tripSave?.id == id) st.copy(tripSave = null) else st }
                throw e
            } catch (e: Throwable) {
                TripSaver.log("save crashed id=$id $e")
                state.update { st -> st.copy(tripSave = st.tripSave?.takeIf { it.id == id }?.copy(done = true) ?: st.tripSave) }
                refresh()
            } finally {
                app.vela.download.DownloadService.end(context, label)
            }
        }
    }

    fun cancel() {
        saveJob?.cancel()
        saveJob = null
    }

    /** Close the finished save card. */
    fun dismiss() = state.update { if (it.tripSave?.done == true) it.copy(tripSave = null) else it }

    /** The bundle folder and the trip's map regions (the corridor and its overview). */
    private fun deleteFiles(id: String) {
        runCatching { TripBundleStore.delete(root(), id) }
        app.vela.offline.OfflineMaps.deleteByPrefix(context, TripSaver.regionNameFor(id))
    }

    fun delete(id: String) {
        deleteFiles(id)
        if (opened?.id == id) opened = null
        refresh()
        env.flashStatus(context.getString(R.string.trip_deleted))
    }

    /** Open a saved trip: the place sheet and the chooser on the mode it was saved with. Offline,
     *  every mode it holds is served from the saved copy (see [serve]). */
    fun open(id: String, wayBack: Boolean = false) {
        scope.launch {
            val b = withContext(Dispatchers.IO) { TripBundleStore.load(root(), id) } ?: return@launch
            opened = b
            val mode = when {
                b.travelMode == TravelMode.TRANSIT && b.transit.isNotEmpty() -> TravelMode.TRANSIT
                b.travelMode == TravelMode.WALK && b.walkRoute != null -> TravelMode.WALK
                b.drives.isNotEmpty() -> TravelMode.DRIVE
                b.transit.isNotEmpty() -> TravelMode.TRANSIT
                b.walkRoute != null -> TravelMode.WALK
                else -> b.travelMode
            }
            env.openTrip(b.destPlace, mode)
            if (wayBack && b.returnRoutes.isNotEmpty()) {
                // From the saved destination back to where the trip began, whatever the phone's own position.
                val o = b.originPlace ?: b.origin?.let { Place(id = "trip-origin:${b.id}", name = b.originName, location = it) }
                if (o != null) {
                    state.update { it.copy(directionsOrigin = o, travelMode = TravelMode.DRIVE) }
                    env.swapDirections()
                    return@launch
                }
            }
            if (b.originPlace != null) {
                state.update { it.copy(directionsOrigin = b.originPlace) }
                env.route(state.value.travelMode)
            }
        }
    }

    /**
     * Serve [mode]'s saved data to the chooser when offline: the trip opened from the list, else a
     * saved trip to this destination (and, for a route, from near here). False = nothing saved
     * for it, and the normal path (the on-device router) runs.
     */
    fun serve(mode: TravelMode, origin: LatLng, dest: LatLng, etaKey: String): Boolean {
        if (!env.offline()) {
            return false
        }
        val s = state.value
        val selId = s.selected?.id
        // The way back: a drive from a saved trip's destination to its origin runs on the return routes saved with it.
        if (mode == TravelMode.DRIVE) {
            val back = TripBundles.matchReturn(trips, origin, dest)
            if (back != null) {
                val savedWhen = android.text.format.DateUtils.getRelativeTimeSpanString(back.createdAtMs).toString()
                back.returnRoutes.firstOrNull()?.let { r -> env.publishModeEta(etaKey, TravelMode.DRIVE, formatDuration(r.durationInTrafficSeconds ?: r.durationSeconds)) }
                env.dropRouteFetch()
                state.update {
                    it.copy(
                        routes = back.returnRoutes, activeRoute = back.returnRoutes.first(), transit = emptyList(), transitLoading = false,
                    )
                }
                env.showStatus(context.getString(R.string.trip_served_back, savedWhen))
                TripSaver.log("served way back from saved trip: ${back.returnRoutes.size} route(s)")
                return true
            }
        }
        val b = opened?.takeIf { it.destPlace.id == selId || it.destPlace.location.distanceTo(dest) <= TripBundles.DEST_MATCH_M }
            ?: TripBundles.matchFor(trips, dest, selId, origin, requireOrigin = mode != TravelMode.TRANSIT)
            ?: return false
        val savedWhen = android.text.format.DateUtils.getRelativeTimeSpanString(b.createdAtMs).toString()
        // The chips: every mode the trip carries shows its saved time.
        b.drives.firstOrNull()?.let { r -> env.publishModeEta(etaKey, TravelMode.DRIVE, formatDuration(r.durationInTrafficSeconds ?: r.durationSeconds)) }
        b.walkRoute?.let { r -> env.publishModeEta(etaKey, TravelMode.WALK, formatDuration(r.durationSeconds)) }
        when (mode) {
            TravelMode.DRIVE, TravelMode.WALK -> {
                val routes = if (mode == TravelMode.DRIVE) b.drives else listOfNotNull(b.walkRoute)
                if (routes.isEmpty()) return false
                env.dropRouteFetch()
                state.update {
                    it.copy(
                        routes = routes, activeRoute = routes.first(), transit = emptyList(), transitLoading = false,
                    )
                }
                env.showStatus(context.getString(R.string.trip_served, savedWhen))
                TripSaver.log("served $mode from saved trip: ${routes.size} route(s)")
                return true
            }
            TravelMode.TRANSIT -> {
                if (b.transit.isEmpty()) return false
                val (shown, passed) = TripBundles.transitToShow(b.transit, app.vela.ui.DemoClock.nowSec())
                shown.firstOrNull()?.durationText?.let { env.publishModeEta(etaKey, TravelMode.TRANSIT, it) }
                state.update {
                    it.copy(
                        routes = emptyList(), activeRoute = null, transit = shown, transitLoading = false, transitPreview = null,
                    )
                }
                env.showStatus(if (passed) context.getString(R.string.trip_transit_passed) else context.getString(R.string.trip_served, savedWhen))
                TripSaver.log("served TRANSIT from saved trip: ${shown.size} of ${b.transit.size} itineraries, passed=$passed")
                return true
            }
            else -> return false
        }
    }

    private fun fmtBytes(b: Long): String =
        if (b < 1024 * 1024) "${b / 1024} KB" else String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)
}
