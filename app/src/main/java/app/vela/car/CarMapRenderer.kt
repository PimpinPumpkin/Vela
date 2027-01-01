package app.vela.car

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import app.vela.core.data.tiles.MapStyle
import app.vela.core.location.LocationProvider
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.model.Route
import app.vela.core.model.bearingTo
import app.vela.core.model.destinationPoint
import app.vela.core.nav.NavSession
import app.vela.core.nav.RouteProjection
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng as MLLatLng
import org.maplibre.android.snapshotter.MapSnapshot
import org.maplibre.android.snapshotter.MapSnapshotter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Draws the styled Vela map on an Android Auto template surface, two ways. The live map
 * ([CarLiveMap], the `carLiveMap` dial, on by default) is a real MapLibre `MapView` in a
 * `Presentation` on a `VirtualDisplay` that renders into the surface at the display's rate. The
 * fallback is MapLibre's [MapSnapshotter]: one still bitmap per [TICK_MS] tick, with the route,
 * the puck and the badges painted over it on the surface's canvas. Both read the same camera,
 * state and overlay code here; the live map takes over the route, the arrows and the pins as
 * style layers and draws the rest in a view over the map.
 *
 * Following, the camera is heading-up and tilted ([CarFraming.NAV_TILT_DEG]) with the arrow low
 * in the view, zoomed by speed, during a drive and once the car is moving with no route (the
 * phone's free-drive follow); north-up, flat and centered while parked with no route, with the
 * phone's "Keep north up" on, and after a pan. The route line is colored by live traffic during a
 * drive; Google's traffic raster shows with no route when the phone's Traffic layer is on.
 *
 * Vela's own palette goes on the snapshotter's style ([applyTheme], the phone's applyMapTheme), dark at
 * night by the host's day/night signal; the old darkening color filter only covers a frame drawn
 * before the palette is applied. The phone's runtime layers (the plaza and parking fills, the
 * traffic raster) are written into the style JSON first ([CarStyle]).
 *
 * With no internet (no validated network, as on the phone) and a downloaded basemap installed, the
 * map draws from the downloaded files ([planStyle], SPEC 7.5): a snapshot fails whole when any tile,
 * glyph range or sprite fails, so a style that needs the network leaves the car screen black. Away
 * from the downloaded regions at street zoom it keeps the streamed source for MapLibre's cache of
 * tiles seen online, as the phone does (`BasemapPick.forCar`).
 */
class CarMapRenderer(
    private val carContext: CarContext,
    private val locationProvider: LocationProvider,
    private val navSession: NavSession,
    private val basemapStore: app.vela.offline.BasemapTileStore? = null,
    // The shared client, for the route's lights and cameras on a drive no phone controller serves.
    private val http: okhttp3.OkHttpClient? = null,
    // The phone's road-name dictionary, for the pill's Latin names (DriveNames).
    private val voice: app.vela.core.voice.VoiceGuide? = null,
    internal val role: CarMapRole = CarMapRole.MAIN,
    private val routeLine: CarRouteLine = CarRouteLine(),
) : SurfaceCallback {

    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var collectJob: Job? = null

    // The live map while it owns the surface; null while snapshots draw it.
    private var live: CarLiveMap? = null
    // The live map failed once this session (an exception, no frame, a GL error): snapshots for
    // the rest of it.
    private var liveBroken = false
    private var surfaceDpi = 0

    private var surface: android.view.Surface? = null
    private var width = 0
    private var height = 0

    private var snapshotter: MapSnapshotter? = null
    private var snapWidth = 0
    private var snapHeight = 0
    private var lastSnapshot: MapSnapshot? = null
    private var rendering = false
    private var dirty = false

    // Camera / motion state. `puck`/`heading` are the DISPLAYED (smoothed) values the draw + camera
    // code reads; `targetPuck`/`targetHeading` are the latest GPS truth. A steady ticker glides the
    // displayed values toward the targets between the ~1 Hz fixes, so the map no longer lurches once
    // a second (the "constantly moving around / choppy" report) — it dead-reckons like a real nav map.
    @Volatile private var puck: LatLng? = null
    @Volatile private var targetPuck: LatLng? = null
    @Volatile private var speedMps: Double = 0.0
    @Volatile private var speedLimitKmh: Double? = null
    private val speedRect = RectF()
    private var center: LatLng? = null
    private var zoom = 16.5
    private var showingWorld = false // the no-location placeholder view is up
    // The arrow's heading (the GPS course, or the route's direction), always; the camera's bearing
    // is a separate eased value, so a north-up view still turns the arrow and the switch to
    // heading-up rotates the map in instead of snapping it.
    private var heading = 0.0
    private var targetHeading = 0.0
    private var camBearing = 0.0
    private var tilt = 0.0
    // Zoom to the next turn on the car (followZoom): the camera's turn toward the maneuver it
    // frames, added to the heading by the ticker, and the maneuver's point cached per step.
    private var turnYaw = 0.0
    private var turnRoute: Route? = null
    private var turnStep = -1
    private var turnPoint: LatLng? = null
    private var following = true // pan turns this off in browse
    // The phone's free-drive latch: once the smoothed speed passes DRIVE_LATCH_MPS with a course
    // known, the view is heading-up with no route and stays so at a red light; it lets go when the
    // follow ends (a pan, a zoom button, the overview).
    private var driving = false
    // The limit sign's latch with no route: set once the smoothed speed passes DRIVE_LATCH_MPS,
    // held through a pan, a nearby list's framing and a stop, and let go after SIGN_REST_MS at
    // rest, as the phone arms its limit lookup. The sign then shows beside every list that keeps
    // the map whenever the car moves.
    private var signMoving = false
    private var signRestSinceMs = 0L
    private var driveSpeed = 0.0
    private var lastFix: LatLng? = null
    private var lastFixMs = 0L
    // The drive-mode screen (no route) shows the speed badge like the drive screen does.
    @Volatile private var driveScreen = false
    private var tickerJob: Job? = null
    // The host's VISIBLE area of the surface (the templates cover the rest with cards); the puck is
    // framed inside it, not inside the raw surface (user 2026-09-21: the arrow hung off the edge).
    @Volatile private var visible: Rect? = null
    // The phone's between-fix glide (ui/map/FollowEstimator): integrate speed along the course and
    // fold each fix in as a correction over ~0.9 s, instead of easing 28% of the gap per tick
    // toward a point that jumps once a second (the "camera snapping every few seconds").
    private val estimator = app.vela.ui.map.FollowEstimator()
    private var lastTickMs = 0L
    private var zoomTarget = 16.5 // the speed-tiered nav zoom eases toward this; it used to step
    @Volatile private var themed = false // Vela's palette applied to the snapshotter's style
    // Which look the palette was applied FOR. The car flips day/night on its own (the head unit's
    // light sensor or clock), and a palette applied once at style load stayed light through a
    // drive into the evening (user 2026-09-22, stock Pixel 9); requestRender re-applies it when
    // carContext.isDarkMode no longer matches.
    @Volatile private var themedNight: Boolean? = null
    // The Vela puck (the same bitmap the phone draws, ui/map/navPuckBitmap), scaled to the screen
    // once per size; the car used to draw its own green chevron (user: "not our pretty puck").
    private var puckBitmap: android.graphics.Bitmap? = null
    private var puckBitmapPx = 0
    private var puckBitmapKey = "" // PuckStyle.key(): the icon can change mid-drive (PuckPicker)
    // The car, UFO, ship and duck as the phone's 3D models (Puck3D), the car's own instance,
    // for the icon in PuckStyle.key(); none for the arrow.
    private var puckModel: app.vela.ui.map.PuckModel? = null
    private var puckModelKey: String? = null

    // Preview mode: draw this route framed (no puck-follow) — used by the route-preview screen.
    @Volatile private var previewRoute: Route? = null
    @Volatile private var previewOthers: List<Route> = emptyList()
    @Volatile private var resultPins: List<LatLng> = emptyList()
    @Volatile private var lastPanMs = 0L // last user pan/zoom; auto-recenter kicks in after RECENTER_MS
    // A fling's remaining glide, surface pixels per second (right is east, down is south).
    private var flingVx = 0.0
    private var flingVy = 0.0

    companion object {
        private val PIN_FILL = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#ea4335") }
        private val PIN_RING = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE }
        private val PIN_TEXT = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true
        }

        /** A red disc with a white ring and a number: one result, on the map and on its row. */
        fun drawNumberedPin(canvas: Canvas, cx: Float, cy: Float, r: Float, n: Int) {
            PIN_RING.strokeWidth = r * 0.2f
            PIN_TEXT.textSize = r * 1.15f
            canvas.drawCircle(cx, cy, r, PIN_FILL)
            canvas.drawCircle(cx, cy, r, PIN_RING)
            canvas.drawText(n.toString(), cx, cy + r * 0.4f, PIN_TEXT)
        }

        /** [drawNumberedPin] as a bitmap, for the result's row in the list. */
        fun pinBitmap(n: Int, px: Int = 72): android.graphics.Bitmap {
            val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
            drawNumberedPin(Canvas(bmp), px / 2f, px / 2f, px * 0.42f, n)
            return bmp
        }

        const val RECENTER_MS = 6000L // auto-recenter this long after a pan
        // The road-name pill: the phone pill's surface colors (white or Google's dark gray, a gray edge).
        private val ROAD_PILL_NIGHT = Color.parseColor("#303134")
        private val ROAD_EDGE_NIGHT = Color.parseColor("#5F6368")
        private val ROAD_EDGE_DAY = Color.parseColor("#DADCE0")
        private val ROAD_TEXT_DAY = Color.parseColor("#202124")
        val LIMIT_INK = Color.parseColor("#111111")
        val LIMIT_OVER = Color.parseColor("#e8514a") // the phone's over-the-limit red
        private val COLOR_CAMERA = Color.parseColor("#8E24AA")
        private val COLOR_CROSSING = Color.parseColor("#37474F")
        private val COLOR_HUMP = Color.parseColor("#FFA000")
        private val COLOR_LIMIT_DROP = Color.parseColor("#D32F2F")
        private val COLOR_CONGESTION_SEVERE = Color.parseColor("#9C1C1C")
        private val COLOR_CONGESTION_HEAVY = Color.parseColor("#D93025")
        private val COLOR_CONGESTION_MODERATE = Color.parseColor("#F9AB00")
        private val COLOR_RB_LABEL_BG_NIGHT = Color.parseColor("#d91b1f2b")
        private val COLOR_RB_LABEL_BG_DAY = Color.parseColor("#d9ffffff")
        private val COLOR_RB_INK_NIGHT = Color.parseColor("#e8eaed")
        private val COLOR_RB_INK_DAY = Color.parseColor("#202124")
        private val COLOR_RB_TRACK_NIGHT = Color.parseColor("#e62b3142")
        private val COLOR_RB_TRACK_DAY = Color.parseColor("#e6e1e5eb")
        private val COLOR_RB_TRACK_EDGE_NIGHT = Color.parseColor("#66ffffff")
        private val COLOR_RB_TRACK_EDGE_DAY = Color.parseColor("#44000000")
        private val COLOR_RB_PUCK_NIGHT = Color.parseColor("#1b1f2b")
        private val COLOR_RB_PUCK_EDGE_NIGHT = Color.parseColor("#55ffffff")
        private val COLOR_RB_PUCK_EDGE_DAY = Color.parseColor("#33000000")
        val WORLD_CENTER = LatLng(20.0, 0.0)
        const val WORLD_ZOOM = 1.5
        const val TICK_MS = 70L      // render-loop cadence (snapshots gate the real fps below this)
        const val BEARING_EASE = 0.22
        const val CAM_BEARING_EASE = 0.3 // the camera onto the arrow's heading, and back to north
        const val ZOOM_EASE = 0.06    // per tick, so a speed change glides over a second or so
        const val TILT_EASE = 0.05    // per tick: the tilt comes in over about two seconds
        const val TILT_FRAME_SLACK_DEG = 0.5 // a tilt this close to its target frames the turn as if there
        const val PUCK_DOWN = 0.86    // the puck sits this far down the VISIBLE area in a heading-up view, low as Google Maps keeps it
        /** In a drive the arrow rises off [PUCK_DOWN] to leave the road pill room under it, no higher
         *  than this far down: Google's car sits there on an 800 by 480 screen. */
        const val PUCK_DOWN_MIN = 0.80
        const val TURN_MARGIN_PX = 40.0 // the next maneuver is framed this far under the top of the visible area
        const val PUCK_AIM_PX = 40.0  // how far ahead of the arrow, in ground pixels, its heading is sampled for its turn on screen
        const val DRIVE_LATCH_MPS = 2.5 // the phone's free-drive latch speed, on the smoothed speed
        const val DRIVE_SPEED_TAU_S = 1.0 // the smoothing behind it
        const val SIGN_REST_MS = 120_000L // the limit sign's free-drive latch lets go after this at rest (the phone's 2 min)
        const val FIX_SPEED_MAX_MPS = 70.0 // a speed made from two fixes past this is a jump, not motion
        const val FIX_COURSE_MIN_M = 3.0   // a course made from two fixes needs this much travel
        const val ATTRIBUTION = "\u00a9 OpenStreetMap" // the phone's map_osm_attribution, verbatim

        /** A traffic light is drawn this many times as tall as a stop sign, its glyph's own
         *  proportions (`trafficLightBitmap` is 30 x 60, `stopSignBitmap` 46 x 46). */
        const val LIGHT_TALL = 1.4f

        /**
         * A stop sign's size at the overlay scale [scale] ([CarScale]), at [zoom]: [GLYPH_PX]
         * times the scale (24 px at 160 dpi, wider than the 20 px route line), scaled with zoom
         * the way the phone scales them (`controlsSize`: about 0.7 at 14, 1 at 15.5, 1.3 at 17)
         * and kept between 10 and 64 px.
         */
        fun controlGlyphPx(scale: Float, zoom: Double): Float {
            val k = when {
                zoom <= 14.0 -> 0.7
                zoom >= 17.0 -> 1.3
                zoom <= 15.5 -> 0.7 + (zoom - 14.0) / 1.5 * 0.3
                else -> 1.0 + (zoom - 15.5) / 1.5 * 0.3
            }
            return (GLYPH_PX * scale * k.toFloat()).coerceIn(10f, 64f)
        }
        /** A stop sign's size at scale 1 and z15.5. */
        const val GLYPH_PX = 40f
        const val STOPPED_MPS = 1.0   // below this, treat as parked: don't trust GPS-course noise
        /** Lights, signs and camera dots draw from this zoom in. */
        const val CORRIDOR_MIN_ZOOM = 13.5
        /** The drive's road number shields draw from this zoom in, as the phone's. */
        const val SHIELD_MIN_ZOOM = 11.0
        /** A plate camera's dot, the phone's plate camera purple. */
        val PLATE_DOT = Color.parseColor("#8E24AA")
        /** The map buttons' column down the right side (a 64 dp button and its margin). */
        const val MAP_STRIP_DP = 76
        /** Turn arrows drawn on the car map, from the step in hand on. */
        const val CAR_ARROWS = 3
        /** Locks failing this long mean a stuck surface, not a screen change in progress. */
        const val STUCK_SURFACE_MS = 2_000L
        const val SNAP_MAX_M = 40.0   // map-match to the route only within this distance (else off-route)
        const val FLING_TAU_S = 0.35  // a fling's speed falls to a third in this long
        const val FLING_STOP_PX_S = 40.0 // and stops below this
        /** A turn arrow's indigo edge and white body, its head's width and the edge's growth, in
         *  surface pixels at every size, as the route line they sit in. */
        const val ARROW_EDGE_PX = 13f
        const val ARROW_BODY_PX = 9.5f
        const val ARROW_HEAD_PX = 19f
        const val ARROW_HEAD_GROW_PX = 2.2f
        /** Sizes over the map at overlay scale 1 ([CarScale]): the arrow's square, a result pin's
         *  radius, the destination's radius, ring and center, the credit's text, a corridor dot's
         *  radius. */
        const val PUCK_PX = 100f
        const val PIN_R = 28f
        const val DEST_R = 22f
        const val DEST_RING = 6.5f
        const val DEST_DOT = 7.5f
        const val CREDIT_PX = 18f
        const val DOT_R = 9f
        /** The road pill at overlay scale 1: its height, its bottom margin level with the speed
         *  badge, the bottom margin a drive's arrow row leaves it under the arrow, the least bottom
         *  margin it drops to under an arrow drawn a little below that row, and its clearance from
         *  the arrow and the credit. */
        const val PILL_H = 46f
        const val PILL_LEVEL = 33f
        const val PILL_LOW = 10f
        const val PILL_MIN = 4f
        const val PILL_GAP = 8f
        /** The next limit change beside the limit sign at overlay scale 1: its gap, the smaller sign
         *  and the distance pill under it. */
        const val UPCOMING_W = 72f
        /** The route line: the phone's blue ahead, gray where driven, gray alternates, px at
         *  Normal; the phone's Route line thickness multiplies these and the arrows' sizes. */
        const val ROUTE_PX = 20f
        const val DRIVEN_PX = 18f
        const val OTHER_ROUTE_PX = 14f
        const val ROUTE_BLUE = "#1f6feb"
        const val DRIVEN_GRAY = "#7b8494"
        const val OTHER_GRAY = "#8a93a3"
        const val PAUSED_LAVENDER = "#9c8ad6"
        /** Traffic grades 1 to 3 on the line ahead: moderate, heavy, severe. */
        val TRAFFIC_COLORS = listOf("#f9a825", "#e53935", "#8e1414")
        /** Corridor furniture kinds and dot colors ([corridor]). */
        const val KIND_LIGHT = "light"
        const val KIND_STOP = "stop"
        const val KIND_DOT = "dot"
        val RAIL_DOT = Color.parseColor("#37474F")
        val HUMP_DOT = Color.parseColor("#E8923D")
        val CAMERA_DOT = Color.parseColor("#FB8C00")
        /** A released live map's display lets the buffer queue go this long before snapshots lock it. */
        const val LIVE_HANDOVER_MS = 300L
        /** The live map's cover while its style loads: the light palette's land by day, navy by night. */
        const val COVER_DAY = 0xFFF8F7F7.toInt()
        const val COVER_NIGHT = 0xFF0F1420.toInt()
        /** The live map frames the drive's overview again once the car has moved this far. */
        const val OVERVIEW_STEP_M = 25.0
        /** The loaded-style key of the streamed map; a map drawn from downloaded files has its own. */
        const val STREAM_KEY = "stream"
        /** The loaded-style key of the streamed map held offline for MapLibre's tile cache. */
        const val CACHED_KEY = "cached"
        /** A failed snapshot of the cached map is tried again after this long ([CarCacheWatch]). */
        const val CACHED_RETRY_MS = 1_000L
        /** How often the car checks the loaded style against the map look and its patched style. */
        const val STYLE_CHECK_MS = 1_000L
        /** How often the car checks the network and which downloaded file the view is in. */
        const val BASEMAP_CHECK_MS = 4_000L
        /** The least time between two builds of the style (a new snapshotter, or a new style on
         *  the live map) for a new map source. */
        const val BASEMAP_SWAP_MS = 10_000L
        /** A repeated snapshot failure is logged again after this long. */
        const val FAIL_LOG_MS = 60_000L

        private val URL_PATH = Regex("""([a-z]+://[^/\s"']*)[^\s"']*""")
        private val TILE_PATH = Regex("""\d+/\d+/\d+""")
        private val DECIMAL = Regex("""-?\d+\.\d+""")

        /** A snapshot error as it may be logged: an address keeps its host only, and tile numbers
         *  and decimals go, since either can say where the car is. */
        fun scrubReason(msg: String?): String = (msg ?: "no reason given")
            .replace(URL_PATH) { it.groupValues[1] + "/..." }
            .replace(TILE_PATH, "z/x/y")
            .replace(DECIMAL, "#")
            .take(200)
    }

    /** The overlay scale on this surface ([CarScale]): the pill, the pins, the bubbles, the glyphs
     *  and the credit are drawn at it. */
    internal fun scale(): Float = CarScale.of(width, height, mapDpi())

    /** The arrow's and the speed badge and limit sign's scale ([CarScale.glance]): [scale] with the
     *  floor the dial `carGlanceMin` sets, held between 0 (no floor) and [CarScale.MAX]. */
    internal fun glanceScale(): Float = CarScale.glance(
        width, height, mapDpi(),
        app.vela.ui.AppTune.value("carGlanceMin", CarScale.GLANCE_MIN.toDouble()).toFloat().coerceIn(0f, CarScale.MAX),
    )

    private fun navigating() = navSession.state.value.navigating

    /** The phone's next limit change on the route being driven, `(kmh, meters ahead)`, or null. */
    private fun carUpcomingLimit(): Pair<Double, Double>? {
        val st = navSession.state.value
        val route = st.route ?: return null
        return if (st.navigating) app.vela.car.CarBridge.upcomingFor(route.polyline, st.nav.traveledM) else null
    }

    private var courseKnown = false
    private var heldStill = false // the at-rest sensor is held while a drive is on
    // The phone's no-route road snap, for its road heading only: the car's arrow is not moved.
    private val roadSnap = app.vela.core.location.RoadSnap()

    /**
     * The heading the road turns the arrow and the view by with no route, or null for the GPS
     * course (#1131): the phone's [app.vela.core.location.RoadSnap] on the road lines the live map
     * has drawn ([CarLiveMap.roadsNear]), with [course] the fix's trusted course or null. Only with
     * the `roadHeading` dial on, no drive, and the map following the car with no preview or results
     * framed. The snapshot fallback has no roads to read and keeps the course, and so does the
     * cluster: reading them holds up the main thread, and with it the main screen's map.
     */
    private fun roadSteer(at: LatLng, speed: Double, course: Double?, nowMs: Long): Double? {
        val lm = live
        if (lm == null || role == CarMapRole.CLUSTER || !app.vela.ui.map.RoadHeadingDials.on() || navigating() || !following || overview ||
            previewRoute != null || resultPins.isNotEmpty()
        ) {
            if (roadSnap.snapped || !roadSnap.roadDeg.isNaN()) { roadSnap.clear(); lm?.forgetRoads() }
            return null
        }
        val roads = if (course != null && speed >= app.vela.core.location.RoadSnap.START_MPS) lm.roadsNear(at.lat, at.lng, speed, nowMs) else null
        roadSnap.onFix(at.lat, at.lng, speed, course, roads, nowMs,
            app.vela.ui.map.RoadHeadingDials.spanM(), app.vela.ui.map.RoadHeadingDials.bendDeg(), vertexNotRival = true)
        val steer = if (course == null || roadSnap.roadDeg.isNaN()) null else app.vela.ui.map.RoadHeadingDials.steer(roadSnap, course)
        // adb only (`setprop debug.vela.tune.dotLog 1`): angles, never a position.
        if (app.vela.ui.AppTune.localOn("dotLog")) android.util.Log.d("VelaDot", String.format(java.util.Locale.US,
            "car road: %d roads near (query %d: %.1f ms), %s", roads?.size ?: -1, lm.roadQueries, lm.roadQueryMs,
            if (course == null || roadSnap.roadDeg.isNaN()) "none"
            else String.format(java.util.Locale.US, "%+.1f deg off the course, steering %+.1f", CarLiveMath.angleDelta(course, roadSnap.roadDeg), CarLiveMath.angleDelta(course, steer!!))))
        return steer
    }

    private var routeCum: Pair<Route, DoubleArray>? = null

    /** The drive's line as the car draws it ([CarRouteLine]). */
    internal fun lineFor(route: Route): CarLine = routeLine.of(route)

    /** The guidance line's running length, once per route. */
    private fun cumulative(route: Route): DoubleArray = routeCum?.takeIf { it.first === route }?.second
        ?: (route to RouteProjection.cumulative(route.polyline)).also { routeCum = it }.second

    // The preview's routes as drawn, once per preview.
    private var previewLines: Map<Route, List<LatLng>> = java.util.IdentityHashMap()

    /** [route]'s drawn line ([CarLine.drawn]) while it is in the preview. */
    internal fun previewLine(route: Route): List<LatLng> = previewLines[route] ?: CarLine.drawn(route)

    /** Whether the following view turns with the car: during a drive; on the map-only landing screen,
     *  standing still too, as Google Maps' car screen does; or moving with no route. With no route it
     *  needs the phone's "Turn the map as you drive", and never with its "Keep north up". */
    private fun headingUp(): Boolean =
        following && previewRoute == null && !overview && !app.vela.ui.NorthLock.on.value &&
            (navigating() || ((driving || driveScreen) && app.vela.ui.TurnWithTravel.on.value))

    /** The map-only landing screen is up: no route, the speed badge drawn, tilted heading-up. */
    fun setDriveScreen(on: Boolean) { driveScreen = on; requestRender() }

    /** The car's speed as the map shows it (m/s, 0 at a standstill): the turn card's lane and "then"
     *  gate scales with it (`TurnCard.laneShowM`), as the phone's does. */
    fun shownSpeedMps(): Double = speedMps

    /** The last fix the map took, unsmoothed, or null before the first: where the car is for the
     *  arrival card's Save parking. */
    fun lastFix(): LatLng? = targetPuck

    /** The width in dp of the part of the map the host leaves visible, which split screen narrows
     *  while the surface stays full width; the surface's width before the host reports it. */
    fun visibleWidthDp(): Int {
        val d = runCatching { carContext.resources.displayMetrics.density }.getOrDefault(1f).takeIf { it > 0f } ?: 1f
        val v = visible
        return if (v != null && v.width() > 0) (v.width() / d).toInt() else surfaceWidthDp()
    }

    /** The map surface's width in dp, 0 before the host has handed it over. */
    fun surfaceWidthDp(): Int {
        val d = runCatching { carContext.resources.displayMetrics.density }.getOrDefault(1f).takeIf { it > 0f } ?: 1f
        return (width / d).toInt()
    }

    /** Follow the puck (browse north-up / nav heading-up) — the landing + active-nav screens. */
    fun follow() {
        live?.glide()
        flingVx = 0.0; flingVy = 0.0
        // Back from a framed preview or results to the zoom from before them: the landing stayed
        // zoomed out on the preview's route, the car a dot in a county.
        zoomBeforeFrame?.let { zoom = it; zoomTarget = it }
        zoomBeforeFrame = null
        previewRoute = null; previewBubbles = emptyList()
        previewOthers = emptyList()
        previewLines = emptyMap()
        resultPins = emptyList()
        overview = false
        following = true
        if (driveSpeed > DRIVE_LATCH_MPS && courseKnown) driving = true // already moving: heading-up at once
        requestRender()
    }

    // OVERVIEW: the whole remaining route framed north-up; the auto-recenter leaves it alone until
    // the driver taps it off (or recenters). The phone has the same toggle.
    @Volatile private var overview = false
    fun toggleOverview() {
        live?.glide()
        flingVx = 0.0; flingVy = 0.0
        overviewOf = null
        overview = !overview
        following = !overview
        if (!overview) lastPanMs = 0L
        requestRender()
    }

    /** Step the zoom (map-control buttons); pins follow off briefly so the change is visible. */
    fun zoomBy(delta: Double) {
        live?.glide()
        flingVx = 0.0; flingVy = 0.0
        zoom = (zoom + delta).coerceIn(2.0, 20.0)
        // The ticker eases zoom toward zoomTarget, and requestRender only re-aims zoomTarget once no
        // snapshot is in flight: a zoom made during one was eased back toward the old level until
        // the next render, so the map zoomed and then crept part of the way back.
        zoomTarget = zoom
        lastPanMs = android.os.SystemClock.uptimeMillis()
        following = false
        requestRender()
    }

    /** Nearby results as numbered pins, framed together with the car, so a driver can see which
     *  way each row of the list is. The numbers match [pinBitmap] on the rows. [follow] clears them. */
    fun showResults(points: List<LatLng>) {
        live?.glide()
        flingVx = 0.0; flingVy = 0.0
        previewRoute = null; previewBubbles = emptyList()
        previewOthers = emptyList()
        resultPins = points
        following = points.isEmpty()
        if (points.isNotEmpty()) framePoints(points + listOfNotNull(puck))
        requestRender()
    }

    /** Frame [route] on the surface for the route-preview screen (no live follow). [others] are
     *  the routes not picked, drawn in gray under it so the choice can be seen on the map. */
    fun showPreview(route: Route?, others: List<Route> = emptyList()) {
        live?.glide()
        flingVx = 0.0; flingVy = 0.0
        previewRoute = route
        previewOthers = others
        previewLines = java.util.IdentityHashMap<Route, List<LatLng>>().apply {
            for (r in listOfNotNull(route) + others) put(r, CarLine.drawn(r))
        }
        previewBubbles = previewBubblesFor(route, others)
        resultPins = emptyList()
        following = false
        // Every route offered in view, as Google's preview frames them, not the picked one alone.
        if (route != null) framePoints(route.polyline + others.flatMap { it.polyline })
        requestRender()
    }

    /** Each previewed route's time on the map, as Google's car preview labels them: on the
     *  route's own stretch ([app.vela.ui.map.RouteBubblePoints], the phone picker's placement),
     *  the picked route's filled in its blue. */
    private data class TimeBubble(val at: LatLng, val label: String, val picked: Boolean)
    @Volatile private var previewBubbles: List<TimeBubble> = emptyList()

    private fun previewBubblesFor(route: Route?, others: List<Route>): List<TimeBubble> {
        if (route == null || others.isEmpty()) return emptyList() // one route: the list says its time
        val all = listOf(route) + others
        val points = runCatching { app.vela.ui.map.RouteBubblePoints.of(all.map { it.polyline }) }.getOrNull() ?: return emptyList()
        return all.mapIndexedNotNull { i, r ->
            val at = points.getOrNull(i) ?: return@mapIndexedNotNull null
            TimeBubble(at, app.vela.ui.formatDuration(r.durationInTrafficSeconds ?: r.durationSeconds), i == 0)
        }
    }

    private val bubbleFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.parseColor("#33000000") }
    private val bubbleText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }

    /** A time bubble over its point on the route, skipped where the host's cards cover it. */
    private fun drawTimeBubble(canvas: Canvas, proj: CarProjector, b: TimeBubble) {
        val pt = project(proj, b.at) ?: return
        val k = scale()
        bubbleText.textSize = 24f * k
        bubbleText.color = if (b.picked) Color.WHITE else Color.parseColor("#202124")
        bubbleFill.color = if (b.picked) Color.parseColor("#1f6feb") else Color.WHITE
        bubbleEdge.strokeWidth = 2f * k
        val w = bubbleText.measureText(b.label) + 28f * k
        val h = 40f * k
        val r = android.graphics.RectF(pt.x - w / 2f, pt.y - h / 2f, pt.x + w / 2f, pt.y + h / 2f)
        if (!android.graphics.RectF(framingArea()).contains(r)) return // half under a card reads as a stray
        canvas.drawRoundRect(r, 9f * k, 9f * k, bubbleFill)
        canvas.drawRoundRect(r, 9f * k, 9f * k, bubbleEdge)
        val fm = bubbleText.fontMetrics
        canvas.drawText(b.label, pt.x, pt.y - (fm.ascent + fm.descent) / 2f, bubbleText)
    }

    /** The phone's route line thickness ([app.vela.ui.RouteLineWidth]): the factor the line
     *  paints were last widened by. Every route and arrow width here is times it. */
    private var lineFactor = 1f

    /** Brings the line paints to the thickness setting when it has changed since the last frame. */
    private fun syncLineWidth() {
        val f = app.vela.ui.RouteLineWidth.factor().toFloat()
        if (f == lineFactor) return
        lineFactor = f
        drivenPaint.strokeWidth = DRIVEN_PX * f
        otherRoutePaint.strokeWidth = OTHER_ROUTE_PX * f
        pausedPaint.strokeWidth = ROUTE_PX * f
        for (p in trafficPaints.values) p.strokeWidth = ROUTE_PX * f
        arrowEdge.strokeWidth = ARROW_EDGE_PX * f
        arrowBody.strokeWidth = ARROW_BODY_PX * f
    }

    private val drivenPaint = strokePaint(DRIVEN_GRAY, DRIVEN_PX)
    private val otherRoutePaint = strokePaint(OTHER_GRAY, OTHER_ROUTE_PX)
    private val pausedPaint = strokePaint(PAUSED_LAVENDER, ROUTE_PX) // the phone's paused-drive lavender
    private val pinFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#ea4335") }
    private val pinRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE }
    private val pinDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val bgPaint = Paint().apply { color = Color.parseColor("#0f1420") }
    // Traffic colors (match the phone route line): free-flow blue → amber → red.
    private val trafficPaints = mapOf(
        0 to strokePaint(ROUTE_BLUE, ROUTE_PX), // free-flowing, the phone route's blue; wider and darker like Google's car line (user 2026-10-15)
        1 to strokePaint(TRAFFIC_COLORS[0], ROUTE_PX), // moderate
        2 to strokePaint(TRAFFIC_COLORS[1], ROUTE_PX), // heavy
        3 to strokePaint(TRAFFIC_COLORS[2], ROUTE_PX), // severe
    )
    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#cc1b1f2b") }
    private val badgeNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 42f; isFakeBoldText = true
    }
    private val badgeUnit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#b9c0cc"); textAlign = Paint.Align.CENTER; textSize = 18f
    }
    private val limitDisc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val limitRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#d32f2f"); style = Paint.Style.STROKE; strokeWidth = 7f
    }
    private val limitNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111111"); textAlign = Paint.Align.CENTER; textSize = 36f; isFakeBoldText = true
    }
    private val limitEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#202124"); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val limitWord = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3c4043"); textAlign = Paint.Align.CENTER; textSize = 13f; isFakeBoldText = true
    }

    // Night tint: darken + slight blue base so the map isn't a blinding white slab after dark.
    private val nightFilter = ColorMatrixColorFilter(
        ColorMatrix(floatArrayOf(
            0.34f, 0f, 0f, 0f, 6f,
            0f, 0.34f, 0f, 0f, 10f,
            0f, 0f, 0.40f, 0f, 24f,
            0f, 0f, 0f, 1f, 0f,
        )),
    )
    private val nightBitmapPaint = Paint().apply { colorFilter = nightFilter }
    private val dayBitmapPaint = Paint()

    private fun strokePaint(hex: String, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(hex); style = Paint.Style.STROKE; strokeWidth = w
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    // The HOST's day/night signal, not a wall-clock guess (a fixed 6/19 split is wrong across
    // seasons and latitudes; the car host already computes this from location + time).
    /** Whether the car map draws dark. The PHONE's theme choice decides when it is explicit
     *  (Light, Dark, AMOLED; Auto follows the sun the phone already computes), and only the
     *  "System" choice defers to the car's own day/night. A driver who set Vela to dark got a
     *  light car map because the head unit said day (user 2026-09-22); Google's app follows the
     *  car, but Vela has a theme setting and the car is one more screen it applies to. */
    private fun isNight(): Boolean {
        // A look Vela does not paint is as dark as it comes, as on the phone, also when the bundled
        // Liberty stands in for it offline. The look the loaded style was planned for: a look
        // picked a moment ago does not repaint the old style before the new one loads.
        CarStyleWatch.lookDark(loadedLook ?: app.vela.ui.MapLook.style.value)?.let { return it }
        return when (app.vela.ui.theme.AppTheme.mode.value) {
            app.vela.ui.theme.ThemeMode.LIGHT -> false
            app.vela.ui.theme.ThemeMode.DARK, app.vela.ui.theme.ThemeMode.AMOLED -> true
            app.vela.ui.theme.ThemeMode.AUTO -> app.vela.ui.theme.AppTheme.night.value
            else -> runCatching { carContext.isDarkMode }.getOrDefault(false)
        }
    }

    /** The live map's cover until its palette is on ([CarLiveMap]), light or dark as the map will
     *  be ([isNight]), so a day map does not load under a dark cover. */
    internal fun coverColor(): Int = if (isNight()) COVER_NIGHT else COVER_DAY

    fun start() {
        collectJob?.cancel()
        collectJob = scope.launch {
            CarLocationAccess.granted.first { it } // asked for on the landing screen if missing
            locationProvider.updates().collect { loc ->
                // Puck feed gate: once we have a good GPS puck, IGNORE network/fused/coarse fixes. The
                // phone interleaves gps(hAcc≈3 m) with network/fused fixes (hAcc 18–86 m) even while
                // parked, and taking them ungated jumped the arrow around a stationary car. The nav
                // engine already gates the same way (GPS-only, ≤50 m). Before any puck (bootstrap),
                // accept anything so browse shows a location immediately.
                val goodGps = (loc.provider == android.location.LocationManager.GPS_PROVIDER ||
                    loc.provider == app.vela.core.location.SIM_PROVIDER || loc.provider == app.vela.core.location.REPLAY_PROVIDER) &&
                    (!loc.hasAccuracy() || loc.accuracy <= 50f)
                if (!goodGps && puck != null) return@collect
                val raw = LatLng(loc.latitude, loc.longitude)
                // Map-match to the route while navigating so the puck rides the road (Google/Waze do
                // this); off-route/far falls back to the raw fix.
                val here = if (navigating()) snapToRoute(raw) ?: raw else raw
                // A fix without a speed (a provider that does not report one) read as parked, so
                // the following zoom stayed at its closest: the speed then comes from the distance
                // since the last fix.
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val dtFix = if (lastFixMs == 0L) 0.0 else (nowMs - lastFixMs) / 1000.0
                val prev = lastFix?.takeIf { dtFix in 0.2..5.0 }
                val movedM = prev?.let { raw.distanceTo(it) } ?: 0.0
                speedMps = when {
                    loc.hasSpeed() -> loc.speed.toDouble()
                    prev != null -> (movedM / dtFix).coerceIn(0.0, FIX_SPEED_MAX_MPS)
                    else -> 0.0
                }
                // A wide fix under SLOW_MPS, or any crawl while the phone is at rest, is a parked
                // car: its speed reads 0 and its course is not believed (issues #818, #819).
                val wide = loc.hasAccuracy() && loc.accuracy > app.vela.core.location.Stillness.ACC_TRUST_M
                if (speedMps < app.vela.core.location.Stillness.SLOW_MPS && (wide || app.vela.core.location.Stillness.still)) speedMps = 0.0
                val nav = navigating()
                if (nav != heldStill) { if (nav) app.vela.core.location.Stillness.hold(carContext) else app.vela.core.location.Stillness.release(); heldStill = nav }
                // The same for a fix without a bearing: the direction from the last fix, once it
                // has moved far enough for that to mean something.
                val fixCourse: Double? = when {
                    loc.hasBearing() -> loc.bearing.toDouble()
                    prev != null && movedM >= FIX_COURSE_MIN_M -> prev.bearingTo(raw)
                    else -> null
                }
                lastFix = raw; lastFixMs = nowMs
                driveSpeed += (speedMps - driveSpeed) * (1.0 - exp(-(if (dtFix > 0.0) dtFix else 1.0) / DRIVE_SPEED_TAU_S))
                if (driveSpeed > DRIVE_LATCH_MPS) { signMoving = true; signRestSinceMs = 0L }
                else if (signMoving) {
                    if (signRestSinceMs == 0L) signRestSinceMs = nowMs
                    else if (nowMs - signRestSinceMs > SIGN_REST_MS) signMoving = false
                }
                // Stopped, the heading holds: asking the nearest route segment on every wide fix at
                // a light before a turn swung the arrow between the two streets.
                val courseOk = fixCourse != null && speedMps > STOPPED_MPS && (!wide || speedMps >= app.vela.core.location.Stillness.SLOW_MPS)
                // A stationary or low-confidence bearing is noise (bAcc seen at 134 degrees while
                // parked); that spun the map, so the arrow takes the course only past this gate.
                val trustCourse = courseOk && (!loc.hasBearingAccuracy() || loc.bearingAccuracyDegrees <= 45f)
                // With no route and `roadHeading` on, the road the car is on turns the arrow and the
                // view, and the glide runs along it (#1131).
                val roadCrs = roadSteer(here, speedMps, if (trustCourse) fixCourse else null, nowMs)
                val course = if (courseOk) (roadCrs ?: fixCourse) else if (speedMps <= STOPPED_MPS && courseKnown) targetHeading else routeHeading(here)
                estimator.onFix(here.lat, here.lng, speedMps, course, nowMs)
                targetPuck = here
                if (puck == null) {
                    puck = here // first fix: snap into place, don't glide in from null
                    android.util.Log.i(role.tag, "first fix from ${loc.provider}")
                }
                if (showingWorld) {
                    // Leave the placeholder world view for the street view the map normally opens at.
                    showingWorld = false
                    zoom = 16.5; zoomTarget = 16.5
                    center = here
                }
                // The posted limit, from the phone badge's sources (CarRoadLimit): the downloaded
                // region's routing file, else the streamed limit archives. The lookup runs off the
                // main thread and lands by the next fix; this collector never waits on it.
                // Read in a free drive too ([signMoving]), so the sign shows beside the car's lists
                // while the car moves.
                speedLimitKmh = if (role.speed && (navigating() || driveScreen || signMoving) && app.vela.ui.SpeedDisplay.on.value) // hidden: no lookup either
                    CarRoadLimit.at(here)
                else null
                // The route's lights, signs and cameras: the phone controller's through CarBridge, or
                // loaded here once a second for a drive no phone controller serves (ensureCarCorridor).
                val drive = navSession.state.value
                val driveRoute = drive.route
                if (role.roadAhead) {
                    if (drive.navigating && driveRoute != null) ensureCarCorridor(driveRoute)
                    else if (carCorridorActiveKey != null || barPoly != null) clearCarCorridor()
                }
                // The arrow's heading (the ticker eases toward this, so it never snap-rotates):
                //  1. Moving with a TRUSTWORTHY GPS course (trustCourse above) → the actual travel
                //     direction (what the phone nav uses; correct even when off-route), or with no
                //     route the road's direction while it steers (roadCrs).
                //  2. Else the route SEGMENT bearing (stable road direction; a nearest-vertex search
                //     flickered between adjacent points and swung the view even while driving).
                //  3. Else hold the last heading, never chase noise. With no route the arrow
                //     keeps its course through a stop, and a north-up view still turns it.
                if (trustCourse) { targetHeading = roadCrs ?: fixCourse!!; courseKnown = true }
                else if (!courseKnown || speedMps > STOPPED_MPS) routeHeading(here)?.let { targetHeading = it; courseKnown = true }
                if ((previewRoute != null || resultPins.isNotEmpty()) && !navigating()) { requestRender(); return@collect } // a preview or the results own the camera
                // Auto-recenter a few seconds after the user pans (Google-style: pan to look around, then snap back).
                if (!following && !overview && android.os.SystemClock.uptimeMillis() - lastPanMs > RECENTER_MS) following = true
                // The free-drive latch rides the follow: released with it, set again on the next
                // fix at driving speed.
                if (!following) driving = false
                else if (!driving && driveSpeed > DRIVE_LATCH_MPS && courseKnown) driving = true
                // Render once per fix too (not only from the ticker): draw() reads LIVE state, so a
                // route swap / reroute / faster-route adoption, per-span traffic recolor, the speed
                // badge, and the auto-recenter flip must repaint even when the puck is momentarily
                // stationary (fixes still arrive ~1 Hz while parked). The ticker adds the smooth
                // between-fix interpolation on top; both go through the rendering/dirty guard.
                requestRender()
            }
        }
        startTicker()
        startStyleWatch()
    }

    /** Steady loop that eases the displayed puck/bearing toward the GPS targets, so the map glides
     *  between the ~1 Hz fixes instead of lurching once a second. Renders only when something moved
     *  (a standstill draws nothing new); snapshots cap the true fps well below the tick rate, but each
     *  frame lands partway to the target, which reads as smooth motion rather than a jump. The live
     *  map runs no ticker: it steps [stepMotion] once per display frame while anything moves. */
    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = null
        if (live != null) return
        tickerJob = scope.launch {
            while (true) {
                val now = android.os.SystemClock.elapsedRealtime()
                val dt = if (lastTickMs == 0L) 0.0 else ((now - lastTickMs) / 1000.0).coerceAtMost(0.5)
                lastTickMs = now
                if (stepMotion(dt, now)) requestRender()
                kotlinx.coroutines.delay(TICK_MS)
            }
        }
    }

    /** One step, [dt] seconds long, of the glide toward the GPS truth: the puck, the arrow's heading,
     *  the camera's bearing, tilt and zoom, a fling. The ease factors are per [TICK_MS] tick and
     *  taken in time ([CarLiveMath.ease]), so a display frame eases the same curve. True when
     *  anything moved. */
    internal fun stepMotion(dt: Double, now: Long): Boolean {
        var moved = false
        estimator.step(dt, now)
        val p = puck
        if (!estimator.lat.isNaN() && p != null) {
            val nlat = estimator.lat; val nlng = estimator.lng
            if (abs(nlat - p.lat) > 1e-7 || abs(nlng - p.lng) > 1e-7) { puck = LatLng(nlat, nlng); moved = true }
        }
        val db = shortestAngleDelta(heading, targetHeading)
        if (abs(db) > 0.2 && dt > 0.0) { heading = normalizeAngle(heading + db * CarLiveMath.ease(BEARING_EASE, dt)); moved = true }
        // The camera turns onto the arrow's heading, or back to north, and once there it
        // follows the heading exactly, so a turn is not eased twice.
        val camTarget = if (headingUp()) normalizeAngle(heading + turnYaw) else 0.0
        val dc = shortestAngleDelta(camBearing, camTarget)
        if (abs(dc) > 0.3) { if (dt > 0.0) { camBearing = normalizeAngle(camBearing + dc * CarLiveMath.ease(CAM_BEARING_EASE, dt)); moved = true } }
        else if (dc != 0.0) { camBearing = camTarget; moved = true }
        // Zoomed out to a far turn the camera lies flatter, as the phone's does.
        val tiltTarget = if (headingUp()) app.vela.ui.map.NavFraming.tiltAt(zoomTarget, CarFraming.NAV_TILT_DEG) else 0.0
        if (abs(tiltTarget - tilt) > 0.05) { if (dt > 0.0) { tilt += (tiltTarget - tilt) * CarLiveMath.ease(TILT_EASE, dt); moved = true } }
        else if (tilt != tiltTarget) { tilt = tiltTarget; moved = true }
        if (abs(zoomTarget - zoom) > 0.004 && dt > 0.0) { zoom += (zoomTarget - zoom) * CarLiveMath.ease(ZOOM_EASE, dt); moved = true }
        if (stepFling(dt)) moved = true
        if (following && previewRoute == null) puck?.let { center = it }
        return moved
    }

    /** Signed shortest angular delta a→b in degrees, in (-180, 180]. */
    private fun shortestAngleDelta(a: Double, b: Double): Double {
        var d = (b - a) % 360.0
        if (d < -180.0) d += 360.0
        if (d > 180.0) d -= 360.0
        return d
    }

    private fun normalizeAngle(a: Double): Double = ((a % 360.0) + 360.0) % 360.0

    fun stop() {
        if (heldStill) { app.vela.core.location.Stillness.release(); heldStill = false }
        collectJob?.cancel()
        collectJob = null
        mainHandler.removeCallbacksAndMessages(null)
        tickerJob?.cancel()
        tickerJob = null
        clearCarCorridor()
        styleWatchJob?.cancel()
        styleWatchJob = null
        buildJob?.cancel()
        buildJob = null
        // Session teardown: release the native snapshotter too (onSurfaceDestroyed may not fire on an
        // abnormal projection end). Safe here because stop() is session-scoped, not per-screen.
        runCatching { snapshotter?.cancel() }
        snapshotter = null
        lastSnapshot = null
        loadedKey = null
        loadedLook = null
        releaseHolds()
        cacheBroken = false
        live?.release()
        live = null
    }

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        if (liveWanted()) {
            // A surface with no size is not one to draw on; the live map keeps what it has.
            if (container.surface != null && container.width > 0 && container.height > 0) liveSurface(container)
            return
        }
        if (live != null) {
            // The dial went to snapshots: let the display go, and give its connection to the
            // buffer queue a moment to close before the first lock.
            leaveLive("dial off", container)
            return
        }
        snapshotSurface(container)
    }

    /** Whether the live map should draw: the `carLiveMap` dial (SPEC 11.5), unless it failed this session. */
    private fun liveWanted(): Boolean = !liveBroken && app.vela.ui.AppTune.on("carLiveMap", true)

    /** The live map takes [container]: built on the first surface, moved onto each new one after. */
    private fun liveSurface(container: SurfaceContainer) {
        val old = surface
        surface = container.surface
        width = container.width
        height = container.height
        surfaceDpi = container.dpi
        lockFailed = false
        if (snapshotter != null) {
            // From snapshots to the live map: the snapshotter and its CPU connection go first.
            runCatching { snapshotter?.cancel() }
            snapshotter = null
            snapWidth = 0; snapHeight = 0
            lastSnapshot = null
            rendering = false; dirty = false; cacheWatch.reset()
        }
        // The old object holds the buffer queue's CPU connection when snapshots drew on it.
        if (old != null && old !== surface) runCatching { old.release() }
        // A snapshotter still being planned would land on the display's surface.
        buildJob?.cancel()
        buildJob = null
        runCatching { MapLibre.getInstance(carContext); app.vela.offline.LocalBasemapTiles.installIntoMapLibre() }
        center = center ?: puck ?: runCatching { locationProvider.lastKnown() }.getOrNull()
        if (center == null) {
            center = WORLD_CENTER
            zoom = WORLD_ZOOM; zoomTarget = WORLD_ZOOM
            showingWorld = true
        }
        // A map kept from the last surface still draws from the downloaded files.
        holdFor(snapshots = false)
        val m = live ?: CarLiveMap(carContext, this).also { live = it }
        tickerJob?.cancel(); tickerJob = null // the live map steps per display frame
        val ok = runCatching { m.attach(container.surface!!, width, height, container.dpi) }
        ok.onFailure { liveFailed("attach: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /**
     * The live map could not draw: it threw, rendered no frame within [CarLiveMap.FIRST_FRAME_MS],
     * or MapLibre reported a render error. Snapshots draw the rest of this session.
     */
    internal fun liveFailed(reason: String) {
        if (live == null) return
        android.util.Log.w(role.tag, "live car map failed ($reason); drawing snapshots")
        liveBroken = true
        val s = surface ?: run { live?.release(); live = null; startTicker(); return }
        leaveLive(reason, SurfaceContainer(s, width, height, surfaceDpi.takeIf { it > 0 } ?: carContext.resources.displayMetrics.densityDpi))
    }

    /** Releases the live map and starts snapshots on [container] once the display's connection
     *  to the buffer queue has closed: a lock before then fails. */
    private fun leaveLive(reason: String, container: SurfaceContainer) {
        android.util.Log.i(role.tag, "car map: snapshots ($reason)")
        live?.release()
        live = null
        surface = container.surface
        width = container.width; height = container.height
        mainHandler.postDelayed({
            if (live == null && surface === container.surface) {
                startTicker()
                snapshotSurface(container)
            }
        }, LIVE_HANDOVER_MS)
    }

    private fun snapshotSurface(container: SurfaceContainer) {
        // A screen change hands over a new Surface object for the same buffer queue. The old
        // object keeps the queue's one CPU connection until it is released, and until then every
        // lockCanvas on the new one fails and the map stands still.
        val old = surface
        surface = container.surface
        if (old != null && old !== surface) runCatching { old.release() }
        lockFailed = false
        width = container.width
        height = container.height
        surfaceDpi = container.dpi
        // Clear any in-flight-render state: a surface swap (screen transition) cancels the previous
        // snapshot before its callback fires, so `rendering` would otherwise stay stuck true forever
        // and every future requestRender would no-op — the map freezes after a screen change.
        rendering = false; dirty = false; cacheWatch.reset()
        if (width <= 0 || height <= 0) return
        runCatching { MapLibre.getInstance(carContext); app.vela.offline.LocalBasemapTiles.installIntoMapLibre() }
        center = center ?: puck ?: runCatching { locationProvider.lastKnown() }.getOrNull()
        // No location yet (permission not granted, or no fix ever): draw the world rather than a
        // black surface; the first fix flies in to street level.
        if (center == null) {
            center = WORLD_CENTER
            zoom = WORLD_ZOOM; zoomTarget = WORLD_ZOOM
            showingWorld = true
        }
        // Reuse the existing snapshotter when the surface size is unchanged. A screen transition
        // (Main→Preview→ActiveNav) re-delivers onSurfaceAvailable at the SAME size; recreating the
        // snapshotter each time span up a fresh `vela-car-map` virtual display and reloaded the whole
        // style (the repeated CompositionEngine createDisplay churn = a visible map flash/reload).
        val s = snapshotter
        if (s != null && snapWidth == width && snapHeight == height) {
            requestRender()
            return
        }
        // A snapshotter for this size is being built; it renders when it lands.
        if (s == null && buildJob?.isActive == true && snapWidth == width && snapHeight == height) return
        runCatching { s?.cancel() }
        snapshotter = null
        snapWidth = width; snapHeight = height
        buildSnapshotter()
    }

    // The style the map was built on, snapshotter or live map: STREAM_KEY, CACHED_KEY, or the key
    // of the downloaded files it draws from (the preferred file and the installed set). The basemap
    // watch builds the style again when the wanted key differs.
    private var loadedKey: String? = null
    @Volatile private var loadedFile: java.io.File? = null
    @Volatile private var fromFiles = false
    // The loaded style keeps the streamed source with no internet, for MapLibre's tile cache.
    @Volatile private var fromCache = false
    // Snapshots of the cached map stopped drawing (cacheWatch): the files draw until the car
    // streams again.
    @Volatile private var cacheBroken = false
    private val cacheWatch = CarCacheWatch()
    @Volatile private var stylePainted = true // the loaded style takes Vela's palette (applyTheme)
    // The map look the loaded style was planned for, and whether that look's patched style was
    // listed then (CarStyleWatch). Null before the first plan.
    @Volatile private var loadedLook: MapStyle? = null
    private var loadedPatched = false
    private var lastSwapMs = 0L
    private var forcedOnline = false
    private var buildJob: Job? = null
    private var styleWatchJob: Job? = null

    /** What the map loads, snapshotter or live map: [json], or [uri] when that is null. [file] is
     *  the downloaded file the map draws from, null when it streams. [cached]: the streamed source
     *  is kept with no internet, for MapLibre's tile cache. [look] is the map look it was planned
     *  for and [patched] whether that look's patched style was listed then. [layerIds] are the
     *  style's layers, for the palette's blanket passes. */
    internal class StylePlan(
        val json: String?,
        val uri: String,
        val key: String,
        val file: java.io.File?,
        val look: MapStyle,
        val patched: Boolean,
        val painted: Boolean,
        val layerIds: List<String>,
        val cached: Boolean = false,
    )

    /** The downloaded file the view draws from with no internet, its tile template and key. */
    private class FilePick(val file: java.io.File, val id: String, val tiles: String, val maxZoom: Int, val key: String)

    /** What the map draws from: the streamed map (no [files], not [cached]), the streamed map held
     *  offline for the cache ([cached], with [files] for when that style cannot be built), or the
     *  downloaded [files]. */
    private class SourcePick(val files: FilePick?, val cached: Boolean) {
        val key: String get() = if (cached) CACHED_KEY else files?.key ?: STREAM_KEY
    }

    /** Builds the snapshotter off the main thread: picking the file reads tiles out of the
     *  archives, and the style JSON is read and rewritten. */
    private fun buildSnapshotter() {
        buildJob?.cancel()
        val at = center
        val z = zoom
        val w = width
        val h = height
        buildJob = scope.launch {
            val plan = withContext(Dispatchers.IO) { planOrStream(at, z) }
            if (surface == null || width != w || height != h || live != null) return@launch
            createSnapshotter(plan, w, h)
        }
    }

    /** The live map's style, planned off the main thread as the snapshotter's is; [onPlan] runs
     *  on the main thread with it. */
    internal fun planLiveStyle(onPlan: (StylePlan) -> Unit): Job {
        val at = center
        val z = zoom
        return scope.launch {
            val plan = withContext(Dispatchers.IO) { planOrStream(at, z) }
            onPlan(plan)
        }
    }

    /** [planStyle], or the look's plain URL when planning throws. The patched file counts as seen
     *  as it is now, so a plan that throws is not made again each second for it. */
    private fun planOrStream(at: LatLng?, z: Double): StylePlan = runCatching { planStyle(at, z) }.getOrElse {
        android.util.Log.w(role.tag, "style plan failed: ${it.javaClass.simpleName}")
        val look = app.vela.ui.MapLook.style.value
        StylePlan(null, look.uri, STREAM_KEY, null, look, patchedListed(look), painted = look.painted, layerIds = emptyList())
    }

    /** The network has reached the internet. A car Wi-Fi or a hotspot with no data does not count,
     *  the phone's rule (MapViewModel.isValidated). */
    private fun networkValidated(): Boolean = runCatching {
        val cm = carContext.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(true)

    /**
     * What to draw [at], at camera zoom [z], from: streamed with internet or with nothing to draw
     * offline. With no internet the downloaded file is the phone's offline pick (`installedFor`
     * with `keepMounted`, so the file in use stays while its roads are near), else any region, else
     * the world file; then the phone's rule (`BasemapPick.forCar`): away from the regions at zoom
     * `offlineCachedStreetsZoom` and in, the streamed source stays for MapLibre's cache of tiles
     * seen online, once the glyph pack and the look's patched style are on the phone. Off the main
     * thread. Also keeps the tile hook's list of files current, which the streamed map reads too.
     */
    private fun pickSource(at: LatLng?, z: Double): SourcePick {
        val stream = SourcePick(null, cached = false)
        val store = basemapStore ?: return stream
        val installed = runCatching { store.installed() }.getOrDefault(emptyMap())
        app.vela.offline.LocalBasemapTiles.refresh(installed, app.vela.offline.BasemapTileStore.WORLD_ID, app.vela.offline.BasemapTileStore.FULL_MAP_ZOOM)
        if (networkValidated()) {
            // With internet again, the next stretch without it tries the cache again.
            cacheBroken = false
            return stream
        }
        val world = app.vela.offline.BasemapTileStore.WORLD_ID
        val file = if (installed.isEmpty()) null else runCatching { store.installedFor(at, loadedFile, keepMounted = true) }.getOrNull()
            ?: installed.entries.firstOrNull { it.key != world }?.value
            ?: installed[world]
        val id = file?.let { f -> installed.entries.firstOrNull { it.value == f }?.key }
        // The source's depth is the file's own (a shallow bake overzooms its last level). The
        // world file is shallow, and under it a region tile is still wanted at street zoom.
        val depth = { f: java.io.File -> app.vela.offline.PmtilesReader.header(f)?.maxZoom }
        val files = if (file == null || id == null) null else {
            val maxZoom = if (id != world) depth(file) ?: app.vela.offline.BasemapTileStore.FULL_MAP_ZOOM
            else installed.filterKeys { it != world }.values.mapNotNull { depth(it) }.maxOrNull() ?: depth(file) ?: 6
            val tiles = app.vela.offline.LocalBasemapTiles.fileTiles(id)
            val labels = app.vela.offline.GlyphPackStore.installed(carContext)
            FilePick(file, id, tiles, maxZoom, "files:$tiles|z$maxZoom|labels=$labels")
        }
        val kind = when {
            files == null -> app.vela.offline.BasemapPick.FileKind.NONE
            files.id == world -> app.vela.offline.BasemapPick.FileKind.WORLD
            else -> app.vela.offline.BasemapPick.FileKind.REGION
        }
        val shallow = files != null && (depth(files.file) ?: app.vela.offline.BasemapTileStore.FULL_MAP_ZOOM) < app.vela.offline.BasemapTileStore.FULL_MAP_ZOOM
        val onStrip = navigating() && at != null && app.vela.offline.OfflineMaps.stripCovers(at)
        val look = app.vela.ui.MapLook.style.value
        val use = app.vela.offline.BasemapPick.forCar(
            cantStream = true, file = kind, shallow = shallow, onStrip = onStrip, zoom = z,
            cachedOn = cachedStreetsOn(),
            worldBelowZoom = app.vela.ui.AppTune.value("offlineCachedStreetsZoom", app.vela.ui.map.MapViewModel.OFFLINE_WORLD_BELOW_ZOOM).coerceIn(0.0, 22.0),
            filesReady = app.vela.offline.GlyphPackStore.installed(carContext) && patchedListed(look),
        )
        return when (use) {
            app.vela.offline.BasemapPick.Use.CACHED -> SourcePick(files, cached = true)
            app.vela.offline.BasemapPick.Use.MOUNT -> SourcePick(files, cached = false)
            app.vela.offline.BasemapPick.Use.STREAM -> stream
        }
    }

    /** Whether the car may keep the streamed map with no internet: the phone's dial
     *  `offlineCachedStreets`, the car's own `carCachedStreets`, and not after its snapshots
     *  stopped drawing this offline stretch ([cacheBroken]). */
    private fun cachedStreetsOn(): Boolean = !cacheBroken &&
        app.vela.ui.AppTune.on("offlineCachedStreets", true) && app.vela.ui.AppTune.on("carCachedStreets", true)

    /**
     * The style for the map at [at]. Online, as the phone streams it: MapFonts' Roboto-patched copy
     * of the look when its cache is ready (read and handed over as JSON), else the plain URL,
     * without the car layers until the patched copy exists ([startStyleWatch] builds the style
     * again then). With no internet and a downloaded basemap, the phone's offline style (the look's
     * cache, else the bundled Liberty), the car layers, then the files rewrite
     * (OfflineStyleJson.fromFiles). With no internet away from the regions at street zoom, the
     * look's cache with the car layers and the streamed source kept for MapLibre's tile cache
     * (OfflineStyleJson.cachedStreets). Picked before the first style load, as the phone does (SPEC 7.5).
     */
    private fun planStyle(at: LatLng?, z: Double): StylePlan {
        val look = app.vela.ui.MapLook.style.value
        val traffic = app.vela.core.config.CalibrationStore.latest.trafficTileUrl
        val effective = app.vela.ui.map.MapFonts.effective(look.uri)
        val listed = effective.startsWith("file://")
        val cached = if (listed) {
            runCatching { java.io.File(effective.removePrefix("file://")).readText() }.getOrNull()?.takeIf { it.isNotBlank() }
        } else null
        val asset = { runCatching { carContext.assets.open("styles/liberty-roboto.json").bufferedReader().use { it.readText() } }.getOrNull() }
        val source = pickSource(at, z)
        if (source.cached && cached != null) {
            // The look's own streamed style: the bundled Liberty names an older tile snapshot than
            // the one the cache holds (SPEC 7.2, Basemap, offline).
            val json = app.vela.offline.OfflineStyleJson.cachedStreets(
                CarStyle.inject(cached, traffic, twins = look.painted),
                glyphs = app.vela.offline.GlyphPackStore.glyphUrl(carContext),
                sprite = app.vela.offline.GlyphPackStore.spriteUrl(carContext),
            )
            if (json != null) {
                return StylePlan(json, look.uri, CACHED_KEY, null, look, listed, painted = look.painted, layerIds = layerIdsOf(json), cached = true)
            }
            android.util.Log.w(role.tag, "no style to draw the map cache with; drawing the downloaded files")
        }
        // The plan's key stays the pick's, so a style that could not be built is not planned again
        // each time the basemap watch asks.
        val pick = source.files?.let { FilePick(it.file, it.id, it.tiles, it.maxZoom, source.key) }
        if (pick != null) {
            val base = app.vela.ui.map.MapFonts.offlineStyle(look, cached, asset)
            val json = base?.let {
                app.vela.offline.OfflineStyleJson.fromFiles(
                    CarStyle.inject(it.json, traffic, twins = it.painted),
                    pick.tiles,
                    pick.maxZoom,
                    glyphs = app.vela.offline.GlyphPackStore.glyphUrl(carContext),
                    sprite = app.vela.offline.GlyphPackStore.spriteUrl(carContext),
                )
            }
            if (base != null && json != null) {
                // Which style stands under the files, for the log: never a place or a file name.
                android.util.Log.i(role.tag, "offline style: ${if (cached != null) "the look's patched copy" else "the bundled Liberty"}")
                return StylePlan(json, look.uri, pick.key, pick.file, look, listed, painted = base.painted, layerIds = layerIdsOf(json))
            }
            android.util.Log.w(role.tag, "no style to draw the downloaded files with; streaming")
        }
        // The phone's runtime layers (the plaza and parking fills, the traffic raster) go into
        // the JSON, since the snapshotter cannot add a layer once loaded. The twins belong to the
        // Vela look: on another look nothing would color them, so only the traffic raster goes in.
        val patched = cached?.let { CarStyle.inject(it, traffic, twins = look.painted) }
        // The layer ids: the patched JSON's, else the bundled Liberty asset's (the same ids as the
        // live style).
        return StylePlan(
            patched, look.uri, source.key, null, look, listed, painted = look.painted,
            layerIds = (patched ?: asset())?.let { layerIdsOf(it) }.orEmpty(),
        )
    }

    /** Whether [look]'s patched style (MapFonts) is on disk, the test [planStyle] makes. */
    private fun patchedListed(look: MapStyle): Boolean = app.vela.ui.map.MapFonts.effective(look.uri).startsWith("file://")

    private fun layerIdsOf(json: String): List<String> = runCatching {
        val layers = org.json.JSONObject(json).getJSONArray("layers")
        (0 until layers.length()).map { layers.getJSONObject(it).getString("id") }
    }.getOrDefault(emptyList())

    /** The map, the snapshotter ([snapshots]) or the live map, is about to load [plan]: its
     *  source, the palette's look and the engine's network hold follow it. */
    internal fun adoptPlan(plan: StylePlan, snapshots: Boolean) {
        loadedLook = plan.look
        loadedPatched = plan.patched
        loadedKey = plan.key
        loadedFile = plan.file
        fromFiles = plan.file != null
        fromCache = plan.cached
        stylePainted = plan.painted
        styleLayerIds = plan.layerIds
        lastSwapMs = android.os.SystemClock.elapsedRealtime()
        cacheWatch.reset()
        holdFor(snapshots)
        val how = when {
            fromFiles -> "map drawn from the downloaded files"
            fromCache -> "map drawn from the map cache of streamed tiles"
            plan.json == null -> "map streamed, plain style"
            else -> "map streamed"
        }
        android.util.Log.i(role.tag, "$how (look ${plan.look.key})")
    }

    private fun createSnapshotter(plan: StylePlan, w: Int, h: Int) {
        adoptPlan(plan, snapshots = true)
        val opts = MapSnapshotter.Options(w, h)
            .let { if (plan.json != null) it.withStyleJson(plan.json) else it.withStyle(plan.uri) }
            .withPixelRatio(1.0f)
            .withLogo(false)
        themed = false
        trafficShown = null; fuelOnlyShown = null
        // A new snapshotter loads a fresh style with the basemap's shields showing.
        shieldsHidden = null
        snapshotter = runCatching { QuietSnapshotter(carContext, opts) }
            .onFailure { android.util.Log.w(role.tag, "snapshotter failed: ${it.javaClass.simpleName}") }
            .getOrNull()?.also { s2 ->
                // The place markers the palette points the place layers at. A JSON style has
                // loaded by now; a style from a URL loads later and drops them, and takes them again
                // in the observer.
                addPoiMarkers(s2)
                // Vela's own palette on the car map (the same applyMapTheme the phone runs). This
                // observer is a backstop: for a JSON style it never fires (the style parses before
                // setObserver runs), so the palette goes on from the first snapshot in requestRender.
                s2.setObserver(object : MapSnapshotter.Observer {
                    override fun onDidFinishLoadingStyle() {
                        addPoiMarkers(s2)
                        applyTheme(s2)
                        requestRender()
                    }
                    override fun onStyleImageMissing(id: String) {}
                })
            }
        snapWidth = w; snapHeight = h
        requestRender()
    }

    /** The density the car map is drawn at: the host's surface's, else the car context's. */
    internal fun mapDpi(): Int = surfaceDpi.takeIf { it > 0 } ?: carContext.resources.displayMetrics.densityDpi

    // The place markers drawn for [mapDpi], kept while it holds.
    private var poiMarkers: Pair<Int, Map<String, android.graphics.Bitmap>>? = null

    /** The basemap's place markers (`vela-poi-<group>`, [app.vela.ui.map.PoiIcons.mapMarkers]),
     *  as large as on the phone's map and drawn at the car's density. */
    internal fun poiMarkers(): Map<String, android.graphics.Bitmap> {
        val dpi = mapDpi()
        poiMarkers?.takeIf { it.first == dpi }?.let { return it.second }
        return app.vela.ui.map.PoiIcons.mapMarkers(carContext, dpi).also { poiMarkers = dpi to it }
    }

    private fun addPoiMarkers(s: MapSnapshotter) {
        poiMarkers().forEach { (id, b) -> runCatching { s.addImage(id, b, false) } }
    }

    /**
     * MapLibre holds every HTTP request, with no timeout, while its connectivity receiver (started
     * by the phone's map view and by the live car map's) says there is no network. The file tiles
     * are HTTP requests that [app.vela.offline.LocalBasemapTiles] answers on the phone, so while the
     * car draws from the files the engine is told it is connected. Cleared when the car streams
     * again, loses its surface or stops.
     */
    private fun holdEngineOnline(on: Boolean) {
        if (on == forcedOnline) return
        forcedOnline = on
        app.vela.offline.EngineOnline.hold(this, on)
    }

    /**
     * The engine's network hold and the tile hook's answers for the cache follow what the map
     * draws from. The files need the hold. Snapshots of the cached map need both: a snapshot waits
     * for a held request with no end and fails on a failed one, so what the cache cannot settle is
     * asked for and answered on the phone ([app.vela.offline.LocalBasemapTiles.cacheOnly], SPEC
     * 7.5 rule 7). The live map needs neither: under the receiver's hold a tile the cache lacks
     * waits, and a cached tile of a lower zoom draws in its place.
     */
    private fun holdFor(snapshots: Boolean) {
        val cacheSnaps = fromCache && snapshots
        holdEngineOnline(fromFiles || cacheSnaps)
        app.vela.offline.LocalBasemapTiles.holdCacheOnly(this, cacheSnaps)
    }

    /** No surface or no session: the engine's network hold and the answers for the cache go. */
    private fun releaseHolds() {
        holdEngineOnline(false)
        app.vela.offline.LocalBasemapTiles.holdCacheOnly(this, false)
    }

    /** A snapshot of the cached map failed: tried again shortly, and after
     *  [CarCacheWatch.FAILS_MAX] in a row the files draw instead. */
    private fun cachedSnapshotFailed() {
        if (cacheWatch.failed()) fallBackFromCache("${CarCacheWatch.FAILS_MAX} snapshots failed in a row")
        else mainHandler.postDelayed({ if (fromCache && live == null) requestRender() }, CACHED_RETRY_MS)
    }

    /** The cached map stopped drawing on the snapshots ([CarCacheWatch]): the downloaded files
     *  draw until the car streams again. */
    private fun fallBackFromCache(why: String) {
        if (cacheBroken) return
        cacheBroken = true
        android.util.Log.w(role.tag, "map cache does not draw ($why); drawing the downloaded files until the internet is back")
        reloadStyle()
    }

    /**
     * Whether the loaded style still fits, every [STYLE_CHECK_MS]: the map look and its patched
     * style as the plan saw them ([CarStyleWatch]). A look picked on the phone, or a patched style
     * written once the network is back, builds the style again at once, one build per change:
     * nothing is asked again while a build is under way. Every [BASEMAP_CHECK_MS] also the source
     * the map should draw from: streamed with internet, else the downloaded file the view is in or
     * the map cache ([pickSource]). A change of source builds the style again at most once per
     * [BASEMAP_SWAP_MS]. Snapshots of the map cache that stop drawing ([CarCacheWatch]) hand over to
     * the files at once.
     */
    private fun startStyleWatch() {
        styleWatchJob?.cancel()
        styleWatchJob = scope.launch {
            var basemapDue = 0L
            while (true) {
                kotlinx.coroutines.delay(STYLE_CHECK_MS)
                val liveMap = live
                if (surface == null || buildJob?.isActive == true) continue
                if (liveMap == null && snapshotter == null || liveMap?.planning() == true) continue
                if (liveMap == null && fromCache && cacheWatch.stuck(android.os.SystemClock.elapsedRealtime())) {
                    fallBackFromCache("no frame in ${CarCacheWatch.WAIT_MS / 1000} s")
                    continue
                }
                val look = app.vela.ui.MapLook.style.value
                val stale = CarStyleWatch.stale(loadedLook, loadedPatched, look, patchedListed(look))
                if (stale != null) {
                    if (reloadStyle()) android.util.Log.i(role.tag, "style built again: ${stale.name.lowercase(java.util.Locale.US)}")
                    continue
                }
                if (basemapStore == null) continue
                val now = android.os.SystemClock.elapsedRealtime()
                if (now < basemapDue) continue
                basemapDue = now + BASEMAP_CHECK_MS
                val at = center
                val z = zoom
                val want = withContext(Dispatchers.IO) { runCatching { pickSource(at, z).key }.getOrNull() } ?: continue
                if (want == loadedKey) continue
                if (android.os.SystemClock.elapsedRealtime() - lastSwapMs < BASEMAP_SWAP_MS) continue
                android.util.Log.i(role.tag, when (want) {
                    STREAM_KEY -> "internet back: streaming the map"
                    CACHED_KEY -> "no internet: drawing the map cache of streamed tiles"
                    else -> "no internet: drawing the downloaded files"
                })
                reloadStyle()
            }
        }
    }

    /** Plans and loads the style again: a new style on the live map, else a new snapshotter. False
     *  when there is nothing to load it into yet (the live map between two presentations). */
    private fun reloadStyle(): Boolean {
        val liveMap = live ?: run { rebuild(); return true }
        return liveMap.reloadStyle()
    }

    /** A new snapshotter on the current surface, for a new style. */
    private fun rebuild() {
        runCatching { snapshotter?.cancel() }
        snapshotter = null
        snapWidth = 0; snapHeight = 0
        rendering = false; dirty = false; cacheWatch.reset()
        // The surface's own density, not the phone's: the overlays are sized by it (CarScale).
        surface?.let { snapshotSurface(SurfaceContainer(it, width, height, mapDpi())) }
    }

    override fun onSurfaceDestroyed(container: SurfaceContainer) {
        runCatching { onSurfaceGone?.invoke() }
        // The live map pauses, and its display lets the surface go before the object is released.
        runCatching { live?.detach() }
        runCatching { surface?.release() }
        surface = null
        buildJob?.cancel()
        runCatching { snapshotter?.cancel() }
        snapshotter = null
        snapWidth = 0; snapHeight = 0
        lastSnapshot = null
        // The live map keeps its style for the next surface, which holds the engine online again.
        if (live == null) loadedKey = null
        releaseHolds()
        rendering = false; dirty = false; cacheWatch.reset() // the canceled snapshot's callback will not fire: unstick the flag
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) { visible = Rect(visibleArea); reframeIfFitChanged(); requestRender() }
    override fun onStableAreaChanged(stableArea: Rect) { stable = Rect(stableArea); requestRender() }
    // The host's STABLE area: the part of the surface it says no template UI covers. The speed
    // badge and the credit live in it, because the visible area alone still had the map action
    // strip stacked over the badge on a tall unit; and in the part of it that is visible, because
    // Gearslip keeps its card column in the stable area and the credit sat under its trip card.
    @Volatile private var stable: Rect? = null

    /** Where the corner pieces go: [CarLiveMath.cornerArea] of the host's areas. */
    private fun safeArea(): Rect {
        fun Rect?.arr() = this?.let { intArrayOf(it.left, it.top, it.right, it.bottom) }
        val a = CarLiveMath.cornerArea(visible.arr(), stable.arr(), width, height)
        return Rect(a[0], a[1], a[2], a[3])
    }

    /** The credit's box this frame (left, top, right, bottom): the bottom left of [safeArea]. The
     *  badge, the sign and the road pill move up off it, and it is drawn last, over the arrow. */
    private val creditBox = FloatArray(4)

    private fun placeCredit(): FloatArray {
        val vis = safeArea()
        val k = scale()
        attributionPaint.textSize = (CREDIT_PX * k).coerceAtLeast(8f)
        val fm = attributionPaint.fontMetrics
        val x = vis.left + 13f * k
        val base = vis.bottom - 13f * k
        creditBox[0] = x; creditBox[1] = base + fm.ascent; creditBox[2] = x + attributionPaint.measureText(ATTRIBUTION); creditBox[3] = base + fm.descent
        return creditBox
    }

    /** The part of the surface the map is framed in: the host's visible area, else all of it. */
    private fun framingArea(): Rect =
        visible?.takeIf { !it.isEmpty && it.width() > 0 && it.height() > 0 } ?: Rect(0, 0, width, height)

    /** The arrow's row in a heading-up view of [vis] ([CarLiveMath.puckRowY]): in a drive with the
     *  road pill on, raised to leave the pill room under the arrow's square, down to the corner
     *  area's bottom. The room does not wait for a road name, so the arrow holds its row all drive. */
    private fun puckRowY(vis: Rect): Double {
        val pill = navigating() && app.vela.ui.RoadLabel.mode.value != app.vela.ui.RoadLabel.OFF
        val room = if (pill) puckPx() / 2.0 + (PILL_GAP + PILL_H + PILL_LOW) * scale() else 0.0
        return CarLiveMath.puckRowY(vis.top.toDouble(), vis.bottom.toDouble(), safeArea().bottom.toDouble(), room)
    }

    /** Ground meters per surface pixel at [lat] for the current zoom (MapLibre's 512 px tiles). */
    private fun metersPerPixel(lat: Double): Double = 78271.517 * cos(Math.toRadians(lat)) / Math.pow(2.0, zoom)

    /** Moves [center] by a screen offset in surface pixels: right is east, down is south. A pan
     *  always draws north-up (following is off), so no heading needs rotating in. */
    private fun shiftCenter(dxPx: Double, dyPx: Double) {
        val here = center ?: return
        val mpp = metersPerPixel(here.lat)
        center = here.destinationPoint(dxPx * mpp, 90.0).destinationPoint(dyPx * mpp, 180.0)
    }

    private fun stopPanning() {
        live?.endGlide() // a finger moves the map at once
        following = false
        flingVx = 0.0; flingVy = 0.0
        lastPanMs = android.os.SystemClock.uptimeMillis()
    }

    // The scroll used to set the center to the last snapshot's latLngForPixel(surface center +
    // distance). Panning on Gearslip's preview (2026-10-01) sent the map flying: that snapshot's
    // center is the camera target, which requestRender offsets into the visible area, so every
    // scroll event also jumped the map by that offset; and several events landed on one stale
    // snapshot, so the pan never added up. Each scroll is now a plain metric move of the center.
    override fun onScroll(distanceX: Float, distanceY: Float) {
        stopPanning()
        // GestureDetector convention: distance is previous minus current, so a finger moving
        // left (positive distanceX) shows more of the map to the east.
        shiftCenter(distanceX.toDouble(), distanceY.toDouble())
        requestRender()
    }

    // Pinch zoom keeps the point under the fingers where it is, rather than zooming about the
    // center and sliding what the driver was looking at away.
    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (scaleFactor <= 0f) return
        stopPanning() // else the next nav frame overwrites the pinch zoom with navZoom()
        val here = center
        if (here == null) {
            zoom = (zoom + ln(scaleFactor.toDouble()) / ln(2.0)).coerceIn(CarLiveMath.PINCH_ZOOM_MIN, CarLiveMath.PINCH_ZOOM_MAX)
        } else {
            // While panning, the center is drawn at the middle of the framing area.
            val area = framingArea()
            val (c, z) = CarLiveMath.pinch(here, zoom, focusX, focusY, area.exactCenterX().toDouble(), area.exactCenterY().toDouble(), scaleFactor)
            center = c
            zoom = z
        }
        zoomTarget = zoom // see zoomBy: no easing back toward the pre-pinch level
        requestRender()
    }

    // A fling glides on from the scroll and slows to a stop; the render ticker moves it along.
    override fun onFling(velocityX: Float, velocityY: Float) {
        stopPanning()
        // The finger's velocity: the map follows the finger, so the center moves the other way.
        flingVx = -velocityX.toDouble()
        flingVy = -velocityY.toDouble()
    }

    /** One ticker step of a fling, [dt] seconds long. True while the map is still gliding. */
    private fun stepFling(dt: Double): Boolean {
        if (flingVx == 0.0 && flingVy == 0.0) return false
        shiftCenter(flingVx * dt, flingVy * dt)
        val decay = exp(-dt / FLING_TAU_S)
        flingVx *= decay; flingVy *= decay
        if (hypot(flingVx, flingVy) < FLING_STOP_PX_S) { flingVx = 0.0; flingVy = 0.0 }
        lastPanMs = android.os.SystemClock.uptimeMillis() // the auto-recenter waits for the glide to end
        return true
    }

    /** Zoom that tightens as you slow (more detail at junctions) and widens at speed. */
    private fun navZoom(): Double = CarFraming.navZoom(speedMps * 3.6)

    // When the live map last logged its turn framing: it asks every display frame.
    private var turnLoggedMs = 0L

    /**
     * The following zoom: the speed's, or in a drive heading-up with the phone's "Zoom to the next
     * turn" on, the lesser of that and the zoom that puts the next maneuver [TURN_MARGIN_PX] under
     * the top of the visible area, never below the phone's floor (NavFraming, SPEC 4.7 Framing).
     * Sets [turnYaw], the camera's turn toward that maneuver, zero when the speed's zoom governs or
     * the phone's "Turn toward the next turn" is off.
     */
    private fun followZoom(nav: Boolean): Double {
        val speed = navZoom()
        val from = puck
        val st = navSession.state.value
        if (!nav || from == null || !app.vela.ui.ZoomToTurn.on.value || !headingUp()) { turnYaw = 0.0; return speed }
        if (st.route !== turnRoute || st.nav.stepIndex != turnStep) {
            turnRoute = st.route; turnStep = st.nav.stepIndex
            turnPoint = app.vela.ui.map.NavTurnTarget.pointFor(st.route, st.nav.stepIndex)
        }
        val target = turnPoint ?: run { turnYaw = 0.0; return speed }
        val area = framingArea()
        val row = puckRowY(area)
        val upPx = row - area.top - TURN_MARGIN_PX
        // The arrow sits under the snapshot's center (requestRender moves the target, it does not
        // pad the view), and a tilted view reaches less ground above a row under its center.
        val belowPx = row - height / 2.0
        val ground = from.distanceTo(target)
        val solved = app.vela.ui.map.NavFraming.turnZoomFlattening(ground, upPx, height.toDouble(), CarFraming.NAV_TILT_DEG, from.lat, belowPx)
        // The zoom is solved for the tilt the camera is heading for, and the tilt eases in over
        // about two seconds (TILT_EASE). Until it arrives the camera is flatter and shows less road,
        // so where the view tilts up from top-down, about a mile from a freeway turn, the turn slid
        // off the top, under the turn card (#995). Framed for the flatter of the two, it stays in.
        val raw = if (!solved.isNaN() && tilt < app.vela.ui.map.NavFraming.tiltAt(solved, CarFraming.NAV_TILT_DEG) - TILT_FRAME_SLACK_DEG) {
            app.vela.ui.map.NavFraming.turnZoom(ground, upPx, height.toDouble(), tilt, from.lat, belowPx)
        } else solved
        // "Turn toward the next turn" (#1122) on: the camera turns toward the maneuver. Off, it
        // stays heading-up and the zoom also keeps the maneuver inside the area's sides.
        val toward = app.vela.ui.ZoomToTurn.turn.value
        turnYaw = if (toward) app.vela.ui.map.NavFraming.turnYaw(heading, from.bearingTo(target), speed, raw) else 0.0
        val framed = if (toward) raw else app.vela.ui.map.NavFraming.withSide(
            raw, ground, from.bearingTo(target) - heading, area.width() / 2.0 - TURN_MARGIN_PX,
            minOf(CarFraming.NAV_TILT_DEG, tilt), height.toDouble(), from.lat, belowPx,
        )
        val out = app.vela.ui.map.NavFraming.withTurn(speed, framed, app.vela.ui.map.NavFraming.turnFloor())
        // The live map asks every display frame: the line goes out once a second there.
        val logNow = android.os.SystemClock.elapsedRealtime()
        val logIt = (live == null || logNow - turnLoggedMs >= 1_000L) && android.util.Log.isLoggable(role.tag, android.util.Log.DEBUG)
        if (logIt) turnLoggedMs = logNow
        if (logIt) android.util.Log.d(
            role.tag,
            "turn frame: ground=${ground.toInt()} m up=${upPx.toInt()} below=${belowPx.toInt()} px of ${height} vis=${area.toShortString()} " +
                "solved=${"%.2f".format(java.util.Locale.US, solved)} raw=${"%.2f".format(java.util.Locale.US, raw)} " +
                "speedZoom=${"%.2f".format(java.util.Locale.US, speed)} out=${"%.2f".format(java.util.Locale.US, out)} tilt=${tilt.toInt()} step=${st.nav.stepIndex}",
        )
        return out
    }

    private var styleLayerIds: List<String> = emptyList()

    /** Vela's palette on the snapshotter's style, for the car's current day/night. Logged under
     *  `VelaCar`, with the failure when it throws: a drive on a stock Pixel 9 (2026-09-22) showed
     *  a light map that did not look like Vela's light palette at all, and a swallowed exception
     *  here is the one explanation the log could not rule out. */
    private fun applyTheme(s: MapSnapshotter) = applyTheme(app.vela.ui.map.SnapshotterHost(s, styleLayerIds))

    // The style's paint before its first palette, read back before each palette after it.
    private var paletteBase: app.vela.ui.map.PaletteBaseline? = null

    /** The same palette on any style: the snapshotter's or the live map's. A style painted before
     *  is first put back as it loaded ([app.vela.ui.map.PaletteBaseline]): a day palette over a
     *  night one kept the night's labels. */
    internal fun applyTheme(host: app.vela.ui.map.StyleLayers) {
        val night = isNight()
        val t0 = android.os.SystemClock.elapsedRealtime()
        val base = paletteBase?.takeIf { it.of(host) }
        if (base != null) runCatching { base.restore(host) }.onFailure { android.util.Log.w(role.tag, "palette restore failed: $it") }
        else paletteBase = runCatching { app.vela.ui.map.PaletteBaseline.capture(host) }.getOrNull()
        val ok = runCatching {
            // The Vela look takes the palette; another OpenFreeMap look keeps its own, as on the phone.
            // Offline, the Liberty asset standing in for a look with no cache is painted as Vela's.
            if (stylePainted) app.vela.ui.map.applyMapTheme(
                host,
                dark = night,
                amoled = night && app.vela.ui.theme.AppTheme.mode.value == app.vela.ui.theme.ThemeMode.AMOLED,
            ) else app.vela.ui.map.applyLookTheme(host, dark = night)
        }
        ok.onFailure { android.util.Log.w(role.tag, "theme failed (dark=$night, ${styleLayerIds.size} ids): $it") }
        ok.onSuccess { android.util.Log.i(role.tag, "theme applied dark=$night again=${base != null} layers=${host.layers.size} in ${android.os.SystemClock.elapsedRealtime() - t0} ms") }
        // The digest of the paint the baseline covers: a day palette after a night one reads the
        // same as one on a fresh style (`setprop log.tag.VelaCar DEBUG`).
        if (android.util.Log.isLoggable(role.tag, android.util.Log.DEBUG)) {
            android.util.Log.d(role.tag, "palette digest dark=$night again=${base != null}: ${paletteBase?.let { p -> runCatching { p.digest(host) }.getOrNull() }}")
        }
        themed = true
        themedNight = night
        // The palette narrows the place tiers' filters; the overlays set them again after it, as
        // on a style that has just loaded.
        fuelOnlyShown = null
    }

    /** Something changed: the snapshot path takes a snapshot, the live map wakes its frame loop. */
    internal fun requestRender() {
        live?.let { it.wake(); return }
        val snap = snapshotter
        val here = center
        if (snap == null || here == null) return
        if (rendering) { dirty = true; return }
        rendering = true
        // The car flipped day/night since the palette went on: re-theme before this frame.
        if (themed && themedNight != isNight()) applyTheme(snap)

        val nav = navigating()
        if (nav && overview) navSession.state.value.route?.let { r -> frameRoute(remainingRoute(r)); zoomTarget = zoom }
        aimZoom(nav)
        if (themed) applyOverlays(snap, nav)
        val cam = cameraFor(here, nav)
        val clip = clipFor(cam)
        val bearingUsed = cam.bearing
        val camera = CameraPosition.Builder()
            .target(MLLatLng(cam.lat, cam.lng))
            .zoom(cam.zoom)
            .bearing(cam.bearing)
            .tilt(cam.tilt)
            .padding(cam.padLeft, 0.0, cam.padRight, 0.0)
            .build()
        val startedMs = android.os.SystemClock.elapsedRealtime()
        val ofCache = fromCache
        runCatching {
            snap.setSize(width, height)
            snap.setCameraPosition(camera)
            if (ofCache) cacheWatch.started(startedMs)
            snap.start({ result ->
                rendering = false
                if (ofCache) cacheWatch.drew()
                // Frame cost per snapshot, for a tile or raster that slows the map: `setprop
                // log.tag.VelaCar DEBUG` on the phone turns it on.
                if (android.util.Log.isLoggable(role.tag, android.util.Log.DEBUG)) {
                    android.util.Log.d(
                        role.tag,
                        "snapshot ${android.os.SystemClock.elapsedRealtime() - startedMs} ms zoom=${"%.1f".format(java.util.Locale.US, zoom)} tilt=${tilt.toInt()} yaw=${turnYaw.toInt()} traffic=${trafficShown == true} speed=${(speedMps * 3.6).toInt()} cam=${bearingUsed.toInt()} hdg=${heading.toInt()} tgt=${targetHeading.toInt()}",
                    )
                }
                // THE STYLE OBSERVER NEVER FIRED IN PRACTICE (Gearslip preview, 2026-09-22: no
                // theme line in the log, the map drawn as stock Liberty under the old darkening
                // filter): a style handed over as JSON finishes parsing before setObserver runs.
                // A returned snapshot proves the style is loaded, so the palette goes on here on
                // the first one, and that frame is thrown away for a themed one.
                if (!themed) {
                    applyTheme(snap)
                    requestRender()
                    return@start
                }
                lastSnapshot = result
                draw(result, bearingUsed, cam.tilt, clip)
                if (dirty) { dirty = false; requestRender() }
            }, { err ->
                rendering = false
                logSnapshotFailure(err)
                // A snapshotter replaced since this one started reports nothing about the new one.
                if (ofCache && snapshotter === snap && fromCache) cachedSnapshotFailed()
            })
        }.onFailure { rendering = false }
    }

    private var failLoggedMs = 0L
    private var failLogged = ""

    /** A failed snapshot draws nothing, so the screen keeps its last frame, or stays black before
     *  the first. Why goes to the log, once per [FAIL_LOG_MS] for the same reason. */
    private fun logSnapshotFailure(err: String?) {
        val why = scrubReason(err)
        val now = android.os.SystemClock.elapsedRealtime()
        if (why == failLogged && now - failLoggedMs < FAIL_LOG_MS) return
        failLogged = why
        failLoggedMs = now
        android.util.Log.w(role.tag, "snapshot failed (${if (fromFiles) "downloaded files" else if (fromCache) "map cache" else "streamed"}): $why")
    }

    /** Re-aims the eased zoom: by speed whenever the view follows a moving car (a drive, or
     *  driving with no route), else the zoom in hand. */
    private fun aimZoom(nav: Boolean) {
        zoomTarget = if (following && !overview && previewRoute == null && (nav || driving)) followZoom(nav) else { turnYaw = 0.0; zoom }
    }

    /** The ground [cam] can draw: a tilted camera has ground behind it, and nothing may be
     *  projected from there. */
    internal fun clipFor(cam: CarCam): FrontClip =
        FrontClip(cam.lat, cam.lng, cam.bearing, CarFraming.behindLimitPx(cam.tilt, height.toDouble()) * 78271.517 * cos(Math.toRadians(cam.lat)) / Math.pow(2.0, cam.zoom))

    /** The camera for the state in hand, the same for a snapshot and a live frame. */
    private fun cameraFor(here: LatLng, nav: Boolean): CarCam {
        val follow = following // false while the user has panned (until auto-recenter)
        // FRAME INSIDE THE VISIBLE AREA. The camera target lands at the bitmap's center, but the host
        // covers part of the surface with its cards, so the point the driver should see (the puck,
        // low in the view while heading-up; the center otherwise) is placed at a pixel inside
        // the visible rect and the target is moved by that pixel offset, rotated into the map's
        // heading. Meters per pixel use MapLibre's 512 px tiles (78271.517 at z0), not the 256 px
        // constant that put the puck twice as far down as intended, off the bottom edge. Tilted,
        // the ground nearer the camera draws larger, which CarFraming.targetOffset accounts for.
        val vis = framingArea()
        val mpp = metersPerPixel(here.lat)
        val up = headingUp()
        // A framed route or results sit in the middle of the fit area, clear of the buttons.
        val framed = !follow && (previewRoute != null || resultPins.isNotEmpty() || (nav && overview))
        val fit = if (framed) fitArea() else vis
        val wantX = fit.exactCenterX()
        val wantY = if (up) puckRowY(vis).toFloat() else fit.exactCenterY()
        // SIDEWAYS, THE CENTER OF PERSPECTIVE MOVES, NOT THE TARGET. Tilted, the road straight
        // ahead runs straight up the screen only through the camera's center of perspective, and
        // the host's cards push the arrow off the surface's middle: with the target moved across
        // instead, a straight road through the arrow leaned toward the middle (14 degrees on a
        // 1280 px unit with the arrow 234 px right of it) under an arrow that stayed upright.
        // Camera padding puts the center of perspective on the arrow's column, so the target
        // offset is only the one down the screen.
        val (aheadPx, _) = CarFraming.targetOffset((wantY - height / 2f).toDouble(), 0.0, tilt, height.toDouble())
        val bearingUsed = camBearing // eased onto the heading, or back to north, by the ticker
        val anchor = if (follow && (nav || driving) && previewRoute == null) (puck ?: here) else here
        val target = anchor.destinationPoint(aheadPx * mpp, bearingUsed)
        return CarCam(
            target.lat, target.lng, zoom, bearingUsed, tilt,
            (2f * wantX - width).coerceAtLeast(0f).toDouble(), (width - 2f * wantX).coerceAtLeast(0f).toDouble(),
        )
    }

    private var trafficShown: Boolean? = null
    private var fuelOnlyShown: Boolean? = null
    private var shieldsHidden: Boolean? = null

    /** The style's switchable layers, set when their state changes: Google's traffic raster with
     *  no route when the phone's Traffic layer is on (and Google is allowed), as the phone shows
     *  it, never while the map draws from the downloaded files; and the basemap's place icons cut
     *  to fuel during a drive, as on the phone. */
    private fun applyOverlays(s: MapSnapshotter, nav: Boolean) = applyOverlays(app.vela.ui.map.SnapshotterHost(s, styleLayerIds), nav)

    /** [applyOverlays] on any style; [forgetStyle] first for a style that has just loaded. */
    internal fun applyOverlays(host: app.vela.ui.map.StyleLayers, nav: Boolean) {
        val traffic = app.vela.ui.Traffic.on.value && !app.vela.ui.GoogleFree.on.value && !nav && !fromFiles && !fromCache
        if (traffic != trafficShown) {
            trafficShown = traffic
            runCatching {
                host.getLayer(CarStyle.TRAFFIC_LAYER)?.setProperties(
                    org.maplibre.android.style.layers.PropertyFactory.visibility(
                        if (traffic) org.maplibre.android.style.layers.Property.VISIBLE else org.maplibre.android.style.layers.Property.NONE,
                    ),
                )
            }
        }
        if (nav != fuelOnlyShown) {
            fuelOnlyShown = nav
            runCatching { app.vela.ui.map.applyPoiTierFilters(host, fuelOnly = nav, namedOnly = true) }
        }
        // A drive hides the basemap's road numbers, as the phone's does: every numbered road in
        // view carried them, the other carriageway's too. The drive's own go along its line.
        if (nav != shieldsHidden) {
            shieldsHidden = nav
            val vis = if (nav) org.maplibre.android.style.layers.Property.NONE else org.maplibre.android.style.layers.Property.VISIBLE
            for (id in app.vela.ui.map.MapLayerOrder.BASEMAP_SHIELDS) {
                runCatching { host.getLayer(id)?.setProperties(org.maplibre.android.style.layers.PropertyFactory.visibility(vis)) }
            }
        }
    }

    // The drive's road numbers along its line (RouteShields), once per route, and their images
    // at the overlay scale.
    private var shieldsFor: Pair<Route, List<app.vela.core.nav.RouteShields.Shield>>? = null
    private var shieldImages: Pair<Float, Map<String, android.graphics.Bitmap>>? = null

    /** The road number shields along [route], as the phone puts them on its route line. */
    internal fun routeShields(route: Route): List<app.vela.core.nav.RouteShields.Shield> =
        shieldsFor?.takeIf { it.first === route || CarLine.sameGeometry(it.first, route) }?.second
            ?: (route to runCatching { app.vela.core.nav.RouteShields.points(route) }.getOrDefault(emptyList())).also { shieldsFor = it }.second

    /** The density the shield images are drawn at: the overlay scale ([CarScale]) as a density, 1 at 160 dpi. */
    internal fun shieldDensity(): Float = scale() / CarScale.UNIT

    /** The phone's shield images ([app.vela.ui.map.RoadShields]) at [shieldDensity], by name. */
    internal fun shieldImages(): Map<String, android.graphics.Bitmap> {
        val d = shieldDensity()
        shieldImages?.takeIf { it.first == d }?.let { return it.second }
        return app.vela.ui.map.RoadShields.images(d).also { shieldImages = d to it }
    }

    private val shieldText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD }
    private val shieldBoxes = ArrayList<RectF>()
    private val shieldBlit = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** The drive's road numbers on a snapshot, as the live map's shield layer draws them: from
     *  [SHIELD_MIN_ZOOM], inside the visible area, and none over another. */
    private fun drawRouteShields(canvas: Canvas, proj: CarProjector, route: Route) {
        if (zoom < SHIELD_MIN_ZOOM) return
        val list = routeShields(route)
        if (list.isEmpty()) return
        val images = shieldImages()
        shieldText.textSize = app.vela.ui.map.RoadShields.TEXT_DP * shieldDensity()
        val area = RectF(framingArea())
        val box = viewBox
        shieldBoxes.clear()
        for (sh in list) {
            if (box != null && !box.contains(sh.at)) continue
            val pt = project(proj, sh.at) ?: continue
            val bmp = images[app.vela.ui.map.RoadShields.routeIcon(sh.type, sh.text)] ?: continue
            val r = RectF(pt.x - bmp.width / 2f, pt.y - bmp.height / 2f, pt.x + bmp.width / 2f, pt.y + bmp.height / 2f)
            if (!area.contains(r) || shieldBoxes.any { RectF.intersects(it, r) }) continue
            shieldBoxes += r
            canvas.drawBitmap(bmp, r.left, r.top, shieldBlit)
            val light = app.vela.ui.map.RoadShields.lightText(sh.type)
            shieldText.color = if (light) Color.WHITE else ROAD_TEXT_DAY
            val drop = if (light) app.vela.ui.map.RoadShields.INTERSTATE_TEXT_DROP * shieldText.textSize else 0f
            val fm = shieldText.fontMetrics
            canvas.drawText(sh.text, pt.x, pt.y - (fm.ascent + fm.descent) / 2f + drop, shieldText)
        }
    }

    /** A new style: the palette and the switchable layers go on again. */
    internal fun forgetStyle() {
        themed = false; themedNight = null
        trafficShown = null; fuelOnlyShown = null; shieldsHidden = null
    }

    /** Whether the palette on the style was applied for another day/night than now. */
    internal fun themeStale(): Boolean = !themed || themedNight != isNight()

    private var lockFailed = false
    private var lockFailedAtMs = 0L
    private var surfaceAsked = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * A Vela process that died while connected (an update, a crash, a low-memory kill) can leave
     * the host's map surface connected to it, and every lock from the new process then fails
     * ("already connected") while the car keeps showing the dead process's last frame, an old
     * route line included. Setting the surface callback again hands back the same stuck surface;
     * a screen without a map in between makes the host build a new one, so [onSurfaceStuck] (the
     * car session) shows one for a moment. Once until a lock works again, after the locks have
     * failed for [STUCK_SURFACE_MS].
     */
    private fun askForNewSurface() {
        if (surfaceAsked || android.os.SystemClock.elapsedRealtime() - lockFailedAtMs < STUCK_SURFACE_MS) return
        surfaceAsked = true
        surfaceStuck()
    }

    /** Asks the session for a new surface, where it can get one ([onSurfaceStuck]). */
    internal fun surfaceStuck() {
        val rebuild = onSurfaceStuck
        android.util.Log.w(role.tag, "surface stuck${if (rebuild != null) "; rebuilding it" else ""}")
        runCatching { rebuild?.invoke() }
    }

    /** Called on the main thread when the map surface will not draw ([askForNewSurface]). */
    var onSurfaceStuck: (() -> Unit)? = null

    /** Called when the host drops the map surface ([app.vela.car.screen.MapReloadCarScreen]). */
    var onSurfaceGone: (() -> Unit)? = null

    // The ground the snapshot being drawn can show ([FrontClip]); set by [draw] for [project].
    private var frontClip: FrontClip? = null
    // The box around that ground ([CarViewBox]); set by [draw]: only what can land on the snapshot
    // is projected. Null projects everything.
    private var viewBox: CarViewBox? = null

    /** Draws [snap], rendered with the camera bearing [camUsed], and the overlays on it. [clip]
     *  is the ground that camera can show. */
    private fun draw(snap: MapSnapshot, camUsed: Double, tiltUsed: Double, clip: FrontClip) {
        frontClip = clip
        syncLineWidth()
        val s = surface ?: return
        if (!s.isValid || width <= 0 || height <= 0) return
        val bmp = runCatching { snap.bitmap }.getOrNull()
        viewBox = bmp?.let { b ->
            runCatching {
                val w = b.width.toFloat()
                val h = b.height.toFloat()
                CarViewBox.around(
                    listOf(PointF(0f, 0f), PointF(w, 0f), PointF(0f, h), PointF(w, h)).map { p ->
                        snap.latLngForPixel(p).let { LatLng(it.latitude, it.longitude) }
                    },
                )
            }.getOrNull()
        }
        val canvas: Canvas = try { s.lockCanvas(null) } catch (t: Throwable) {
            if (!lockFailed) {
                lockFailed = true
                lockFailedAtMs = android.os.SystemClock.elapsedRealtime()
                android.util.Log.w(role.tag, "car surface would not lock: ${t.javaClass.simpleName}")
                // Parked, nothing else asks for a frame: try again once the surface counts as stuck.
                mainHandler.postDelayed({ requestRender() }, STUCK_SURFACE_MS + 100)
            }
            askForNewSurface()
            return
        }
        lockFailed = false
        surfaceAsked = false
        try {
            if (bmp != null) {
                // The darkening filter was the night look before the palette could be applied; a
                // themed style is drawn as is.
                val paint = if (isNight() && !themed) nightBitmapPaint else dayBitmapPaint
                canvas.drawBitmap(bmp, Rect(0, 0, bmp.width, bmp.height), Rect(0, 0, width, height), paint)
            } else {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
            }
            val sx = if (bmp != null) width.toFloat() / bmp.width else 1f
            val sy = if (bmp != null) height.toFloat() / bmp.height else 1f
            val proj = snapProjector(snap, sx, sy)
            // Each overlay guarded so a projection hiccup in one can't blank the rest.
            val preview = previewRoute
            val state = navSession.state.value
            var here = puck
            if (state.navigating) {
                val route = state.route
                if (route != null && route.polyline.size >= 2) {
                    val line = lineFor(route)
                    val cut = CarRouteCut.at(line.poly, line.cum, here, state.nav, line.scale)
                    here = cut.puck
                    runCatching { drawRoute(canvas, proj, line, state.paused, cut, app.vela.ui.RouteTrail.on.value) }
                }
                // Under the light and sign glyphs, as on the phone: the stop sign or light at a
                // turn stays visible on top of its arrow.
                runCatching { drawTurnArrows(canvas, proj, state) }
                state.route?.let { rt -> runCatching { drawRouteShields(canvas, proj, rt) } }
                runCatching { drawCorridor(canvas, proj) }
            } else if (preview != null && preview.polyline.size >= 2) {
                // Preview screen: the whole route in blue, framed.
                for (other in previewOthers) {
                    val o = previewLine(other)
                    if (o.size >= 2) runCatching { canvas.drawPath(pathOf(proj, o, o.indices), otherRoutePaint) }
                }
                val p = previewLine(preview)
                runCatching { canvas.drawPath(pathOf(proj, p, p.indices), trafficPaints[0]!!) }
                runCatching { drawDestination(canvas, proj, p.last()) }
                for (b in previewBubbles) runCatching { drawTimeBubble(canvas, proj, b) }
            }
            // With no route, the plate cameras in view, as the phone's map shows them with no route.
            if (!state.navigating && preview == null) runCatching { drawPlatesInView(canvas, proj) }
            if (!state.navigating) resultPins.forEachIndexed { i, at -> runCatching { drawResultPin(canvas, proj, at, i + 1) } }
            drawRouteBarIfOn(canvas, state)
            runCatching { drawPuck(canvas, proj, camUsed, tiltUsed, here) }
            runCatching { drawTurnLabel(canvas, proj, state) }
            // The speed badge on the drive screen, the map-only landing and in a free drive, unless
            // Settings > Navigation "Show speed and speed limit" is off (issue #625).
            if (role.speed && (state.navigating || driveScreen || signMoving) && app.vela.ui.SpeedDisplay.on.value) runCatching { drawSpeed(canvas) }
            if (state.navigating) runCatching { drawRoadName(canvas) }
            runCatching { drawAttribution(canvas) }
        } finally {
            runCatching { s.unlockCanvasAndPost(canvas) }
        }
    }

    /**
     * The live map's overlay view: what its style layers do not draw, painted by the same code as
     * the snapshot path. The preview's time bubbles, the result pins, the puck at [here], the speed
     * badge and limit sign, the road pill and the credit. [cam] is the camera the map shows.
     */
    internal fun drawLiveOverlay(canvas: Canvas, proj: CarProjector, cam: CarCam, here: LatLng?) {
        frontClip = clipFor(cam)
        val state = navSession.state.value
        if (!state.navigating && previewRoute != null) for (b in previewBubbles) runCatching { drawTimeBubble(canvas, proj, b) }
        if (!state.navigating) resultPins.forEachIndexed { i, at -> runCatching { drawResultPin(canvas, proj, at, i + 1) } }
        drawRouteBarIfOn(canvas, state)
        runCatching { drawPuck(canvas, proj, cam.bearing, cam.tilt, here) }
        runCatching { drawTurnLabel(canvas, proj, state) }
        if (role.speed && (state.navigating || driveScreen || signMoving) && app.vela.ui.SpeedDisplay.on.value) runCatching { drawSpeed(canvas) }
        if (state.navigating) runCatching { drawRoadName(canvas) }
        runCatching { drawAttribution(canvas) }
    }

    /** What one live frame shows ([liveFrame]). [puck] is the arrow as drawn: on the route's drawn
     *  [line] at the [cut] during a drive. [trail] is the phone's "Road behind you" (`RouteTrail`). */
    internal class LiveScene(
        val cam: CarCam,
        val moved: Boolean,
        val route: Route?,
        val line: CarLine?,
        val cut: CarRouteCut?,
        val paused: Boolean,
        val preview: Route?,
        val others: List<Route>,
        val puck: LatLng?,
        val trail: Boolean,
    )

    /** One display frame of the live map, [dt] seconds after the last: the motion step, then the
     *  camera and the drive's cut for it. Null with nothing to center on. */
    internal fun liveFrame(dt: Double, now: Long): LiveScene? {
        val moved = stepMotion(dt, now)
        val here = center ?: return null
        val nav = navigating()
        if (nav && overview) reframeOverview()
        aimZoom(nav)
        val cam = cameraFor(here, nav)
        val st = navSession.state.value
        var drawn = puck
        val route = st.route?.takeIf { st.navigating && it.polyline.size >= 2 }
        var line: CarLine? = null
        var cut: CarRouteCut? = null
        if (route != null) {
            line = lineFor(route)
            cut = CarRouteCut.at(line.poly, line.cum, drawn, st.nav, line.scale)
            drawn = cut.puck
        }
        val preview = previewRoute?.takeIf { !st.navigating && it.polyline.size >= 2 }
        return LiveScene(
            cam, moved, route, line, cut, st.paused, preview, if (preview != null) previewOthers else emptyList(), drawn,
            app.vela.ui.RouteTrail.on.value,
        )
    }

    // The drive's overview on the live map: framed again once the car has moved
    // OVERVIEW_STEP_M, or the route or the fit area changed, not every frame (it walks the line).
    private var overviewOf: Route? = null
    private var overviewAt: LatLng? = null

    private fun reframeOverview() {
        val r = navSession.state.value.route ?: return
        val p = puck
        val fit = fitArea()
        if (r === overviewOf && p != null && overviewAt?.let { it.distanceTo(p) < OVERVIEW_STEP_M } == true && lastFit == fit.width() to fit.height()) return
        if (overviewOf != null) live?.glide()
        overviewOf = r; overviewAt = p
        frameRoute(remainingRoute(r))
        zoomTarget = zoom
    }

    /** The next turn arrows on the drive's route, as the snapshot path draws them; none while
     *  paused or with Settings > Navigation "Turn arrows" off. */
    internal fun currentArrows(st: NavSession.State): List<app.vela.core.nav.TurnArrowGeometry.Arrow> {
        val route = st.route ?: return emptyList()
        if (st.paused || !app.vela.ui.TurnArrows.on.value) return emptyList()
        val step = st.nav.stepIndex
        val until = app.vela.ui.TurnArrows.untilM(st)
        val key = ArrowsKey(route, step, until)
        if (arrowsFor != key) {
            arrowsFor = key
            arrows = runCatching { app.vela.core.nav.TurnArrowGeometry.arrows(route, step, lineFor(route).poly, until) }.getOrDefault(emptyList()).take(CAR_ARROWS)
        }
        return arrows
    }

    /** One piece of corridor furniture: a light, a stop sign, or a dot in [dot]'s color. */
    internal class CorridorMark(val at: LatLng, val kind: String, val dot: Int)

    /** The lists the corridor furniture is made from, compared by identity: they change only when
     *  the furniture does, so the live map builds [corridor] again only then. */
    internal fun corridorKey(): List<Any?> {
        val route = navSession.state.value.route
        return listOf(corridorControls(route), corridorCams(route), flockMarks())
    }

    /** The corridor furniture [drawCorridor] paints, and the live map's layers show. */
    internal fun corridor(): List<CorridorMark> {
        val route = navSession.state.value.route
        val controls = corridorControls(route)
        val cams = corridorCams(route)
        val flock = flockMarks()
        val out = ArrayList<CorridorMark>()
        controls.forEach { c ->
            when (c.kind) {
                app.vela.core.data.TrafficControl.Kind.SIGNAL -> out += CorridorMark(c.loc, KIND_LIGHT, 0)
                app.vela.core.data.TrafficControl.Kind.STOP -> out += CorridorMark(c.loc, KIND_STOP, 0)
                app.vela.core.data.TrafficControl.Kind.RAIL_CROSSING -> out += CorridorMark(c.loc, KIND_DOT, RAIL_DOT)
                app.vela.core.data.TrafficControl.Kind.SPEED_HUMP -> out += CorridorMark(c.loc, KIND_DOT, HUMP_DOT)
            }
        }
        cams.forEach { out += CorridorMark(it, KIND_DOT, CAMERA_DOT) }
        flock.forEach { out += CorridorMark(it, KIND_DOT, PLATE_DOT) }
        return out
    }

    /** The plate cameras along the drive's route, from the bundled set, with Flock on. */
    private fun flockMarks(): List<LatLng> {
        if (!role.roadAhead || !app.vela.ui.Flock.on.value) return emptyList()
        val route = navSession.state.value.route
        val key = System.identityHashCode(route)
        if (key != flockRouteKey) {
            // Another route: none of the last one's cameras while this one's are read.
            flockAlong = emptyList()
            if (route != null && app.vela.data.FlockCameras.isLoaded) {
                flockRouteKey = key
                flockAlong = runCatching { app.vela.data.FlockCameras.along(route.polyline).map { it.loc } }.getOrDefault(emptyList())
            }
        }
        return flockAlong
    }

    /** The phone's light and stop sign glyphs, for the live map's style images. */
    internal fun lightBitmap(): android.graphics.Bitmap = lightGlyph
    internal fun stopBitmap(): android.graphics.Bitmap = stopGlyph

    /** The camera for the state in hand, for the live map's first frame. */
    internal fun liveCamera(): CarCam? = center?.let { cameraFor(it, navigating()) }

    internal fun navState(): NavSession.State = navSession.state.value
    internal fun surfaceWidth(): Int = width
    internal fun surfaceHeight(): Int = height
    internal fun nav(): Boolean = navigating()

    /** [p] on the surface, or null when it is behind the snapshot's camera: tilted, the
     *  projection answers for such a point with its mirror image (issue 780). */
    private fun project(proj: CarProjector, p: LatLng): PointF? {
        if (frontClip?.inFront(p.lat, p.lng) == false) return null
        return proj.toScreen(p.lat, p.lng)
    }

    /** The snapshot's projection, scaled from the bitmap to the surface. */
    private fun snapProjector(snap: MapSnapshot, sx: Float, sy: Float) = CarProjector { lat, lng ->
        runCatching { snap.pixelForLatLng(MLLatLng(lat, lng)) }.getOrNull()?.let { PointF(it.x * sx, it.y * sy) }
    }

    /** The drive's line on a snapshot, cut at the arrow: the driven part in gray only with "Road
     *  behind you" ([trail]) on, then the line ahead in its traffic colors, or lavender [paused]. */
    private fun drawRoute(
        canvas: Canvas, proj: CarProjector,
        line: CarLine, paused: Boolean, cut: CarRouteCut, trail: Boolean,
    ) {
        val poly = line.poly
        val cum = line.cum
        val edge = cut.end - 1
        if (CarLiveMath.drivenDrawn(trail, cut.meters)) {
            canvas.drawPath(pathOf(proj, poly, 0..cut.end, last = cut.point), drivenPaint)
        }
        if (cut.meters < cum.last()) {
            canvas.drawPath(pathOf(proj, poly, edge..poly.lastIndex, first = cut.point), if (paused) pausedPaint else trafficPaints[0]!!)
        }
        runCatching { drawDestination(canvas, proj, poly.last()) }
        if (paused || cut.meters >= cum.last()) return

        // Overlay per-span traffic color on the ahead portion (best-effort; the blue baseline shows
        // regardless if this finds nothing).
        val spans = line.spans
        if (spans.isEmpty() || line.total <= 0) return
        fun levelAt(m: Double): Int {
            for (sp in spans) if (m >= sp.startMeters && m < sp.startMeters + sp.lengthMeters) return sp.level.coerceIn(1, 3)
            return 0
        }
        val box = viewBox
        for (i in edge until poly.lastIndex) {
            if (cum[i + 1] <= cut.meters) continue
            if (box != null && !box.touches(poly[i], poly[i + 1])) continue
            val lvl = levelAt((cum[i] + cum[i + 1]) / 2.0)
            if (lvl == 0) continue // free-flow already blue from the baseline
            val from = if (i == edge) cut.point else poly[i]
            val a = project(proj, from)
            val b = project(proj, poly[i + 1])
            val paint = trafficPaints.getValue(lvl)
            if (a != null && b != null) canvas.drawLine(a.x, a.y, b.x, b.y, paint)
            else if (a != null || b != null) canvas.drawPath(pathOf(proj, poly, i..i + 1, first = from), paint)
        }
    }

    // The turn arrows (issue #804), as the phone draws them: a white shaft with Google's indigo
    // edge inside the route line, and a triangle head. Cut by the shared [TurnArrowGeometry] from
    // the line drawn here, for the next [CAR_ARROWS] turns up to the next stop, and kept until the
    // route, the step or the leg changes. Settings > Navigation "Turn arrows" turns them off here too.
    private class ArrowsKey(val route: Route, val step: Int, val untilM: Double) {
        // The route by identity: a new route object is a new set of arrows.
        override fun equals(other: Any?) = other is ArrowsKey && other.route === route && other.step == step &&
            other.untilM == untilM
        override fun hashCode() = System.identityHashCode(route) * 31 + step
    }
    private var arrowsFor: ArrowsKey? = null
    private var arrows: List<app.vela.core.nav.TurnArrowGeometry.Arrow> = emptyList()
    private val arrowEdge = strokePaint("#1A1470", ARROW_EDGE_PX)
    private val arrowBody = strokePaint("#FFFFFF", ARROW_BODY_PX)
    private val headEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1A1470"); style = Paint.Style.FILL }
    private val headBody = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }

    private fun drawTurnArrows(canvas: Canvas, proj: CarProjector, st: NavSession.State) {
        val arrows = currentArrows(st)
        for (a in arrows) {
            if (a.points.size < 2) continue
            val path = pathOf(proj, a.points, a.points.indices)
            canvas.drawPath(path, arrowEdge)
            val end = project(proj, a.points.last()) ?: run { canvas.drawPath(path, arrowBody); continue }
            val back = project(proj, a.points.last().destinationPoint(app.vela.core.nav.TurnArrowGeometry.HEAD_CHORD_M, a.endBearingDeg + 180.0))
            val head = back?.let { arrowHead(end, it, ARROW_HEAD_PX * lineFactor) }
            val headOut = back?.let { arrowHead(end, it, ARROW_HEAD_PX * lineFactor, grow = ARROW_HEAD_GROW_PX * lineFactor) }
            headOut?.let { canvas.drawPath(it, headEdge) }
            canvas.drawPath(path, arrowBody)
            head?.let { canvas.drawPath(it, headBody) }
        }
    }

    /** A triangle with its base centered on [end], pointing away from [back], [w] wide with a
     *  74 degree tip; [grow] widens it all round for the edge drawn under it. */
    private fun arrowHead(end: PointF, back: PointF, w: Float, grow: Float = 0f): Path? {
        val dx = end.x - back.x; val dy = end.y - back.y
        val len = kotlin.math.hypot(dx, dy)
        if (len < 0.5f) return null
        val ux = dx / len; val uy = dy / len
        val half = w / 2f + grow
        val h = (w / 2f) / kotlin.math.tan(Math.toRadians(37.0)).toFloat() + grow * 1.6f
        val bx = end.x - ux * grow; val by = end.y - uy * grow
        return Path().apply {
            moveTo(bx + ux * h, by + uy * h)
            lineTo(bx - uy * half, by + ux * half)
            lineTo(bx + uy * half, by - ux * half)
            close()
        }
    }

    private fun drawResultPin(canvas: Canvas, proj: CarProjector, at: LatLng, n: Int) {
        val pt = project(proj, at) ?: return
        drawNumberedPin(canvas, pt.x, pt.y, PIN_R * scale(), n)
    }

    /** The destination: a red dot with a white ring, where the route ends. */
    private fun drawDestination(canvas: Canvas, proj: CarProjector, at: LatLng) {
        val pt = project(proj, at) ?: return
        val k = scale()
        pinRing.strokeWidth = DEST_RING * k
        canvas.drawCircle(pt.x, pt.y, DEST_R * k, pinFill)
        canvas.drawCircle(pt.x, pt.y, DEST_R * k, pinRing)
        canvas.drawCircle(pt.x, pt.y, DEST_DOT * k, pinDot)
    }

    /** The line through [poly]'s [range], cut where it passes behind the snapshot's camera: a
     *  stretch back there is left out, and the line ends and picks up again at the crossing, so a
     *  long segment with one end behind still draws its visible part. [first] and [last] can
     *  shorten an end segment without copying the line. */
    private fun pathOf(
        proj: CarProjector, poly: List<LatLng>, range: IntRange,
        first: LatLng = poly[range.first], last: LatLng = poly[range.last],
    ): Path {
        val p = Path()
        val clip = frontClip
        // Points off the snapshot are not projected: the pen lifts across them (CarViewBox).
        val keep = viewBox?.keep(poly, range, first, last)
        var penDown = false
        var prev: LatLng? = null
        var prevIn = false
        for (i in range) {
            if (keep != null && !keep[i - range.first]) { penDown = false; prev = null; continue }
            val cur = when (i) {
                range.first -> first
                range.last -> last
                else -> poly[i]
            }
            val curIn = clip?.inFront(cur.lat, cur.lng) != false
            val before = prev
            if (clip != null && before != null && prevIn != curIn) {
                val t = clip.crossing(before.lat, before.lng, cur.lat, cur.lng)
                proj.toScreen(before.lat + (cur.lat - before.lat) * t, before.lng + (cur.lng - before.lng) * t)?.let { x ->
                    if (prevIn && penDown) { p.lineTo(x.x, x.y); penDown = false } else if (curIn) { p.moveTo(x.x, x.y); penDown = true }
                }
            }
            if (curIn) {
                proj.toScreen(cur.lat, cur.lng)?.let { pt ->
                    if (penDown) p.lineTo(pt.x, pt.y) else { p.moveTo(pt.x, pt.y); penDown = true }
                }
            } else {
                penDown = false
            }
            prev = cur; prevIn = curIn
        }
        return p
    }

    private val attributionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 11f; setShadowLayer(2f, 0f, 0f, Color.BLACK)
    }

    /** The ODbL credit, ours and only ours: the library's own overlay ([QuietSnapshotter]) printed
     *  every source's attribution string, which on this basemap is a line of tile-provider names
     *  (user 2026-09-21, "the watermark is wrong and says way more than just OpenStreetMap"). The
     *  phone map shows the same single line. Drawn in the corner area ([CarLiveMath.cornerArea]): the
     *  host's stable area where it is visible now, so a host's own cards don't cover it. */
    private fun drawAttribution(canvas: Canvas) {
        val box = placeCredit()
        canvas.drawText(ATTRIBUTION, box[0], box[3] - attributionPaint.fontMetrics.descent, attributionPaint)
    }

    private fun drawPuck(canvas: Canvas, proj: CarProjector, camUsed: Double, tiltDeg: Double, here: LatLng?) {
        puckDrawn = false
        if (here == null) return
        val pt = project(proj, here) ?: return
        // The phone's puck bitmap (disc, shadow, chevron), turned by the heading against the
        // camera's bearing: straight up in heading-up nav, by the course in a north-up view.
        // PUCK_PX at the glance scale (CarScale.glance, 60 px at 160 dpi and on a 720 by 825 surface
        // at 120 dpi), times Settings > Navigation > Puck size (PuckStyle), as on the phone.
        val px = puckPx()
        val key = app.vela.ui.PuckStyle.key()
        // The car, UFO, ship and duck stand on the road as the phone's do: its 3D models, drawn
        // from the camera's tilt and the heading against the camera's bearing. Only the flat arrow
        // lies on the road, squashed by the tilt (below).
        val model = modelFor(key)
        if (model != null) {
            val rel = CarLiveMath.normalize(heading - camUsed).toFloat()
            model.draw(canvas, pt.x, pt.y, px.toFloat(), app.vela.ui.map.PuckMesh.step(rel), app.vela.ui.map.PuckMesh.step(tiltDeg.toFloat()))
            puckBox.set(pt.x - px / 2f, pt.y - px / 2f, pt.x + px / 2f, pt.y + px / 2f)
            puckDrawn = true
            return
        }
        val bmp = puckBitmap?.takeIf { puckBitmapPx == px && puckBitmapKey == key } ?: android.graphics.Bitmap.createScaledBitmap(
            app.vela.ui.map.navPuckBitmap(scale = 1f), px, px, true,
        ).also { puckBitmap = it; puckBitmapPx = px; puckBitmapKey = key }
        val turn = puckTurn(proj, camUsed, here, pt)
        // Lying on the tilted road, as the phone's arrow does (its follow overlay): squashed on the
        // screen's vertical by the cosine of the tilt, after the turn. The turn before the squash
        // is chosen so the arrow still points along [turn] once squashed.
        val squash = CarLiveMath.puckSquash(tiltDeg)
        val before = CarLiveMath.turnBeforeSquash(turn, squash)
        canvas.save()
        canvas.scale(1f, squash.toFloat(), pt.x, pt.y)
        canvas.rotate(before.toFloat(), pt.x, pt.y)
        canvas.drawBitmap(bmp, pt.x - px / 2f, pt.y - px / 2f, dayBitmapPaint)
        canvas.restore()
        val halfH = px * squash.toFloat() / 2f
        puckBox.set(pt.x - px / 2f, pt.y - halfH, pt.x + px / 2f, pt.y + halfH)
        puckDrawn = true
    }

    /** The arrow's square side in surface pixels: [PUCK_PX] at the glance scale times the puck size setting. */
    private fun puckPx(): Int = (PUCK_PX * glanceScale() * app.vela.ui.PuckStyle.scale()).roundToInt().coerceIn(16, 220)

    /** The 3D model for the icon [key] names ([app.vela.ui.PuckStyle.key]), the car's own, or null
     *  for the arrow. A duck's render that lands draws the map again. */
    private fun modelFor(key: String): app.vela.ui.map.PuckModel? {
        if (key != puckModelKey) {
            puckModelKey = key
            puckModel = app.vela.ui.map.PuckModels.create(app.vela.ui.PuckStyle.shape.value, app.vela.ui.PuckStyle.carColor.value)
            (puckModel as? app.vela.ui.map.SmoothDuck)?.onLanded = { requestRender() }
        }
        return puckModel
    }

    /** The arrow's turn on the screen, degrees clockwise from up, drawn at [pt]: a point a
     *  little ahead of it along its heading, projected, gives the direction as the map draws it.
     *  Tilted, a turn on the ground is a wider turn in the picture, so the heading against the
     *  camera's bearing (the flat answer, kept for when the point cannot be projected)
     *  under-turned the arrow whenever the camera was still easing onto a new heading. */
    private fun puckTurn(proj: CarProjector, camUsed: Double, here: LatLng, pt: PointF): Double {
        val aim = here.destinationPoint(PUCK_AIM_PX * metersPerPixel(here.lat), heading).let { proj.toScreen(it.lat, it.lng) }
        return if (aim != null && hypot(aim.x - pt.x, aim.y - pt.y) >= 2f) {
            Math.toDegrees(Math.atan2((aim.x - pt.x).toDouble(), (pt.y - aim.y).toDouble()))
        } else heading - camUsed
    }

    /** Where the live map's overlay draws the arrow at [here] for the camera [cam]: x, y and
     *  turn, or null off the camera's ground. The overlay draws again only when this moves. */
    internal fun livePuckPose(proj: CarProjector, cam: CarCam, here: LatLng?): FloatArray? {
        if (here == null || !clipFor(cam).inFront(here.lat, here.lng)) return null
        val pt = proj.toScreen(here.lat, here.lng) ?: return null
        return floatArrayOf(pt.x, pt.y, puckTurn(proj, cam.bearing, here, pt).toFloat(), cam.tilt.toFloat())
    }

    /** Whether the live overlay draws something besides the arrow that moves with the map: the
     *  turn label, or the preview's time bubbles or result pins. */
    internal fun liveOverlayFollowsCamera(): Boolean =
        turnLabel != null || !navigating() && (previewBubbles.isNotEmpty() && previewRoute != null || resultPins.isNotEmpty())

    /** Where this frame's arrow was drawn, for the road pill to keep clear of. */
    private val puckBox = RectF()
    private var puckDrawn = false

    /** Bottom-right current-speed badge (km/h or mph per the user's units), plus the posted limit
     *  to its left when it is known: the US "SPEED LIMIT" sign in miles, the round red-ring sign
     *  in kilometers, the same choice the phone makes. The number turns red past the limit. Drawn
     *  after the arrow, and kept clear of it: where the corner would touch the arrow (a short or
     *  narrow map with the arrow low and to the right), it moves up above the arrow. During a drive
     *  with "Show upcoming speed limit changes" on, the next change and its distance sit left of
     *  the sign ([drawUpcoming]). */
    private fun drawSpeed(canvas: Canvas) {
        val imperial = app.vela.ui.Units.imperial.value
        val v = if (imperial) speedMps * 2.236936 else speedMps * 3.6
        val num = v.roundToInt().coerceAtLeast(0)
        val unit = if (imperial) "mph" else "km/h"
        // Inside the corner area (CarLiveMath.cornerArea: the stable area where it is visible),
        // not the surface's corner: the template's map action strip (overview, zoom) sits over the
        // surface's bottom right, and the badge drew under it (user 2026-09-22, stock Pixel 9). Scaled like the puck so a small unit keeps room.
        val vis = safeArea()
        // Sized by the glance scale (CarScale.glance), text and the limit sign included: the
        // overlay scale, as the host sizes its own cards (issue #817), with a floor for a
        // low-density surface.
        val k = glanceScale()
        val rad = 46f * k
        badgeNum.textSize = 42f * k; badgeUnit.textSize = 18f * k
        limitNum.textSize = 36f * k; limitWord.textSize = 13f * k
        limitRing.strokeWidth = 7f * k; limitEdge.strokeWidth = 3f * k
        // The badge itself is off by default on the car (CarSpeed): the car has a speedometer.
        // Without it the limit sign takes the badge's corner.
        val badge = app.vela.ui.CarSpeed.on.value
        val limit = speedLimitKmh?.let { (if (imperial) it / 1.609344 else it).roundToInt() }?.takeIf { it > 0 }
        if (!badge && limit == null) return
        val rectSign = app.vela.core.nav.RegionRules.rectangleSpeedSign(app.vela.ui.Units.region, imperial)
        val hw = if (rectSign) 34f * k else 42f * k // the sign's half width and half height
        val hh = if (rectSign) 44f * k else 42f * k
        val cx = vis.right - rad - 27f * k
        val lx = if (badge) cx - rad - 14f * k - hw else vis.right - 27f * k - hw
        // The next limit change, left of the sign, widens the corner and reaches its bottom.
        val up = upcomingShown(limit, imperial)
        val half = maxOf(if (badge) rad else 0f, if (limit != null) hh else 0f, if (up != null) 44f * k else 0f)
        val left = if (limit != null) lx - hw - (if (up != null) UPCOMING_W * k else 0f) else cx - rad
        var cy = vis.bottom - rad - 33f * k
        val gap = 8f * k
        if (puckDrawn && left < puckBox.right + gap && vis.right > puckBox.left - gap &&
            cy + half > puckBox.top - gap && cy - half < puckBox.bottom + gap
        ) cy = maxOf(vis.top + half + 13f * k, puckBox.top - gap - half)
        // Off the credit too, which is drawn last in the bottom left of the same area.
        val right = if (badge) cx + rad else lx + hw
        cy = minOf(cy, CarLiveMath.clearOfCredit(left, cy - half, right, cy + half, placeCredit(), gap) - half)
        if (badge) {
            speedRect.set(cx - rad, cy - rad, cx + rad, cy + rad)
            canvas.drawRoundRect(speedRect, 20f * k, 20f * k, badgeBg)
            canvas.drawText(num.toString(), cx, cy + 6f * k, badgeNum)
            canvas.drawText(unit, cx, cy + 30f * k, badgeUnit)
        }
        if (limit == null) return
        limitNum.color = if (v > limit + (if (imperial) 3 else 5)) LIMIT_OVER else LIMIT_INK
        if (rectSign) {
            speedRect.set(lx - hw, cy - hh, lx + hw, cy + hh)
            canvas.drawRoundRect(speedRect, 9f * k, 9f * k, limitDisc)
            canvas.drawRoundRect(speedRect, 9f * k, 9f * k, limitEdge)
            canvas.drawText("SPEED", lx, cy - 24f * k, limitWord)
            canvas.drawText("LIMIT", lx, cy - 10f * k, limitWord)
            canvas.drawText(limit.toString(), lx, cy + 30f * k, limitNum)
        } else {
            canvas.drawCircle(lx, cy, hw, limitDisc)
            canvas.drawCircle(lx, cy, hw, limitRing)
            canvas.drawText(limit.toString(), lx, cy + 14f * k, limitNum)
        }
        if (up != null) drawUpcoming(canvas, lx - hw, cy, up, rectSign, k)
    }

    /** The next limit change to show beside the sign, `(limit in the shown unit, meters ahead)`:
     *  with "Show upcoming speed limit changes" on, during a drive, when it differs from [limit]. */
    private fun upcomingShown(limit: Int?, imperial: Boolean): Pair<Int, Double>? {
        if (limit == null || !app.vela.ui.SpeedDisplay.upcomingOn.value) return null
        val up = carUpcomingLimit() ?: return null
        val shown = (if (imperial) up.first / 1.609344 else up.first).roundToInt()
        return if (shown > 0 && shown != limit && up.second > 0.0) shown to up.second else null
    }

    /** The next limit change left of the sign's left edge [signLeft]: a smaller sign of the same
     *  shape, with the distance to it in a pill under it ([upcomingShown]). */
    private fun drawUpcoming(canvas: Canvas, signLeft: Float, cy: Float, up: Pair<Int, Double>, rectSign: Boolean, k: Float) {
        limitNum.color = LIMIT_INK
        limitNum.textSize = 25f * k
        val upCy = cy - 8f * k
        val upX: Float
        if (rectSign) {
            val uw = 25f * k; val uh = 24f * k
            upX = signLeft - 12f * k - uw
            speedRect.set(upX - uw, upCy - uh, upX + uw, upCy + uh)
            limitEdge.strokeWidth = 2.2f * k
            canvas.drawRoundRect(speedRect, 7f * k, 7f * k, limitDisc)
            canvas.drawRoundRect(speedRect, 7f * k, 7f * k, limitEdge)
        } else {
            val ur = 28f * k
            upX = signLeft - 12f * k - ur
            limitRing.strokeWidth = 5f * k
            canvas.drawCircle(upX, upCy, ur, limitDisc)
            canvas.drawCircle(upX, upCy, ur, limitRing)
        }
        canvas.drawText(up.first.toString(), upX, upCy + 9f * k, limitNum)
        val distText = app.vela.ui.formatDistance(up.second)
        badgeUnit.textSize = 15f * k
        val tw = badgeUnit.measureText(distText)
        val padX = 6f * k
        speedRect.set(upX - tw * 0.5f - padX, cy + 22f * k, upX + tw * 0.5f + padX, cy + 44f * k)
        canvas.drawRoundRect(speedRect, 8f * k, 8f * k, badgeBg)
        val ink = badgeUnit.color
        badgeUnit.color = Color.WHITE
        canvas.drawText(distText, upX, cy + 38f * k, badgeUnit)
        badgeUnit.color = ink
    }

    private val turnLabelFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(ROUTE_BLUE) }
    private val turnLabelEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.5f }
    private val turnLabelText = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; isFakeBoldText = true }

    /** The label of [step] as drawn at [scale] in [room] px. */
    private class TurnLabelArt(
        val step: app.vela.core.model.Maneuver, val scale: Float, val room: Float, val latin: Map<String, String>,
        val glyph: android.graphics.Bitmap, val text: String, val textW: Float,
    )

    /** The turn label while one is due, in view or not. */
    private var turnLabel: TurnLabelArt? = null

    /** The label at the coming turn ([app.vela.core.nav.TurnLabel]): its glyph and the road it enters. */
    private fun drawTurnLabel(canvas: Canvas, proj: CarProjector, state: NavSession.State) {
        if (!role.turnLabel) return
        val steps = state.route?.maneuvers.orEmpty()
        val i = app.vela.core.nav.TurnLabel.step(state, speedMps)
        if (i == null) { turnLabel = null; return }
        val vis = safeArea()
        val k = scale()
        val pad = 14f * k
        val latin = app.vela.ui.nav.DriveNames.dict(voice?.roadNameLatin.orEmpty(), state.route)
        val gap = 12f * k
        val art = turnLabelArt(steps, i, k, vis.width() / 2f - gap, latin)
        val at = project(proj, steps[i].location) ?: return
        val w = 2f * pad + art.glyph.width + art.textW
        val h = 42f * k
        // Above the road pill's row and the credit.
        val bottom = vis.bottom - (PILL_LEVEL + PILL_H + PILL_GAP) * k
        val area = floatArrayOf(vis.left.toFloat(), vis.top.toFloat(), vis.right.toFloat(), bottom)
        val puckAt = if (puckDrawn) floatArrayOf(puckBox.left, puckBox.top, puckBox.right, puckBox.bottom) else null
        val (left, top) = CarLiveMath.turnLabelAt(at.x, at.y, w, h, gap, area, puckAt) ?: return
        val box = RectF(left, top, left + w, top + h)
        canvas.drawRoundRect(box, h / 2f, h / 2f, turnLabelFill)
        canvas.drawRoundRect(box, h / 2f, h / 2f, turnLabelEdge)
        canvas.drawBitmap(art.glyph, left + pad, box.centerY() - art.glyph.height / 2f, dayBitmapPaint)
        val fm = turnLabelText.fontMetrics
        canvas.drawText(art.text, left + w - pad - art.textW + pad / 2f, box.centerY() - (fm.ascent + fm.descent) / 2f, turnLabelText)
    }

    /** The label of step [i], made once: the overlay draws it on every camera move. */
    private fun turnLabelArt(steps: List<app.vela.core.model.Maneuver>, i: Int, k: Float, room: Float, latin: Map<String, String>): TurnLabelArt {
        turnLabel?.let { if (it.step === steps[i] && it.scale == k && it.room == room && it.latin === latin) return it }
        val pad = 14f * k
        val icon = (30f * k).roundToInt().coerceAtLeast(1)
        turnLabelText.textSize = 24f * k
        val road = app.vela.core.nav.TurnLabel.road(steps, i)
            ?.let { app.vela.core.util.RoadNameShort.shorten(app.vela.ui.nav.DriveNames.text(it, latin)) }.orEmpty()
        val text = android.text.TextUtils.ellipsize(road, turnLabelText, room - 2.5f * pad - icon, android.text.TextUtils.TruncateAt.END).toString()
        val textW = if (text.isEmpty()) 0f else turnLabelText.measureText(text) + pad / 2f
        val glyph = app.vela.service.NavGlyphs.bitmap(steps[i].type, icon, Color.TRANSPARENT)
        return TurnLabelArt(steps[i], k, room, latin, glyph, text, textW).also { turnLabel = it }
    }

    private val roadPill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val roadPillEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f }
    private val roadText = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val roadPillRect = RectF()

    /** The road you are on, in a pill centered on the bottom of [safeArea], level with the speed
     *  badge and under the arrow, as Google's car map and the phone's pill name it ([CarRoadName]).
     *  The turn card names the next turn. Off with the phone's "Road name" set to off. A long name
     *  is cut to the room between the speed corner and its mirror on the left. A route number can
     *  extend into that mirror to stay whole. Where the pill would touch the arrow's square (a
     *  short screen, the arrow low and centered), it drops to clear it, down to [PILL_MIN] off the
     *  bottom; in a drive the arrow's row leaves it [PILL_LOW] ([puckRowY]). Where it still does
     *  not fit and would touch the drawn arrow, it moves to the side of the arrow with more room,
     *  cut to fit there, and is left out when neither side has room for a short name. */
    private fun drawRoadName(canvas: Canvas) {
        if (app.vela.ui.RoadLabel.mode.value == app.vela.ui.RoadLabel.OFF) return
        val ns = navSession.state.value
        val latin = app.vela.ui.nav.DriveNames.dict(voice?.roadNameLatin.orEmpty(), ns.route)
        val road = CarRoadName.forPill(ns) { app.vela.ui.nav.DriveNames.text(it, latin) } ?: return
        val vis = safeArea()
        val k = scale()
        roadText.textSize = 26f * k
        val padX = 18f * k
        // The speed corner: the badge (92) and the limit sign (up to 84) with their gaps, at scale
        // 1, drawn at the glance scale, and the upcoming limit change beside the sign while it shows.
        val imperial = app.vela.ui.Units.imperial.value
        val limit = speedLimitKmh?.let { (if (imperial) it / 1.609344 else it).roundToInt() }?.takeIf { it > 0 }
        val upcoming = app.vela.ui.SpeedDisplay.on.value && upcomingShown(limit, imperial) != null
        val reserve = if (role.speed) (227f + if (upcoming) UPCOMING_W else 0f) * glanceScale() else 27f * k
        val room = vis.width() - 2f * reserve - 2f * padX
        if (room < 60f * k) return
        val minX = vis.left + 27f * k
        val maxX = vis.right - reserve
        fun fit(nameRoom: Float, refRoom: Float) = road.fit(nameRoom, refRoom, roadText::measureText) {
            android.text.TextUtils.ellipsize(road.text, roadText, nameRoom, android.text.TextUtils.TruncateAt.END).toString()
        }
        var text = fit(room, maxX - minX - 2f * padX) ?: return
        var w = roadText.measureText(text) + 2f * padX
        val h = PILL_H * k
        var cx = minOf(vis.exactCenterX(), maxX - w / 2f)
        var bottom = vis.bottom - PILL_LEVEL * k
        roadPillRect.set(cx - w / 2f, bottom - h, cx + w / 2f, bottom)
        val gap = PILL_GAP * k
        val drawnClear = RectF(puckBox.left - gap, puckBox.top - gap, puckBox.right + gap, puckBox.bottom + gap)
        // The arrow's square: the flat arrow's box at any tilt, and a 3D model's own box. Tested
        // against it, the pill keeps one place while the tilt eases.
        val half = puckBox.width() / 2f
        val squareClear = RectF(drawnClear.left, puckBox.centerY() - half - gap, drawnClear.right, puckBox.centerY() + half + gap)
        if (puckDrawn && RectF.intersects(roadPillRect, squareClear)) {
            // Under the arrow, unless the credit would push it back up onto it.
            val under = CarLiveMath.pillUnderBottom(puckBox.centerY(), half, gap, h, bottom, vis.bottom - PILL_MIN * k)
            val underFits = !under.isNaN() &&
                CarLiveMath.clearOfCredit(roadPillRect.left, under - h, roadPillRect.right, under, placeCredit(), gap) >= under
            if (underFits) {
                bottom = under
                roadPillRect.set(cx - w / 2f, bottom - h, cx + w / 2f, bottom)
            } else if (RectF.intersects(roadPillRect, drawnClear)) {
                val leftRoom = puckBox.left - gap - minX
                val rightRoom = maxX - (puckBox.right + gap)
                val sideRoom = maxOf(leftRoom, rightRoom) - 2f * padX
                if (sideRoom < 60f * k) return
                text = fit(sideRoom, sideRoom) ?: return
                w = roadText.measureText(text) + 2f * padX
                cx = if (leftRoom >= rightRoom) puckBox.left - gap - w / 2f else puckBox.right + gap + w / 2f
                roadPillRect.set(cx - w / 2f, bottom - h, cx + w / 2f, bottom)
            }
        }
        // Up off the credit, which is drawn last in the bottom left; left out if that puts it on the arrow.
        val lifted = CarLiveMath.clearOfCredit(roadPillRect.left, roadPillRect.top, roadPillRect.right, roadPillRect.bottom, placeCredit(), gap)
        if (lifted < roadPillRect.bottom) {
            roadPillRect.set(roadPillRect.left, lifted - h, roadPillRect.right, lifted)
            if (puckDrawn && RectF.intersects(roadPillRect, drawnClear)) return
        }
        val night = isNight()
        roadPill.color = if (night) ROAD_PILL_NIGHT else Color.WHITE
        roadPillEdge.color = if (night) ROAD_EDGE_NIGHT else ROAD_EDGE_DAY
        roadText.color = if (night) Color.WHITE else ROAD_TEXT_DAY
        canvas.drawRoundRect(roadPillRect, h / 2f, h / 2f, roadPill)
        canvas.drawRoundRect(roadPillRect, h / 2f, h / 2f, roadPillEdge)
        val fm = roadText.fontMetrics
        canvas.drawText(text, cx, roadPillRect.centerY() - (fm.ascent + fm.descent) / 2f, roadText)
    }

    /** Center the camera on [route] and pick a zoom that fits its bounding box (preview screen). */
    /** The route from the puck onward (the whole route until the puck is on it). */
    private fun remainingRoute(route: Route): Route {
        val p = puck ?: return route
        val poly = route.polyline
        if (poly.size < 2) return route
        var best = 0; var bestD = Double.MAX_VALUE
        for (i in poly.indices) { val d = poly[i].distanceTo(p); if (d < bestD) { bestD = d; best = i } }
        return if (bestD > 200.0 || best >= poly.size - 1) route else route.copy(polyline = listOf(p) + poly.drop(best + 1))
    }

    // Corridor furniture the phone's nav map draws, from the same data (CarBridge): lights, stop
    // signs, speed cameras, plus the plate cameras along the route straight off the bundled set.
    // Lights and stop signs are the phone's own glyphs (issue #844: dots the size of a pinhead
    // were lost on a car screen); the rest stay dots.
    private val glyphFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.5f }
    private val glyphBlit = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val lightGlyph by lazy { app.vela.ui.map.trafficLightBitmap() }
    private val stopGlyph by lazy { app.vela.ui.map.stopSignBitmap() }
    private val glyphRect = android.graphics.RectF()
    private var flockRouteKey: Int = 0
    private var flockAlong: List<LatLng> = emptyList()

    /** A corridor dot at [at], skipped when it is off the snapshot. */
    private fun corridorDot(canvas: Canvas, proj: CarProjector, at: LatLng, color: Int) {
        val box = viewBox
        if (box != null && !box.contains(at)) return
        val pt = project(proj, at) ?: return
        val r = (DOT_R * scale()).coerceIn(3f, 12f)
        glyphFill.color = color
        canvas.drawCircle(pt.x, pt.y, r, glyphFill)
        canvas.drawCircle(pt.x, pt.y, r, glyphRing)
    }

    // With no route, the plate cameras in view: read from the bundled set for the view grown by
    // half its size on every side, and read again once the view no longer sits in the middle of
    // that box (CarViewBox.serves), as the phone's map reads them with no route.
    @Volatile private var platesInView: List<LatLng> = emptyList()
    private var platesBox: CarViewBox? = null
    private var platesJob: Job? = null

    /**
     * With no route, the plate cameras in view, with "Surveillance cameras" on and from
     * [CORRIDOR_MIN_ZOOM]: the list in hand, the same object until a new read lands. [view] is
     * the ground the frame shows, asked only when the list is wanted; null when a corner of the
     * frame has no ground under it. The snapshot path draws the list as dots, the live map puts it
     * in its corridor layer ([CarLiveLayers]).
     */
    internal fun platesInView(view: () -> CarViewBox?): List<LatLng> {
        if (!role.roadAhead || !app.vela.ui.Flock.on.value || zoom < CORRIDOR_MIN_ZOOM || !app.vela.data.FlockCameras.isLoaded) return emptyList()
        val v = view() ?: center?.let { c ->
            // No ground at a corner (a tilted view's horizon): a box around the center as wide as
            // the screen's longer side, either way.
            val m = maxOf(width, height) * metersPerPixel(c.lat)
            val dLat = m / 111_320.0
            val dLng = m / (111_320.0 * cos(Math.toRadians(c.lat)).coerceAtLeast(0.01))
            CarViewBox(c.lat - dLat, c.lng - dLng, c.lat + dLat, c.lng + dLng)
        } ?: return platesInView
        if (platesBox?.serves(v) != true && platesJob?.isActive != true) {
            val box = v.padded()
            platesJob = scope.launch {
                val found = withContext(Dispatchers.Default) {
                    runCatching { app.vela.data.FlockCameras.inBox(box.south, box.west, box.north, box.east).map { it.loc } }.getOrDefault(emptyList())
                }
                platesInView = found
                platesBox = box
                requestRender()
            }
        }
        return platesInView
    }

    private fun drawPlatesInView(canvas: Canvas, proj: CarProjector) {
        for (p in platesInView { viewBox }) corridorDot(canvas, proj, p, PLATE_DOT)
    }

    private fun drawCorridor(canvas: Canvas, proj: CarProjector) {
        if (zoom < CORRIDOR_MIN_ZOOM) return
        val box = viewBox
        val signPx = controlGlyphPx(scale(), zoom)
        fun glyph(at: LatLng, bmp: android.graphics.Bitmap, h: Float) {
            if (box != null && !box.contains(at)) return
            val pt = project(proj, at) ?: return
            val w = h * bmp.width / bmp.height
            glyphRect.set(pt.x - w / 2f, pt.y - h / 2f, pt.x + w / 2f, pt.y + h / 2f)
            canvas.drawBitmap(bmp, null, glyphRect, glyphBlit)
        }
        for (m in corridor()) when (m.kind) {
            KIND_LIGHT -> glyph(m.at, lightGlyph, signPx * LIGHT_TALL)
            KIND_STOP -> glyph(m.at, stopGlyph, signPx)
            else -> corridorDot(canvas, proj, m.at, m.dot)
        }
    }

    private var carCorridorActiveKey: String? = null
    private var carControlsDoneKey: String? = null
    private var carCamsDoneKey: String? = null
    private var carControlsTryMs: Long = 0L
    private var carCamsTryMs: Long = 0L
    private var carCorridorJob: Job? = null
    @Volatile private var carControls: List<app.vela.core.data.TrafficControl> = emptyList()
    @Volatile private var carSpeedCameras: List<LatLng> = emptyList()

    private fun routeCorridorKey(route: Route): String {
        val poly = route.polyline
        val f = poly.first(); val l = poly.last()
        return String.format(
            java.util.Locale.US, "%.4f,%.4f|%.4f,%.4f|%d",
            f.lat, f.lng, l.lat, l.lng, (route.distanceMeters / 500).toInt(),
        )
    }

    // [routeCorridorKey] of the route it was made for, once per route object: the frames ask it.
    private var keyRoute: Route? = null
    private var keyOfRoute = ""

    private fun corridorKeyOf(route: Route): String {
        if (route !== keyRoute) { keyOfRoute = routeCorridorKey(route); keyRoute = route }
        return keyOfRoute
    }

    /** The lights and stop signs of [route]: the phone controller's ([CarBridge]) when they are for
     *  this line, else those the car loaded itself ([ensureCarCorridor]). */
    private fun corridorControls(route: Route?): List<app.vela.core.data.TrafficControl> {
        val poly = route?.polyline ?: return emptyList()
        if (!role.roadAhead || poly.size < 2) return emptyList()
        return app.vela.car.CarBridge.matchRouteData(app.vela.car.CarBridge.controls.value, poly)
            ?: carControls.takeIf { carControlsDoneKey == corridorKeyOf(route) }
            ?: emptyList()
    }

    /** The fixed speed cameras of [route] the same way, with "Speed cameras" on and outside a
     *  recorded-trip replay. */
    private fun corridorCams(route: Route?): List<LatLng> {
        val poly = route?.polyline ?: return emptyList()
        if (!role.roadAhead || poly.size < 2 || !app.vela.ui.SpeedCams.on.value || !app.vela.car.CarBridge.liveCorridorAllowed) return emptyList()
        return app.vela.car.CarBridge.matchRouteData(app.vela.car.CarBridge.speedCameras.value, poly)
            ?: carSpeedCameras.takeIf { carCamsDoneKey == corridorKeyOf(route) }
            ?: emptyList()
    }

    private suspend fun clusterCarControls(
        route: Route,
        f: LatLng,
        raw: List<app.vela.core.data.TrafficControl>,
    ): List<app.vela.core.data.TrafficControl> = withContext(Dispatchers.Default) {
        val onRoute = app.vela.ui.map.controlsOnRoute(route, raw)
        val merged = onRoute.groupBy { it.kind }.flatMap { (kind, group) ->
            app.vela.core.data.MapDeclutter.cluster(group, app.vela.ui.map.MapViewModel.CONTROLS_CLUSTER_M) { it.loc }
                .map { c -> app.vela.core.data.TrafficControl(c.centroid, kind) }
        }
        if (merged.size <= app.vela.ui.map.MapViewModel.CONTROLS_ROUTE_CAP) merged else {
            val lngScale = kotlin.math.cos(Math.toRadians(f.lat))
            merged.sortedBy {
                val dLat = it.loc.lat - f.lat; val dLng = (it.loc.lng - f.lng) * lngScale
                dLat * dLat + dLng * dLng
            }.take(app.vela.ui.map.MapViewModel.CONTROLS_ROUTE_CAP)
        }
    }

    private fun clearCarCorridor() {
        carCorridorJob?.cancel()
        carCorridorJob = null
        carCorridorActiveKey = null
        carControlsDoneKey = null
        carCamsDoneKey = null
        carControlsTryMs = 0L
        carCamsTryMs = 0L
        carControls = emptyList()
        carSpeedCameras = emptyList()
        carRouteBarJob?.cancel()
        carRouteBarJob = null
        barGen++
        barPoly = null; barControls = null; barCams = null; barFlock = false
        carRouteBarMarks = emptyList()
        carRouteBarTotalM = null
        barModelRoute = null
        carRouteBarModel = null
    }

    /** Populate local fallback corridor controls and speed cameras when a drive runs on Android
     *  Auto without the phone UI's `NavController` having fetched them into [CarBridge]. */
    private fun ensureCarCorridor(route: Route) {
        val poly = route.polyline
        if (poly.size < 2) return
        val f = poly.first()
        val key = corridorKeyOf(route)
        if (key != carCorridorActiveKey) {
            carCorridorJob?.cancel()
            carCorridorJob = null
            carCorridorActiveKey = key
            carControlsDoneKey = null
            carCamsDoneKey = null
            carControlsTryMs = 0L
            carCamsTryMs = 0L
            carControls = emptyList()
            carSpeedCameras = emptyList()
        }
        val allowLive = app.vela.car.CarBridge.liveCorridorAllowed
        val camsOn = app.vela.ui.SpeedCams.on.value
        if (!camsOn || !allowLive) {
            val hadCams = carSpeedCameras.isNotEmpty() || carCamsDoneKey != null
            carSpeedCameras = emptyList()
            carCamsDoneKey = null
            carCamsTryMs = 0L
            if (hadCams) requestRender()
        }
        app.vela.car.CarBridge.matchRouteData(app.vela.car.CarBridge.controls.value, poly)?.let { bridged ->
            if (carControlsDoneKey != key || carControls !== bridged) {
                carControls = bridged
                carControlsDoneKey = key
            }
        }
        if (camsOn && allowLive) {
            app.vela.car.CarBridge.matchRouteData(app.vela.car.CarBridge.speedCameras.value, poly)?.let { bridged ->
                if (carCamsDoneKey != key || carSpeedCameras !== bridged) {
                    carSpeedCameras = bridged
                    carCamsDoneKey = key
                }
            }
        }
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val plan = CarFraming.planCorridorFetch(
            key = key,
            controlsDoneKey = carControlsDoneKey,
            camsDoneKey = carCamsDoneKey,
            controlsTryMs = carControlsTryMs,
            camsTryMs = carCamsTryMs,
            nowMs = nowMs,
            jobActive = carCorridorJob?.isActive == true,
            allowLive = allowLive,
            camsEnabled = camsOn,
        )
        if (!plan.fetchControls && !plan.fetchCams) return
        if (plan.fetchControls) carControlsTryMs = nowMs
        if (plan.fetchCams) carCamsTryMs = nowMs
        carCorridorJob?.cancel()
        carCorridorJob = scope.launch {
            // Give the phone's NavController a moment to populate CarBridge first if it is alive.
            kotlinx.coroutines.delay(400)
            if (carCorridorActiveKey != key) return@launch
            val manifestUrl = app.vela.core.config.VelaLinks.roadFeaturesManifest()
            val covered = runCatching { app.vela.data.RoadFeatures.ensureAlong(carContext, manifestUrl, poly) }.getOrDefault(false)
            val currentAllowLive = app.vela.car.CarBridge.liveCorridorAllowed
            val currentCamsOn = app.vela.ui.SpeedCams.on.value

            var controlsDone = false
            var loadedControls: List<app.vela.core.data.TrafficControl>? = null
            if (plan.fetchControls) {
                val bridgedControls = app.vela.car.CarBridge.matchRouteData(app.vela.car.CarBridge.controls.value, poly)
                if (bridgedControls != null) {
                    loadedControls = bridgedControls
                    controlsDone = true
                } else if (covered) {
                    val raw = withContext(Dispatchers.Default) { app.vela.data.RoadFeatures.controlsAlong(poly, 120.0) }
                    loadedControls = clusterCarControls(route, f, raw)
                    controlsDone = true
                } else if (!currentAllowLive) {
                    // Recorded-trip replay without baked road features must stay free of live Overpass requests.
                    loadedControls = emptyList()
                    controlsDone = true
                } else {
                    val hasRegion = runCatching { app.vela.data.RoadFeatures.hasRegion(carContext, manifestUrl, f.lat, f.lng) }.getOrDefault(false)
                    if (!hasRegion && http != null && !app.vela.car.CarBridge.phoneNav) {
                        val raw = runCatching {
                            withContext(Dispatchers.IO) {
                                app.vela.core.data.OverpassTrafficSignals.fetchControlsAlongCorridor(http, poly)
                            }
                        }.getOrNull()
                        if (raw != null) {
                            loadedControls = clusterCarControls(route, f, raw)
                            controlsDone = true
                        }
                    }
                }
            }

            var camsDone = false
            var loadedCams: List<LatLng>? = null
            if (plan.fetchCams && currentCamsOn && currentAllowLive) {
                val bridgedCams = app.vela.car.CarBridge.matchRouteData(app.vela.car.CarBridge.speedCameras.value, poly)
                if (bridgedCams != null) {
                    loadedCams = bridgedCams
                    camsDone = true
                } else if (covered) {
                    loadedCams = withContext(Dispatchers.Default) { app.vela.data.RoadFeatures.camerasAlong(poly, 150.0) }.map { it.loc }
                    camsDone = true
                } else {
                    val hasRegion = runCatching { app.vela.data.RoadFeatures.hasRegion(carContext, manifestUrl, f.lat, f.lng) }.getOrDefault(false)
                    if (!hasRegion && http != null && !app.vela.car.CarBridge.phoneNav) {
                        val cams = runCatching {
                            withContext(Dispatchers.IO) {
                                app.vela.core.data.OverpassSpeedCameras.fetchAlongCorridor(http, poly)
                            }
                        }.getOrNull()
                        if (cams != null) {
                            loadedCams = cams.map { it.loc }
                            camsDone = true
                        }
                    }
                }
            }

            withContext(Dispatchers.Main.immediate) {
                if (carCorridorActiveKey != key) return@withContext
                var changed = false
                if (controlsDone) {
                    carControls = loadedControls ?: emptyList()
                    carControlsDoneKey = key
                    changed = true
                }
                if (camsDone && app.vela.ui.SpeedCams.on.value && app.vela.car.CarBridge.liveCorridorAllowed) {
                    carSpeedCameras = loadedCams ?: emptyList()
                    carCamsDoneKey = key
                    changed = true
                }
                if (changed) requestRender()
            }
        }
    }

    // What the bar's marks were read from, compared by identity, and the read's generation.
    private var barPoly: List<LatLng>? = null
    private var barControls: List<app.vela.core.data.TrafficControl>? = null
    private var barCams: List<LatLng>? = null
    private var barFlock = false
    @Volatile private var barGen = 0
    private var carRouteBarJob: Job? = null
    @Volatile private var carRouteBarMarks: List<Pair<app.vela.core.nav.RouteBar.Mark, Double>> = emptyList()
    @Volatile private var carRouteBarTotalM: Double? = null
    // The bar's model, made again when the route, the marks or 5 m of progress change.
    private var barModelRoute: Route? = null
    private var barModelStep = -1
    private var barModelMarks: Any? = null
    private var barModelDrops: Any? = null
    private var carRouteBarModel: app.vela.core.nav.RouteBar.Model? = null
    private val routeBarTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val routeBarStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val routeBarLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val routeBarLimitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val routeBarRect = RectF()
    private val routeBarPath = Path()
    private val routeBarLensPath = Path()
    private val routeBarTriPath = Path()

    private fun carLimitDrops(route: Route): List<app.vela.core.nav.LimitDrops.Drop> {
        val (poly, drops) = app.vela.car.CarBridge.limitDrops.value
        return if (poly === route.polyline) drops else emptyList()
    }

    private fun ensureRouteBarMarks(route: Route) {
        val poly = route.polyline
        if (poly.size < 2) return
        val controls = corridorControls(route)
        val speedCams = corridorCams(route)
        val flockOn = app.vela.ui.Flock.on.value && app.vela.data.FlockCameras.isLoaded
        if (poly === barPoly && controls === barControls && speedCams === barCams && flockOn == barFlock) return
        if (CarFraming.shouldResetRouteBarMarks(barPoly, poly)) {
            carRouteBarMarks = emptyList()
            carRouteBarTotalM = null
        }
        barPoly = poly; barControls = controls; barCams = speedCams; barFlock = flockOn
        val gen = ++barGen
        carRouteBarJob?.cancel()
        carRouteBarJob = scope.launch(Dispatchers.Default) {
            val cum = app.vela.core.nav.RouteBar.cumulative(poly)
            val marks = buildList {
                for (c in controls) {
                    val m = app.vela.core.nav.RouteBar.alongMeters(poly, cum, c.loc) ?: continue
                    add(
                        when (c.kind) {
                            app.vela.core.data.TrafficControl.Kind.SIGNAL -> app.vela.core.nav.RouteBar.Mark.SIGNAL
                            app.vela.core.data.TrafficControl.Kind.STOP -> app.vela.core.nav.RouteBar.Mark.STOP
                            app.vela.core.data.TrafficControl.Kind.RAIL_CROSSING -> app.vela.core.nav.RouteBar.Mark.RAIL_CROSSING
                            app.vela.core.data.TrafficControl.Kind.SPEED_HUMP -> app.vela.core.nav.RouteBar.Mark.SPEED_HUMP
                        } to m,
                    )
                }
                for (loc in speedCams) {
                    val m = app.vela.core.nav.RouteBar.alongMeters(poly, cum, loc) ?: continue
                    add(app.vela.core.nav.RouteBar.Mark.CAMERA to m)
                }
                if (flockOn) {
                    val cams = runCatching { app.vela.data.FlockCameras.along(poly, 40.0) }.getOrDefault(emptyList())
                    for (c in cams) {
                        val m = app.vela.core.nav.RouteBar.alongMeters(poly, cum, c.loc) ?: continue
                        add(app.vela.core.nav.RouteBar.Mark.CAMERA to m)
                    }
                }
            }
            if (barGen == gen) {
                carRouteBarMarks = marks
                carRouteBarTotalM = cum.last()
                withContext(Dispatchers.Main.immediate) { requestRender() }
            }
        }
    }

    /** The road-ahead bar during a drive, with "Road ahead bar" and its car switch on, out of the
     *  overview: on the snapshots and over the live map alike. */
    private fun drawRouteBarIfOn(canvas: Canvas, state: NavSession.State) {
        if (!role.roadAhead || !state.navigating || overview || !app.vela.ui.RouteBarPref.carOn.value) return
        runCatching { drawRouteBar(canvas) }
    }

    /** The road-ahead bar along the left edge of the corner area: traffic congestion bands, traffic
     *  lights and stop signs on the track, and round icon badges for cameras, rail crossings, humps
     *  and sharp limit drops. */
    private fun drawRouteBar(canvas: Canvas) {
        val st = navSession.state.value
        val route = st.route ?: return
        if (route.polyline.size < 2) return
        ensureRouteBarMarks(route)
        val marks = carRouteBarMarks
        val drops = carLimitDrops(route)
        val totalM = carRouteBarTotalM
        val step = (st.nav.traveledM / 5.0).toInt()
        val held = carRouteBarModel
        val model = if (held != null && route === barModelRoute && step == barModelStep && marks === barModelMarks && drops === barModelDrops) held
        else app.vela.core.nav.RouteBar.build(route, st.nav.traveledM, marks, totalM = totalM, limitDrops = drops).also {
            barModelRoute = route; barModelStep = step; barModelMarks = marks; barModelDrops = drops; carRouteBarModel = it
        }
        // As on the phone: a bar the driver turned on stays up unless "Hide when nothing is ahead".
        if (!model.shown(app.vela.ui.RouteBarPref.hideEmpty.value)) return

        val vis = safeArea()
        // The overlay scale ([CarScale]) over its 160 dpi value: the sizes below are at 160 dpi.
        val k = scale() / CarScale.UNIT

        val trackColW = 28f * k
        val trackW = 9f * k
        val badgeD = 28f * k
        val badgeR = badgeD * 0.5f
        val miniH = 18f * k
        // Inside the corner area, beside the host's cards: no card covers it there, whatever
        // height the turn card grows to ([CarFraming.routeBarBounds]).
        val leftX = vis.left + 12f * k
        val (topY, botY) = CarFraming.routeBarBounds(vis.top.toFloat(), vis.bottom.toFloat(), k) ?: return
        val trackCx = leftX + trackColW * 0.5f
        val badgeCx = leftX + trackColW + 3f * k + badgeR

        val labelOffset = if (model.reachesDestination) 0f else 22f * k
        val trackTop = topY + labelOffset + badgeR
        val trackBot = botY - badgeR
        val trackH = (trackBot - trackTop).coerceAtLeast(1f)
        fun yAt(f: Double): Float = trackBot - (f.toFloat() * trackH)

        val night = isNight()
        if (!model.reachesDestination) {
            val distText = app.vela.ui.formatDistance(model.spanM)
            routeBarLabelPaint.textSize = 13f * k
            val tw = routeBarLabelPaint.measureText(distText)
            val padX = 6f * k
            val pillW = tw + 2f * padX
            val pillLeft = (trackCx - pillW * 0.5f).coerceAtLeast(vis.left + 4f * k)
            val pillCx = pillLeft + pillW * 0.5f
            val cy = topY + 12f * k
            routeBarTrackPaint.color = if (night) COLOR_RB_LABEL_BG_NIGHT else COLOR_RB_LABEL_BG_DAY
            routeBarRect.set(pillLeft, cy - 10f * k, pillLeft + pillW, cy + 6f * k)
            canvas.drawRoundRect(routeBarRect, 7f * k, 7f * k, routeBarTrackPaint)
            routeBarLabelPaint.color = if (night) COLOR_RB_INK_NIGHT else COLOR_RB_INK_DAY
            canvas.drawText(distText, pillCx, cy + 2f * k, routeBarLabelPaint)
        }

        val halfT = trackW * 0.5f
        routeBarRect.set(trackCx - halfT, trackTop, trackCx + halfT, trackBot)
        routeBarTrackPaint.color = if (night) COLOR_RB_TRACK_NIGHT else COLOR_RB_TRACK_DAY
        canvas.drawRoundRect(routeBarRect, halfT, halfT, routeBarTrackPaint)
        routeBarStrokePaint.color = if (night) COLOR_RB_TRACK_EDGE_NIGHT else COLOR_RB_TRACK_EDGE_DAY
        routeBarStrokePaint.strokeWidth = 1.2f * k
        canvas.drawRoundRect(routeBarRect, halfT, halfT, routeBarStrokePaint)

        for (b in model.bands) {
            val yTop = yAt(b.to)
            val yBot = maxOf(yAt(b.from), yTop + trackW)
            routeBarTrackPaint.color = when {
                b.level >= 3 -> COLOR_CONGESTION_SEVERE
                b.level == 2 -> COLOR_CONGESTION_HEAVY
                else -> COLOR_CONGESTION_MODERATE
            }
            routeBarRect.set(trackCx - halfT, yTop, trackCx + halfT, yBot)
            canvas.drawRoundRect(routeBarRect, halfT, halfT, routeBarTrackPaint)
        }

        val imperial = app.vela.ui.Units.imperial.value
        for (p in model.pins) {
            val py = yAt(p.at).coerceIn(trackTop, trackBot)
            when (p.kind) {
                app.vela.core.nav.RouteBar.Mark.SIGNAL -> {
                    val bmp = lightGlyph
                    val h = miniH
                    val w = h * bmp.width / bmp.height
                    glyphRect.set(trackCx - w * 0.5f, py - h * 0.5f, trackCx + w * 0.5f, py + h * 0.5f)
                    canvas.drawBitmap(bmp, null, glyphRect, glyphBlit)
                }
                app.vela.core.nav.RouteBar.Mark.STOP -> {
                    val bmp = stopGlyph
                    val h = miniH
                    glyphRect.set(trackCx - h * 0.5f, py - h * 0.5f, trackCx + h * 0.5f, py + h * 0.5f)
                    canvas.drawBitmap(bmp, null, glyphRect, glyphBlit)
                }
                app.vela.core.nav.RouteBar.Mark.LIMIT_DROP -> {
                    val limitNum = app.vela.ui.formatSpeedLimit(p.limitKmh ?: 0.0).first.toString()
                    routeBarTrackPaint.color = Color.WHITE
                    routeBarStrokePaint.color = if (imperial) Color.BLACK else COLOR_LIMIT_DROP
                    routeBarStrokePaint.strokeWidth = (if (imperial) 2.2f else 3.2f) * k
                    if (imperial) {
                        val cr = 4f * k
                        routeBarRect.set(badgeCx - badgeR, py - badgeR, badgeCx + badgeR, py + badgeR)
                        canvas.drawRoundRect(routeBarRect, cr, cr, routeBarTrackPaint)
                        canvas.drawRoundRect(routeBarRect, cr, cr, routeBarStrokePaint)
                    } else {
                        canvas.drawCircle(badgeCx, py, badgeR, routeBarTrackPaint)
                        canvas.drawCircle(badgeCx, py, badgeR, routeBarStrokePaint)
                    }
                    routeBarLimitTextPaint.textSize = 11f * k
                    val fm = routeBarLimitTextPaint.fontMetrics
                    canvas.drawText(limitNum, badgeCx, py - (fm.ascent + fm.descent) * 0.5f, routeBarLimitTextPaint)
                }
                else -> {
                    routeBarTrackPaint.color = when (p.kind) {
                        app.vela.core.nav.RouteBar.Mark.CAMERA -> COLOR_CAMERA
                        app.vela.core.nav.RouteBar.Mark.RAIL_CROSSING -> COLOR_CROSSING
                        else -> COLOR_HUMP
                    }
                    canvas.drawCircle(badgeCx, py, badgeR, routeBarTrackPaint)
                    routeBarStrokePaint.color = Color.WHITE
                    routeBarStrokePaint.strokeWidth = 1.5f * k
                    canvas.drawCircle(badgeCx, py, badgeR, routeBarStrokePaint)
                    drawRouteBarBadgeGlyph(canvas, p.kind, badgeCx, py, badgeR * 0.52f)
                }
            }
        }

        routeBarTrackPaint.color = if (night) COLOR_RB_PUCK_NIGHT else Color.WHITE
        canvas.drawCircle(trackCx, trackBot, badgeR, routeBarTrackPaint)
        routeBarStrokePaint.color = if (night) COLOR_RB_PUCK_EDGE_NIGHT else COLOR_RB_PUCK_EDGE_DAY
        routeBarStrokePaint.strokeWidth = 1.5f * k
        canvas.drawCircle(trackCx, trackBot, badgeR, routeBarStrokePaint)
        val ar = badgeR * 0.48f
        routeBarPath.reset()
        routeBarPath.moveTo(trackCx, trackBot - ar)
        routeBarPath.lineTo(trackCx + ar * 0.78f, trackBot + ar * 0.85f)
        routeBarPath.lineTo(trackCx, trackBot + ar * 0.42f)
        routeBarPath.lineTo(trackCx - ar * 0.78f, trackBot + ar * 0.85f)
        routeBarPath.close()
        routeBarTrackPaint.color = if (night) Color.WHITE else COLOR_RB_INK_DAY
        canvas.drawPath(routeBarPath, routeBarTrackPaint)
    }

    private fun drawRouteBarBadgeGlyph(canvas: Canvas, kind: app.vela.core.nav.RouteBar.Mark, cx: Float, cy: Float, r: Float) {
        routeBarTrackPaint.color = Color.WHITE
        when (kind) {
            app.vela.core.nav.RouteBar.Mark.CAMERA -> {
                val bw = r * 0.75f
                val bh = r * 0.52f
                routeBarRect.set(cx - bw, cy - bh, cx + bw * 0.35f, cy + bh)
                canvas.drawRoundRect(routeBarRect, r * 0.2f, r * 0.2f, routeBarTrackPaint)
                routeBarLensPath.reset()
                routeBarLensPath.moveTo(cx + bw * 0.35f, cy)
                routeBarLensPath.lineTo(cx + bw, cy - bh * 0.8f)
                routeBarLensPath.lineTo(cx + bw, cy + bh * 0.8f)
                routeBarLensPath.close()
                canvas.drawPath(routeBarLensPath, routeBarTrackPaint)
            }
            app.vela.core.nav.RouteBar.Mark.RAIL_CROSSING -> {
                routeBarStrokePaint.color = Color.WHITE
                routeBarStrokePaint.strokeWidth = r * 0.32f
                routeBarStrokePaint.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(cx - r * 0.75f, cy - r * 0.75f, cx + r * 0.75f, cy + r * 0.75f, routeBarStrokePaint)
                canvas.drawLine(cx + r * 0.75f, cy - r * 0.75f, cx - r * 0.75f, cy + r * 0.75f, routeBarStrokePaint)
                routeBarStrokePaint.strokeCap = Paint.Cap.BUTT
            }
            else -> {
                routeBarTriPath.reset()
                routeBarTriPath.moveTo(cx, cy - r * 0.85f)
                routeBarTriPath.lineTo(cx + r * 0.85f, cy + r * 0.75f)
                routeBarTriPath.lineTo(cx - r * 0.85f, cy + r * 0.75f)
                routeBarTriPath.close()
                canvas.drawPath(routeBarTriPath, routeBarTrackPaint)
            }
        }
    }

    private fun frameRoute(route: Route?) {
        framePoints(route?.polyline ?: return)
    }

    /** Center on [poly]'s bounding box at a zoom that fits it, north up. */
    private fun framePoints(poly: List<LatLng>) {
        if (poly.isEmpty()) return
        var minLat = 90.0; var maxLat = -90.0; var minLng = 180.0; var maxLng = -180.0
        for (p in poly) {
            minLat = Math.min(minLat, p.lat); maxLat = Math.max(maxLat, p.lat)
            minLng = Math.min(minLng, p.lng); maxLng = Math.max(maxLng, p.lng)
        }
        val c = LatLng((minLat + maxLat) / 2, (minLng + maxLng) / 2)
        center = c
        lastFramed = poly
        // The drive's overview reframes every frame and its zoom is the speed's when it ends.
        if (zoomBeforeFrame == null && !navigating()) zoomBeforeFrame = zoom
        val fit = fitArea()
        lastFit = fit.width() to fit.height()
        zoom = if (width > 0 && height > 0 && fit.width() > 0 && fit.height() > 0) {
            CarFraming.fitZoom(minLat, maxLat, minLng, maxLng, fit.width().toDouble(), fit.height().toDouble())
        } else {
            // No surface yet: the old span rule, until the host hands one over.
            val span = Math.max(maxLat - minLat, (maxLng - minLng) * cos(Math.toRadians(c.lat))).coerceAtLeast(0.0015)
            (ln(360.0 / (span * 1.7)) / ln(2.0)).coerceIn(3.0, 16.0)
        }
        zoomTarget = zoom // as in zoomBy: a framing made while a snapshot is out is not eased back
    }

    // What the last framing fitted, and into what size, so a change in the host's cards (the route
    // list arriving after its loading state) frames it again.
    private var lastFramed: List<LatLng>? = null
    private var zoomBeforeFrame: Double? = null
    private var lastFit: Pair<Int, Int>? = null

    /**
     * The part of the surface a framed route or set of results goes in: the host's visible area,
     * kept clear of the map buttons down the right side and the action strip along the top even
     * while they are hidden. The visible area takes them in and out as they show and hide, so a
     * route framed against it ran under the buttons, and a tap would move the map.
     */
    private fun fitArea(): Rect {
        val vis = framingArea()
        val d = runCatching { carContext.resources.displayMetrics.density }.getOrDefault(1f)
        val strip = (MAP_STRIP_DP * d).toInt()
        val right = minOf(vis.right, width - strip).takeIf { it - vis.left > vis.width() / 2 } ?: vis.right
        val top = maxOf(vis.top, strip).takeIf { vis.bottom - it > vis.height() / 2 } ?: vis.top
        return Rect(vis.left, top, right, vis.bottom)
    }

    /** A preview or results view framed against an area that has since changed size: frame again. */
    private fun reframeIfFitChanged() {
        if (following || navigating()) return
        if (previewRoute == null && resultPins.isEmpty()) return
        val pts = lastFramed ?: return
        val fit = fitArea()
        if (lastFit == fit.width() to fit.height()) return
        live?.glide()
        framePoints(pts)
    }

    /** Heading = the bearing of the route SEGMENT the puck is on, not the bearing to the nearest
     *  vertex. A nearest-vertex search flickers between adjacent points on the ~2 m GPS jitter you get
     *  while parked, swinging the whole heading-up view ("moving in all directions in the driveway").
     *  The segment bearing is stable: small jitter keeps you on the same segment, so the heading holds. */
    private fun routeHeading(here: LatLng): Double? {
        val st = navSession.state.value
        val route = st.route ?: return null
        val poly = route.polyline
        if (poly.size < 2) return null
        // On the route, the direction at the engine's own progress along it (NavState.traveledM),
        // the way OsmAnd and Organic Maps point the arrow: anchored to the route, not to the fix,
        // so a wide fix at a corner cannot flip it between the two streets. Off the route, or
        // before the first progress, the segment nearest the fix.
        if (!st.nav.offRoute && st.nav.traveledM > 0.0) {
            val cum = cumulative(route)
            return RouteProjection.bearingAt(poly, cum, st.nav.traveledM.coerceAtMost(cum.last()))
        }
        var bestSeg = 0; var best = Double.MAX_VALUE
        for (i in 0 until poly.lastIndex) {
            val d = distToSegment(here, poly[i], poly[i + 1])
            if (d < best) { best = d; bestSeg = i }
        }
        return poly[bestSeg].bearingTo(poly[bestSeg + 1])
    }

    /** Approx point→segment distance in a local equirectangular frame (lng scaled by cos lat). Good
     *  enough to pick the nearest segment; not used for display meters. */
    private fun distToSegment(p: LatLng, a: LatLng, b: LatLng): Double {
        val cosLat = cos(Math.toRadians(p.lat))
        val ax = a.lng * cosLat; val ay = a.lat
        val bx = b.lng * cosLat; val by = b.lat
        val px = p.lng * cosLat; val py = p.lat
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 < 1e-12) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** MAP MATCHING: project [here] onto the nearest ROUTE segment and return the on-road point — but
     *  only when it's within [SNAP_MAX_M] of the route (you're on it). This is how Google/Waze keep the
     *  puck glued to the road and glide it smoothly; it also fully absorbs residual GPS jitter and any
     *  stray coarse fix. Off-route / far (before a reroute lands) → null, so the raw fix is used and a
     *  genuine deviation still reads as off the line. */
    private fun snapToRoute(here: LatLng): LatLng? {
        val poly = navSession.state.value.route?.takeIf { it.polyline.size >= 2 }?.let { lineFor(it).poly } ?: return null
        if (poly.size < 2) return null
        val cosLat = cos(Math.toRadians(here.lat))
        val px = here.lng * cosLat; val py = here.lat
        var best = Double.MAX_VALUE; var bx = 0.0; var by = 0.0
        for (i in 0 until poly.lastIndex) {
            val a = poly[i]; val b = poly[i + 1]
            val ax = a.lng * cosLat; val ay = a.lat
            val dx = b.lng * cosLat - ax; val dy = b.lat - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 < 1e-12) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
            val projx = ax + t * dx; val projy = ay + t * dy
            val d = hypot(px - projx, py - projy)
            if (d < best) { best = d; bx = projx; by = projy }
        }
        if (best * 111_320.0 > SNAP_MAX_M) return null // too far from the route → keep the raw fix
        return LatLng(by, bx / cosLat) // unproject the equirectangular point back to lat/lng
    }

}

/** Ground to surface pixels for the frame being drawn: the snapshot's projection, or the live map's. */
internal fun interface CarProjector {
    fun toScreen(lat: Double, lng: Double): PointF?
}

/** A [MapSnapshotter] that does not stamp the library's logo and attribution overlay onto the
 *  bitmap: `addOverlay` is the protected hook that draws both, and `withLogo(false)` only ever
 *  removed the logo. The car renderer draws its own single-line credit instead. */
private class QuietSnapshotter(context: android.content.Context, options: Options) : MapSnapshotter(context, options) {
    override fun addOverlay(mapSnapshot: MapSnapshot) {}
}
