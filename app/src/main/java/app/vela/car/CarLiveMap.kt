package app.vela.car

import android.app.Presentation
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.car.app.CarContext
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.nav.TurnArrowGeometry
import app.vela.ui.map.place
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.android.geometry.LatLng as MLLatLng

/**
 * The live car map: a MapLibre [MapView] in a [Presentation] on a [VirtualDisplay] whose surface
 * is the host's map surface, so the map renders at the display's rate. [CarMapRenderer] keeps the
 * state, the camera and the overlay code; this class owns the display, steps the renderer once
 * per display frame while anything moves, and draws the route, the turn arrows, the pins and the
 * corridor furniture as style layers. The puck, the badges, the road pill and the credit are an
 * overlay view drawn with the renderer's canvas code.
 *
 * Lifecycle: the first surface is probed for a dead process's connection, then gets the display.
 * A new surface object (each screen change) moves the display onto it; a new size resizes the
 * display and builds a new presentation, which Android dismisses when its display's metrics
 * change. A destroyed surface pauses the map and detaches the display; [release] ends it all.
 * The renderer falls back to snapshots on an exception, on no frame within [FIRST_FRAME_MS] of
 * the style loading, on a render error ([CarMapRenderer.liveFailed]), or on a map that stops
 * drawing while it should be moving ([CarStallWatch]).
 */
internal class CarLiveMap(private val carContext: CarContext, private val r: CarMapRenderer) {

    companion object {
        /** A map that has loaded its style and drawn no frame by then is not drawing. */
        const val FIRST_FRAME_MS = 6_000L
        /** How long a style may take to load before the missing frame counts anyway. */
        const val STYLE_WAIT_MS = 20_000L
        /** Frames with nothing moving before the frame loop stops. */
        const val IDLE_FRAMES = 3
        /** The stall watch's second, and how late its tick may come and still count. */
        private const val STALL_TICK_MS = 1_000L
        private const val STALL_LATE_MS = 1_500L
        /** The map's frame cap while the phone is hot (the phone's [app.vela.ui.map.HeatCap]). */
        const val HOT_FPS = 30
        private const val TAG = "VelaCar"
        private const val DISPLAY_NAME = "vela-car-map"
        private const val PROBE_RETRY_MS = 500L
        /** Presentations Android may dismiss in a session before the live map gives up. */
        private const val DISMISSALS_MAX = 3
        // The arrow moving less than this on the screen does not draw the overlay again.
        private const val POSE_PX = 0.3f
        private const val POSE_DEG = 0.3
    }

    private val main = Handler(Looper.getMainLooper())
    private val choreographer = Choreographer.getInstance()

    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapView: MapView? = null
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var styleHost: app.vela.ui.map.StyleLayers? = null
    private var layers: CarLiveLayers? = null
    private var overlay: OverlayView? = null
    private var memory: AutoCloseable? = null

    private var w = 0
    private var h = 0
    private var dpi = 0
    // The surface the display draws into; null while the host has none for it.
    private var target: Surface? = null
    // MapView started and resumed.
    private var running = false
    private var released = false
    private var dismissals = 0

    // A first surface that would not lock: the time of the first failure, and whether the session
    // was asked for a new surface ([CarMapRenderer.onSurfaceStuck]).
    private var pending: Surface? = null
    private var probeFailedAt = 0L
    private var stuckAsked = false

    private var createdAt = 0L
    private var framesSeen = 0
    private var styleLoaded = false
    // The style being planned off the main thread ([loadStyle]).
    private var styleJob: kotlinx.coroutines.Job? = null

    // The frame loop.
    private var looping = false
    private var lastStepNs = 0L
    private var idleFrames = 0
    private var cap = 60
    private var capSet = -1
    private var shown: CarCam? = null
    private var glideFrom: CarCam? = null
    private var glideAt = 0L
    private var scene: CarMapRenderer.LiveScene? = null
    private var overlayDirty = true
    // The stall watch: totals of the loop's steps and camera moves, their values and the map's frames
    // at the last tick, and whether the loop went idle or the map was covered since.
    private val stall = CarStallWatch()
    private var steps = 0
    private var camMoves = 0
    private var idled = false
    private var stallTicking = false
    private var stallAt = 0L
    private var stallMarks = IntArray(3)
    // The arrow's pose on the screen when the overlay last drew.
    private var drawnPose: FloatArray? = null

    // The fps log (`setprop log.tag.VelaCar DEBUG`), read once a second.
    private var fpsLog = false
    private var fpsCheckedAt = 0L
    private var fpsSince = 0L
    private var fpsFrames = 0
    private var fpsLastFrame = 0L
    private var fpsWorst = 0L
    private var libFps = Double.NaN
    private var loopSince = 0L
    private var loopSteps = 0
    private var loopMoves = 0
    // Until the palette is on, the overlay covers the map: a JSON style can draw a frame of
    // stock Liberty before its load callback runs.
    private var covered = true

    /** The host's surface [s], [width] by [height] at [density] dpi. */
    fun attach(s: Surface, width: Int, height: Int, density: Int) {
        if (released) return
        val resized = width != w || height != h || density != dpi
        w = width; h = height; dpi = density
        val vd = display
        if (vd == null || target == null) {
            // No display on a surface: a dead Vela process can hold this buffer queue's one
            // connection, and a display on it would draw nothing, with no error to see.
            if (!probe(s)) { stuckWait(s); return }
            pending = null; probeFailedAt = 0L; stuckAsked = false
        }
        if (vd == null) {
            create(s)
            return
        }
        readCap(vd)
        if (resized) {
            vd.resize(w, h, dpi)
            vd.surface = s
            target = s
            rebuildPresentation("resized to ${w}x$h")
            return
        }
        // A screen change: a new object for the same buffer queue. The display moves onto it.
        vd.surface = s
        target = s
        if (presentation == null) rebuildPresentation("no presentation") else resume()
        overlayDirty = true
        map?.triggerRepaint()
        wake()
    }

    /** The host destroyed the surface: the map pauses and the display lets go of it. */
    fun detach() {
        pending = null
        main.removeCallbacks(retryProbe)
        pause()
        runCatching { display?.surface = null }
        target = null
    }

    /** Ends the live map: the map, the presentation and the display. */
    fun release() {
        if (released) return
        released = true
        main.removeCallbacks(watchdog)
        main.removeCallbacks(stallTick)
        stallTicking = false
        main.removeCallbacks(retryProbe)
        choreographer.removeFrameCallback(frame)
        looping = false
        runCatching { memory?.close() }
        memory = null
        tearDownPresentation()
        runCatching { display?.release() }
        display = null
        target = null
    }

    /** The map's source or look changed (the network came or went, the view moved into another
     *  downloaded file, another map look, the look's patched style written): the style is planned
     *  and loaded again ([CarMapRenderer.planLiveStyle]). False with no map to load it into yet; a
     *  map made later plans its style anyway. */
    fun reloadStyle(): Boolean {
        val m = map ?: return false
        if (released) return false
        loadStyle(m)
        return true
    }

    /** A style is being planned and has not been set yet. */
    fun planning(): Boolean = styleJob?.isActive == true

    private val roadQuery = app.vela.ui.map.RoadSnapQuery()

    /** The road lines this map has drawn near the fix, for the road heading with no route
     *  ([CarMapRenderer], #1131), or null while the map cannot say: no surface, paused, the style
     *  loading or still under the cover. Asked once a fix, never from the frame loop, and the query
     *  reuses one answer for several seconds of road ([app.vela.ui.map.RoadSnapQuery]). */
    fun roadsNear(lat: Double, lng: Double, speedMps: Double, nowMs: Long): List<app.vela.core.location.RoadSnap.Road>? {
        if (released || !running || target == null || covered || !styleLoaded) return null
        val m = map ?: return null
        val st = style ?: return null
        if (!st.isFullyLoaded) return null
        return runCatching { roadQuery.roadsNear(m, st, lat, lng, speedMps, nowMs) }.getOrNull()
    }

    /** Forgets the last answer: the follow ended or a route took over. */
    fun forgetRoads() = roadQuery.clear()

    /** Road queries run on this map, and the last one's wait on the render thread in ms, for the
     *  dotLog line. */
    val roadQueries: Int get() = roadQuery.queries
    val roadQueryMs: Double get() = roadQuery.lastQueryMs

    /** Something changed: step the map on the next display frame, and again while anything moves. */
    fun wake() {
        overlayDirty = true
        if (released || !running || looping) return
        looping = true
        idleFrames = 0
        choreographer.postFrameCallback(frame)
        if (!stallTicking) armStall()
    }

    /** The camera glides from where it is to where the next frames put it ([CarLiveMath.GLIDE_MS]). */
    fun glide() {
        val from = shown ?: return
        glideFrom = from
        glideAt = SystemClock.elapsedRealtime()
    }

    /** A finger moves the map at once. */
    fun endGlide() { glideFrom = null }

    // ---- The display and the presentation ----

    /** Whether [s] takes a lock, on a copy of the object so the copy's release frees the
     *  connection again: a lock on [s] itself would hold it, and the display could not connect. */
    private fun probe(s: Surface): Boolean {
        if (!s.isValid) return false
        val copy = runCatching {
            val p = Parcel.obtain()
            try {
                s.writeToParcel(p, 0)
                p.setDataPosition(0)
                Surface.CREATOR.createFromParcel(p)
            } finally {
                p.recycle()
            }
        }.getOrNull() ?: return true // nothing to probe with: let the display try
        return try {
            val c = copy.lockCanvas(null)
            c.drawColor(r.coverColor())
            copy.unlockCanvasAndPost(c)
            true
        } catch (t: Throwable) {
            if (probeFailedAt == 0L) Log.w(TAG, "car surface would not lock: ${t.javaClass.simpleName}")
            false
        } finally {
            runCatching { copy.release() }
        }
    }

    private val retryProbe = Runnable {
        val s = pending
        if (s != null && !released && s.isValid) {
            runCatching { attach(s, w, h, dpi) }.onFailure { fail("attach: ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    /** The surface would not lock: try again, and after [CarMapRenderer.STUCK_SURFACE_MS] ask
     *  the session for a new one, once until a lock works. */
    private fun stuckWait(s: Surface) {
        val now = SystemClock.elapsedRealtime()
        if (probeFailedAt == 0L) probeFailedAt = now
        pending = s
        if (!stuckAsked && now - probeFailedAt >= CarMapRenderer.STUCK_SURFACE_MS) {
            stuckAsked = true
            Log.w(TAG, "car surface stuck; rebuilding it")
            runCatching { r.onSurfaceStuck?.invoke() }
        }
        main.removeCallbacks(retryProbe)
        main.postDelayed(retryProbe, PROBE_RETRY_MS)
    }

    /** The frame cap for [vd]: its rate, held to the dial `carFrameCap` (read at each new surface). */
    private fun readCap(vd: VirtualDisplay) {
        cap = CarLiveMath.capFor(vd.display.refreshRate, app.vela.ui.AppTune.value("carFrameCap", 0.0))
    }

    private fun create(s: Surface) {
        val dm = carContext.getSystemService(DisplayManager::class.java) ?: error("no display manager")
        val vd = dm.createVirtualDisplay(DISPLAY_NAME, w, h, dpi, s, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
            ?: error("no virtual display")
        display = vd
        target = s
        // The display reports 60 Hz whatever the host sends the car; the dial holds the map to a
        // host's real rate (CarLiveMath.capFor).
        val hz = vd.display.refreshRate
        readCap(vd)
        memory = app.vela.ui.MemoryPressure.register { level ->
            if (app.vela.ui.MemoryPressure.isSevere(level)) runCatching { mapView?.onLowMemory() }
        }
        Log.i(TAG, "live car map on a ${w}x$h display at $dpi dpi and ${hz.toInt()} Hz, $cap fps cap")
        buildPresentation(vd)
    }

    private fun buildPresentation(vd: VirtualDisplay) {
        createdAt = SystemClock.elapsedRealtime()
        framesSeen = 0
        styleLoaded = false
        covered = true
        // The cover is light or dark as the map will be (CarMapRenderer.isNight).
        val cover = r.coverColor()
        val p = Presentation(carContext, vd.display)
        p.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(cover))
        val root = FrameLayout(p.context)
        val prefs = carContext.getSharedPreferences("vela_settings", android.content.Context.MODE_PRIVATE)
        // Pixel ratio 1, as the snapshots drew: the camera math and every size here are in surface pixels.
        val opts = MapLibreMapOptions.createFromAttributes(p.context)
            .pixelRatio(1f)
            .textureMode(!app.vela.ui.map.MapGl.tooOld(p.context) && prefs.getBoolean("texture_render", app.vela.ui.map.fragileGpuDefault()))
            .compassEnabled(false).logoEnabled(false).attributionEnabled(false)
            .rotateGesturesEnabled(false).scrollGesturesEnabled(false).tiltGesturesEnabled(false)
            .zoomGesturesEnabled(false).doubleTapGesturesEnabled(false).quickZoomGesturesEnabled(false)
            .foregroundLoadColor(cover)
        r.liveCamera()?.let { opts.camera(it.toPosition()) }
        val mv = MapView(p.context, opts)
        mv.isFocusable = false
        root.addView(mv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val ov = OverlayView(p.context)
        root.addView(ov, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        p.setContentView(root)
        p.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // Android dismisses a presentation whose display changes under it: build it again.
        p.setOnDismissListener {
            if (!released && presentation === p) main.post {
                if (!released && presentation === p) {
                    if (++dismissals > DISMISSALS_MAX) fail("presentation dismissed $dismissals times")
                    else runCatching { rebuildPresentation("dismissed") }.onFailure { fail("rebuild: ${it.javaClass.simpleName}: ${it.message}") }
                }
            }
        }
        presentation = p
        mapView = mv
        overlay = ov
        p.show()
        mv.onCreate(null)
        mv.onStart()
        mv.onResume()
        running = true
        mv.addOnDidFinishRenderingFrameListener { _, _, _ -> onRendered() }
        mv.addOnRenderErrorListener { fail("render error") }
        mv.addOnShaderCompileFailedListener { _, _, _ -> fail("shader compile failed") }
        mv.addOnDidFailLoadingMapListener { msg -> Log.w(TAG, "live car map style failed: ${CarMapRenderer.scrubReason(msg)}") }
        mv.getMapAsync { m -> onMap(m) }
        armWatchdog(FIRST_FRAME_MS)
    }

    private fun rebuildPresentation(why: String) {
        val vd = display ?: return
        Log.i(TAG, "live car map: new presentation ($why)")
        tearDownPresentation()
        if (target != null) buildPresentation(vd)
    }

    private fun tearDownPresentation() {
        choreographer.removeFrameCallback(frame)
        looping = false
        styleJob?.cancel()
        styleJob = null
        val mv = mapView
        val p = presentation
        presentation = null
        mapView = null
        overlay = null
        map = null
        style = null
        styleHost = null
        layers = null
        shown = null
        glideFrom = null
        runCatching { if (running) { mv?.onPause(); mv?.onStop() } }
        running = false
        runCatching { mv?.onDestroy() }
        runCatching { p?.dismiss() }
        r.forgetStyle()
    }

    private fun pause() {
        if (!running) return
        running = false
        choreographer.removeFrameCallback(frame)
        looping = false
        runCatching { mapView?.onPause(); mapView?.onStop() }
    }

    private fun resume() {
        val mv = mapView ?: return
        if (running) return
        runCatching { mv.onStart(); mv.onResume() }
        running = true
        if (framesSeen == 0) { createdAt = SystemClock.elapsedRealtime(); armWatchdog(FIRST_FRAME_MS) }
    }

    // ---- Failure ----

    private val watchdog = Runnable {
        if (released || framesSeen > 0 || !running) return@Runnable
        val waited = SystemClock.elapsedRealtime() - createdAt
        if (!styleLoaded && waited < STYLE_WAIT_MS) armWatchdog(1_000L) else fail("no frame in $waited ms")
    }

    private fun armWatchdog(ms: Long) {
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, ms)
    }

    private fun fail(reason: String) {
        main.post { if (!released) r.liveFailed(reason) }
    }

    /** Once a second while the frame loop runs, on the main thread's clock: the display's own is
     *  the one that may have stopped. */
    private val stallTick = Runnable {
        stallTicking = false
        val limit = CarStallWatch.limit(app.vela.ui.AppTune.value("carStallS", CarStallWatch.STALL_S))
        if (released || !running || !looping || limit == null) { stall.reset(); return@Runnable }
        val now = SystemClock.elapsedRealtime()
        // A late tick is the main thread or the whole phone asleep, and a covered map draws nothing.
        if (now - stallAt > STALL_LATE_MS || covered || framesSeen == 0 || target == null) stall.reset()
        else {
            val s = steps - stallMarks[0]; val m = camMoves - stallMarks[1]; val f = framesSeen - stallMarks[2]
            if (stall.second(looped = !idled, steps = s, moves = m, frames = f) >= limit) {
                r.liveStalled("stalled $limit s: $s steps, $m camera moves, $f frames in the last")
                return@Runnable
            }
        }
        armStall()
    }

    private fun armStall() {
        stallTicking = true
        stallAt = SystemClock.elapsedRealtime()
        stallMarks[0] = steps; stallMarks[1] = camMoves; stallMarks[2] = framesSeen
        idled = false
        main.postDelayed(stallTick, STALL_TICK_MS)
    }

    // ---- The map and its style ----

    private fun onMap(m: MapLibreMap) {
        if (released || mapView == null) return
        map = m
        m.uiSettings.setAllGesturesEnabled(false)
        m.uiSettings.isCompassEnabled = false
        m.uiSettings.isLogoEnabled = false
        m.uiSettings.isAttributionEnabled = false
        applyCap()
        m.setOnFpsChangedListener { fps -> libFps = fps }
        loadStyle(m)
    }

    /**
     * The same style as the snapshots, planned off the main thread by the renderer
     * ([CarMapRenderer.planLiveStyle]): streamed, as the phone's patched style file with the car
     * layers written in ([CarStyle.inject]) or the look's plain URL until that file exists; or with
     * no internet, drawn from the downloaded files or from MapLibre's cache of streamed tiles
     * (SPEC 7.5). The style on screen
     * stays until the plan lands, then the cover hides the new one until its palette is on.
     */
    private fun loadStyle(m: MapLibreMap) {
        styleJob?.cancel()
        styleJob = r.planLiveStyle { plan ->
            if (released || map !== m) return@planLiveStyle
            r.adoptPlan(plan, snapshots = false)
            styleLoaded = false
            layers = null
            style = null
            styleHost = null
            r.forgetStyle()
            covered = true
            overlay?.invalidate()
            val b = if (plan.json != null) Style.Builder().fromJson(plan.json) else Style.Builder().fromUri(plan.uri)
            m.setStyle(b) { st -> onStyle(st) }
        }
    }

    private fun onStyle(st: Style) {
        if (released || map == null) return
        style = st
        styleLoaded = true
        val host = app.vela.ui.map.StyleHost(st)
        styleHost = host
        r.applyTheme(host)
        covered = false
        overlayDirty = true
        layers = runCatching { CarLiveLayers(st, r).also { it.install() } }
            .onFailure { Log.w(TAG, "live car map layers failed: $it") }.getOrNull()
        layers?.view = {
            runCatching { map?.projection?.visibleRegion?.latLngBounds }.getOrNull()
                ?.let { b -> doubleArrayOf(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast) }
        }
        layers?.ground = { groundBox() }
        r.applyOverlays(host, r.nav())
        wake()
    }

    /** The ground at the map's corners with a margin, as the snapshot path reads it
     *  ([CarViewBox.around]); null when a corner has no ground under it. */
    private fun groundBox(): CarViewBox? {
        val proj = map?.projection ?: return null
        val fw = w.toFloat(); val fh = h.toFloat()
        return runCatching {
            CarViewBox.around(
                listOf(android.graphics.PointF(0f, 0f), android.graphics.PointF(fw, 0f), android.graphics.PointF(0f, fh), android.graphics.PointF(fw, fh))
                    .map { pt -> proj.fromScreenLocation(pt).let { LatLng(it.latitude, it.longitude) } },
            )
        }.getOrNull()
    }

    private fun applyCap() {
        val want = if (app.vela.ui.map.HeatCap.hot.value) minOf(cap, HOT_FPS) else cap
        if (want == capSet) return
        if (runCatching { mapView?.setMaximumFps(want) }.isSuccess) capSet = want
    }

    // ---- The frame loop ----

    private val frame = Choreographer.FrameCallback { t -> onFrame(t) }

    private fun onFrame(frameNs: Long) {
        looping = false
        if (released || !running) return
        if (!CarLiveMath.frameDue(frameNs, lastStepNs, capSet.takeIf { it > 0 } ?: cap)) {
            looping = true
            choreographer.postFrameCallback(frame)
            return
        }
        val dt = if (lastStepNs == 0L) 1.0 / cap else ((frameNs - lastStepNs) / 1e9).coerceIn(0.0, 0.5)
        lastStepNs = frameNs
        val now = SystemClock.elapsedRealtime()
        var busy = runCatching { step(dt, now) }.onFailure { Log.w(TAG, "live car map frame failed: $it") }.getOrDefault(false)
        if (glideFrom != null) busy = true
        if (busy) idleFrames = 0 else idleFrames++
        if (idleFrames < IDLE_FRAMES) {
            looping = true
            choreographer.postFrameCallback(frame)
        } else {
            lastStepNs = 0L // the next wake starts with one frame's step
            idled = true
        }
    }

    /** One map frame. True when anything moved. */
    private fun step(dt: Double, now: Long): Boolean {
        val sc = r.liveFrame(dt, now) ?: return false
        scene = sc
        var busy = sc.moved
        val m = map ?: return busy
        var cam = sc.cam
        glideFrom?.let { g ->
            val t = (now - glideAt).toDouble() / CarLiveMath.GLIDE_MS
            if (t >= 1.0) glideFrom = null else cam = CarCam.blend(g, cam, CarLiveMath.glide(t))
        }
        loopSteps++
        steps++
        if (!cam.near(shown)) {
            m.moveCamera(CameraUpdateFactory.newCameraPosition(cam.toPosition()))
            shown = cam
            busy = true
            // Bubbles and pins move with the map; with neither, only the arrow's pose counts.
            if (r.liveOverlayFollowsCamera()) overlayDirty = true
            loopMoves++
            camMoves++
        }
        if (fpsLog && now - loopSince >= 1_000L) {
            if (loopSince != 0L) Log.d(TAG, "live map loop: $loopSteps steps, $loopMoves camera moves, z=${"%.2f".format(java.util.Locale.US, cam.zoom)} tilt=${cam.tilt.toInt()} brg=${cam.bearing.toInt()}")
            loopSince = now; loopSteps = 0; loopMoves = 0
        }
        val st = style
        val host = styleHost
        if (st != null && host != null) {
            if (r.themeStale()) r.applyTheme(host)
            r.applyOverlays(host, r.nav())
            if (layers?.update(sc) == true) busy = true
        }
        applyCap()
        val proj = m.projection
        val pose = r.livePuckPose(CarProjector { lat, lng -> runCatching { proj.toScreenLocation(MLLatLng(lat, lng)) }.getOrNull() }, cam, sc.puck)
        val was = drawnPose
        if ((pose == null) != (was == null) || (pose != null && was != null &&
                (kotlin.math.abs(pose[0] - was[0]) > POSE_PX || kotlin.math.abs(pose[1] - was[1]) > POSE_PX ||
                    kotlin.math.abs(CarLiveMath.angleDelta(was[2].toDouble(), pose[2].toDouble())) > POSE_DEG ||
                    kotlin.math.abs(pose[3] - was[3]) > POSE_DEG))
        ) {
            drawnPose = pose
            overlayDirty = true
        }
        if (overlayDirty) {
            overlayDirty = false
            overlay?.invalidate()
        }
        return busy
    }

    private fun onRendered() {
        if (framesSeen++ == 0) {
            main.removeCallbacks(watchdog)
            Log.i(TAG, "live car map: first frame ${SystemClock.elapsedRealtime() - createdAt} ms after start")
        }
        val now = SystemClock.elapsedRealtime()
        if (now - fpsCheckedAt > 1_000L) {
            fpsCheckedAt = now
            fpsLog = Log.isLoggable(TAG, Log.DEBUG)
        }
        if (!fpsLog) return
        if (fpsSince == 0L) { fpsSince = now; fpsFrames = 0; fpsWorst = 0L; fpsLastFrame = now }
        fpsFrames++
        if (fpsLastFrame != 0L) fpsWorst = maxOf(fpsWorst, now - fpsLastFrame)
        fpsLastFrame = now
        if (now - fpsSince >= 1_000L) {
            Log.d(TAG, "live map ${fpsFrames * 1000L / (now - fpsSince)} fps ($fpsFrames frames, worst gap $fpsWorst ms, MapLibre ${"%.0f".format(java.util.Locale.US, libFps)}, cap $capSet)")
            fpsSince = now; fpsFrames = 0; fpsWorst = 0L
        }
    }

    private fun CarCam.toPosition(): CameraPosition = CameraPosition.Builder()
        .target(MLLatLng(lat, lng))
        .zoom(zoom)
        .bearing(bearing)
        .tilt(tilt)
        .padding(padLeft, 0.0, padRight, 0.0)
        .build()

    /** The puck, the bubbles and pins, the badges, the road pill and the credit, over the map. */
    private inner class OverlayView(ctx: android.content.Context) : View(ctx) {
        init { setWillNotDraw(false) }

        override fun onDraw(canvas: Canvas) {
            if (covered) { canvas.drawColor(r.coverColor()); return }
            val m = map ?: return
            val cam = shown ?: return
            val proj = m.projection
            r.drawLiveOverlay(canvas, CarProjector { lat, lng -> runCatching { proj.toScreenLocation(MLLatLng(lat, lng)) }.getOrNull() }, cam, scene?.puck)
        }
    }
}

/**
 * The live car map's style layers: the drive's route, the preview's routes, the turn arrows, the
 * destination and the corridor furniture, in the snapshot path's colors and pixel widths. Their
 * order is the map's draw-order table ([app.vela.ui.map.MapLayerOrder.CAR_ROUTE], `CAR_ARROWS`,
 * `CAR_MARKS`): the route and the arrows under every label, the marks over everything. Data
 * goes up only when it changes. The drive's line is three pieces: the whole route in the driven
 * gray, shown only with the phone's "Road behind you" on (`RouteTrail`); a [CarLiveMath.PIECE_M]
 * piece whose gradient is the driven part up to the arrow, gray with the trail on and clear with
 * it off, and the line's own colors after it ([CarLiveMath.pieceSteps]); and the line ahead from
 * the piece's end in its traffic colors. The arrow moving is a paint change on that piece. The
 * piece and the line ahead have two copies ([CarPieceSlots]): when the piece moves on, both go up
 * into the hidden copy, which is shown once its tiles hold them.
 */
internal class CarLiveLayers(private val style: Style, private val r: CarMapRenderer) {

    private companion object {
        const val P = "vela-car-"
        const val SRC_OTHERS = P + "others-src"
        const val SRC_PREVIEW = P + "preview-src"
        const val SRC_FULL = P + "route-src"
        const val SRC_AHEAD = P + "ahead-src"
        const val SRC_AHEAD_B = P + "ahead-b-src"
        const val SRC_PIECE = P + "piece-src"
        const val SRC_PIECE_B = P + "piece-b-src"
        const val SRC_ARROW_LINES = P + "arrow-lines-src"
        const val SRC_ARROW_HEADS = P + "arrow-heads-src"
        const val SRC_DEST = P + "dest-src"
        const val SRC_CORRIDOR = P + "corridor-src"
        const val SRC_SHIELDS = P + "shields-src"
        // Layer ids in full, so MapLayerOrderTest's scan of the code reads them.
        const val L_OTHERS = "vela-car-others"
        const val L_PREVIEW = "vela-car-preview"
        const val L_DRIVEN = "vela-car-driven"
        const val L_AHEAD = "vela-car-ahead"
        const val L_AHEAD_B = "vela-car-ahead-b"
        const val L_PIECE = "vela-car-piece"
        const val L_PIECE_B = "vela-car-piece-b"
        /** The property each upload to a copy is tagged with, its generation. */
        const val GEN = "g"
        const val L_ARROW_EDGE = "vela-car-arrow-edge"
        const val L_ARROW_HEAD_EDGE = "vela-car-arrow-head-edge"
        const val L_ARROW_BODY = "vela-car-arrow-body"
        const val L_ARROW_HEAD = "vela-car-arrow-head"
        const val L_CORRIDOR_DOTS = "vela-car-corridor-dots"
        const val L_LIGHTS = "vela-car-lights"
        const val L_STOPS = "vela-car-stops"
        const val L_DEST_RING = "vela-car-dest-ring"
        const val L_DEST_DOT = "vela-car-dest-dot"
        const val L_SHIELDS = "vela-car-shields"
        const val IMG_HEAD = P + "arrow-head-img"
        const val IMG_HEAD_EDGE = P + "arrow-head-edge-img"
        const val IMG_LIGHT = P + "light-img"
        const val IMG_STOP = P + "stop-img"
        const val ARROW_EDGE = "#1A1470"
        const val TEXELS = 256
        const val HEAD_PAD = 2

        val COPIES = listOf(L_AHEAD, L_AHEAD_B, L_PIECE, L_PIECE_B)
        val AHEAD_LAYERS = listOf(L_AHEAD, L_AHEAD_B)
        val PIECE_LAYERS = listOf(L_PIECE, L_PIECE_B)
        val AHEAD_SRCS = listOf(SRC_AHEAD, SRC_AHEAD_B)
        val PIECE_SRCS = listOf(SRC_PIECE, SRC_PIECE_B)
        val PREVIEW = listOf(L_OTHERS, L_PREVIEW)
        val ARROWS = listOf(L_ARROW_EDGE, L_ARROW_HEAD_EDGE, L_ARROW_BODY, L_ARROW_HEAD)
        val CORRIDOR = listOf(L_CORRIDOR_DOTS, L_LIGHTS, L_STOPS)
        val DEST = listOf(L_DEST_RING, L_DEST_DOT)
    }

    // The overlay scale ([CarScale]) for the marks: the dots, the glyphs and the destination.
    private val k = r.scale()

    // What is up, by identity.
    private var mode = -1 // 0 none, 1 drive, 2 preview
    private var route: Route? = null
    private var levels: IntArray = IntArray(0)
    private var preview: Route? = null
    private var others: List<Route>? = null
    private var pieceStart = Double.NaN
    private var pieceEnd = 0.0
    private var paused: Boolean? = null
    private var trail: Boolean? = null
    // The two copies of the piece and the line ahead, and per copy the traffic runs on its piece
    // (for its gradient), its piece's box and whether its line ahead is empty.
    private val slots = CarPieceSlots()
    private val copyRuns = arrayOf<List<CarLiveMath.Run>>(emptyList(), emptyList())
    private val copyBox = arrayOfNulls<DoubleArray>(2)
    private val aheadEmpty = booleanArrayOf(true, true)
    private val aheadStart = arrayOfNulls<LatLng>(2)

    /** The ground the map shows (south, west, north, east), read at most once a frame while a copy waits. */
    var view: () -> DoubleArray? = { null }
    private var arrowList: List<TurnArrowGeometry.Arrow>? = null
    private var corridorKey: List<Any?>? = null
    // With no route, the plate cameras in view as put up last ([plates]).
    private var platesShown: List<LatLng>? = null

    /** The ground the map shows ([CarViewBox.around] its corners), asked only while the plate
     *  cameras in view are wanted. */
    var ground: () -> CarViewBox? = { null }

    fun install() {
        listOf(SRC_OTHERS, SRC_PREVIEW, SRC_FULL, SRC_AHEAD, SRC_AHEAD_B, SRC_ARROW_LINES, SRC_ARROW_HEADS, SRC_DEST, SRC_CORRIDOR, SRC_SHIELDS)
            .forEach { style.addSource(GeoJsonSource(it)) }
        for (src in PIECE_SRCS) style.addSource(GeoJsonSource(src, GeoJsonOptions().withLineMetrics(true)))
        style.addImage(IMG_HEAD, headBitmap(edge = false))
        style.addImage(IMG_HEAD_EDGE, headBitmap(edge = true))
        style.addImage(IMG_LIGHT, atOneX(r.lightBitmap()))
        style.addImage(IMG_STOP, atOneX(r.stopBitmap()))
        // The basemap's place markers, which the palette points the place layers at
        // (PoiIcons.applyToLiberty): without them the places are names alone.
        r.poiMarkers().forEach { (id, b) -> style.addImage(id, b) }
        // The drive's road numbers: the phone's shield images at the overlay scale.
        r.shieldImages().forEach { (id, b) -> style.addImage(id, atOneX(b)) }
        val shieldD = r.shieldDensity()

        fun hidden(l: Layer) = l.apply { setProperties(PropertyFactory.visibility(Property.NONE)) }
        val dotR = (CarMapRenderer.DOT_R * k).coerceIn(3f, 12f)
        val destR = CarMapRenderer.DEST_R * k
        val destRing = CarMapRenderer.DEST_RING * k
        val made: Map<String, Layer> = mapOf(
            L_OTHERS to line(L_OTHERS, SRC_OTHERS, CarMapRenderer.OTHER_ROUTE_PX).withProperties(PropertyFactory.lineColor(CarMapRenderer.OTHER_GRAY)),
            L_PREVIEW to line(L_PREVIEW, SRC_PREVIEW, CarMapRenderer.ROUTE_PX).withProperties(PropertyFactory.lineColor(CarMapRenderer.ROUTE_BLUE)),
            L_DRIVEN to line(L_DRIVEN, SRC_FULL, CarMapRenderer.DRIVEN_PX).withProperties(PropertyFactory.lineColor(CarMapRenderer.DRIVEN_GRAY)),
            L_AHEAD to line(L_AHEAD, SRC_AHEAD, CarMapRenderer.ROUTE_PX).withProperties(PropertyFactory.lineColor(trafficColor())),
            L_AHEAD_B to line(L_AHEAD_B, SRC_AHEAD_B, CarMapRenderer.ROUTE_PX).withProperties(PropertyFactory.lineColor(trafficColor())),
            L_PIECE to line(L_PIECE, SRC_PIECE, CarMapRenderer.ROUTE_PX).withProperties(PropertyFactory.lineGradient(gradient(listOf(CarLiveMath.PieceStep(0.0, 0))))),
            L_PIECE_B to line(L_PIECE_B, SRC_PIECE_B, CarMapRenderer.ROUTE_PX).withProperties(PropertyFactory.lineGradient(gradient(listOf(CarLiveMath.PieceStep(0.0, 0))))),
            L_ARROW_EDGE to line(L_ARROW_EDGE, SRC_ARROW_LINES, CarMapRenderer.ARROW_EDGE_PX).withProperties(PropertyFactory.lineColor(ARROW_EDGE)),
            L_ARROW_HEAD_EDGE to head(L_ARROW_HEAD_EDGE, IMG_HEAD_EDGE, CarMapRenderer.ARROW_HEAD_GROW_PX + HEAD_PAD),
            L_ARROW_BODY to line(L_ARROW_BODY, SRC_ARROW_LINES, CarMapRenderer.ARROW_BODY_PX).withProperties(PropertyFactory.lineColor("#FFFFFF")),
            L_ARROW_HEAD to head(L_ARROW_HEAD, IMG_HEAD, HEAD_PAD.toFloat()),
            L_CORRIDOR_DOTS to CircleLayer(L_CORRIDOR_DOTS, SRC_CORRIDOR).withProperties(
                PropertyFactory.circleRadius(dotR),
                PropertyFactory.circleColor(Expression.toColor(Expression.get("c"))),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(1.5f),
                PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.circlePitchScale(Property.CIRCLE_PITCH_SCALE_VIEWPORT),
            ).withFilter(Expression.eq(Expression.get("k"), CarMapRenderer.KIND_DOT)).also { it.minZoom = CarMapRenderer.CORRIDOR_MIN_ZOOM.toFloat() },
            L_STOPS to glyph(L_STOPS, CarMapRenderer.KIND_STOP, IMG_STOP, r.stopBitmap().height, 1f),
            L_LIGHTS to glyph(L_LIGHTS, CarMapRenderer.KIND_LIGHT, IMG_LIGHT, r.lightBitmap().height, CarMapRenderer.LIGHT_TALL),
            // The destination: a red dot with a white ring and a white center, the ring centered on its edge.
            L_DEST_RING to CircleLayer(L_DEST_RING, SRC_DEST).withProperties(
                PropertyFactory.circleRadius(destR - destRing / 2f),
                PropertyFactory.circleColor("#ea4335"),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(destRing),
                PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.circlePitchScale(Property.CIRCLE_PITCH_SCALE_VIEWPORT),
            ),
            // The drive's road numbers, upright, as the phone's route shield layer.
            L_SHIELDS to SymbolLayer(L_SHIELDS, SRC_SHIELDS).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconSize(1f),
                PropertyFactory.textField(Expression.get("text")),
                PropertyFactory.textSize(app.vela.ui.map.RoadShields.TEXT_DP * shieldD),
                PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                PropertyFactory.textHaloWidth(0f),
                PropertyFactory.textColor(
                    Expression.switchCase(Expression.get("light"), Expression.color(Color.WHITE), Expression.color(0xFF202124.toInt())),
                ),
                PropertyFactory.textOffset(
                    Expression.switchCase(
                        Expression.get("light"), Expression.literal(arrayOf(0f, app.vela.ui.map.RoadShields.INTERSTATE_TEXT_DROP)),
                        Expression.literal(arrayOf(0f, 0f)),
                    ),
                ),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.iconPadding(6f * shieldD),
                PropertyFactory.iconOptional(false),
                PropertyFactory.textOptional(false),
            ).also { it.minZoom = CarMapRenderer.SHIELD_MIN_ZOOM.toFloat() },
            L_DEST_DOT to CircleLayer(L_DEST_DOT, SRC_DEST).withProperties(
                PropertyFactory.circleRadius(CarMapRenderer.DEST_DOT * k),
                PropertyFactory.circleColor("#FFFFFF"),
                PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                PropertyFactory.circlePitchScale(Property.CIRCLE_PITCH_SCALE_VIEWPORT),
            ),
        )
        // A copy is swapped in by opacity and visibility, at once: the default 300 ms fade dipped
        // the line at every swap.
        for (id in COPIES) (made.getValue(id) as LineLayer).lineOpacityTransition = org.maplibre.android.style.layers.TransitionOptions(0, 0)
        val order = app.vela.ui.map.MapLayerOrder
        check(made.keys == (order.CAR_ROUTE + order.CAR_ARROWS + order.CAR_SHIELDS + order.CAR_MARKS).toSet()) { "car layers and the order table differ" }
        // The route lines, the arrows and the drive's shields under every label, each above the
        // one before, where the phone seats its route (MapLayerOrder.route); the marks over everything.
        var slot = order.route(app.vela.ui.map.StyleStack(style))
        for (id in order.CAR_ROUTE + order.CAR_ARROWS + order.CAR_SHIELDS) {
            style.place(hidden(made.getValue(id)), slot)
            if (slot is app.vela.ui.map.MapLayerOrder.Slot.Above) slot = app.vela.ui.map.MapLayerOrder.Slot.Above(id)
        }
        for (id in order.CAR_MARKS) style.addLayer(hidden(made.getValue(id)))
    }

    // The route line thickness the layers are drawn at ([syncLineWidth]); [install] makes them at 1.
    private var lineFactor = 1f

    /** Widens the route lines and the arrows to the phone's Route line thickness
     *  ([app.vela.ui.RouteLineWidth]) when it differs from what they show. True when it did. */
    private fun syncLineWidth(): Boolean {
        val f = app.vela.ui.RouteLineWidth.factor().toFloat()
        if (f == lineFactor) return false
        lineFactor = f
        fun width(id: String, px: Float) = layer(id)?.setProperties(PropertyFactory.lineWidth(px * f))
        width(L_OTHERS, CarMapRenderer.OTHER_ROUTE_PX)
        width(L_DRIVEN, CarMapRenderer.DRIVEN_PX)
        for (id in listOf(L_PREVIEW) + COPIES) width(id, CarMapRenderer.ROUTE_PX)
        width(L_ARROW_EDGE, CarMapRenderer.ARROW_EDGE_PX)
        width(L_ARROW_BODY, CarMapRenderer.ARROW_BODY_PX)
        // The heads are bitmaps at Normal: the icon size scales them and their offsets with them.
        for (id in listOf(L_ARROW_HEAD_EDGE, L_ARROW_HEAD)) layer(id)?.setProperties(PropertyFactory.iconSize(f))
        return true
    }

    /** Brings the layers up to [sc]. True when anything was set. */
    fun update(sc: CarMapRenderer.LiveScene): Boolean {
        var changed = syncLineWidth()
        val want = when { sc.route != null -> 1; sc.preview != null -> 2; else -> 0 }
        if (want != mode) {
            mode = want
            // The corridor layer holds the drive's furniture, or with no route the plate cameras in view.
            show(CORRIDOR, want != 2)
            show(PREVIEW, want == 2)
            show(DEST, want != 0)
            show(listOf(L_SHIELDS), want == 1)
            show(ARROWS, false)
            show(listOf(L_DRIVEN), false) // the drive shows it by the trail setting
            // Both copies hidden and emptied: the next drive's first piece shows at once.
            show(COPIES, false)
            for (c in 0..1) emptyCopy(c)
            slots.reset()
            // The destination source is shared: everything goes up again for the new mode.
            route = null; preview = null; others = null; arrowList = null; corridorKey = null; paused = null; trail = null
            platesShown = null
            pieceStart = Double.NaN
            changed = true
        }
        when (want) {
            0 -> changed = plates() or changed
            1 -> changed = drive(sc) or changed
            2 -> changed = previewRoutes(sc) or changed
        }
        return changed
    }

    /** With no route and no preview, the plate cameras in view ([CarMapRenderer.platesInView]),
     *  as the snapshot path draws them. Set only when the renderer hands over another list. */
    private fun plates(): Boolean {
        val list = r.platesInView(ground)
        if (list === platesShown) return false
        platesShown = list
        set(SRC_CORRIDOR, FeatureCollection.fromFeatures(list.map { dotFeature(it, CarMapRenderer.PLATE_DOT) }))
        return true
    }

    private fun dotFeature(at: LatLng, color: Int) = pointFeature(at).apply {
        addStringProperty("k", CarMapRenderer.KIND_DOT)
        addStringProperty("c", String.format(java.util.Locale.US, "#%06X", 0xFFFFFF and color))
    }

    /** The drive's whole line, its end and its road number shields. */
    private fun uploadRoute(rt: Route, line: CarLine) {
        set(SRC_FULL, FeatureCollection.fromFeature(lineFeature(line.poly)))
        set(SRC_DEST, FeatureCollection.fromFeature(pointFeature(line.poly.last())))
        set(SRC_SHIELDS, FeatureCollection.fromFeatures(r.routeShields(rt).map { sh ->
            pointFeature(sh.at).apply {
                addStringProperty("icon", app.vela.ui.map.RoadShields.routeIcon(sh.type, sh.text))
                addStringProperty("text", sh.text)
                addBooleanProperty("light", app.vela.ui.map.RoadShields.lightText(sh.type))
            }
        }))
    }

    private fun drive(sc: CarMapRenderer.LiveScene): Boolean {
        val rt = sc.route ?: return false
        val line = sc.line ?: return false
        val cum = line.cum
        val cut = sc.cut ?: return false
        var changed = false
        if (rt !== route) {
            val sameLine = CarLine.sameGeometry(route, rt)
            route = rt
            levels = CarLiveMath.segmentLevels(cum, line.spans)
            // A re-check's copy with new traffic keeps its line, end and shields: uploading them
            // again would place every shield symbol again.
            if (!sameLine) uploadRoute(rt, line)
            pieceStart = Double.NaN
            changed = true
        }
        val total = cum.last()
        val start = CarLiveMath.pieceStart(cut.meters, pieceStart, total)
        if (start != pieceStart) {
            pieceStart = start
            pieceEnd = minOf(total, start + CarLiveMath.PIECE_M)
            upload(slots.move(start, pieceEnd, rt), line)
            changed = true
        }
        // A waiting copy is shown once its tiles hold its upload, the other copy hidden and
        // emptied in the same frame. The frame loop runs while one waits.
        val p = slots.pending
        if (p >= 0) {
            val c = slots.copies[p]
            val mpp = CarLiveMath.metersPerPixel(sc.cam.lat, sc.cam.zoom)
            val v = view()
            val blind = CarLiveMath.pendingBlind(c.end - c.start, mpp, copyBox[p], v)
            if (slots.step(blind) { holds(p, v) }) {
                for (id in listOf(AHEAD_LAYERS[p], PIECE_LAYERS[p])) layer(id)?.setProperties(PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.lineOpacity(1f))
                show(listOf(AHEAD_LAYERS[1 - p], PIECE_LAYERS[1 - p]), false)
                emptyCopy(1 - p)
                if (Log.isLoggable("VelaCar", Log.DEBUG)) Log.d("VelaCar", "route piece moved: copy shown after ${slots.lastShown}")
            }
            changed = true
        }
        if (sc.paused != paused) {
            paused = sc.paused
            for (id in AHEAD_LAYERS) layer(id)?.setProperties(PropertyFactory.lineColor(if (sc.paused) Expression.color(Color.parseColor(CarMapRenderer.PAUSED_LAVENDER)) else trafficColor()))
            slots.copies.forEach { it.texel = Int.MIN_VALUE }
            changed = true
        }
        // "Road behind you": the whole route in gray under the rest, and the piece's driven part
        // gray or clear.
        if (sc.trail != trail) {
            trail = sc.trail
            show(listOf(L_DRIVEN), sc.trail)
            slots.copies.forEach { it.texel = Int.MIN_VALUE }
            changed = true
        }
        // The cut, on each copy against its own piece: the driven color up to the arrow, the
        // line's own after it. A paint change, only when it crosses a texel of the gradient (the
        // piece's length over 256, about 1.6 m), the piece moves on, or the pause or the trail
        // setting changes. A copy cut from another route (a reroute waiting for its tiles) keeps
        // its paint: the arrow's meters are on the new route.
        for (s in intArrayOf(slots.shown, slots.pending)) {
            if (s < 0) continue
            val c = slots.copies[s]
            if (!c.filled || c.route !== rt) continue
            val len = c.end - c.start
            val f = if (len > 0.5) ((cut.meters - c.start) / len).coerceIn(0.0, 1.0) else 1.0
            val tx = (f * TEXELS).toInt()
            if (tx == c.texel) continue
            c.texel = tx
            val steps = CarLiveMath.pieceSteps(f, sc.trail, sc.paused, copyRuns[s], c.start, len)
            layer(PIECE_LAYERS[s])?.setProperties(PropertyFactory.lineGradient(gradient(steps)))
            changed = true
        }
        val arrows = r.currentArrows(r.navState())
        if (arrows !== arrowList) {
            arrowList = arrows
            set(SRC_ARROW_LINES, FeatureCollection.fromFeatures(arrows.filter { it.points.size >= 2 }.map { lineFeature(it.points) }))
            set(SRC_ARROW_HEADS, FeatureCollection.fromFeatures(arrows.filter { it.points.size >= 2 }.map { a ->
                pointFeature(a.points.last()).apply { addNumberProperty("b", a.endBearingDeg) }
            }))
            show(ARROWS, arrows.isNotEmpty())
            changed = true
        }
        val key = r.corridorKey()
        val was = corridorKey
        if (was == null || key.size != was.size || key.indices.any { key[it] !== was[it] }) {
            corridorKey = key
            set(SRC_CORRIDOR, FeatureCollection.fromFeatures(r.corridor().map { m ->
                pointFeature(m.at).apply {
                    addStringProperty("k", m.kind)
                    addStringProperty("c", String.format(java.util.Locale.US, "#%06X", 0xFFFFFF and m.dot))
                }
            }))
            changed = true
        }
        return changed
    }

    /** Copy [s] takes the newest piece and the line ahead from its end, tagged with its
     *  generation. A copy on screen at once (the first piece) is shown at full opacity; one that
     *  waits for its tiles is drawn at [CarPieceSlots.PENDING_OPACITY]. Its gradient is painted
     *  the same frame ([CarPieceSlots.Copy.texel] is reset). */
    private fun upload(s: Int, line: CarLine) {
        val cum = line.cum
        val c = slots.copies[s]
        val gen = c.gen
        val total = cum.last()
        // The line ahead starts where the piece ends: the piece draws its own colors, so with
        // the trail off nothing is under its clear part.
        val ahead = CarLiveMath.runs(cum, levels, c.end, total).mapNotNull { run ->
            CarLiveMath.slice(line.poly, cum, run.fromM, run.toM).takeIf { it.size >= 2 }
                ?.let { lineFeature(it).apply { addNumberProperty("lvl", run.level); addNumberProperty(GEN, gen) } }
        }
        aheadEmpty[s] = ahead.isEmpty()
        aheadStart[s] = app.vela.core.nav.RouteProjection.pointAt(line.poly, cum, c.end)
        set(AHEAD_SRCS[s], FeatureCollection.fromFeatures(ahead))
        copyRuns[s] = CarLiveMath.runs(cum, levels, c.start, c.end)
        val piece = CarLiveMath.slice(line.poly, cum, c.start, c.end)
        copyBox[s] = piece.takeIf { it.isNotEmpty() }?.let { CarLiveMath.box(it) }
        set(PIECE_SRCS[s], if (piece.size >= 2) FeatureCollection.fromFeature(lineFeature(piece).apply { addNumberProperty(GEN, gen) })
            else FeatureCollection.fromFeatures(emptyList<Feature>()))
        val opacity = if (slots.shown == s) 1f else CarPieceSlots.PENDING_OPACITY
        for (id in listOf(AHEAD_LAYERS[s], PIECE_LAYERS[s])) layer(id)?.setProperties(PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.lineOpacity(opacity))
        if (slots.shown == s) show(listOf(AHEAD_LAYERS[1 - s], PIECE_LAYERS[1 - s]), false)
    }

    /** Whether copy [s]'s tiles hold its upload: its piece, and its line ahead unless that is empty
     *  or starts off the map's view [v]. Each is a blocking call to the render thread. */
    private fun holds(s: Int, v: DoubleArray?): Boolean {
        val gen = slots.copies[s].gen
        fun has(src: String) = runCatching {
            style.getSourceAs<GeoJsonSource>(src)?.querySourceFeatures(Expression.eq(Expression.get(GEN), Expression.literal(gen)))?.isNotEmpty() == true
        }.getOrDefault(false)
        if (!has(PIECE_SRCS[s])) return false
        if (aheadEmpty[s]) return true
        val at = aheadStart[s]
        if (v != null && at != null && !CarLiveMath.touches(doubleArrayOf(at.lat, at.lng, at.lat, at.lng), v)) return true
        return has(AHEAD_SRCS[s])
    }

    /** Empties copy [s]'s sources, so a copy shown before its tiles are in draws nothing rather
     *  than an old piece. */
    private fun emptyCopy(s: Int) {
        set(AHEAD_SRCS[s], FeatureCollection.fromFeatures(emptyList<Feature>()))
        set(PIECE_SRCS[s], FeatureCollection.fromFeatures(emptyList<Feature>()))
        copyBox[s] = null
        aheadEmpty[s] = true
        aheadStart[s] = null
        copyRuns[s] = emptyList()
    }

    private fun previewRoutes(sc: CarMapRenderer.LiveScene): Boolean {
        val p = sc.preview ?: return false
        if (p === preview && sc.others === others) return false
        preview = p
        others = sc.others
        val drawn = r.previewLine(p)
        set(SRC_PREVIEW, FeatureCollection.fromFeature(lineFeature(drawn)))
        set(SRC_OTHERS, FeatureCollection.fromFeatures(sc.others.map { r.previewLine(it) }.filter { it.size >= 2 }.map { lineFeature(it) }))
        set(SRC_DEST, FeatureCollection.fromFeature(pointFeature(drawn.last())))
        return true
    }

    // ---- Building blocks ----

    private fun line(id: String, src: String, widthPx: Float) = LineLayer(id, src).withProperties(
        PropertyFactory.lineWidth(widthPx),
        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
    )

    /** An arrowhead on the map's plane, turned to the arrow's end bearing, set back [offsetPx]
     *  from the bitmap's bottom edge so its base lands on the arrow's end. */
    private fun head(id: String, img: String, offsetPx: Float) = SymbolLayer(id, SRC_ARROW_HEADS).withProperties(
        PropertyFactory.iconImage(img),
        PropertyFactory.iconRotate(Expression.get("b")),
        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
        PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
        PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
        PropertyFactory.iconOffset(arrayOf(0f, offsetPx)),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(true),
    )

    /** A light or a stop sign, upright and sized as [CarMapRenderer.controlGlyphPx] by zoom. */
    private fun glyph(id: String, kind: String, img: String, bitmapPx: Int, tall: Float) = SymbolLayer(id, SRC_CORRIDOR).withProperties(
        PropertyFactory.iconImage(img),
        PropertyFactory.iconSize(Expression.interpolate(
            Expression.linear(), Expression.zoom(),
            *CarLiveMath.glyphSizeStops(k, bitmapPx, tall).map { (z, s) -> Expression.stop(z, s) }.toTypedArray(),
        )),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(true),
    ).withFilter(Expression.eq(Expression.get("k"), kind)).also { it.minZoom = CarMapRenderer.CORRIDOR_MIN_ZOOM.toFloat() }

    /** The line ahead by traffic grade: the route's blue, then moderate, heavy, severe. */
    private fun trafficColor(): Expression = Expression.step(
        Expression.get("lvl"), Expression.color(Color.parseColor(CarMapRenderer.ROUTE_BLUE)),
        Expression.stop(1, Expression.color(Color.parseColor(CarMapRenderer.TRAFFIC_COLORS[0]))),
        Expression.stop(2, Expression.color(Color.parseColor(CarMapRenderer.TRAFFIC_COLORS[1]))),
        Expression.stop(3, Expression.color(Color.parseColor(CarMapRenderer.TRAFFIC_COLORS[2]))),
    )

    /** The piece's gradient from [CarLiveMath.pieceSteps]: hard steps along its length. */
    private fun gradient(steps: List<CarLiveMath.PieceStep>): Expression {
        val stops = ArrayList<Expression.Stop>()
        var last = 0f
        for (st in steps.drop(1)) {
            val at = st.from.toFloat().coerceIn(0.0001f, 0.9999f)
            if (at <= last) continue
            stops += Expression.stop(at, pieceColor(st.color))
            last = at
        }
        val first = pieceColor(steps.firstOrNull()?.color ?: 0)
        // A step takes at least one stop.
        if (stops.isEmpty()) stops += Expression.stop(0.5f, first)
        return Expression.step(Expression.lineProgress(), first, *stops.toTypedArray())
    }

    private fun pieceColor(c: Int): Expression = Expression.color(when (c) {
        CarLiveMath.DRIVEN_GRAY -> Color.parseColor(CarMapRenderer.DRIVEN_GRAY)
        CarLiveMath.DRIVEN_CLEAR -> Color.TRANSPARENT
        CarLiveMath.PAUSED -> Color.parseColor(CarMapRenderer.PAUSED_LAVENDER)
        in 1..3 -> Color.parseColor(CarMapRenderer.TRAFFIC_COLORS[c - 1])
        else -> Color.parseColor(CarMapRenderer.ROUTE_BLUE)
    })

    private fun show(ids: List<String>, on: Boolean) {
        for (id in ids) layer(id)?.setProperties(PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE))
    }

    private fun layer(id: String) = runCatching { style.getLayer(id) }.getOrNull()

    private fun set(src: String, fc: FeatureCollection) {
        runCatching { style.getSourceAs<GeoJsonSource>(src)?.setGeoJson(fc) }
    }

    private fun lineFeature(pts: List<LatLng>) = Feature.fromGeometry(LineString.fromLngLats(pts.map { Point.fromLngLat(it.lng, it.lat) }))

    private fun pointFeature(p: LatLng) = Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat))

    /** [b] read by MapLibre at one pixel per pixel: it scales a bitmap by its density. */
    private fun atOneX(b: android.graphics.Bitmap): android.graphics.Bitmap =
        b.copy(b.config ?: android.graphics.Bitmap.Config.ARGB_8888, false).apply { density = DisplayMetrics.DENSITY_DEFAULT }

    /**
     * The snapshot path's arrowhead pointing up, its base on the bitmap's bottom edge less
     * [HEAD_PAD]: a [CarMapRenderer.ARROW_HEAD_PX] wide white triangle with a 74 degree tip, or
     * with [edge] the indigo one under it, grown by [CarMapRenderer.ARROW_HEAD_GROW_PX] all round
     * and set back by as much (the layer's offset).
     */
    private fun headBitmap(edge: Boolean): android.graphics.Bitmap {
        val wBody = CarMapRenderer.ARROW_HEAD_PX
        val grow = if (edge) CarMapRenderer.ARROW_HEAD_GROW_PX else 0f
        val half = wBody / 2f + grow
        val tall = (wBody / 2f) / kotlin.math.tan(Math.toRadians(37.0)).toFloat() + grow * 1.6f
        val bw = kotlin.math.ceil(2 * half + 2 * HEAD_PAD).toInt()
        val bh = kotlin.math.ceil(tall + 2 * HEAD_PAD).toInt()
        val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.density = DisplayMetrics.DENSITY_DEFAULT
        val cx = bw / 2f
        val base = bh - HEAD_PAD.toFloat()
        val path = Path().apply {
            moveTo(cx, base - tall)
            lineTo(cx - half, base)
            lineTo(cx + half, base)
            close()
        }
        Canvas(bmp).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (edge) Color.parseColor(ARROW_EDGE) else Color.WHITE
            style = Paint.Style.FILL
        })
        return bmp
    }
}
