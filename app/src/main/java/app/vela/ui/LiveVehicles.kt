package app.vela.ui

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.widget.Toast
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.data.OpenServiceDials
import app.vela.core.data.transit.FeedCatalog
import app.vela.core.model.LatLng
import app.vela.ui.map.transit3d.IdlePass
import app.vela.ui.map.transit3d.Transit3d
import app.vela.core.transit.FeedClockSkew
import app.vela.core.transit.LeftHandTraffic
import app.vela.core.transit.LineLabel
import app.vela.core.transit.TrackMatch
import app.vela.core.transit.VehiclePlacement
import app.vela.ui.VehicleColors.RAIL_MODES
import app.vela.ui.VehicleColors.UNKNOWN_COLOR
import app.vela.ui.VehicleColors.modeColor
import app.vela.ui.VehicleColors.modeDefaultColor
import app.vela.ui.VehicleFeedReader.HttpError
import app.vela.ui.VehicleFeedReader.fetch
import app.vela.ui.VehicleFeedReader.fetchText
import app.vela.ui.VehicleFeedReader.parseTransitSegments
import app.vela.ui.VehicleFeedReader.parseVehicles
import app.vela.ui.VehicleFeedReader.retryAfterMs
import app.vela.ui.VehicleSchedule.INDEX_FAIL_RETRY_MS
import app.vela.ui.VehicleSchedule.STATIC_ZIP_MAX_BYTES
import app.vela.ui.VehicleSchedule.builtFrom
import app.vela.ui.VehicleSchedule.loadIndex
import app.vela.ui.VehicleSchedule.loadRoutes
import app.vela.ui.VehicleSchedule.loadShapes
import app.vela.ui.VehicleSchedule.meteredTooBig
import app.vela.ui.VehicleSchedule.preferDirect
import app.vela.ui.VehicleSchedule.refreshMark
import app.vela.ui.VehicleSchedule.refreshWaitMs
import app.vela.ui.VehicleSchedule.replaceFile
import app.vela.ui.VehicleSchedule.routesFile
import app.vela.ui.VehicleSchedule.scheduleStale
import app.vela.ui.VehicleSchedule.shapesFile
import app.vela.ui.VehicleSchedule.staticUrls
import app.vela.ui.VehicleSchedule.zipCapBytes
import app.vela.ui.VehicleTrack.CORRECTION_DECAY_S
import app.vela.ui.VehicleTrack.MAX_SPEED_MPS
import app.vela.ui.VehicleTrack.PREDICT_CAP_S
import app.vela.ui.VehicleTrack.SHAPE_SNAP_M
import app.vela.ui.VehicleTrack.haversine
import app.vela.ui.VehicleTrack.pointAtDistanceInto
import app.vela.ui.VehicleTrack.predictSpeed
import app.vela.ui.VehicleTrack.predictedDistance
import app.vela.ui.VehicleTrack.projectOntoShape
import app.vela.ui.VehicleTrack.shapePasses
import app.vela.ui.VehicleTrack.smoothstep
import app.vela.ui.VehicleTrack.trackLengths
import java.io.File
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature


/**
 * Buses, trams, trains and ferries moving on the map (SPEC 8, Moving vehicles), while [MovingTransitLayer] is on.
 *
 * Two sources. The agencies' own GTFS-Realtime VehiclePositions feeds are GPS fixes: [VehicleCatalog] knows about 600 of them and picks the ones
 * in view. Where none covers the view, or for the kinds of vehicle a feed lacks, Transitous gives each run's legs between two stops with
 * their live or timetable times.
 *
 * A live feed names a vehicle only by its trip. [VehicleSchedule] reads the line, its color and the route's shape out of the agency's schedule,
 * once a week; until it lands the vehicles move without a name.
 *
 * Motion: a feed changes about every 30 s. A vehicle on a known shape is driven along it at the speed of its last fixes, and the difference
 * a new fix brings melts away over a few seconds; one without a shape glides to its new fix. Nothing jumps.
 *
 * Cost: the sources get GeoJSON text written into reused builders ([VehicleJson]), only as often as a vehicle can move a visible part of a
 * pixel ([VehicleCadence]), and not at all when the text is the same as the last. What a vehicle looks like is worked out once ([Look]).
 */
object LiveVehicles {
    data class Feed(
        val id: String,
        val south: Double, val west: Double, val north: Double, val east: Double,
        val vehiclesUrl: String,
        val staticGtfsUrl: String,
        /** The schedule's own download address when it differs from [staticGtfsUrl] (the catalog's mirror, which can lag the agency's file by a timetable period). */
        val staticDirectUrl: String = "",
        /** Traffic keeps left in the feed's country. */
        val left: Boolean = false,
        /** Line short name to color, for an agency whose schedule carries none. */
        val colors: Map<String, String> = emptyMap(),
        /** Line short name to what the vehicle's label says, when the short name is a code. */
        val labels: Map<String, String> = emptyMap(),
        /** How many cars the agency's light rail trains have. */
        val lightRailCars: Int = 3,
    )

    /** Feeds the catalog lists under an address that no longer answers, or without what their lines are drawn with. */
    internal val BUILT_IN = listOf(
        Feed(
            "calgary", south = 50.80, west = -114.40, north = 51.25, east = -113.80,
            vehiclesUrl = "https://data.calgary.ca/download/am7c-qe3u/application%2Foctet-stream",
            staticGtfsUrl = "https://data.calgary.ca/download/npk7-z3bj/application%2Fzip",
            colors = mapOf(
                "201" to "#D52B1E", "202" to "#0067B1", // the CTrain's Red and Blue lines
                "MG" to "#3FA535", "MO" to "#F58220", "MY" to "#F2B705", "MT" to "#00A19A", "MP" to "#7E57A5",
            ),
            labels = mapOf("201" to "Red", "202" to "Blue", "MG" to "MAX", "MO" to "MAX", "MY" to "MAX", "MT" to "MAX", "MP" to "MAX"),
            lightRailCars = 4,
        ),
    )

    /** One GTFS-RT VehiclePosition. */
    data class Fix(val vehicleId: String, val tripId: String?, val routeId: String?, val lat: Double, val lng: Double, val ts: Long, val speed: Double = Double.NaN,
                   /** Position.bearing in degrees clockwise from north, NaN when the feed sends none. */
                   val bearing: Double = Double.NaN)

    /** What the static GTFS says about a trip. */
    data class TripInfo(val route: String, val type: Int, val headsign: String, val shapeId: String? = null, val routeId: String = "")

    /** What the static GTFS says about a route: its label (short name, else long name), type, and route_color / route_text_color as `#rrggbb` (null when absent or unusable). */
    data class RouteInfo(val label: String, val type: Int, val color: String?, val textColor: String?)

    internal const val SRC = VehicleIds.SRC
    internal const val DOT_LAYER = VehicleIds.DOT
    internal const val LABEL_LAYER = VehicleIds.LABEL
    private const val POLL_MS = 15_000L
    private const val FRAME_MS = 50L
    /** Follow moves the camera once the vehicle is this many screen pixels from where it was put. */
    private const val FOLLOW_MIN_PX = 0.5
    /** Follow keeps its hands off the camera this long after a gesture ends. */
    private const val FOLLOW_PAUSE_MS = 5000L
    private const val MIN_ZOOM = 11.0
    private const val STALE_FIX_S = 300L       // a vehicle silent this long has parked / logged off
    private const val SNAP_M = 2_000.0         // a jump this big is a teleport (new block), not a drive
    // Transitous map/trips: one vehicle per segment, every city without a direct feed.
    private val TRANSIT_BASE get() = OpenServiceDials.transitousBase() + "/api/v1/map/trips"
    private const val TRANSIT_POLLS_MS = 30_000L
    private const val TRANSIT_SPAN_DEG = 0.3
    private const val TRANSIT_WINDOW_S = 90L
    private const val SLOW_FRAME_MS = 100L
    private const val BUSY_VEHICLES = 150
    /** One Transitous segment: one vehicle driving from one stop to the next. */
    internal data class TransitSeg(
        val id: String,
        val pts: List<LatLng>,
        val cumM: List<Double>,
        val totalM: Double,
        val depS: Long, val arrS: Long,
        val schedDepS: Long?,
        val realTime: Boolean,
        val mode: String,
        val color: String?,
        val label: String,
        val tripId: String?,
        val fromName: String, val toName: String,
        /** The network's own default when the feed sends no color ([app.vela.core.transit.TransitDefaultColors]: TfL's line colors and bus red); null elsewhere. */
        val dflt: String? = null,
    ) {
        /** Per-frame copies, made once: the cumulative meters as an array and the tap id. */
        val cumA: DoubleArray by lazy { cumM.toDoubleArray() }
        val vid: String by lazy { "t:${tripId ?: id}" }
        /** The track evidence of this leg's network and whether the leg already rides a mapped track (set by the 6 s road pass). */
        var railNet: VehiclePlacement.RailEvidence? = null
        var railOn = false
        private val sideCache = arrayOfNulls<List<LatLng>>(6)
        private val baseKey: Int by lazy { VehicleRoads.sideKeyOf(look.kind3d, LeftHandTraffic.ofTransitousTrip(tripId)) }
        /** The polyline to draw on: [pts] shifted to the side the vehicle drives (same vertex count, so [cumA] still indexes it) while the placement fix is on. */
        fun trk(): List<LatLng> {
            if (!placeOn) return pts
            val key = if (baseKey == VehicleRoads.RAIL_BY_EVIDENCE) VehicleRoads.railKey(railNet, railOn) else baseKey
            if (key < 0 || pts.size < 2) return pts
            return sideCache[key] ?: VehicleRoads.offsetKey(pts, key).also { sideCache[key] = it }
        }
        /** What the vehicle looks like, built once: the segment never changes. */
        val look: Look by lazy {
            val rail = mode in RAIL_MODES
            val c = color ?: dflt ?: modeColor(mode)
            Look(
                vid = vid, label = label, color = c, textColor = VehicleShapes.onColor(c),
                kind = VehicleShapes.kindOf(rail, mode), rail = rail, live = realTime, dest = toName,
                transit = true, delay = if (realTime) delayMin(depS, schedDepS) else null,
                trip = tripId.orEmpty(), feed = "", kind3d = VehicleKind.kindOfMode(mode),
            )
        }
    }

    /** Whole minutes off the timetable (negative = early), or null when either time is missing. */
    internal fun delayMin(depS: Long?, schedS: Long?): Int? {
        if (depS == null || schedS == null) return null
        return Math.round((depS - schedS) / 60.0).toInt()
    }

    /** A simplified GTFS shape with its along-track meters, shared by every vehicle on it. */
    internal data class ShapeTrack(
        val pts: List<LatLng>,
        val cumM: DoubleArray,
        val totalM: Double,
    ) {
        /** The track shifted to the right of travel per side key (made once each, see [drawTrackOf]); not part of equality. */
        var sides: Array<ShapeTrack?>? = null
    }

    /** Where a fix lands on its shape: meters along it, and meters off it. */
    internal data class ShapeProjection(val distM: Double, val offM: Double)

    /** The tapped vehicle; null when no vehicle is picked. [line] is its label, [tripId] and [feedId] find its route. */
    data class SelectedVehicle(
        val id: String,
        val line: String,
        val color: String,
        val dest: String,
        val transit: Boolean,
        val realTime: Boolean,
        val delayMin: Int?,
        val rail: Boolean = false,
        val tripId: String = "",
        val feedId: String = "",
    )
    private val _selection = MutableStateFlow<SelectedVehicle?>(null)
    val selection: StateFlow<SelectedVehicle?> = _selection

    /** Whether the camera rides along with the picked vehicle. */
    private val _following = MutableStateFlow(false)
    val following: StateFlow<Boolean> = _following

    fun setFollowing(on: Boolean) {
        if (on && _selection.value == null) return
        followLat = Double.NaN
        followMs = 0L
        _following.value = on
    }

    /** A tap on a vehicle picks it; the card reads [selection]. The vehicle's details come from this frame's list
     *  (kept out of the drawn properties: they cost an allocation per vehicle per frame and only a tap reads them). */
    fun tapFeature(f: Feature) {
        val id = f.getStringProperty("vid") ?: return
        if (_selection.value?.id != id) { _following.value = false; followLat = Double.NaN }
        var c: Look? = null
        for (i in 0 until candN) if (cands[i].look.vid == id) { c = cands[i].look; break }
        _selection.value = if (c != null) {
            SelectedVehicle(id, c.label, c.color, c.dest, c.transit, c.live, c.delay, c.rail, c.trip, c.feed)
        } else {
            SelectedVehicle(
                id, f.getStringProperty("label").orEmpty(), f.getStringProperty("color") ?: UNKNOWN_COLOR, "", false,
                runCatching { f.getBooleanProperty("live") }.getOrDefault(false), null,
                runCatching { f.getBooleanProperty("rail") }.getOrDefault(false),
            )
        }
    }

    /** Tapping anywhere but a vehicle, or the vehicle going away, clears the pick (and Follow). */
    fun clearSelection() {
        _selection.value = null
        _following.value = false
        Transit3d.kickNow() // after the state, so the woken frame sees it
    }

    // ---- Animation state (main thread only) ----
    internal class Glide(var fromLat: Double, var fromLng: Double, var toLat: Double, var toLng: Double,
                        var startMs: Long, var durMs: Long, var fixTs: Long, var tripId: String?, var routeId: String?,
                        var shapeId: String? = null, var shape: ShapeTrack? = null,
                        var predD0: Double = 0.0, var predT0: Long = 0L, var predOff0: Double = Double.MAX_VALUE,
                        var predD1: Double = 0.0, var predT1: Long = 0L, var predOff1: Double = Double.MAX_VALUE,
                        var predSpeed: Double = 0.0,
                        var correctionM: Double = 0.0, var correctionStartMs: Long = 0L,
                        var correctionDecayS: Double = CORRECTION_DECAY_S, var rejects: Int = 0,
                        var usePrediction: Boolean = false,
                        var feedId: String = "",
                        var heading: Double = Double.NaN, var vid: String? = null,
                        var look: Look? = null, var lookGen: Int = -1) {
        /** Fixes on the current pass for the speed window ([VehicleMotion.windowSpeed]), oldest first. */
        val histD = DoubleArray(VehicleMotion.HISTORY_N)
        val histT = LongArray(VehicleMotion.HISTORY_N)
        var histN = 0
        /** Changes whenever the vehicle is re-seated on its track (new trip, teleport, another pass): the 3D
         *  overlay holds a vehicle that would go backwards only within one seat. */
        var seatGen = 0
        /** [VehicleRoads.sideKeyOf] of the vehicle (-1 none); the feed's own bearing of the last fix. */
        var sideKey = -1
        var rawBearing = Double.NaN
        /** A metro or train: the evidence of its network and whether it already rides a mapped track. */
        var railNet: VehiclePlacement.RailEvidence? = null
        var railOn = false
        /** A tram or train with no shape glides along the mapped track from where it was drawn to its new fix, not along the straight chord; [pathHd] is the tangent where it is drawn. */
        var path: List<LatLng>? = null
        var pathCum: DoubleArray? = null
        var pathTotal = 0.0
        var pathHd = Double.NaN
    }

    private var seatCounter = 0

    private fun reseat(g: Glide, d: Double, t: Long) {
        g.histN = 0
        pushHist(g, d, t)
        g.seatGen = ++seatCounter
    }

    private fun pushHist(g: Glide, d: Double, t: Long) {
        var k = 0
        for (i in 0 until g.histN) {
            if (t - g.histT[i] > VehicleMotion.HISTORY_S) continue
            g.histD[k] = g.histD[i]; g.histT[k] = g.histT[i]; k++
        }
        if (k == g.histD.size) {
            System.arraycopy(g.histD, 1, g.histD, 0, k - 1)
            System.arraycopy(g.histT, 1, g.histT, 0, k - 1)
            k--
        }
        g.histD[k] = d; g.histT[k] = t
        g.histN = k + 1
    }
    internal val glides = HashMap<String, Glide>()
    /** Per direct feed: its last reply carried a train (else Transitous supplies the trains in its views). */
    internal val feedHasRail = HashMap<String, Boolean>()
    /** Per direct feed: the vehicle classes ([classBit]) its last reply carried; a fix of unknown type counts as a bus. */
    internal val feedClasses = HashMap<String, Int>()

    /** One bit per class of vehicle a direct feed can stand in for: bus 1, tram and light rail 2, metro 4, rail 8, ferry 16. */
    internal fun classBit(kind3d: Int): Int = when (kind3d) {
        VehicleKind.LRV, VehicleKind.LRV4,
        VehicleKind.TRAM -> 2
        VehicleKind.METRO -> 4
        VehicleKind.RAIL -> 8
        VehicleKind.FERRY -> 16
        else -> 1
    }

    /** The classes a direct feed's fixes stand in for, from their GTFS route types. A fix of unknown type (the schedule index
     *  not loaded yet, or a trip it does not list) counts for nothing: such a vehicle is drawn only where Transitous has
     *  nothing ([Look.typed]), so it can neither hide Transitous's named vehicles nor be drawn as a bus when it is a train. */
    internal fun classesOf(types: List<Int?>): Int {
        var m = 0
        for (t in types) if (t != null) m = m or classBit(VehicleKind.kindOfRouteType(t))
        return m
    }

    /** The classes the direct feeds [ids] draw themselves; a feed not polled yet counts as buses. */
    internal fun coverMask(ids: Iterable<String>): Int {
        var m = 0
        for (id in ids) m = m or (feedClasses[id] ?: 1)
        return m
    }

    /** The direct feeds draw a whole network (buses and a rail class): Transitous is neither asked nor drawn. A rail-only
     *  feed (a commuter rail operator) leaves the buses, trams and metro to Transitous; a bus-only feed leaves the trains. */
    internal fun wholeNetwork(mask: Int): Boolean = (mask and 1) != 0 && (mask and (2 or 4 or 8)) != 0

    /** GTFS route types (basic and extended) that are trains: tram/light rail, metro, rail. */
    internal fun isRailType(type: Int): Boolean =
        type == 0 || type == 1 || type == 2 || type in 100..199 || type in 400..499 || type in 900..999
    private val feedIntervals = HashMap<String, Long>()
    private val lastHeaders = HashMap<String, Long>()
    private fun intervalOf(feedId: String) = feedIntervals[feedId] ?: 30_000L
    private val shapesRebuildTried = HashSet<String>()
    internal val indexes = HashMap<String, Map<String, TripInfo>>()
    internal val shapeIndexes = HashMap<String, Map<String, ShapeTrack>>()
    internal val routeIndexes = HashMap<String, Map<String, RouteInfo>>()
    private var transitSegs: List<TransitSeg> = emptyList()
    private var lastTransitPollMs = 0L
    private var transitBox: DoubleArray? = null // south, west, north, east of the last Transitous request
    private var lastDrawn = 0
    private var runGen = 0
    /** Vehicles stand on the mapped street or track, on the side they drive. On whenever the map runs; unit tests of the bare motion leave it off. */
    @Volatile internal var placeOn = false
    /** A tram or train with no shape follows the mapped track between fixes. The same. */
    @Volatile internal var tramOn = false
    private var appContext: Context? = null

    /**
     * Runs while the map shows: polls the feeds covering the view and redraws the dots. Cancel the
     * calling coroutine to stop; the layers are removed on the way out. Call on the main thread.
     */
    suspend fun run(context: Context, map: MapLibreMap, style: Style, belowLayerId: String?) {
        val gen = ++runGen
        VehicleStyle.ensureLoaded(context)
        val density = context.resources.displayMetrics.density
        // A touch on the map pauses Follow while the hand owns the camera and for FOLLOW_PAUSE_MS after it lets go
        // (the camera's own moves are not gestures); Follow then eases back to the vehicle at the zoom the hand left.
        val gestureListener = MapLibreMap.OnCameraMoveStartedListener { reason ->
            if (FollowKeep.isUserPan(reason, MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE)) {
                userGesture = true; preTilt = Double.NaN; followLat = Double.NaN
            }
        }
        val idleListener = MapLibreMap.OnCameraIdleListener {
            if (userGesture) { userGesture = false; followPauseUntilMs = SystemClock.elapsedRealtime() + FOLLOW_PAUSE_MS }
        }
        map.addOnCameraMoveStartedListener(gestureListener)
        map.addOnCameraIdleListener(idleListener)
        appContext = context.applicationContext
        placeOn = true
        tramOn = true
        runCatching { Transit3d.start(context, map) }
        lastHeaders.clear() // a restart (new style, back from background) takes the current feed at once
        carrySel?.let { cs ->
            if (_selection.value == null && FollowKeep.carryValid(carryAtMs, SystemClock.elapsedRealtime())) {
                _selection.value = cs
                if (carryFollow) { followLat = Double.NaN; followMs = 0L; _following.value = true }
            }
            carrySel = null
        }
        try {
            coroutineScope {
                launch { pollLoop(context, map) }
                // One route request per pick (VehicleFocus caches per trip), never per frame.
                launch {
                    _selection.collectLatest { sel ->
                        if (sel == null) VehicleFocus.reset() else VehicleFocus.load(context, sel)
                    }
                }
                while (isActive) {
                    if (style.isFullyLoaded) runCatching { draw(map, style, belowLayerId, density) }
                    delay(if (lastDrawn > BUSY_VEHICLES) SLOW_FRAME_MS else FRAME_MS)
                }
            }
        } finally {
            runCatching { map.removeOnCameraMoveStartedListener(gestureListener) }
            runCatching { map.removeOnCameraIdleListener(idleListener) }
            userGesture = false; followPauseUntilMs = 0L
            if (gen == runGen) runCatching { Transit3d.stop() }
            // A blocking download keeps a cancelled run alive until it returns, so its cleanup can
            // land after a newer run began: only the newest run tears the shared state down.
            if (gen == runGen) {
                runCatching { VehicleFocus.clear(style) }
                runCatching { VehicleLayers.remove(style) }
                StopCallouts.hide()
                installedStyle = null; ptsSrc = null; flatSrc = null; solidSrc = null
                camLat = Double.NaN; feedsCacheMs = -1_000_000L; segSelSrc = null
                VehicleFocus.reset()
                // A restart of this loop (style reload, lifecycle stop and start) is not the user ending the pick: carry it to the next run.
                val keepSel = _selection.value
                if (keepSel != null) { carrySel = keepSel; carryFollow = _following.value; carryAtMs = SystemClock.elapsedRealtime() }
                _selection.value = null
                _following.value = false
                transitSegs = emptyList(); transitSegsRaw = emptyList()
                lastTransitPollMs = 0L
                transitBox = null
                glides.clear() // stale dots must not flash on the next start
                lastDrawn = 0
            }
        }
    }

    // ---- Catalog feeds (public Mobility Database), added to the hard-coded FEEDS ----
    internal const val CATALOG_URL = "https://share.mobilitydata.org/catalogs-csv"
    private const val CATALOG_MAX_AGE_MS = 7L * 24 * 3600 * 1000
    private const val CATALOG_MAX_BYTES = 8 * 1024 * 1024
    internal const val MAX_FEEDS_IN_VIEW = 3
    internal const val MAX_BOX_PROBES = 8
    internal const val MAX_FEED_BYTES = 3 * 1024 * 1024  // a bigger live response is skipped
    internal const val EMPTY_POLLS_BEFORE_BACKOFF = 3
    internal const val BACKOFF_MS = 10L * 60 * 1000
    internal const val FRESH_FIX_S = 180L                // a fix younger than this is "fresh"

    /** A glide whose last fix is older than [STALE_FIX_S] has parked or logged off (or the feed stopped answering):
     *  it is not drawn, so a dead feed cannot keep buses on the map labeled Live. A fix with no time (0) cannot be aged. */
    internal fun isStale(nowS: Double, fixTs: Long): Boolean = fixTs > 0L && nowS - fixTs > STALE_FIX_S
    @Volatile private var catalogFeeds: List<Feed> = emptyList()
    private var catalogCheckedMs = 0L

    /** Per feed: polls in a row with no vehicle in its box, the backoff end, and whether its last
     *  poll had a fresh vehicle in view (null = not polled yet; Transitous waits for the first poll). */
    internal class FeedHealth { var empty = 0; var pausedUntilMs = 0L; var fresh: Boolean? = null }
    private val health = HashMap<String, FeedHealth>()
    private fun healthOf(id: String) = health.getOrPut(id) { FeedHealth() }

    /** One poll's outcome: [insideBox] is the vehicles inside the feed's box (0 for a failed poll). */
    internal fun recordPoll(h: FeedHealth, insideBox: Int, nowMs: Long) {
        if (insideBox > 0) { h.empty = 0; return }
        h.empty++
        if (h.empty >= EMPTY_POLLS_BEFORE_BACKOFF) { h.empty = 0; h.pausedUntilMs = nowMs + BACKOFF_MS }
    }

    internal fun inBox(f: Fix, feed: Feed): Boolean =
        f.lat >= feed.south && f.lat <= feed.north && f.lng >= feed.west && f.lng <= feed.east

    /** True when at least one fix inside [feed]'s box and the view is under [FRESH_FIX_S] old. */
    internal fun hasFreshInView(
        feed: Feed, fixes: List<Fix>, headerTs: Long, nowS: Long,
        viewS: Double, viewW: Double, viewN: Double, viewE: Double,
    ): Boolean = fixes.any { f ->
        val ts = if (f.ts > 0) f.ts else headerTs
        val lng = nearLng(f.lng, (viewW + viewE) / 2)
        inBox(f, feed) && f.lat >= viewS && f.lat <= viewN && lng >= viewW && lng <= viewE &&
            ts > 0 && nowS - ts < FRESH_FIX_S
    }

    /** [lng] moved by whole turns to the copy nearest [ref] (the view's middle can be unwrapped). */
    internal fun nearLng(lng: Double, ref: Double): Double = lng + 360.0 * Math.round((ref - lng) / 360.0)

    /** The map view: south, west, north, east. */
    internal class ViewBox(val s: Double, val w: Double, val n: Double, val e: Double) {
        val midLng get() = (w + e) / 2
    }

    /** MapLibre answers with UNWRAPPED longitudes after a pan across the date line (west -474 is the
     *  same place as -114). West is folded into [-180, 180) and east keeps the true span, so it can
     *  pass 180 for a view that straddles the date line. */
    internal fun viewBox(s: Double, w: Double, n: Double, e: Double): ViewBox {
        var span = e - w
        if (span < 0) span += 360.0
        val west = w - 360.0 * Math.floor((w + 180.0) / 360.0)
        return ViewBox(s, west, n, west + span)
    }

    private fun viewOf(map: MapLibreMap): ViewBox {
        val b = map.projection.visibleRegion.latLngBounds
        return viewBox(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast)
    }

    /** The catalog's feeds as the map uses them, without the ones that are an agency of [builtIn] (an overlapping area and the same schedule address). */
    internal fun mergeFeeds(entries: List<FeedCatalog.Entry>, builtIn: List<Feed> = BUILT_IN): List<Feed> = entries.filterNot { e ->
        builtIn.any { b ->
            b.south <= e.north && b.north >= e.south && b.west <= e.east && b.east >= e.west &&
                (FeedCatalog.sameAddress(b.staticGtfsUrl, e.staticGtfsUrl) || FeedCatalog.sameAddress(b.staticGtfsUrl, e.staticDirectUrl))
        }
    }.map(::feedOf)

    private fun feedOf(e: FeedCatalog.Entry, box: FeedCatalog.Box = FeedCatalog.Box(e.south, e.west, e.north, e.east)): Feed =
        Feed(
            "mdb-" + e.id, box.south, box.west, box.north, box.east, e.vehiclesUrl, e.staticGtfsUrl,
            staticDirectUrl = e.staticDirectUrl.takeIf { it.isNotEmpty() && !FeedCatalog.sameAddress(it, e.staticGtfsUrl) }.orEmpty(),
            left = LeftHandTraffic.inCountry(e.country),
        )

    /** At most [MAX_FEEDS_IN_VIEW] feeds whose box overlaps the view, smallest box first. A feed
     *  for which [skip] is true (in its backoff) is left out BEFORE the cut, so dead small feeds
     *  cannot crowd a working one out of the three places. */
    internal fun selectFeeds(
        all: List<Feed>, s: Double, w: Double, n: Double, e: Double,
        skip: (Feed) -> Boolean = { false },
    ): List<Feed> =
        all.filter { f ->
            s <= f.north && n >= f.south && !skip(f) &&
                (-1..1).any { k -> w + 360.0 * k <= f.east && e + 360.0 * k >= f.west }
        }
            .sortedBy { (it.north - it.south) * (it.east - it.west) }
            .take(MAX_FEEDS_IN_VIEW)

    private fun feedsInView(map: MapLibreMap): List<Feed> {
        if (map.cameraPosition.zoom < MIN_ZOOM) return emptyList()
        val v = viewOf(map)
        val nowMs = System.currentTimeMillis()
        return selectFeeds(BUILT_IN + catalogFeeds, v.s, v.w, v.n, v.e) { (health[it.id]?.pausedUntilMs ?: 0L) > nowMs }
    }

    /** In-view feeds whose last poll was not an empty one: they own their area against Transitous. */
    private fun activeFeeds(map: MapLibreMap): List<Feed> = feedsInView(map).filter { health[it.id]?.fresh != false }

    /** Reads the catalog file (downloading it first when missing or a week old, under the same
     *  data rule as the schedule zips, see [zipCapBytes]) on IO; a failed download keeps the old
     *  file. Until a catalog exists no catalog feed is used. */
    private fun loadCatalog(context: Context) {
        val dir = File(context.filesDir, "live_vehicles").also { it.mkdirs() }
        val f = File(dir, "catalog.csv")
        val cap = staticZipCap(context)
        if ((!f.exists() || System.currentTimeMillis() - f.lastModified() > CATALOG_MAX_AGE_MS) && cap > 0L) {
            val tmp = File(dir, "catalog.csv." + System.nanoTime() + ".part")
            runCatching {
                tmp.writeBytes(fetch(CATALOG_URL, Math.min(CATALOG_MAX_BYTES.toLong(), cap).toInt()))
                replaceFile(tmp, f)
            }.onFailure { android.util.Log.w("VelaLive", "catalog download failed", it) }
            tmp.delete()
        }
        if (!f.exists()) return
        val entries = runCatching { FeedCatalog.parse(f.readText(Charsets.UTF_8)) }.getOrDefault(emptyList())
        catalogFeeds = mergeFeeds(entries)
        learnUnknownBoxes(context, f)
    }

    private val probedUnknown = HashSet<String>()

    /** A feed whose catalog box is unusable and which has no baked box is tested ONCE per process
     *  with one snapshot (at most [MAX_BOX_PROBES] feeds, never under Low data):
     *  the padded extent of its vehicles becomes its box. Never per pan, so a far-away feed costs one request. */
    private fun learnUnknownBoxes(context: Context, f: File) {
        if (LowDataMode.enabled || !online(context)) return
        val unknown = runCatching { FeedCatalog.parse(f.readText(Charsets.UTF_8), unknownBox = true) }.getOrDefault(emptyList())
            .take(MAX_BOX_PROBES).filter { probedUnknown.add(it.id) }
        val learned = ArrayList<Feed>()
        for (e in unknown) {
            val fixes = runCatching { parseVehicles(fetch(e.vehiclesUrl, MAX_FEED_BYTES)).second }.getOrNull() ?: continue
            val box = FeedCatalog.boxFromPositions(fixes.map { it.lat to it.lng })
            android.util.Log.i("VelaLive", "feed mdb-${e.id} has no usable box; learned from ${fixes.size} vehicles: ${box ?: "none"}")
            if (box != null) learned += feedOf(e, box)
        }
        if (learned.isNotEmpty()) catalogFeeds = catalogFeeds + learned
    }

    private suspend fun pollLoop(context: Context, map: MapLibreMap) {
        while (true) {
            val gap = pollGapMs(
                online(context), AppVisibility.foreground.value, PipMode.active.value,
                LowDataMode.enabled,
            )
            if (gap == null) { delay(POLL_MS); continue } // paused: look again soon, resume at once
            val nowMs = System.currentTimeMillis()
            if ((catalogFeeds.isEmpty() && nowMs - catalogCheckedMs > 60_000L) || nowMs - catalogCheckedMs > CATALOG_MAX_AGE_MS) {
                catalogCheckedMs = nowMs
                withContext(Dispatchers.IO) { runCatching { loadCatalog(context) } }
            }
            val feeds = feedsInView(map)
            val b = viewOf(map)
            for (feed in feeds) {
                val h = healthOf(feed.id)
                if (System.currentTimeMillis() < h.pausedUntilMs) { h.fresh = false; continue }
                val pace = paces.getOrPut(feed.id) { FeedPace() }
                if (System.currentTimeMillis() < pace.nextAtMs) continue // not due yet: a big feed's minimum gap, or its rate-limit backoff
                val res = withContext(Dispatchers.IO) { runCatching { parseVehicles(fetch(feed.vehiclesUrl, MAX_FEED_BYTES)) } }
                val got = res.getOrNull()
                val err = res.exceptionOrNull()
                if (err is HttpError && err.code == 429) {
                    // Rate limited: wait it out (Retry-After, else 1, 2, 4... minutes) without counting an empty poll.
                    paceAfterRateLimit(pace, System.currentTimeMillis(), err.retryAfterMs)
                    h.fresh = false
                    continue
                }
                if (got != null) paceAfterOk(pace, feed.id, LowDataMode.enabled && metered(context), System.currentTimeMillis())
                if (got == null) {
                    // A phone with no network (a tunnel) must not push every feed into a 10 minute pause.
                    if (online(context)) recordPoll(h, 0, System.currentTimeMillis())
                    h.fresh = false
                    continue
                }
                val (headerTs, fixes) = got
                val last = lastHeaders[feed.id] ?: 0L
                if (headerTs != 0L && headerTs == last) {
                    // The feed has not moved on yet. Its snapshot keeps aging though: a frozen feed
                    // must stop being fresh, or its stopped dots hold Transitous off for good.
                    h.fresh = hasFreshInView(feed, fixes, headerTs, System.currentTimeMillis() / 1000, b.s, b.w, b.n, b.e)
                    continue
                }
                if (last != 0L && headerTs > last) feedIntervals[feed.id] = ((headerTs - last) * 1000).coerceIn(10_000L, MAX_FEED_INTERVAL_MS)
                lastHeaders[feed.id] = headerTs
                recordPoll(h, fixes.count { inBox(it, feed) }, System.currentTimeMillis())
                h.fresh = hasFreshInView(feed, fixes, headerTs, System.currentTimeMillis() / 1000, b.s, b.w, b.n, b.e)
                accept(feed, fixes, headerTs)
                // A feed whose zone rules lag by whole hours (Transitous, trip updates): read the lag off these fixes, at most hourly, never under Low data.
                if (!LowDataMode.enabled && FeedClockSkew.needsProbe(feed.id, System.currentTimeMillis())) {
                    val liveFixes = fixes.filter { it.tripId != null && it.lat in b.s..b.n && nearLng(it.lng, b.midLng) in b.w..b.e }
                        .map { FeedClockSkew.Live(it.tripId!!, it.lat, it.lng, if (it.ts > 0) it.ts else headerTs) }
                        .filter { it.atS > 0 } // a fix with no time at all cannot be compared with a schedule
                    // Fewer distinct trips than the estimator needs can never answer: skip, so no request and no hour-long wait.
                    if (liveFixes.distinctBy { it.tripId }.size >= FeedClockSkew.MIN_SAMPLES && withContext(Dispatchers.IO) { TransitSkewProbe.run(feed.id, liveFixes, System.currentTimeMillis(), { fetchText(it) }) }) lastTransitPollMs = 0L
                }
                // Labels after the dots: the first run's ~10 MB schedule download must not hold
                // the vehicles back (they glide on, unlabeled, while it lands).
                // A missing shapes or routes file rebuilds on the next allowed run, not at the weekly refresh.
                val cap = zipCapFor(context, feed)
                val auxGone = feed.id in indexes && feed.id !in shapesRebuildTried &&
                    (!shapesFile(context, feed).exists() || !routesFile(context, feed).exists()) && cap > 0L
                if (auxGone) shapesRebuildTried += feed.id
                if (feed.id !in indexes || auxGone) {
                    val idx = withContext(Dispatchers.IO) { runCatching { loadIndex(context, feed, force = false, maxZipBytes = cap, unmetered = !metered(context)) }.getOrDefault(emptyMap()) }
                    if (idx.isNotEmpty()) indexes[feed.id] = idx
                    val sh = withContext(Dispatchers.IO) { runCatching { loadShapes(context, feed) }.getOrDefault(emptyMap()) }
                    if (sh.isNotEmpty()) shapeIndexes[feed.id] = sh
                    val ro = withContext(Dispatchers.IO) { runCatching { loadRoutes(routesFile(context, feed)) }.getOrDefault(emptyMap()) }
                    if (ro.isNotEmpty()) routeIndexes[feed.id] = ro
                    indexGen++
                }
                maybeRefreshIndex(context, feed, fixes)
            }
            // Vehicles of feeds no longer in view go; a feed back in view takes its current fix at once.
            val inView = feeds.mapTo(HashSet()) { it.id }
            if (glides.values.any { it.feedId !in inView }) {
                glides.values.removeAll { it.feedId !in inView }
                lastHeaders.keys.retainAll(inView)
            }
            trimIndexCaches(inView)
            pollTransit(map)
            delay(gap)
        }
    }

    internal const val SLOW_POLL_MS = 60_000L
    internal const val MAX_FEED_INTERVAL_MS = 90_000L // the longest glide: a slow poll's whole gap

    /** How long to wait between polls, or null to pause them: no polling while offline, in the
     *  background or in picture-in-picture; a quarter of the traffic under Low data. */
    internal fun pollGapMs(online: Boolean, foreground: Boolean, pip: Boolean, lowData: Boolean): Long? = when {
        !online || !foreground || pip -> null
        lowData -> SLOW_POLL_MS
        else -> POLL_MS
    }

    // ---- Per-feed pace: a minimum gap for heavy feeds, and the wait after an HTTP 429 ----

    /** Feeds that must not be asked as often as the 15 s tick: id -> (minimum gap, minimum gap on a metered link). */
    private val PACED_FEEDS = mapOf(
        "mdb-1646" to (30_000L to 60_000L), // OVapi (Netherlands): ~360 KB a fetch, answers 429 to a 30 s re-fetch
    )
    internal const val RATE_LIMIT_BASE_MS = 60_000L
    internal const val RATE_LIMIT_MAX_MS = 15L * 60 * 1000

    internal fun minGapMs(feedId: String, metered: Boolean): Long =
        PACED_FEEDS[feedId]?.let { if (metered) it.second else it.first } ?: 0L

    /** Per feed: when it may be polled next, and how many 429s in a row it has had. */
    internal class FeedPace { var nextAtMs = 0L; var strikes = 0 }
    private val paces = HashMap<String, FeedPace>()

    /** The wait after the [strikes]th 429 in a row: 1, 2, 4, 8, 16 minutes (capped at [RATE_LIMIT_MAX_MS]),
     *  or the server's Retry-After when that is longer. */
    internal fun rateLimitBackoffMs(strikes: Int, retryAfterMs: Long): Long =
        maxOf(RATE_LIMIT_BASE_MS shl (strikes - 1).coerceIn(0, 4), retryAfterMs).coerceAtMost(RATE_LIMIT_MAX_MS)

    internal fun paceAfterOk(p: FeedPace, feedId: String, metered: Boolean, nowMs: Long) {
        p.strikes = 0
        p.nextAtMs = nowMs + minGapMs(feedId, metered)
    }

    internal fun paceAfterRateLimit(p: FeedPace, nowMs: Long, retryAfterMs: Long) {
        p.strikes++
        p.nextAtMs = nowMs + rateLimitBackoffMs(p.strikes, retryAfterMs)
    }

    private fun metered(context: Context): Boolean =
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered == true

    /** Fetches the Transitous segments covering the view, or clears them where they do not apply. */
    private suspend fun pollTransit(map: MapLibreMap) {
        val url = transitUrlFor(map)
        if (url == null) {
            if (transitSegs.isNotEmpty()) { transitSegs = emptyList(); transitSegsRaw = emptyList() }
            transitBox = null
            return
        }
        val nowWall = System.currentTimeMillis()
        val v = viewOf(map)
        val skew = transitSkewFor(v)
        // Throttled, unless the view moved out of the box the segments were fetched for.
        if (nowWall - lastTransitPollMs < TRANSIT_POLLS_MS && boxCovers(transitBox, v)) return
        lastTransitPollMs = nowWall
        val box = doubleArrayOf(v.s, v.w, v.n, v.e)
        transitBox = box
        val segs = withContext(Dispatchers.IO) { runCatching { parseTransitSegments(fetchText(url)) }.getOrNull() }
        // A reply for a view the user has left (a jump to another city) is dropped.
        if (segs != null && transitUrlFor(map) != null && boxCovers(box, viewOf(map))) { transitSegsRaw = TransitSkewProbe.shift(segs, skew); reapplyMatches() }
        else if (segs != null) lastTransitPollMs = 0L
    }

    /** True when the middle of [v] lies inside this south, west, north, east box (null = no box). */
    internal fun boxCovers(box: DoubleArray?, v: ViewBox): Boolean {
        val b = box ?: return false
        val lng = nearLng(v.midLng, (b[1] + b[3]) / 2)
        return (v.s + v.n) / 2 in b[0]..b[2] && lng in b[1]..b[3]
    }

    /** The Transitous map/trips URL for the current view, or null when it must not be requested:
     *  below the zoom gate, too wide a span, or a direct feed already covering the view. */
    private fun transitUrlFor(map: MapLibreMap): String? {
        if (OpenServiceDials.transitousOff()) return null
        if (map.cameraPosition.zoom < MIN_ZOOM) return null
        val b = viewOf(map)
        if (b.n - b.s >= TRANSIT_SPAN_DEG) return null
        if (b.e - b.w >= TRANSIT_SPAN_DEG) return null
        if (b.e > 180.0) return null // across the date line: the request has no way to say it
        // A direct feed covers the view: Transitous only for its trains when that feed carries none (a bus-only
        // feed used to hide every train in any view with one live bus in it).
        if (wholeNetwork(coverMask(activeFeeds(map).map { it.id }))) return null
        val nowS = TransitSkewProbe.windowStartS(System.currentTimeMillis() / 1000, transitSkewFor(b))
        val start = java.time.Instant.ofEpochSecond(nowS).toString()
        val end = java.time.Instant.ofEpochSecond(nowS + TRANSIT_WINDOW_S).toString()
        val zoom = map.cameraPosition.zoom.toInt()
        return "$TRANSIT_BASE?zoom=$zoom&min=${b.s},${b.w}" +
            "&max=${b.n},${b.e}&startTime=$start&endTime=$end"
    }

    /** Seconds to ADD to Transitous times near the view's middle (0 unless a feed there was found lagging). */
    private fun transitSkewFor(b: ViewBox): Long = FeedClockSkew.skewAt((b.s + b.n) / 2, b.midLng)

    private fun accept(feed: Feed, fixes: List<Fix>, headerTs: Long) {
        acceptInto(feed, fixes, headerTs, SystemClock.elapsedRealtime(), System.currentTimeMillis() / 1000.0)
    }

    /**
     * The per-poll vehicle update, with its clocks passed in so JVM tests can drive it without
     * SystemClock. The realtime [accept] above is the only production caller.
     */
    internal fun acceptInto(feed: Feed, fixes: List<Fix>, headerTs: Long, nowElapsed: Long, nowWallS: Double) {
        val nowSLong = if (headerTs > 0) headerTs else nowWallS.toLong()
        val index = indexes[feed.id].orEmpty()
        val shapes = shapeIndexes[feed.id].orEmpty()
        val routes = routeIndexes[feed.id]
        feedHasRail[feed.id] = fixes.any { f ->
            val type = f.tripId?.let { index[it]?.type } ?: f.routeId?.let { routes?.get(it)?.type }
            type != null && isRailType(type)
        }
        feedClasses[feed.id] = classesOf(fixes.map { f -> f.tripId?.let { index[it]?.type } ?: f.routeId?.let { routes?.get(it)?.type } })
        val seen = HashSet<String>()
        val durMs = intervalOf(feed.id)
        for (f in fixes) {
            if (f.ts > 0 && nowSLong - f.ts > STALE_FIX_S) continue
            // A fix without its own time inherits the feed header time.
            val fixTs = if (f.ts > 0) f.ts else headerTs
            val key = glideKey(feed, f.vehicleId)
            seen += key
            val g = glides[key]
            val newShapeId = f.tripId?.let { index[it]?.shapeId }
            val newTrack = newShapeId?.let { sid -> shapes[sid]?.let { matchedShape(feed.id, sid, it, VehicleRoads.sideKindOf(kindOfFix(feed, f, index, routes))) } }
            if (g == null) {
                val ng = Glide(f.lat, f.lng, f.lat, f.lng, nowElapsed, 1, fixTs, f.tripId, f.routeId, feedId = feed.id,
                    heading = f.bearing) // the feed's own bearing faces a new vehicle the right way before it has moved 3 m
                if (newTrack != null && newShapeId != null) {
                    val proj = projectOntoShape(f.lat, f.lng, newTrack.pts, newTrack.cumM)
                    if (proj.offM <= SHAPE_SNAP_M) {
                        ng.shapeId = newShapeId
                        ng.shape = newTrack
                        ng.predD0 = proj.distM
                        ng.predT0 = fixTs
                        ng.predOff0 = proj.offM
                        ng.predD1 = proj.distM
                        ng.predT1 = fixTs
                        ng.predOff1 = proj.offM
                        ng.predSpeed = VehicleMotion.initialSpeed(f.speed)
                        ng.correctionM = 0.0
                        ng.correctionStartMs = nowElapsed
                        ng.usePrediction = true
                        reseat(ng, proj.distM, fixTs)
                    }
                }
                ng.rawBearing = f.bearing
                if (placeOn) {
                    ng.sideKey = sideKeyFor(feed, f, index, routes)
                    if (!ng.usePrediction) snapFree(f, feed, index, routes)?.let { ng.fromLat = it.lat; ng.fromLng = it.lng; ng.toLat = it.lat; ng.toLng = it.lng; if (tramOn && !it.bearing.isNaN() && ng.heading.isNaN()) ng.heading = it.bearing }
                }
                glides[key] = ng
                continue
            }
            // The same fix polled twice, or an older one, never rewinds the vehicle. A fix with
            // no time at all (fixTs 0) cannot be ordered, so it still updates.
            if (fixTs != 0L && fixTs <= g.fixTs) continue
            val (curLat, curLng) = position(g, nowElapsed, nowWallS)
            val prevLat = g.toLat; val prevLng = g.toLng
            val jump = haversine(curLat, curLng, f.lat, f.lng)
            if (jump > SNAP_M) { g.fromLat = f.lat; g.fromLng = f.lng } else { g.fromLat = curLat; g.fromLng = curLng }
            g.toLat = f.lat; g.toLng = f.lng
            // The ordering clock and the glide's timing are restored when the fix turns out to be a glitch (below).
            val prevFixTs = g.fixTs; val prevStartMs = g.startMs; val prevDurMs = g.durMs
            g.startMs = nowElapsed; g.durMs = durMs; g.fixTs = fixTs
            // A new trip on the same shape (a loop that ends where it starts) is a fresh start, not
            // a continuation: the old trip's end must not pull the new one's start to the shape end.
            val sameTrip = g.tripId == f.tripId
            if (g.tripId != f.tripId || g.routeId != f.routeId) g.look = null
            g.tripId = f.tripId; g.routeId = f.routeId
            if (newTrack != null && newShapeId != null) {
                // On a loop or out-and-back route the same street is passed twice: rank segments
                // by nearness to the vehicle's current predicted distance, not just nearness.
                val expectedM = if (sameTrip && g.usePrediction && g.shape != null && g.shapeId == newShapeId) {
                    val base = predictedDistance(g.predD1, g.predSpeed, nowWallS - g.predT1.toDouble(), newTrack.totalM)
                    base + correctionNow(g, nowElapsed)
                } else null
                val proj = projectOntoShape(f.lat, f.lng, newTrack.pts, newTrack.cumM, expectedM)
                if (proj.offM <= SHAPE_SNAP_M) {
                    if (sameTrip && g.usePrediction && g.shape != null && g.shapeId == newShapeId) {
                        val oldBase = predictedDistance(g.predD1, g.predSpeed, nowWallS - g.predT1.toDouble(), g.shape!!.totalM)
                        // What was on screen: position() clamps to the shape, so the jump is measured from there.
                        val oldDrawn = (oldBase + correctionNow(g, nowElapsed)).coerceIn(0.0, g.shape!!.totalM)
                        if (proj.distM < g.predD1 - 15.0 && !establishedForward(g) &&
                            reseatOnOtherPass(g, f, fixTs, prevLat, prevLng, curLat, curLng, newTrack, proj.distM, nowElapsed, nowWallS)
                        ) {
                            // Seated on the wrong pass of an out-and-back shape: moved to the pass it really drives.
                        } else if (Math.abs(proj.distM - oldDrawn) > SNAP_M) {
                            // Teleport (a new block across the map): stand still at the new fix
                            // with no correction streak melting across the map, until a second
                            // fix arrives and gives a real speed.
                            g.predD0 = proj.distM; g.predT0 = fixTs; g.predOff0 = proj.offM
                            g.predD1 = proj.distM; g.predT1 = fixTs; g.predOff1 = proj.offM
                            g.predSpeed = VehicleMotion.initialSpeed(f.speed)
                            g.correctionM = 0.0; g.correctionStartMs = nowElapsed; g.rejects = 0
                            g.shape = newTrack
                            reseat(g, proj.distM, fixTs)
                        } else if (g.look?.rail != true && VehicleMotion.implausible(proj.distM - g.predD1, fixTs - g.predT1, g.rejects)) {
                            // Faster than a bus can go (130 km/h; trains are not checked) within a minute and a half of the last fix: a GPS glitch.
                            // The drawn motion carries on from the last good fix; two in a row are taken as real.
                            g.rejects++
                            g.fixTs = prevFixTs; g.startMs = prevStartMs; g.durMs = prevDurMs // a rejected fix does not advance the ordering clock: a later good fix older than it is still taken
                            g.toLat = prevLat; g.toLng = prevLng // the glitch point is not where the vehicle was: the next fix pairs with the last good one
                        } else {
                            g.rejects = 0
                            val pairSpeed = predictSpeed(g.predD1, g.predT1, proj.distM, fixTs, g.predOff1, proj.offM)
                            val newSpeed = if (proj.offM <= SHAPE_SNAP_M && g.predOff1 <= SHAPE_SNAP_M) {
                                VehicleMotion.windowSpeed(g.histD, g.histT, g.histN, proj.distM, fixTs) ?: pairSpeed
                            } else pairSpeed
                            pushHist(g, proj.distM, fixTs)
                            val newBase = predictedDistance(proj.distM, newSpeed, nowWallS - fixTs.toDouble(), newTrack.totalM)
                            val jumpM = oldDrawn - newBase
                            g.predD0 = g.predD1; g.predT0 = g.predT1; g.predOff0 = g.predOff1
                            g.predD1 = proj.distM; g.predT1 = fixTs; g.predOff1 = proj.offM
                            g.predSpeed = newSpeed
                            g.correctionM = jumpM; g.correctionStartMs = nowElapsed
                            g.correctionDecayS = VehicleMotion.decayS(jumpM, newSpeed)
                            g.shape = newTrack
                        }
                    } else {
                        g.shapeId = newShapeId; g.shape = newTrack
                        g.predD0 = proj.distM; g.predT0 = fixTs; g.predOff0 = proj.offM
                        g.predD1 = proj.distM; g.predT1 = fixTs; g.predOff1 = proj.offM
                        g.predSpeed = VehicleMotion.initialSpeed(f.speed); g.correctionM = 0.0; g.correctionStartMs = nowElapsed
                        g.rejects = 0
                        g.usePrediction = true
                        reseat(g, proj.distM, fixTs)
                    }
                } else {
                    g.usePrediction = false; g.shape = null; g.shapeId = null
                    g.correctionM = 0.0
                }
            } else {
                g.usePrediction = false; g.shape = null; g.shapeId = null
                g.correctionM = 0.0
            }
            g.rawBearing = f.bearing
            if (placeOn) {
                g.sideKey = sideKeyFor(feed, f, index, routes)
                // No shape to ride: the fix goes to the nearest street (or track) of its kind instead of drawing 5 to 20 m off it.
                if (!g.usePrediction) snapFree(f, feed, index, routes)?.let {
                    if (jump > SNAP_M) { g.fromLat = it.lat; g.fromLng = it.lng }
                    g.toLat = it.lat; g.toLng = it.lng
                }
                // A tram or train with no shape follows the mapped track to its new fix instead of cutting the corner.
                g.path = null
                if (tramOn && !g.usePrediction && jump <= SNAP_M && VehicleRoads.sideKindOf(kindOfFix(feed, f, index, routes)) >= 1) railGlideOf(g)
            }
        }
        glides.entries.removeAll { it.value.feedId == feed.id && it.key !in seen }
    }

    /** The vehicle's kind from its trip or route type (a bus when the feed does not say), and with it [VehicleRoads.sideKeyOf]. */
    private fun kindOfFix(feed: Feed, f: Fix, index: Map<String, TripInfo>, routes: Map<String, RouteInfo>?): Int {
        val type = f.tripId?.let { index[it]?.type } ?: f.routeId?.let { routes?.get(it)?.type } ?: return VehicleKind.BUS
        return VehicleKind.kindOfRouteType(type)
    }

    private fun sideKeyFor(feed: Feed, f: Fix, index: Map<String, TripInfo>, routes: Map<String, RouteInfo>?): Int =
        VehicleRoads.sideKeyOf(kindOfFix(feed, f, index, routes), feed.left)

    /** Sets the glide's path along the mapped rail from [Glide.fromLat] to [Glide.toLat], or leaves it straight when the track gives no way. */
    private fun railGlideOf(g: Glide) {
        val m = VehicleRoads.railMatcher() ?: return
        val p = VehiclePlacement.railGlide(m, LatLng(g.fromLat, g.fromLng), LatLng(g.toLat, g.toLng)) ?: return
        val (c, t) = trackLengths(p)
        if (t <= 0.0) return
        g.path = p; g.pathCum = c.toDoubleArray(); g.pathTotal = t; g.pathHd = Double.NaN
    }

    /** The fix moved onto the nearest street or track of the vehicle's kind, or null (none within the snap radius: the fix stands). */
    private fun snapFree(f: Fix, feed: Feed, index: Map<String, TripInfo>, routes: Map<String, RouteInfo>?): VehiclePlacement.Snap? {
        val k = VehicleRoads.sideKindOf(kindOfFix(feed, f, index, routes))
        if (k < 0) return null
        return VehicleRoads.snap(f.lat, f.lng, k, if (tramOn) f.bearing else Double.NaN, tramOn)
    }

    /** The track a glide is drawn on: its shape shifted to the side it drives on (made once per shape and side), else the shape itself. */
    internal fun drawTrackOf(g: Glide): ShapeTrack? {
        val t = (if (g.usePrediction) g.shape else null) ?: return null
        var key = g.sideKey
        if (key == VehicleRoads.RAIL_BY_EVIDENCE) key = VehicleRoads.railKey(g.railNet, g.railOn)
        if (!placeOn || key < 0 || t.pts.size < 2) return t
        val arr = t.sides ?: arrayOfNulls<ShapeTrack>(6).also { t.sides = it }
        return arr[key] ?: ShapeTrack(VehicleRoads.offsetKey(t.pts, key), t.cumM, t.totalM).also { arr[key] = it }
    }

    /**
     * Three or more fixes on this pass that moved it forward more than 30 m: its direction is known, so a fix that lands
     * behind it is jitter on the same pass, never proof that it is on the other pass of an out-and-back street.
     */
    private fun establishedForward(g: Glide): Boolean = g.histN >= 3 && g.histD[g.histN - 1] - g.histD[0] > 30.0

    /**
     * The new fix lands more than 15 m behind the last one on the pass the vehicle is seated on. Most routes
     * drive one street out and back, so the shape passes each point twice in opposite directions a few meters
     * apart, and a first fix (no direction yet) picks the nearer pass: half of such vehicles sat on the wrong one,
     * drawn facing backwards at speed 0. When another pass of the same shape puts the previous fix and this one
     * in forward order at a believable speed, the vehicle is re-seated there, continuous where it is drawn now.
     */
    private fun reseatOnOtherPass(
        g: Glide, f: Fix, fixTs: Long, prevLat: Double, prevLng: Double, curLat: Double, curLng: Double,
        track: ShapeTrack, distM: Double, nowElapsed: Long, nowWallS: Double,
    ): Boolean {
        val dt = Math.max(fixTs - g.predT1, 1L).toDouble()
        for (c in shapePasses(f.lat, f.lng, track.pts, track.cumM, SHAPE_SNAP_M)) {
            if (Math.abs(c.distM - distM) < 150.0) continue
            val p0 = projectOntoShape(prevLat, prevLng, track.pts, track.cumM, c.distM)
            val prog = c.distM - p0.distM
            if (p0.offM > SHAPE_SNAP_M || prog < 0.0 || prog > MAX_SPEED_MPS * dt + 60.0) continue
            val drawnNew = projectOntoShape(curLat, curLng, track.pts, track.cumM, p0.distM).distM
            val v = predictSpeed(p0.distM, g.predT1, c.distM, fixTs, p0.offM, c.offM)
            val t0 = g.predT1
            g.predD0 = p0.distM; g.predT0 = t0; g.predOff0 = p0.offM
            g.predD1 = c.distM; g.predT1 = fixTs; g.predOff1 = c.offM; g.predSpeed = v; g.rejects = 0
            val jumpM = drawnNew - predictedDistance(c.distM, v, nowWallS - fixTs.toDouble(), track.totalM)
            g.correctionM = jumpM; g.correctionStartMs = nowElapsed; g.correctionDecayS = VehicleMotion.decayS(jumpM, v)
            g.shape = track
            reseat(g, p0.distM, t0)
            pushHist(g, c.distM, fixTs)
            return true
        }
        return false
    }

    /** A vehicle id is the glide key; when another feed already owns that id the key carries the feed. */
    private fun glideKey(feed: Feed, vehicleId: String): String {
        val own = "${feed.id}|$vehicleId"
        if (glides.containsKey(own)) return own // keep a dot on its key when the other feed's id goes away
        val owner = glides[vehicleId]?.feedId
        return if (owner == null || owner == feed.id) vehicleId else "${feed.id}|$vehicleId"
    }

    internal fun position(g: Glide, nowElapsed: Long, nowS: Double): Pair<Double, Double> {
        val o = DoubleArray(2)
        positionInto(g, nowElapsed, nowS, o)
        return o[0] to o[1]
    }

    /** What is left of the glide's correction now: a smoothstep over the time its size asked for ([VehicleMotion.decayS]). */
    internal fun correctionNow(g: Glide, nowElapsed: Long): Double =
        VehicleMotion.eased(g.correctionM, (nowElapsed - g.correctionStartMs).toDouble() / 1000.0, g.correctionDecayS)

    /** [position] written to [out] as lat, lng: what the frame loop calls, no Pair per vehicle. */
    internal fun positionInto(g: Glide, nowElapsed: Long, nowS: Double, out: DoubleArray) {
        val track = drawTrackOf(g)
        if (track != null && track.pts.isNotEmpty()) {
            val base = predictedDistance(g.predD1, g.predSpeed, nowS - g.predT1.toDouble(), track.totalM)
            val dist = (base + correctionNow(g, nowElapsed)).coerceIn(0.0, track.totalM)
            pointAtDistanceInto(track.pts, track.cumM, track.totalM, dist, out)
            return
        }
        val t = ((nowElapsed - g.startMs).toDouble() / g.durMs).coerceIn(0.0, 1.0)
        val gp = g.path; val gc = g.pathCum
        if (gp != null && gc != null && g.pathTotal > 0.0) {
            VehicleShapes.sample(gp, gc, g.pathTotal, g.pathTotal * t, pathBuf)
            out[0] = pathBuf[0]; out[1] = pathBuf[1]
            g.pathHd = VehicleShapes.bearingDeg(pathBuf[2], pathBuf[3])
            return
        }
        out[0] = g.fromLat + (g.toLat - g.fromLat) * t
        out[1] = g.fromLng + (g.toLng - g.fromLng) * t
    }

    // ---- Drawing ----

    /** What a vehicle looks like and is called, built once per vehicle and rebuilt only when its trip, route or schedule changes. */
    internal class Look(
        val vid: String, val label: String, val color: String, val textColor: String,
        val kind: VehicleShapes.Kind, val rail: Boolean, val live: Boolean, val dest: String,
        val transit: Boolean, val delay: Int?, val trip: String, val feed: String,
        /** [VehicleKind]. */
        val kind3d: Int = VehicleKind.BUS,
        /** Its mode is known (a direct-feed vehicle the schedule index or routes file names); false = gray and unlabeled. */
        val typed: Boolean = true,
    ) {
        /** The point feature's constant half, ready to append (see [VehicleJson.pointPrefix]). */
        val prefix: String = VehicleJson.pointPrefix(color, label, textColor, rail, vid, live)
        val train: Boolean get() = kind != VehicleShapes.Kind.BUS
    }

    /** One vehicle in view this frame; the objects are reused between frames. */
    private class Cand {
        lateinit var look: Look
        var lat = 0.0; var lng = 0.0; var hd = 0.0
        var d = Double.NaN                 // meters along its shape (the vehicle's center), NaN = no shape
        var pts: List<LatLng>? = null; var cum: DoubleArray? = null; var total = 0.0
        var glide: Glide? = null; var seg: TransitSeg? = null // what the 3D overlay re-evaluates every frame
    }
    private val cands = ArrayList<Cand>()
    private var candN = 0
    private fun nextCand(): Cand { if (candN == cands.size) cands += Cand(); return cands[candN++] }

    private const val SURFACE_RULE_MIN_ZOOM = 14.0 // the basemap's tiles top out at z14, where every rail class is present; below it a tram line can be missing from the read
    private const val RAIL_PTS_MAX = 400
    private var surfaceRuleOn = false
    private var railPts = DoubleArray(64)
    private var railPtsN = 0
    /**
     * A metro, train or tram is drawn only where it stands on mapped surface track within [VehiclePlacement.PIN_RAIL_M]
     * (a tunnel is not surface track). Its place is also kept in [railPts] so the next track read loads the lines around it, drawn or not. The picked vehicle is never held back.
     */
    private fun belowGround(look: Look, lat: Double, lng: Double): Boolean {
        if (!surfaceRuleOn || VehicleRoads.sideKindOf(look.kind3d) < 1) return false
        if (railPtsN < RAIL_PTS_MAX) {
            if (railPtsN * 2 + 2 > railPts.size) railPts = railPts.copyOf(railPts.size * 2)
            railPts[railPtsN * 2] = lat; railPts[railPtsN * 2 + 1] = lng; railPtsN++
        }
        return !VehicleRoads.onSurfaceRail(lat, lng)
    }
    private var d2buf = DoubleArray(256)
    private var d2sort = DoubleArray(256)
    private var shapedBuf = BooleanArray(256)
    private val ringBuf = VehicleShapes.Buf()
    private val distBuf = VehicleShapes.Dists()
    private val sampleBuf = DoubleArray(4)
    private val spanBuf = DoubleArray(2)
    private val posBuf = DoubleArray(2)
    private val posBuf2 = DoubleArray(2)
    private val lightCache = HashMap<String, String>()
    private var installedStyle: Style? = null
    private var installedVehicles = true
    private var ptsSrc: GeoJsonSource? = null
    private var flatSrc: GeoJsonSource? = null
    private var solidSrc: GeoJsonSource? = null
    private var tilted = false
    private var followLat = Double.NaN
    private var followLng = Double.NaN
    // The picked vehicle's last seen place and when it first went missing (0 = present): [FollowKeep] holds the pick across a
    // missed poll, and a restart of the loop (style reload, lifecycle stop and start) carries pick and Follow over ([carrySel]).
    private var heldId: String? = null
    private var heldLat = 0.0; private var heldLng = 0.0; private var heldHd = 0.0
    private var lostAtMs = 0L
    private var carrySel: SelectedVehicle? = null
    private var carryFollow = false
    private var carryAtMs = 0L
    /** The feed a picked glide belongs to even when the view-based feed choice dropped it (a failed poll, the 3 feed cap, a pause). */
    private fun anyFeed(id: String): Feed? = (BUILT_IN + catalogFeeds).firstOrNull { it.id == id }
    /** A finger is on the map (camera move started by a gesture, not yet idle): Follow leaves the camera alone. */
    @Volatile private var userGesture = false
    /** Follow stays off the camera until this elapsedRealtime, after a gesture ended. */
    private var followPauseUntilMs = 0L
    // Follow's first-frame glide.
    private var easeFromLat = Double.NaN
    private var easeFromLng = 0.0
    private var easeStartMs = 0L
    private var easeDurMs = 0.0
    // What the sources hold now (the text last handed over), the builders for the next one, and the clocks.
    private val sbPts = StringBuilder(32 * 1024)
    private val sbFlat = StringBuilder(8 * 1024)
    private val sbSolid = StringBuilder(8 * 1024)
    private var sentPts = VehicleJson.EMPTY
    private var sentFlat = VehicleJson.EMPTY
    private var sentSolid = VehicleJson.EMPTY
    private var lastPtsMs = 0L
    private var lastShapeMs = 0L
    private var lastFormKey = 0

    // While the overlay draws and the camera stands still, this pass only decides who is in view: four times a second will do.
    private var idleOk = false
    private var idleAtMs = 0L
    private var idleStyle = false
    private val idleCam = DoubleArray(5)

    /** True when this pass can be left out: the overlay moves every vehicle by its own clock, nothing is picked, and the camera is where the last full pass saw it. */
    private fun idlePassSkip(cam: org.maplibre.android.camera.CameraPosition, now: Long, style: Style, vstyle: Boolean): Boolean {
        val t = cam.target
        val same = t != null && t.latitude == idleCam[0] && t.longitude == idleCam[1] && cam.zoom == idleCam[2] && cam.bearing == idleCam[3] && cam.tilt == idleCam[4]
        if (t != null) { idleCam[0] = t.latitude; idleCam[1] = t.longitude; idleCam[2] = cam.zoom; idleCam[3] = cam.bearing; idleCam[4] = cam.tilt }
        return IdlePass.skip(idleOk && same && installedStyle === style && vstyle == idleStyle && _selection.value == null && !_following.value, now - idleAtMs)
    }

    private var shapePending = false // a change of form waits here when the 100 ms floor holds it back one frame
    private var camLat = Double.NaN
    private var camLng = 0.0
    private var camZoom = 0.0

    // The feeds in view are looked up twice a second, not every frame; the fresh ones are copied into a small array.
    private var feedsCache: List<Feed> = emptyList()
    private var feedsCacheMs = -1_000_000L
    private val activeFeeds = arrayOfNulls<Feed>(MAX_FEEDS_IN_VIEW)
    private var activeN = 0

    // Fallback vehicles: which leg each trip draws changes once a second at most.
    private var segSel: List<TransitSeg> = emptyList()
    private var segSelSrc: List<TransitSeg>? = null
    private var segSelS = -1e18

    /** Bumped whenever a trip, route or shape index changes, so the cached [Look]s rebuild. */
    private var indexGen = 0

    private fun lighter(c: String) = lightCache.getOrPut(c) { VehicleShapes.lighten(c, 0.28) }

    private fun activeFeed(id: String): Feed? {
        for (i in 0 until activeN) { val f = activeFeeds[i]!!; if (f.id == id) return f }
        return null
    }

    /** The direction a glide is heading, kept from the last time it moved far enough to say. */
    private val pathBuf = DoubleArray(4)
    /** The same tram or train already drawn this pass by another source (a direct feed and Transitous, or two feeds): a candidate of rail class with the same line label, or an unnamed one, within 12 m of [lat], [lng]. The first drawn wins, and direct feeds are drawn before Transitous, so a live fix beats a schedule position. Index or -1. */
    private fun dupOf(look: Look, lat: Double, lng: Double): Int {
        if (VehicleRoads.sideKindOf(look.kind3d) < 1 && look.typed) return -1
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat))
        for (i in 0 until candN) {
            val o = cands[i]
            val ol = o.look
            if (VehicleRoads.sideKindOf(ol.kind3d) < 1 && ol.typed) continue
            if (look.typed && ol.typed && (look.label != ol.label || VehicleRoads.sideKindOf(ol.kind3d) != VehicleRoads.sideKindOf(look.kind3d))) continue
            if ((!look.typed || !ol.typed) && VehicleRoads.sideKindOf(look.kind3d) < 1 && VehicleRoads.sideKindOf(ol.kind3d) < 1) continue // two unnamed road vehicles are two buses
            if (Math.hypot((o.lat - lat) * 111_320.0, (o.lng - lng) * kx) <= DUP_M) return i
        }
        return -1
    }
    private const val DUP_M = 12.0

    private fun glideHeading(g: Glide): Double {
        if (g.path != null && !g.pathHd.isNaN()) { g.heading = g.pathHd; return g.pathHd }
        val dx = (g.toLng - g.fromLng) * Math.cos(Math.toRadians(g.toLat)) * 111_320.0
        val dy = (g.toLat - g.fromLat) * 111_320.0
        if (dx * dx + dy * dy >= 9.0) g.heading = VehicleShapes.bearingDeg(dx, dy)
        return if (g.heading.isNaN()) 0.0 else g.heading
    }

    /** Meters along the predicted shape, or NaN when the vehicle has none. */
    internal fun predictedAlong(g: Glide, nowElapsed: Long, nowS: Double): Double {
        val track = (if (g.usePrediction) g.shape else null) ?: return Double.NaN
        if (track.pts.isEmpty()) return Double.NaN
        val base = predictedDistance(g.predD1, g.predSpeed, nowS - g.predT1.toDouble(), track.totalM)
        return (base + correctionNow(g, nowElapsed)).coerceIn(0.0, track.totalM)
    }

    /** Meters along a fallback segment at wall time [nowS]. */
    internal fun segDist(seg: TransitSeg, nowS: Double): Double {
        if (nowS <= seg.depS.toDouble() || seg.totalM <= 0) return 0.0
        val frac = ((nowS - seg.depS.toDouble()) / (seg.arrS - seg.depS)).coerceIn(0.0, 1.0)
        return smoothstep(frac) * seg.totalM
    }

    /** Heading of the step (lat0, lng0) to (lat1, lng1), or NaN when it is under half a meter. */
    private fun headingOrNaN(lat0: Double, lng0: Double, lat1: Double, lng1: Double): Double {
        val dx = (lng1 - lng0) * Math.cos(Math.toRadians(lat0)) * 111_320.0
        val dy = (lat1 - lat0) * 111_320.0
        return if (dx * dx + dy * dy < 0.25) Double.NaN else VehicleShapes.bearingDeg(dx, dy)
    }

    /** Which fallback legs are drawn: [selectTransitSegs] over a few hundred of them is a pile of lists, so it runs once a second, not every frame. */
    private fun drawnSegs(nowS: Double): List<TransitSeg> {
        if (segSelSrc !== transitSegs || nowS - segSelS >= 1.0 || nowS < segSelS) {
            segSel = selectTransitSegs(transitSegs, nowS)
            segSelSrc = transitSegs
            segSelS = nowS
        }
        return segSel
    }

    /**
     * What the glide [g] of a vehicle of [feed] looks like. The label and color come from its trip
     * (the schedule's trips index), else from its route id (the routes index, for feeds whose
     * vehicles carry no trip id); the color is the feed's own for that line, else the route's
     * route_color, else a default for its mode. The badge text is the route's route_text_color
     * when it reads on that color, else black or white.
     */
    internal fun glideLook(g: Glide, feed: Feed, vid: String, index: Map<String, TripInfo>?, routes: Map<String, RouteInfo>?): Look {
        val info = g.tripId?.let { index?.get(it) }
        val rid = info?.routeId?.takeIf { it.isNotEmpty() } ?: g.routeId
        val ri = rid?.takeIf { it.isNotEmpty() }?.let { routes?.get(it) }
        val short = info?.route ?: ri?.label
        val type = info?.type ?: ri?.type
        val railType = type == 0 || type == 1 || type == 2
        val own = short?.let { feed.colors[it] }
        val color = own ?: ri?.color ?: if (info != null || ri != null) modeDefaultColor(type ?: 3) else UNKNOWN_COLOR
        val declared = if (own == null && ri?.color != null) ri.textColor else null
        return Look(
            vid = vid, label = short?.let { feed.labels[it] ?: LineLabel.of(it) }.orEmpty(), color = color,
            textColor = VehicleShapes.textOn(color, declared), kind = VehicleShapes.kindOf(railType, null),
            rail = railType, live = true, dest = info?.headsign.orEmpty(), transit = false, delay = null,
            trip = g.tripId.orEmpty(), feed = feed.id,
            kind3d = if (type == null) VehicleKind.BUS
            else VehicleKind.kindOfRouteType(type, feed.lightRailCars),
            typed = type != null,
        )
    }

    private fun feedsFor(zoom: Double, b: ViewBox): List<Feed> {
        if (zoom < MIN_ZOOM) return emptyList()
        val nowMs = System.currentTimeMillis()
        return selectFeeds(BUILT_IN + catalogFeeds, b.s, b.w, b.n, b.e) { (health[it.id]?.pausedUntilMs ?: 0L) > nowMs }
    }

    private fun draw(map: MapLibreMap, style: Style, belowLayerId: String?, density: Float) {
        val vstyle = VehicleStyle.vehicles.value
        if (installedStyle !== style || installedVehicles != vstyle || ptsSrc == null) {
            VehicleLayers.install(style, belowLayerId, vstyle)
            VehicleFocus.clear(style)
            VehicleSprites.ensureArrow(style, density)
            ptsSrc = style.getSourceAs(VehicleIds.SRC)
            flatSrc = style.getSourceAs(VehicleIds.FLAT_SRC)
            solidSrc = style.getSourceAs(VehicleIds.SOLID_SRC)
            installedStyle = style; installedVehicles = vstyle
            sentPts = VehicleJson.EMPTY; sentFlat = VehicleJson.EMPTY; sentSolid = VehicleJson.EMPTY
            lastPtsMs = 0L; lastShapeMs = 0L
        }
        val now = SystemClock.elapsedRealtime()
        val wallMs = System.currentTimeMillis()
        val nowS = wallMs / 1000.0
        val cam = map.cameraPosition
        val zoom = cam.zoom
        surfaceRuleOn = placeOn && zoom >= SURFACE_RULE_MIN_ZOOM
        restorePose(map, cam)
        if (idlePassSkip(cam, now, style, vstyle)) return
        idleOk = false
        tilted = VehicleShapes.tiltGate(tilted, cam.tilt)
        val b = viewOf(map)
        if (placeOn && now - VehicleRoads.lastMs >= VehicleRoads.intervalMs()) refreshRoads(style, b, now)
        val centerLat = cam.target?.latitude ?: ((b.n + b.s) / 2)
        val centerLng = b.midLng
        val mpp = VehicleShapes.metersPerPixel(zoom, centerLat)
        val rep = VehicleShapes.repFor(zoom, vstyle)
        val sel = _selection.value
        if (matchReady.getAndSet(false)) reapplyMatches()
        // How fast the camera is moving: a fast pan or zoom takes a slower update, nobody can see a vehicle's few pixels then.
        val fastCam = !camLat.isNaN() && VehicleCadence.fast(
            VehicleCadence.cameraMovePx(
                (centerLat - camLat) * 111_320.0, (centerLng - camLng) * 111_320.0 * Math.cos(Math.toRadians(centerLat)),
                zoom - camZoom, mpp,
            ),
        )
        camLat = centerLat; camLng = centerLng; camZoom = zoom
        // A change of form, style or pick shows at once; anything else waits for its interval.
        // The 3D overlay draws the vehicles in its zoom band; the flat forms step aside.
        val t3d = Transit3d.wants(zoom)
        val formKey = ((((if (vstyle) 1 else 0) * 4 + rep) * 2 + (if (tilted) 1 else 0)) * 2 + (if (t3d) 1 else 0)) * 31 + (sel?.id?.hashCode() ?: 0)
        val force = formKey != lastFormKey
        lastFormKey = formKey
        if (force) shapePending = true
        val polysShown = sentFlat.length != VehicleJson.EMPTY.length || sentSolid.length != VehicleJson.EMPTY.length
        val ptsDue = !t3d && (force || now - lastPtsMs >= VehicleCadence.pointInterval(mpp, fastCam))
        val shapeDue = !t3d && ((shapePending && now - lastShapeMs >= VehicleCadence.SHAPE_MIN_MS) || ((rep == 2 || polysShown) && now - lastShapeMs >= VehicleCadence.shapeInterval(mpp, fastCam)))
        if (sel == null && !ptsDue && !shapeDue && !t3d) {
            VehicleFocus.paint(style, null, 0.0, 0.0, 0.0, false, wallMs)
            return
        }

        if (now - feedsCacheMs >= 500L) { feedsCache = feedsFor(zoom, b); feedsCacheMs = now }
        activeN = 0
        for (i in feedsCache.indices) {
            val f = feedsCache[i]
            if (health[f.id]?.fresh != false && activeN < activeFeeds.size) activeFeeds[activeN++] = f
        }
        val padLat = (b.n - b.s) * VehicleShapes.VIEW_MARGIN
        val padLng = (b.e - b.w) * VehicleShapes.VIEW_MARGIN
        var selIdx = -1
        var selFound = false
        var selLat = 0.0; var selLng = 0.0; var selHd = 0.0
        candN = 0; railPtsN = 0
        if (activeN > 0 || sel != null) {
            // A vehicle whose last fix is far outside the view (farther than it can have driven since) is skipped
            // before its motion is evaluated: a feed of thousands (a whole country) costs a few comparisons each.
            val cullLat = padLat + 300.0 / 111_320.0
            for ((vehicleId, g) in glides) {
                // The picked vehicle keeps its feed whatever the view-based feed choice says (one failed poll, the 3 feed cap, a pause).
                val feed = activeFeed(g.feedId) ?: (if (sel != null && g.vid == sel.id) anyFeed(g.feedId) else null) ?: continue
                if (isStale(nowS, g.fixTs)) continue
                if (sel == null || g.vid != sel.id) {
                    val reachDeg = cullLat + MAX_SPEED_MPS * Math.min(Math.max(nowS - g.fixTs, 0.0), PREDICT_CAP_S) / 111_320.0
                    val reachLng = reachDeg / Math.max(Math.cos(Math.toRadians(g.toLat)), 0.05) + padLng
                    // The whole glide (from where it was drawn to its fix) must miss the view, or a gliding vehicle would vanish mid-screen.
                    val gl = nearLng(g.toLng, b.midLng)
                    val fl = nearLng(g.fromLng, b.midLng)
                    if (Math.max(g.toLat, g.fromLat) < b.s - reachDeg || Math.min(g.toLat, g.fromLat) > b.n + reachDeg ||
                        Math.max(gl, fl) < b.w - reachLng || Math.min(gl, fl) > b.e + reachLng) continue
                }
                val d = predictedAlong(g, now, nowS)
                val track = if (!d.isNaN()) drawTrackOf(g) else null
                val lat: Double; val lng: Double; val hd: Double
                if (track != null) {
                    VehicleShapes.sample(track.pts, track.cumM, track.totalM, d, sampleBuf)
                    lat = sampleBuf[0]; lng = sampleBuf[1]
                    hd = VehicleShapes.bearingDeg(sampleBuf[2], sampleBuf[3])
                } else {
                    positionInto(g, now, nowS, posBuf)
                    lat = posBuf[0]; lng = posBuf[1]
                    hd = glideHeading(g)
                }
                if (StopCallouts.active) StopCallouts.offer(g.tripId.orEmpty(), lat, lng, now)
                val vid = g.vid ?: "d:$vehicleId".also { g.vid = it }
                val isSel = sel != null && vid == sel.id
                if (isSel) {
                    selFound = true; selLat = lat; selLng = lng; selHd = hd
                    notePickedSpeed(vid, if (track == null) Double.NaN else if (d >= track.totalM - 0.5) 0.0 else g.predSpeed, now)
                }
                val vl = nearLng(lng, b.midLng)
                if (lat < b.s - padLat || lat > b.n + padLat || vl < b.w - padLng || vl > b.e + padLng) continue
                var look = g.look
                if (look == null || g.lookGen != indexGen) {
                    look = glideLook(g, feed, vid, indexes[feed.id], routeIndexes[feed.id])
                    g.look = look; g.lookGen = indexGen
                }
                // An unnamed vehicle (mode unknown) gives way to Transitous's named ones while Transitous has any for the view.
                if (!look.typed && !isSel && transitSegs.isNotEmpty()) continue
                if (tramOn && !isSel && dupOf(look, lat, lng) >= 0) continue
                if (!isSel && belowGround(look, lat, lng)) continue
                val c = nextCand()
                c.look = look; c.lat = lat; c.lng = lng; c.hd = hd; c.d = d
                c.pts = track?.pts; c.cum = track?.cumM; c.total = track?.totalM ?: 0.0
                c.glide = g; c.seg = null
                if (isSel) selIdx = candN - 1
            }
        }
        // Transitous where no direct feed covers the view, and for the classes the direct feeds in view lack.
        var cover = 0
        for (i in 0 until activeN) cover = cover or (feedClasses[activeFeeds[i]!!.id] ?: 1)
        if (!wholeNetwork(cover) && zoom >= MIN_ZOOM && b.n - b.s < TRANSIT_SPAN_DEG && b.e - b.w < TRANSIT_SPAN_DEG) {
            val segs = drawnSegs(nowS)
            for (si in segs.indices) {
                val seg = segs[si]
                if ((cover and classBit(seg.look.kind3d)) != 0) continue // a live feed in view draws this class
                if (!segPositionInto(seg, nowS, posBuf)) continue
                val lat = posBuf[0]; val lng = posBuf[1]
                var hd = if (segPositionInto(seg, nowS + 2.0, posBuf2)) headingOrNaN(lat, lng, posBuf2[0], posBuf2[1]) else Double.NaN
                // The matched line's own tangent where the vehicle is, never the chord to where it will be in 2 s (that cuts every bend, and the 3D overlay already draws the tangent).
                if (placeOn && seg.totalM > 0.0) { VehicleShapes.sample(seg.trk(), seg.cumA, seg.totalM, segDist(seg, nowS), tanBuf); hd = VehicleShapes.bearingDeg(tanBuf[2], tanBuf[3]) }
                if (hd.isNaN()) hd = headingOrNaN(seg.pts[0].lat, seg.pts[0].lng, seg.pts[1].lat, seg.pts[1].lng)
                if (hd.isNaN()) hd = 0.0
                val look = seg.look
                if (StopCallouts.active) StopCallouts.offer(look.trip, lat, lng, now)
                val isSel = sel != null && look.vid == sel.id
                if (isSel) {
                    selFound = true; selLat = lat; selLng = lng; selHd = hd
                    notePickedSpeed(look.vid, (segDist(seg, nowS + 1.0) - segDist(seg, nowS - 1.0)) / 2.0, now)
                }
                val vl = nearLng(lng, b.midLng)
                if (lat < b.s - padLat || lat > b.n + padLat || vl < b.w - padLng || vl > b.e + padLng) continue
                if (tramOn && !isSel && dupOf(look, lat, lng) >= 0) continue // the live fix of the same vehicle is already drawn
                if (!isSel && belowGround(look, lat, lng)) continue
                val c = nextCand()
                c.look = look; c.lat = lat; c.lng = lng; c.hd = hd; c.d = segDist(seg, nowS)
                c.pts = seg.trk(); c.cum = seg.cumA; c.total = seg.totalM
                c.glide = null; c.seg = seg
                if (isSel) selIdx = candN - 1
            }
        }
        if (sel != null) {
            if (heldId != sel.id) { heldId = sel.id; lostAtMs = 0L; heldLat = Double.NaN }
            if (selFound) {
                lostAtMs = 0L
                heldLat = selLat; heldLng = selLng; heldHd = selHd
            } else {
                // Not in this pass: a poll that omitted it, a late or failed feed, a new id. Look for it under another id on the same
                // line near where it was, else hold its last place for the grace window with Follow still on; only then drop the pick.
                val k = if (heldLat.isNaN()) -1 else FollowKeep.rebind(
                    candN, sel.id, heldLat, heldLng,
                    { cands[it].look.vid }, { sel.line.isNotBlank() && cands[it].look.label == sel.line },
                    { cands[it].lat }, { cands[it].lng }, ::haversine,
                )
                if (k >= 0) {
                    val l = cands[k].look
                    _selection.value = SelectedVehicle(l.vid, l.label, l.color, l.dest, l.transit, l.live, l.delay, l.rail, l.trip, l.feed)
                    heldId = l.vid; lostAtMs = 0L
                    selFound = true; selIdx = k; selLat = cands[k].lat; selLng = cands[k].lng; selHd = cands[k].hd
                    heldLat = selLat; heldLng = selLng; heldHd = selHd
                } else {
                    if (lostAtMs == 0L && !heldLat.isNaN()) lostAtMs = now
                    if (!heldLat.isNaN() && FollowKeep.lostAction(false, lostAtMs, now) == FollowKeep.Lost.HOLD) {
                        selFound = true; selLat = heldLat; selLng = heldLng; selHd = heldHd
                    } else {
                        val wasFollowing = _following.value
                        _selection.value = null
                        if (wasFollowing) {
                            _following.value = false
                            appContext?.let { c -> runCatching { Toast.makeText(c, R.string.live_vehicle_follow_lost, Toast.LENGTH_LONG).show() } }
                        }
                        heldId = null; lostAtMs = 0L
                    }
                }
            }
        }
        lastDrawn = candN
        // Which vehicles get a footprint: the 60 nearest the center (the picked one always), the rest stay sprites.
        if (rep == 2 && candN > 0 && !t3d) {
            if (d2buf.size < candN) { d2buf = DoubleArray(candN * 2); d2sort = DoubleArray(candN * 2); shapedBuf = BooleanArray(candN * 2) }
            val cosC = Math.cos(Math.toRadians(centerLat))
            for (i in 0 until candN) {
                val c = cands[i]
                val dy = (c.lat - centerLat) * 111_320.0
                val dx = (nearLng(c.lng, centerLng) - centerLng) * 111_320.0 * cosC
                d2buf[i] = dx * dx + dy * dy
            }
            VehicleShapes.nearestInto(d2buf, candN, VehicleShapes.MAX_SHAPES, selIdx, d2sort, shapedBuf)
        }
        val q = VehicleJson.quantumDeg(mpp)

        if (ptsDue) {
            lastPtsMs = now
            VehicleJson.begin(sbPts)
            for (i in 0 until candN) if (i != selIdx) emitPoint(sbPts, cands[i], rep, sel, style, density, rep == 2 && shapedBuf[i], q)
            if (selIdx >= 0) emitPoint(sbPts, cands[selIdx], rep, sel, style, density, rep == 2 && shapedBuf[selIdx], q) // the picked one on top
            VehicleJson.end(sbPts)
            if (!sentPts.contentEquals(sbPts)) {
                sentPts = sbPts.toString()
                ptsSrc?.setGeoJson(sentPts)
            }
        }
        if (shapeDue) {
            lastShapeMs = now
            shapePending = false
            VehicleJson.begin(sbFlat); VehicleJson.begin(sbSolid)
            if (rep == 2) {
                for (i in 0 until candN) if (shapedBuf[i]) addFootprint(cands[i], mpp, i == selIdx, sel, q)
            }
            VehicleJson.end(sbFlat); VehicleJson.end(sbSolid)
            if (!sentFlat.contentEquals(sbFlat)) {
                sentFlat = sbFlat.toString()
                flatSrc?.setGeoJson(sentFlat)
            }
            if (!sentSolid.contentEquals(sbSolid)) {
                sentSolid = sbSolid.toString()
                solidSrc?.setGeoJson(sentSolid)
            }
        }

        if (t3d) emptySourcesFor3d()
        VehicleFocus.paint(style, sel, selLat, selLng, selHd, selFound, wallMs)
        StopCallouts.frame(style, now, density) // the open stop's bubbles: a source of their own, once a second
        // In the 3D band Follow moves the camera every frame ([followFrame]); a picked vehicle off screen is not in the overlay's list.
        if (_following.value && selFound && (!t3d || selIdx < 0)) followStep(map, selLat, selLng, selHd, mpp)
        if (t3d) Transit3d.kick()
        idleOk = t3d && sel == null && !force && !_following.value
        idleAtMs = now; idleStyle = vstyle
        // Pool slots past this pass hold no vehicle (no stale shapes kept alive).
        for (i in candN until cands.size) { val c = cands[i]; if (c.glide == null && c.seg == null && c.pts == null) break; c.glide = null; c.seg = null; c.pts = null; c.cum = null }
    }

    private var roadPts = DoubleArray(256)
    private val rrView = DoubleArray(4)
    private var rrOk = false
    private var rrReadMs = 0L

    /** Reads the basemap's streets and tracks near the vehicles with no shape, once per [VehicleRoads.REFRESH_MS]. */
    private fun refreshRoads(style: Style, b: ViewBox, now: Long) {
        var n = 0
        // Which kinds of line this read must load: the read is main-thread work and a street read is the big one, so a read for tracks alone skips the streets.
        var needRoad = false; var needRail = false
        fun add(lat: Double, lng: Double) {
            if (n * 2 + 2 > roadPts.size) roadPts = roadPts.copyOf(roadPts.size * 2)
            roadPts[n * 2] = lat; roadPts[n * 2 + 1] = lng; n++
        }
        run {
            // A metro or train only needs the tracks until its network's running side is decided (see railVotes).
            for (i in 0 until candN) { val c = cands[i]; if (VehicleRoads.sideKindOf(c.look.kind3d) == 2 && railNetOf(c).runSide == 0) { add(c.lat, c.lng); needRail = true } }
            for (g in glides.values) {
            if (g.usePrediction) continue
            val l = nearLng(g.toLng, b.midLng)
            if (g.toLat < b.s - 0.003 || g.toLat > b.n + 0.003 || l < b.w - 0.003 || l > b.e + 0.003) continue
            add(g.toLat, g.toLng); needRoad = true; needRail = true
            }
        }
        var mn = 0
        matchIds.clear()
        val nowS = System.currentTimeMillis() / 1000L
        var legs = 0
        fun addLeg(s: TransitSeg) {
            if (legs >= MATCH_LEGS_PER_READ || mn >= 4000 || !wantsMatch(s)) return
            // Only a leg that runs now (or within two minutes) and lies in view is drawn, so only its track is read.
            if (nowS < s.depS - 120 || nowS > s.arrS + 60 || !legInView(s, b)) return
            legs++
            if (VehicleRoads.sideKindOf(s.look.kind3d) == 0) needRoad = true else needRail = true
            matchIds += s.id
            val pts = s.pts
            for (i in 1 until pts.size) {
                val a = pts[i - 1]; val c = pts[i]
                // Only the part of the leg in view (a 15 km train leg through a city would use the whole point budget and starve the buses).
                if (Math.max(a.lat, c.lat) < b.s - 0.004 || Math.min(a.lat, c.lat) > b.n + 0.004 ||
                    nearLng(Math.max(a.lng, c.lng), b.midLng) < b.w - 0.004 || nearLng(Math.min(a.lng, c.lng), b.midLng) > b.e + 0.004) continue
                val chordM = haversine(a.lat, a.lng, c.lat, c.lng)
                if (chordM > MATCH_MAX_CHORD_M) continue
                val steps = Math.max(1, Math.ceil(chordM / 100.0).toInt())
                for (k in 0..steps) {
                    if (mn * 2 + 2 > matchPts.size) matchPts = matchPts.copyOf(matchPts.size * 2)
                    val t = k.toDouble() / steps
                    matchPts[mn * 2] = a.lat + (c.lat - a.lat) * t; matchPts[mn * 2 + 1] = a.lng + (c.lng - a.lng) * t; mn++
                }
            }
        }
        for (s in transitSegs) if (VehicleRoads.sideKindOf(s.look.kind3d) >= 1) addLeg(s) // rail and tram first: fewer legs, and the chords that show most
        for (s in transitSegs) if (VehicleRoads.sideKindOf(s.look.kind3d) == 0) addLeg(s)
        // The surface rule needs the track lines around each metro, train and tram, drawn or held back, as far as it can travel before the next read (200 m pad).
        for (i in 0 until railPtsN) {
            if (mn >= 4000) break
            if (mn * 2 + 2 > matchPts.size) matchPts = matchPts.copyOf(matchPts.size * 2)
            matchPts[mn * 2] = railPts[i * 2]; matchPts[mn * 2 + 1] = railPts[i * 2 + 1]; mn++; needRail = true
        }
        // A direct feed's coarse trip shapes that vehicles ride (queued by matchedShape): the part of each in view, up to 12 per read.
        shapeSampled.clear()
        for ((k, v) in shapeQueue) {
            if (shapeSampled.size >= 12 || mn >= 4000) break
            val pts = v.first.pts
            var any = false
            for (i in 1 until pts.size) {
                val a = pts[i - 1]; val c = pts[i]
                val la0 = Math.min(a.lat, c.lat); val la1 = Math.max(a.lat, c.lat)
                val lo0 = nearLng(Math.min(a.lng, c.lng), b.midLng); val lo1 = nearLng(Math.max(a.lng, c.lng), b.midLng)
                if (la1 < b.s - 0.004 || la0 > b.n + 0.004 || lo1 < b.w - 0.004 || lo0 > b.e + 0.004) continue
                val chordM = haversine(a.lat, a.lng, c.lat, c.lng)
                if (chordM > MATCH_MAX_CHORD_M) continue
                any = true
                val steps = Math.max(1, Math.ceil(chordM / 100.0).toInt())
                for (q in 0..steps) {
                    if (mn * 2 + 2 > matchPts.size) matchPts = matchPts.copyOf(matchPts.size * 2)
                    val t = q.toDouble() / steps
                    matchPts[mn * 2] = a.lat + (c.lat - a.lat) * t; matchPts[mn * 2 + 1] = a.lng + (c.lng - a.lng) * t; mn++
                }
            }
            if (any) { shapeSampled += k; if (v.second == 0) needRoad = true else needRail = true } else shapeQueue.remove(k)
        }
        // The read converts every street feature of the tiles on screen and keeps the lines near the points. On a still view it asks for the whole view
        // (a grid of points over it), so a vehicle that stays inside the view needs no second read: skip it while the view is the same (at most 60 s).
        var skipRead = false
        var readN = n
        if (mn == 0 && n > 0) {
            val same = rrOk && rrView[0] == b.s && rrView[1] == b.w && rrView[2] == b.n && rrView[3] == b.e
            var inside = same
            if (inside) for (i in 0 until n) { val la = roadPts[i * 2]; val ln = nearLng(roadPts[i * 2 + 1], b.midLng); if (la < b.s || la > b.n || ln < b.w || ln > b.e) { inside = false; break } }
            if (inside && VehicleRoads.lastLines > 0 && now - rrReadMs < 60_000L) skipRead = true
            else {
                val g = 10
                if ((n + g * g) * 2 > roadPts.size) roadPts = roadPts.copyOf((n + g * g) * 4)
                for (i in 0 until g) for (j in 0 until g) {
                    roadPts[readN * 2] = b.s + (b.n - b.s) * (i + 0.5) / g; roadPts[readN * 2 + 1] = b.w + (b.e - b.w) * (j + 0.5) / g; readN++
                }
                rrView[0] = b.s; rrView[1] = b.w; rrView[2] = b.n; rrView[3] = b.e; rrOk = true
            }
        } else rrOk = false
        if (skipRead) VehicleRoads.lastMs = now
        else { rrReadMs = now; VehicleRoads.refresh(style, roadPts, readN, matchPts, mn, now, needRoad, needRail) }
        railVotes()
        matchSegs()
    }

    private const val MATCH_LEGS_PER_READ = 80
    /** A leg longer than this is an intercity coach or train (one reply held a 220 km coach leg of 2,400 points and one of 540 km): its chords are not a city's street grid and sampling them took 52,000 points and a 1.6 s read. A chord longer than [MATCH_MAX_CHORD_M] is not sampled either. */
    private const val MATCH_MAX_LEG_M = 25_000.0
    private const val MATCH_MAX_CHORD_M = 2_500.0
    private var matchPts = DoubleArray(512)
    /** The legs whose sample points went into the last read: only these have their lines loaded, so only these are matched. */
    private val matchIds = HashSet<String>()
    /** Transitous leg id -> its polyline put back on the mapped track ([TrackMatch]); written by the matching thread, read on the main thread. */
    private val matched = ConcurrentHashMap<String, List<LatLng>>()
    /** Legs finished matching (every long chord either replaced or judged to have no track), and how many tries the others had. */
    private val matchDone: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val matchTries = ConcurrentHashMap<String, Int>()
    private val matchScore = ConcurrentHashMap<String, Int>()
    private val matchBusy = AtomicBoolean(false)
    private val matchReady = AtomicBoolean(false)
    private val matchExec by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vehMatch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    /** The legs as fetched (skew applied), before any matched polyline is swapped in. */
    private var transitSegsRaw: List<TransitSeg> = emptyList()

    /** True when a leg's box lies inside or touches the view padded by about 300 m. */
    private fun legInView(s: TransitSeg, b: ViewBox): Boolean {
        var lo = 90.0; var hi = -90.0; var w = 1e9; var e = -1e9
        for (p in s.pts) { val l = nearLng(p.lng, b.midLng); if (p.lat < lo) lo = p.lat; if (p.lat > hi) hi = p.lat; if (l < w) w = l; if (l > e) e = l }
        val pad = 0.003
        return hi >= b.s - pad && lo <= b.n + pad && e >= b.w - pad && w <= b.e + pad
    }

    /** A bus, tram, metro or train leg whose polyline is coarse (a vertex every 40 m or more on average: the stop points and chords between them; 1647 of 1838 bus legs of one Spanish city reply were two-point chords). */
    private fun wantsMatch(seg: TransitSeg): Boolean =
        VehicleRoads.sideKindOf(seg.look.kind3d) >= 0 && seg.pts.size >= 2 && seg.id !in matchDone && seg.totalM <= MATCH_MAX_LEG_M &&
            (seg.totalM / (seg.pts.size - 1) > TrackMatch.MIN_CHORD_M || hasDrawn(seg))

    /** A rail or tram leg whose own color has a drawn line (the colored layer): it rides that line even when its own vertices are fine (a fine leg can lie 50 m beside the drawn line). */
    private fun hasDrawn(seg: TransitSeg): Boolean = VehicleRoads.sideKindOf(seg.look.kind3d) >= 1 && seg.color != null && VehicleRoads.routeByColor.containsKey(seg.color.lowercase())

    /** A direct feed's trip shapes put back on the street or track the same way (key feed|shape): the matched track once it exists, else the shape itself (and a coarse shape is queued for the next read). A vehicle re-seats on the new track at its next fix. */
    private val shapeMatched = ConcurrentHashMap<String, ShapeTrack>()
    private val shapeQueue = ConcurrentHashMap<String, Pair<ShapeTrack, Int>>()
    private val shapeDone: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val shapeTries = ConcurrentHashMap<String, Int>()
    private val shapeScore = ConcurrentHashMap<String, Int>()
    private val shapeSampled = HashSet<String>()
    private fun matchedShape(feedId: String, shapeId: String, t: ShapeTrack, sideKind: Int): ShapeTrack {
        if (!placeOn || sideKind < 0) return t
        val k = "$feedId|$shapeId"
        shapeMatched[k]?.let { return it }
        if (k !in shapeDone && t.pts.size >= 2 && t.totalM / (t.pts.size - 1) > TrackMatch.MIN_CHORD_M) shapeQueue.putIfAbsent(k, t to sideKind)
        return t
    }

    /** The legs with their matched polylines swapped in (a copy per matched leg); the same list when none. */
    private fun applyMatches(segs: List<TransitSeg>): List<TransitSeg> {
        if (matched.isEmpty()) return segs
        var any = false
        val out = segs.map { sg ->
            val m = matched[sg.id]
            if (m != null && m !== sg.pts) {
                any = true
                val (c, t) = trackLengths(m)
                sg.copy(pts = m, cumM = c, totalM = t)
            } else sg
        }
        return if (any) out else segs
    }

    /** The drawn legs from the raw ones. */
    private fun reapplyMatches() { transitSegs = if (placeOn) applyMatches(transitSegsRaw) else transitSegsRaw }

    /**
     * The coarse legs of the last read are matched on a worker thread (one graph per kind per read, then a search per chord); the main
     * thread only swaps the finished lists in ([matchReady]). A leg with a chord that had no track yet (its tiles not loaded) is tried
     * again on up to three later reads.
     */
    private fun matchSegs() {
        if (!placeOn || !matchBusy.compareAndSet(false, true)) return
        val jobs = ArrayList<TransitSeg>()
        for (sg in transitSegsRaw) { if (jobs.size >= MATCH_LEGS_PER_READ) break; if (sg.id in matchIds && wantsMatch(sg)) jobs += sg }
        val road = VehicleRoads.roadLines; val rail = VehicleRoads.railLines
        val sjobs = shapeQueue.entries.filter { it.key in shapeSampled }.map { it.key to it.value }
        if ((jobs.isEmpty() && sjobs.isEmpty() && !VehicleRoads.drawnStale()) || (road.isEmpty() && rail.isEmpty() && VehicleRoads.routeSource.isEmpty())) { matchBusy.set(false); return }
        matchExec.execute {
            try {
                VehicleRoads.ensureDrawn()
                val route = VehicleRoads.routeLines; val byColor = VehicleRoads.routeByColor
                var roadM: TrackMatch.Matcher? = null
                var railM: TrackMatch.Matcher? = null
                val colorM = HashMap<String, TrackMatch.Matcher>()
                fun railMatcher(lat0: Double) = railM ?: TrackMatch.Matcher(rail, lat0, if (route.isEmpty()) null else TrackMatch.Matcher(route, lat0)).also { railM = it }
                for (sg in jobs) {
                    val isRoad = VehicleRoads.sideKindOf(sg.look.kind3d) == 0
                    val lat0 = sg.pts[sg.pts.size / 2].lat
                    // A rail or tram leg rides the DRAWN line of its own color when there is one (within 80 m of its stops, even a fine leg 50 m beside it), else the basemap's track, else any drawn line.
                    val own = if (isRoad) null else sg.color?.lowercase()?.let { c -> byColor[c]?.let { ls -> colorM.getOrPut(c) { TrackMatch.Matcher(ls, lat0, railMatcher(lat0), 10.0, 80.0) } } }
                    val mt = own ?: if (isRoad) (roadM ?: TrackMatch.Matcher(road, lat0).also { roadM = it }) else railMatcher(lat0)
                    val lines = if (isRoad) road else rail
                    if (lines.isEmpty() && own == null) continue
                    val st = IntArray(4)
                    val out = mt.match(sg.pts, st)
                    // A later try (more tiles loaded) replaces an earlier result only when it matched more chords; one made on the drawn line always replaces one made without it.
                    val drawnScore = if (own != null) 1_000_000 else 0
                    if (out !== sg.pts && st[3] + drawnScore > (matchScore[sg.id] ?: 0)) { matched[sg.id] = out; matchScore[sg.id] = st[3] + drawnScore }
                    val tries = (matchTries[sg.id] ?: 0) + 1
                    matchTries[sg.id] = tries
                    // A rail leg done without its drawn line is tried again when the lines arrive (they load on the view's own schedule), up to 12 reads.
                    val waitsForDrawn = own == null && !isRoad && sg.color != null && tries < 12
                    if ((st[1] + st[2] == 0 || tries >= 3) && !waitsForDrawn) matchDone += sg.id
                }
                for ((k, v) in sjobs) {
                    val t = v.first
                    val isRoad = v.second == 0
                    val lines = if (isRoad) road else rail
                    if (lines.isEmpty() && route.isEmpty()) continue
                    val lat0 = t.pts[t.pts.size / 2].lat
                    val mt = if (isRoad) (roadM ?: TrackMatch.Matcher(road, lat0).also { roadM = it }) else railMatcher(lat0)
                    val st = IntArray(4)
                    val out = mt.match(t.pts, st)
                    if (out !== t.pts && st[3] > (shapeScore[k] ?: 0)) { val (c, tot) = trackLengths(out); shapeMatched[k] = ShapeTrack(out, c.toDoubleArray(), tot); shapeScore[k] = st[3] }
                    val tries = (shapeTries[k] ?: 0) + 1
                    shapeTries[k] = tries
                    if (st[1] + st[2] == 0 || tries >= 3) { shapeDone += k; shapeQueue.remove(k) }
                }
                matchReady.set(true)
            } catch (_: Throwable) {
            } finally {
                matchBusy.set(false)
            }
        }
        if (matched.size > 4000) { matched.clear(); matchDone.clear(); matchTries.clear(); matchScore.clear() }
    }

    private val voteBuf = IntArray(2)
    private val tanBuf = DoubleArray(4)

    /** The track evidence of a rail vehicle's network: its feed, or a half-degree cell for Transitous. */
    private fun railNetOf(c: Cand) = VehicleRoads.net(if (c.look.feed.isNotEmpty()) c.look.feed else "t%d,%d".format(Math.floor(c.lat * 2).toInt(), Math.floor(c.lng * 2).toInt()))

    /** Each metro or train standing on a mapped track with a parallel track beside it votes for its network's running side (see [VehiclePlacement.RailEvidence]). */
    private fun railVotes() {
        for (i in 0 until candN) {
            val c = cands[i]
            if (VehicleRoads.sideKindOf(c.look.kind3d) != 2) continue
            val g = c.glide; val seg = c.seg
            val net = railNetOf(c)
            // The shape's own point, not the drawn one: the drawn one carries this very shift.
            val lat: Double; val lng: Double
            if (g != null) {
                val d = predictedAlong(g, SystemClock.elapsedRealtime(), System.currentTimeMillis() / 1000.0)
                val t = g.shape ?: continue
                if (d.isNaN()) continue
                pointAtDistanceInto(t.pts, t.cumM, t.totalM, d, voteBuf2); lat = voteBuf2[0]; lng = voteBuf2[1]
            } else if (seg != null) {
                val d = segDist(seg, System.currentTimeMillis() / 1000.0)
                pointAtDistanceInto(seg.pts, seg.cumA, seg.totalM, d, voteBuf2); lat = voteBuf2[0]; lng = voteBuf2[1]
            } else continue
            VehicleRoads.railVote(lat, lng, c.hd, voteBuf)
            if (voteBuf[0] == 1) net.vote(voteBuf[1])
            // A schedule leg is drawn on ONE center line for both directions (a matched track or the route line), so it always takes the side shift once the network's side is known; only a GPS-fed vehicle that stands on a mapped track keeps its place.
            if (g != null) { g.railNet = net; g.railOn = voteBuf[0] == 1 } else if (seg != null) { seg.railNet = net; seg.railOn = false }
        }
    }
    private val voteBuf2 = DoubleArray(2)

    /** The flat vehicles' sources, emptied once when the 3D overlay takes over. */
    private fun emptySourcesFor3d() {
        if (sentPts.length != VehicleJson.EMPTY.length) { sentPts = VehicleJson.EMPTY; ptsSrc?.setGeoJson(sentPts) }
        if (sentFlat.length != VehicleJson.EMPTY.length) { sentFlat = VehicleJson.EMPTY; flatSrc?.setGeoJson(sentFlat) }
        if (sentSolid.length != VehicleJson.EMPTY.length) { sentSolid = VehicleJson.EMPTY; solidSrc?.setGeoJson(sentSolid) }
    }

    // ---- The 3D overlay's per-frame view (main thread) ----

    /** One vehicle as the 3D overlay sees it at a frame's own time. */
    internal class FrameVehicle {
        lateinit var look: Look
        var lat = 0.0; var lng = 0.0; var hd = 0.0
        /** Meters along [pts] (the vehicle's center), NaN when it has no track. */
        var d = Double.NaN
        var pts: List<LatLng>? = null; var cum: DoubleArray? = null; var total = 0.0
        /** The glide's [Glide.seatGen] (0 for a Transitous leg): a change means the vehicle was re-seated on its track. */
        var seatGen = 0
    }
    private val fSample = DoubleArray(4)
    private val fPos = DoubleArray(2)
    private val fPos2 = DoubleArray(2)

    /** How many vehicles the last pass found in view (the overlay walks 0 until this). */
    internal fun frameCount(): Int = candN

    /**
     * Vehicle [i] of the last pass, its motion evaluated at [nowMs] (elapsedRealtime) and [nowS]
     * (wall seconds, fractional): the same pure motion model the pass used, at the display's own
     * frame time, so the overlay glides at the frame rate instead of the pass's 20 per second.
     */
    internal fun frameEval(i: Int, nowMs: Long, nowS: Double, out: FrameVehicle): Boolean {
        if (i < 0 || i >= candN) return false
        val c = cands[i]
        out.look = c.look
        val g = c.glide
        val seg = c.seg
        out.seatGen = g?.seatGen ?: 0
        if (g != null) {
            if (isStale(nowS, g.fixTs)) return false
            val d = predictedAlong(g, nowMs, nowS)
            val track = if (!d.isNaN()) drawTrackOf(g) else null
            if (track != null) {
                VehicleShapes.sample(track.pts, track.cumM, track.totalM, d, fSample)
                out.lat = fSample[0]; out.lng = fSample[1]
                out.hd = VehicleShapes.bearingDeg(fSample[2], fSample[3])
                out.d = d; out.pts = track.pts; out.cum = track.cumM; out.total = track.totalM
            } else {
                positionInto(g, nowMs, nowS, fPos)
                out.lat = fPos[0]; out.lng = fPos[1]; out.hd = glideHeading(g)
                out.d = Double.NaN; out.pts = null; out.cum = null; out.total = 0.0
            }
        } else if (seg != null) {
            if (!segPositionInto(seg, nowS, fPos)) return false
            out.lat = fPos[0]; out.lng = fPos[1]
            var hd = if (segPositionInto(seg, nowS + 2.0, fPos2)) headingOrNaN(fPos[0], fPos[1], fPos2[0], fPos2[1]) else Double.NaN
            if (hd.isNaN()) hd = c.hd
            out.hd = hd
            out.d = segDist(seg, nowS); out.pts = seg.trk(); out.cum = seg.cumA; out.total = seg.totalM
        } else {
            out.lat = c.lat; out.lng = c.lng; out.hd = c.hd
            out.d = c.d; out.pts = c.pts; out.cum = c.cum; out.total = c.total
        }
        return true
    }

    /** Follow, one display frame: the overlay calls this with the picked vehicle where it draws it this frame. */
    internal fun followFrame(map: MapLibreMap, lat: Double, lng: Double, hd: Double, zoom: Double) {
        if (_following.value) followStep(map, lat, lng, hd, VehicleShapes.metersPerPixel(zoom, lat))
    }

    /** Picks vehicle [id], which the 3D overlay found under a finger. */
    internal fun tapVid(id: String) {
        val c = (0 until candN).firstOrNull { cands[it].look.vid == id }?.let { cands[it].look } ?: return
        if (_selection.value?.id != id) { _following.value = false; followLat = Double.NaN }
        _selection.value = SelectedVehicle(id, c.label, c.color, c.dest, c.transit, c.live, c.delay, c.rail, c.trip, c.feed)
        Transit3d.kickNow()
    }

    /** One vehicle's point feature. [shaped] says it is drawn as a footprint (the point is then only its tap target and label). */
    private fun emitPoint(sb: StringBuilder, c: Cand, rep: Int, sel: SelectedVehicle?, style: Style, density: Float, shaped: Boolean, q: Double) {
        val look = c.look
        val dim = sel != null && VehicleFocus.dimmed(sel.id, sel.line, sel.color, look.vid, look.label, look.color)
        var repI = if (shaped) 2 else if (rep >= 1) 1 else 0
        var img: String? = null
        if (repI == 1) {
            img = VehicleSprites.name(style, look.train, look.color, !look.live, density)
            if (img == null) repI = 0 // past the image cap: a dot
        }
        if (sb[sb.length - 1] != '[') sb.append(',')
        VehicleJson.appendPoint(sb, look.prefix, repI, img, c.hd, sel != null && look.vid == sel.id, dim, c.lat, c.lng, q)
    }

    /** The footprint polygons of one vehicle, written to the flat or the solid builder: each car along its route shape (or straight along its heading). */
    private fun addFootprint(c: Cand, mpp: Double, isSel: Boolean, sel: SelectedVehicle?, q: Double) {
        val look = c.look
        val dim = sel != null && VehicleFocus.dimmed(sel.id, sel.line, sel.color, look.vid, look.label, look.color)
        val hollow = !look.live
        val dims = VehicleShapes.dimsFor(look.kind)
        val scale = VehicleShapes.legibilityScale(dims.totalM, mpp)
        val track = c.pts
        val cumA = c.cum
        val onShape = track != null && cumA != null && !c.d.isNaN() && track.size >= 2
        val centerM = if (onShape) c.d else dims.totalM * scale / 2
        val extrude = tilted && !dim && !hollow
        val halfW = dims.widthM * scale / 2.0
        for (k in 0 until dims.cars) {
            VehicleShapes.carSpan(dims, scale, centerM, k, spanBuf)
            if (onShape) VehicleShapes.bodyRing(track!!, cumA!!, c.total, spanBuf[0], spanBuf[1], halfW, ringBuf, distBuf, sampleBuf)
            else VehicleShapes.straightRing(c.lat, c.lng, c.hd, spanBuf[0] - centerM, spanBuf[1] - centerM, halfW, ringBuf)
            val n = ringBuf.points
            if (n < 4) continue
            val sb = if (extrude) sbSolid else sbFlat
            if (sb[sb.length - 1] != '[') sb.append(',')
            if (extrude) VehicleJson.appendSolidPolygon(sb, look.color, lighter(look.color), dims.heightM, dims.heightM - VehicleShapes.ROOF_CAP_M, ringBuf.a, n, q)
            else VehicleJson.appendFlatPolygon(sb, look.color, hollow, dim, isSel, ringBuf.a, n, q)
        }
    }

    private var followMs = 0L

    /** The picked vehicle's speed in m/s as its motion model drives it, eased; NaN without a model. The Cyber card shows it. */
    @Volatile var pickedSpeedMps = Double.NaN
        private set
    private var pickedSpeedMs = 0L
    private var pickedSpeedId: String? = null

    private fun notePickedSpeed(id: String, target: Double, now: Long) {
        if (id != pickedSpeedId || target.isNaN()) { pickedSpeedId = id; pickedSpeedMps = target; pickedSpeedMs = now; return }
        pickedSpeedMps = if (pickedSpeedMps.isNaN()) target else CyberGeo.smooth(pickedSpeedMps, target.coerceAtLeast(0.0), (now - pickedSpeedMs).toDouble(), 1_000.0)
        pickedSpeedMs = now
    }

    private val chaseBuf = DoubleArray(2)
    // The map's angle before a Cyber Follow took the camera, NaN when there is none to put back. A hand on the map forgets it.
    private var preTilt = Double.NaN
    private var preBearing = 0.0

    /** Follow has ended: the map eases to the angle it had. */
    private fun restorePose(map: MapLibreMap, pose: org.maplibre.android.camera.CameraPosition) {
        if (preTilt.isNaN() || _following.value) return
        val to = org.maplibre.android.camera.CameraPosition.Builder(pose).tilt(preTilt).bearing(preBearing).build()
        preTilt = Double.NaN
        map.easeCamera(CameraUpdateFactory.newCameraPosition(to), 800)
    }

    /** Set when vehicle Follow takes the camera; the map view reads it once from its camera-move listener and treats it as a pan, which drops my-location follow (the free-drive ticker would pull the camera back to the user's fix). */
    @Volatile private var followStartPending = false
    internal fun takeFollowStart(): Boolean { val v = followStartPending; followStartPending = false; return v }

    /** The user's hand, or the 5 s after it, owns the camera: Follow does not move it. */
    private fun followPaused(): Boolean = userGesture || SystemClock.elapsedRealtime() < followPauseUntilMs

    /**
     * Follow: the middle of the map rides the picked vehicle. Anything else that moved the camera ends it; a gesture only pauses it.
     * [followLat] and [followLng] are where the camera was put, which is what the disturbance check compares against.
     * In the Cyber style the camera tilts, turns to the vehicle's heading [hd] and looks a little ahead of it, each easing by its own time.
     */
    private fun followStep(map: MapLibreMap, vLat: Double, vLng: Double, hd: Double, mpp: Double) {
        if (followPaused()) return
        val pose = map.cameraPosition
        val cur = pose.target ?: return
        val chase = CyberFocus.allowed() && !hd.isNaN()
        var lat = vLat; var lng = vLng
        if (chase) { CyberGeo.chaseCenter(vLat, vLng, hd, CyberGeo.CHASE_AHEAD_DP * mpp, chaseBuf); lat = chaseBuf[0]; lng = chaseBuf[1] }
        if (!followLat.isNaN() && VehicleFocus.followDisturbed(haversine(cur.latitude, cur.longitude, followLat, followLng), mpp)) {
            _following.value = false; followLat = Double.NaN; return
        }
        val now = SystemClock.elapsedRealtime()
        val dt = if (followMs == 0L) 16.0 else (now - followMs).coerceIn(1L, 200L).toDouble()
        followMs = now
        val wantLng = nearLng(lng, cur.longitude) // across the date line the camera takes the short way
        val fromLat = if (followLat.isNaN()) cur.latitude else followLat
        val fromLng = if (followLat.isNaN()) cur.longitude else followLng
        if (followLat.isNaN()) {
            // The first frame: glide from where the camera is, never jump the distance to the vehicle.
            followStartPending = true
            easeFromLat = fromLat; easeFromLng = fromLng; easeStartMs = now
            easeDurMs = VehicleMotion.followEaseMs(haversine(fromLat, fromLng, lat, wantLng))
        }
        val share = VehicleMotion.followShare((now - easeStartMs).toDouble(), easeDurMs)
        var newLat = if (share < 1.0) easeFromLat + (lat - easeFromLat) * share else if (chase) CyberGeo.smooth(fromLat, lat, dt, CyberGeo.TAU_CENTER_MS) else lat
        var newLng = if (share < 1.0) easeFromLng + (wantLng - easeFromLng) * share else if (chase) CyberGeo.smooth(fromLng, wantLng, dt, CyberGeo.TAU_CENTER_MS) else wantLng
        // A vehicle that jumps (a new block across town, a bad fix) is followed in a quick glide, never in one frame.
        val step = haversine(fromLat, fromLng, newLat, newLng)
        val capped = if (share >= 1.0) VehicleMotion.capStep(step, mpp * (dt / FRAME_MS).coerceIn(0.5, 4.0)) else step
        if (capped < step && step > 0.0) {
            val k = capped / step
            newLat = fromLat + (newLat - fromLat) * k
            newLng = fromLng + (newLng - fromLng) * k
        }
        if (chase) {
            // The angle the map had before, also when the style is switched during a Follow; it is put back at the end.
            if (preTilt.isNaN() && Math.abs(pose.tilt - CyberGeo.CHASE_TILT_DEG) > 12.0) { preTilt = pose.tilt; preBearing = pose.bearing }
            map.moveCamera(CameraUpdateFactory.newCameraPosition(
                org.maplibre.android.camera.CameraPosition.Builder(pose).target(org.maplibre.android.geometry.LatLng(newLat, newLng))
                    .tilt(CyberGeo.smooth(pose.tilt, CyberGeo.CHASE_TILT_DEG, dt, CyberGeo.TAU_TILT_MS))
                    .bearing(CyberGeo.smoothAngle(pose.bearing, hd, dt, CyberGeo.TAU_BEARING_MS)).build(),
            ))
            followLat = newLat; followLng = newLng
            return
        }
        // A step under half a pixel redraws the whole map for nothing anyone can see.
        if (!followLat.isNaN() && share >= 1.0 && step < FOLLOW_MIN_PX * mpp) return
        map.moveCamera(CameraUpdateFactory.newLatLng(org.maplibre.android.geometry.LatLng(newLat, newLng)))
        followLat = newLat; followLng = newLng
    }

    private val nextIndexRetry = HashMap<String, Long>()

    /** A new schedule period renumbers every trip: when most live trips no longer match the index ([VehicleSchedule.scheduleStale]),
     *  fetch it again, from the agency's own address where the catalog has one. [VehicleSchedule.refreshWaitMs] limits how often. */
    private suspend fun maybeRefreshIndex(context: Context, feed: Feed, fixes: List<Fix>) {
        val index = indexes[feed.id].orEmpty()
        val onMirror = feed.staticDirectUrl.isNotEmpty() && feed.id !in preferDirect
        if (!scheduleStale(fixes, index, routeIndexes[feed.id], onMirror)) return
        if (feed.staticDirectUrl.isNotEmpty()) preferDirect += feed.id
        val cap = zipCapFor(context, feed)
        if (cap <= 0L) return
        val now = System.currentTimeMillis()
        val mark = refreshMark(context, feed)
        if (now < nextIndexRetry.getOrPut(feed.id) { runCatching { mark.readText().toLong() }.getOrDefault(0L) }) return
        fun waitFor(ms: Long) {
            nextIndexRetry[feed.id] = now + ms
            runCatching { mark.parentFile?.mkdirs(); mark.writeText((now + ms).toString()) }
        }
        waitFor(INDEX_FAIL_RETRY_MS) // an app closed in the middle of the download asks again in half an hour
        builtFrom.remove(feed.id)
        val fresh = withContext(Dispatchers.IO) { runCatching { loadIndex(context, feed, force = true, maxZipBytes = cap, unmetered = !metered(context)) }.getOrDefault(index) }
        if (fresh.isNotEmpty()) indexes[feed.id] = fresh
        val freshShapes = withContext(Dispatchers.IO) { runCatching { loadShapes(context, feed) }.getOrDefault(emptyMap()) }
        if (freshShapes.isNotEmpty()) shapeIndexes[feed.id] = freshShapes
        val freshRoutes = withContext(Dispatchers.IO) { runCatching { loadRoutes(routesFile(context, feed)) }.getOrDefault(emptyMap()) }
        if (freshRoutes.isNotEmpty()) routeIndexes[feed.id] = freshRoutes
        indexGen++
        // loadIndex keeps the old file when the download fails; that is not a day's attempt spent.
        val from = builtFrom[feed.id]
        waitFor(refreshWaitMs(from != null, from == staticUrls(feed, feed.id in preferDirect).firstOrNull(), scheduleStale(fixes, fresh, routeIndexes[feed.id], onMirror = false)))
    }

    /** A phone with a network at all. isActiveNetworkMetered answers false with none, which must not
     *  read as "unmetered, go download". */
    internal fun online(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        return cm.activeNetwork != null
    }

    private fun staticZipCap(context: Context): Long {
        val cap = zipCapBytes(online(context), metered(context), LowDataMode.enabled)
        if (cap >= STATIC_ZIP_MAX_BYTES) meteredTooBig.clear()
        return cap
    }

    /** [staticZipCap], or 0 for a feed whose zip already proved too big for mobile data. */
    private fun zipCapFor(context: Context, feed: Feed): Long {
        val cap = staticZipCap(context)
        return if (cap < STATIC_ZIP_MAX_BYTES && feed.id in meteredTooBig) 0L else cap
    }

    internal const val MAX_CACHED_INDEXES = 4

    /** Trip and shape indexes stay in memory for the feeds in view and a few recent ones; the rest
     *  are dropped (they reload from their files), so a session across many cities holds no more
     *  than [MAX_CACHED_INDEXES] schedules. */
    internal fun trimIndexCaches(inView: Set<String>) {
        if (indexes.size <= MAX_CACHED_INDEXES) return
        val drop = indexes.keys.filter { it !in inView }.take(indexes.size - MAX_CACHED_INDEXES)
        for (id in drop) { indexes.remove(id); shapeIndexes.remove(id); routeIndexes.remove(id) }
        if (drop.isNotEmpty()) indexGen++
    }

    /** Position as a fraction of the track length; null once the run has arrived. */
    internal fun segPosition(seg: TransitSeg, nowS: Double): Pair<Double, Double>? {
        val o = DoubleArray(2)
        return if (segPositionInto(seg, nowS, o)) o[0] to o[1] else null
    }

    /** [segPosition] written to [out] as lat, lng; false once the run has arrived. */
    internal fun segPositionInto(seg: TransitSeg, nowS: Double, out: DoubleArray): Boolean {
        if (nowS > seg.arrS.toDouble()) return false
        val pts = seg.trk()
        val first = pts.first()
        if (nowS <= seg.depS.toDouble() || seg.totalM <= 0) { out[0] = first.lat; out[1] = first.lng; return true }
        val frac = ((nowS - seg.depS.toDouble()) / (seg.arrS - seg.depS)).coerceIn(0.0, 1.0)
        val target = smoothstep(frac) * seg.totalM
        var i = 1
        while (i < seg.cumM.size - 1 && seg.cumM[i] < target) i++
        val c0 = seg.cumM[i - 1]
        val c1 = seg.cumM[i]
        val t = if (c1 > c0) ((target - c0) / (c1 - c0)).coerceIn(0.0, 1.0) else 0.0
        val a = pts[i - 1]
        val b = pts[i]
        out[0] = a.lat + (b.lat - a.lat) * t
        out[1] = a.lng + (b.lng - a.lng) * t
        return true
    }

    /**
     * One vehicle per trip: the reply holds upcoming legs of vehicles still on an earlier leg, so
     * per trip id draw the leg with departure <= now < arrival. A trip with none active draws its
     * earliest future leg at its first point (waiting at that stop); an all-arrived trip is absent.
     * Segments without a trip id each stand alone.
     */
    internal fun selectTransitSegs(segs: List<TransitSeg>, nowS: Double): List<TransitSeg> {
        if (segs.isEmpty()) return emptyList()
        val byTrip = LinkedHashMap<String, MutableList<TransitSeg>>()
        for (seg in segs) byTrip.getOrPut(seg.tripId ?: seg.id) { ArrayList() } += seg
        val out = ArrayList<TransitSeg>(byTrip.size)
        for (group in byTrip.values) {
            val active = group.filter { it.depS.toDouble() <= nowS && nowS < it.arrS.toDouble() }
            if (active.isNotEmpty()) { out += active.maxByOrNull { it.depS }!!; continue }
            group.filter { it.depS.toDouble() > nowS }.minByOrNull { it.depS }?.let { out += it }
        }
        return out
    }

}
