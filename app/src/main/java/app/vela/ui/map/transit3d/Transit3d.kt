package app.vela.ui.map.transit3d

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import app.vela.ui.AppVisibility
import app.vela.ui.CyberFocus
import app.vela.ui.FocusStylePref
import app.vela.ui.LiveVehicles
import app.vela.ui.MemoryPressure
import app.vela.ui.PipMode
import app.vela.ui.VehicleColors
import app.vela.ui.VehicleFocus
import app.vela.ui.VehicleShapes
import app.vela.ui.VehicleStyle
import app.vela.ui.map.GroundCam
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.lang.ref.WeakReference

/**
 * Buses, trams and trains as 3D models (SPEC 8, Moving vehicles): the controller of [Transit3dView], run on the UI thread. While
 * [LiveVehicles] runs and the map is at [MIN_ZOOM] or closer, one Choreographer callback per display frame asks where every vehicle in view
 * is at that frame's own time (the motion model is a pure function of time, so the glide is as smooth as the display), moves the Follow
 * camera, fits the camera from the live map ([GroundCam]), puts each car on its track and hands the frame to the GL thread. Further out,
 * in picture-in-picture, with dots chosen or after a GL failure the flat vehicles of the map draw instead.
 *
 * MapLibre 13 has no layer for models, so this is a transparent view inside the MapView. A frame is drawn only when the camera moved or a
 * vehicle moved by 1 dp or turned by a degree, and at most [CAP_HZ] times a second while the map stands still.
 */
internal object Transit3d {
    /** The map is dark: lit windows, head and tail lamps. Set by the map view. */
    @Volatile var dark = false
    /** The overlay draws the vehicles; the map's own flat ones step aside. */
    @Volatile var drawing = false
        private set
    @Volatile private var failed = false
    /** The overlay draws the picked vehicle; it then writes [VehicleFocus]' place every frame. */
    @Volatile var pickedDrawn = false
        private set

    private var trimHandle: AutoCloseable? = null
    private var changeRule = FrameChangeRule(1.0, 1.0)
    /** A new surface asks for a frame whether or not anything moved. */
    @Volatile private var forceDraw = false
    private var lastDrawnNs = 0L
    private var mapViewRef: WeakReference<MapView>? = null
    private var map: MapLibreMap? = null
    private var appContext: Context? = null
    private var running = false
    private var view: Transit3dView? = null
    @Volatile private var meshes: Array<VehicleMesh?>? = null
    private var loading = false
    private var inBand = false
    private var cleared = true
    private var density = 1f
    /** The models with a texture are drawn; off on a GPU whose driver hangs on them. */
    @Volatile private var textures = true

    /** GL is up on [renderer]: decides about the textures once. */
    fun gpuUp(renderer: String?) {
        textures = Transit3dGpu.texturesOn(renderer)
        if (!textures) android.util.Log.i(TAG, "no textures on $renderer: its driver hangs on them")
    }

    fun attach(mv: MapView) {
        if (mapViewRef?.get() !== mv) {
            detachView()
            mapViewRef = WeakReference(mv)
            map = null // the old map goes with its view; the next start() brings the new one
        }
        if (running) ensureView()
    }

    fun start(context: Context, map: MapLibreMap) {
        appContext = context.applicationContext
        density = context.resources.displayMetrics.density
        changeRule = FrameChangeRule(density.toDouble(), 1.0)
        if (this.map !== map) {
            this.map?.let { old -> runCatching { old.removeOnCameraMoveListener(cameraMove) } }
            map.addOnCameraMoveListener(cameraMove)
        }
        this.map = map
        running = true
        // Short of memory in the background: the whole layer goes, and the vehicle pass makes it again when the app is back in front.
        if (trimHandle == null) trimHandle = MemoryPressure.register { level ->
            if (MemoryPressure.isSevere(level)) Handler(Looper.getMainLooper()).post { if (!AppVisibility.foreground.value) detachView() }
        }
        loadMeshes()
        ensureView()
    }

    fun stop() {
        trimHandle?.let { runCatching { it.close() } }
        trimHandle = null
        running = false
        inBand = false
        map?.let { runCatching { it.removeOnCameraMoveListener(cameraMove) } }
        map = null
        detachView()
    }

    /** Asked by the vehicle pass, 20 times a second: is the overlay drawing at this [zoom]? */
    fun wants(zoom: Double): Boolean {
        if (running && view == null && !failed && AppVisibility.foreground.value) ensureView() // let go of when memory ran short
        val ok = running && !failed && view != null && map != null && VehicleStyle.vehicles.value && !PipMode.active.value && AppVisibility.foreground.value
        inBand = ok && (if (inBand) zoom >= MIN_ZOOM - 0.25 else zoom >= MIN_ZOOM)
        if (inBand || !cleared) kick() // leaving the band, the next frame clears the overlay
        drawing = inBand && view?.ready == true
        return drawing
    }

    private fun loadMeshes() {
        if (meshes != null || loading || failed) return
        val ctx = appContext ?: return
        loading = true
        Thread({
            val m = Array(Transit3dPlace.MESHES) { VehicleMesh.load(ctx, Transit3dPlace.NAMES[it]) }
            Handler(Looper.getMainLooper()).post {
                loading = false
                if (m.all { it == null }) { failed = true; return@post }
                meshes = m
                for (i in m.indices) m[i]?.let { lengths[i] = it.length; gaps[i] = it.gap }
                if (running) ensureView()
            }
        }, "VelaTransit3dLoad").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun ensureView() {
        if (view != null || failed || !running) return
        val mv = mapViewRef?.get() ?: return
        val m = meshes ?: return
        // Over a SurfaceView map the overlay is a SurfaceView too (no redraw of the app's own UI per vehicle frame); over a TextureView
        // map a SurfaceView would cover the controls, so it is a TextureView.
        val mapIsTexture = (0 until mv.childCount).any { mv.getChildAt(it) is TextureView }
        val v = Transit3dView(mv.context, m, surfaceMode = !mapIsTexture)
        v.onFailed = { why ->
            failed = true
            android.util.Log.w(TAG, "off for this process: $why")
            detachView()
        }
        // Right above the map's own surface, under the compass and every Compose control.
        mv.addView(v, minOf(1, mv.childCount), ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // A SurfaceView gets its surface in a pass over the window. With the window idle none may come until something else redraws, so lay
        // it out now and ask for one.
        if (mv.width > 0 && mv.height > 0) {
            v.measure(View.MeasureSpec.makeMeasureSpec(mv.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(mv.height, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, mv.width, mv.height)
        }
        mv.rootView.invalidate()
        v.post { if (view === v) v.rootView.invalidate() }
        view = v
        cleared = true
        forceDraw = true
        kick()
    }

    private fun detachView() {
        drawing = false
        pickedDrawn = false
        hitOk = false
        val v = view ?: return
        view = null
        (v.parent as? ViewGroup)?.removeView(v)
        v.release()
    }

    // ---- Frame loop ----
    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }
    private var loopOn = false
    /** The pending callback is a rest (posted with a delay), not the next frame. */
    private var loopResting = false
    private val frameCb = Choreographer.FrameCallback { t ->
        loopOn = false
        loopResting = false
        val next = runCatching { frame(t) }.getOrElse { android.util.Log.w(TAG, "frame failed", it); -1L }
        if (next == 0L) kick() else if (next > 0L) rest(next)
    }

    fun kick() {
        if (loopOn || !running || view == null) return
        loopOn = true
        choreographer.postFrameCallback(frameCb)
    }

    /** The camera moved or the pick changed: run at the next frame, also when the loop was resting. */
    fun kickNow() {
        if (loopOn && loopResting) { choreographer.removeFrameCallback(frameCb); loopOn = false; loopResting = false }
        kick()
    }

    private fun rest(ms: Long) {
        if (loopOn || !running || view == null) return
        loopOn = true
        loopResting = true
        choreographer.postFrameCallbackDelayed(frameCb, ms)
    }

    private val cameraMove = MapLibreMap.OnCameraMoveListener { lastCamMoveNs = System.nanoTime(); kickNow() }
    /** The last camera change, System.nanoTime: within [CapRule.STILL_MS] of it every display frame draws. */
    private var lastCamMoveNs = 0L
    private val gate = FrameGate()

    // Per-frame state.
    private val gc = GroundCam()
    private val proj = DoubleArray(12)
    private val gcKey = DoubleArray(11)
    private val gcKeyNew = DoubleArray(11)
    private var gcValid = false
    private var gcNear = 0.0
    private var gcFar = 0.0
    private val eye = DoubleArray(3)
    private val gbuf = DoubleArray(2)
    private val lengths = FloatArray(Transit3dPlace.MESHES)
    private val gaps = FloatArray(Transit3dPlace.MESHES)
    private var fv = Array(64) { LiveVehicles.FrameVehicle() }
    private val states = HashMap<String, VState>()
    private var frameNo = 0L
    private val place = DoubleArray(3)
    private val pbuf = DoubleArray(4)
    private val haloR2 = DoubleArray(2)
    private val sp = FloatArray(2)
    private val colorCache = HashMap<String, FloatArray>()
    private val lastSig = DoubleArray(8) { Double.NaN }
    private var lastFrameNs = 0L
    private var lastCarN = -1
    private var lastPicked = -2
    // The camera of the last frame that had vehicles in the feed and none on screen, and their count; -1 = not that case.
    private var emptyN0 = -1
    private val emptyCam = DoubleArray(5)

    // Cars of this frame, before they are sorted into its normal and faded groups.
    private var carN = 0
    private var carMesh = IntArray(256)
    private var carDim = BooleanArray(256)
    private var carData = FloatArray(256 * 16)
    private var carVeh = IntArray(256)
    private val fill = IntArray(Transit3dPlace.MESHES)
    private val dimFill = IntArray(Transit3dPlace.MESHES)

    // Hit test: the last drawn frame's projection and per-vehicle cars and badges.
    private val hitProj = DoubleArray(12)
    private var hitOk = false
    private var hitVid = arrayOfNulls<String>(64)
    private var hitVehN = 0
    private var hitBadge = FloatArray(64 * 4)
    private var hitHas = BooleanArray(64)

    // Badge collision boxes of this frame.
    private var boxes = FloatArray(64 * 4)
    private var boxN = 0
    private var viewW = 0
    private var viewH = 0

    /** What the overlay remembers about a vehicle between frames. */
    private class VState {
        var seen = 0L
        /** The frame that last placed its first car ([candX], [candY] and [speed] are from then). */
        var placedNo = -1L
        var lastD = Double.NaN
        var lastTrack: Any? = null
        var lastSeat = -1
        var hd = Double.NaN
        var badgeA = 0f
        var spec: BadgeSpec? = null
        var specLook: Any? = null
        var specBig = false
        /** The rounded track a train's cars ride, made once per shape. */
        var smSrc: Any? = null
        var sm: Transit3dTrack.Smoothed? = null
        // Place, heading and visibility at the last drawn frame, and at the last one worked out.
        var lastX = Double.NaN
        var lastY = Double.NaN
        var lastHd = Double.NaN
        var lastVis = true
        var candX = Double.NaN
        var candY = Double.NaN
        var candHd = Double.NaN
        var candVis = true
        var hitIdx = -1
        var prevMs = 0L
        /** Ground speed in meters per ms, unknown until two frames have measured it. */
        var speed = Double.NaN
    }

    /** One empty frame; true once it is on its way. */
    private fun clear(): Boolean {
        if (cleared) return true
        val v = view ?: return true
        val f = v.obtain() ?: return false
        f.width = v.width; f.height = v.height
        v.submit(f)
        cleared = true
        lastCarN = 0
        return true
    }

    /**
     * One display frame. Returns when to run again: 0 = the next one, a positive number = rest that many ms (nothing on screen will have
     * moved enough before then; a camera move or a pick ends the rest), -1 = stop (the vehicle pass kicks the loop again).
     */
    private fun frame(frameNs: Long): Long {
        if (!gate.tryDraw(frameNs)) return -1L // a second callback for one display frame: the first owns it
        val v = view ?: return -1L
        val m = map ?: return -1L
        if (failed || !running) return -1L
        if (!inBand || PipMode.active.value || !VehicleStyle.vehicles.value || !AppVisibility.foreground.value) {
            hitOk = false; drawing = false; pickedDrawn = false
            return if (clear()) -1L else 0L
        }
        if (!v.isAttachedToWindow) return -1L
        val w = v.width; val h = v.height
        if (w <= 0 || h <= 0) return REST_MAX_MS
        frameNo++
        viewW = w; viewH = h
        val sel = LiveVehicles.selection.value
        // Inside the cap's wait nothing can be drawn whatever the vehicles did: do not work them out.
        if (!cleared && lastDrawnNs != 0L && sel == null) capWait(frameNs)?.let { return it }
        // The frame's time on the two clocks the motion runs by, read every frame: an offset kept across deep sleep would lag by the sleep.
        val nano = System.nanoTime()
        val nowMs = (frameNs + SystemClock.elapsedRealtimeNanos() - nano) / 1_000_000L
        val nowS = (frameNs + System.currentTimeMillis() * 1_000_000L - nano) / 1e9
        val dtMs = if (lastFrameNs == 0L) 16.0 else ((frameNs - lastFrameNs) / 1e6).coerceIn(1.0, 200.0)
        lastFrameNs = frameNs

        // 1. Every vehicle in view at this frame's time.
        val n0 = LiveVehicles.frameCount()
        if (n0 == 0) { clear(); return -1L }
        val before = m.cameraPosition
        // None was on screen last time and the camera stands where it stood: one that drives in is seen within a rest.
        if (emptyN0 == n0 && !cleared && sel == null && sameCamera(before)) return REST_MAX_MS * 2
        if (fv.size < n0) fv = Array(n0 * 2) { if (it < fv.size) fv[it] else LiveVehicles.FrameVehicle() }
        var picked = -1
        for (i in 0 until n0) {
            val f = fv[i]
            if (!LiveVehicles.frameEval(i, nowMs, nowS, f)) { f.d = Double.NaN; f.pts = null; f.lat = Double.NaN; continue }
            val st = states.getOrPut(f.look.vid) { VState() }
            st.seen = frameNo
            if (!f.d.isNaN() && f.pts != null) {
                // Never backwards along one track: a correction slows a vehicle, it never reverses it. A new trip or a jump is a new seat.
                if (st.lastTrack === f.pts && st.lastSeat == f.seatGen && !st.lastD.isNaN() && f.d < st.lastD) {
                    f.d = st.lastD
                    Transit3dPlace.sampleInto(f.pts!!, f.cum!!, f.total, f.d, gbuf)
                    f.lat = gbuf[0]; f.lng = gbuf[1]
                    if (!st.hd.isNaN()) f.hd = st.hd
                }
                st.lastD = f.d; st.lastTrack = f.pts; st.lastSeat = f.seatGen; st.hd = f.hd
            } else {
                st.lastD = Double.NaN; st.lastTrack = null
                st.hd = Transit3dPlace.easeAngle(st.hd, f.hd, dtMs, 350.0)
                f.hd = st.hd
            }
            if (sel != null && f.look.vid == sel.id) picked = i
        }
        // 2. Follow moves the camera now, to where the vehicle is drawn this frame.
        if (picked >= 0 && LiveVehicles.following.value && !fv[picked].lat.isNaN()) LiveVehicles.followFrame(m, fv[picked].lat, fv[picked].lng, fv[picked].hd, before.zoom)
        // 3. The camera.
        val cam = m.cameraPosition
        val tgt = cam.target ?: return 0L
        if (!fitCamera(m, w, h)) return 0L
        val zoom = cam.zoom
        val mppPx = VehicleShapes.metersPerPixel(zoom, tgt.latitude) / density
        // On a tilted map the foreground shows a meter larger than the middle does, so the move test is tightened by that much.
        val moveMpp = mppPx * Math.cos(Math.toRadians(cam.tilt)).let { it * it }.coerceAtLeast(0.15)
        val f = v.obtain() ?: return 0L
        var handed = false
        try {
            val camChanged = sigChanged(tgt.latitude, tgt.longitude, zoom, cam.bearing, cam.tilt, w.toDouble(), h.toDouble(), if (dark) 1.0 else 0.0)
            changed = camChanged || forceDraw
            forceDraw = false
            if (camChanged) lastCamMoveNs = frameNs
            f.width = w; f.height = h
            if (!Transit3dCam.fromProjection(proj, w.toDouble(), h.toDouble(), gcNear, gcFar, f.mvp) || !Transit3dCam.eye(proj, eye)) {
                java.util.Arrays.fill(lastSig, Double.NaN) // draw this pose as soon as a matrix can be made
                return 0L
            }
            for (k in 0..2) f.eye[k] = eye[k].toFloat()
            f.night = dark
            f.density = density
            f.timeS = (nowMs % 100_000L) / 1000f
            val cyber = sel != null && FocusStylePref.cyber.value
            f.cyberDim = cyber
            if (dark) { f.shadowX = 0.10f; f.shadowY = 0.16f } else { f.shadowX = 0.41f; f.shadowY = 0.53f }
            // 4. The cars, and the ring under the picked vehicle.
            placeCars(f, n0, picked, sel, mppPx, moveMpp, nowMs)
            // 5. The badges.
            val animating = placeBadges(f, n0, picked, dtMs, sel, mppPx)
            System.arraycopy(proj, 0, hitProj, 0, 12)
            hitOk = true
            if (carN != lastCarN || picked != lastPicked) changed = true // a vehicle came, went or was picked
            val glowing = cyber && picked >= 0 // the band of light on the picked one moves every frame
            if (glowing) changed = true
            lastCarN = carN; lastPicked = picked
            if (carN == 0) { emptyN0 = n0; keepCamera(cam) } else emptyN0 = -1
            prune()
            if (!changed && !animating && !cleared) return restMs(n0, moveMpp)
            val riding = picked >= 0 && LiveVehicles.following.value
            if (!cleared && lastDrawnNs != 0L && !riding && !glowing) capWait(frameNs)?.let { return it }
            lastDrawnNs = frameNs
            cleared = false
            v.submit(f)
            handed = true
            for (i in 0 until n0) { val st = states[fv[i].look.vid] ?: continue; st.lastX = st.candX; st.lastY = st.candY; st.lastVis = st.candVis; st.lastHd = st.candHd }
            if (camChanged || animating || glowing) return 0L
            val rest = restMs(n0, moveMpp)
            return if (riding) rest else CapRule.restAfterDraw(CAP_HZ, (frameNs - lastCamMoveNs) / 1e6, rest, FRAME_EARLY_MS, REST_MIN_MS)
        } finally {
            if (!handed) v.giveBack(f)
        }
    }

    /** Whether this frame shows anything the last drawn one did not. */
    private var changed = false

    /** How long the still-map cap holds the next draw back, null when it does not. */
    private fun capWait(frameNs: Long): Long? {
        val wait = CapRule.waitMs(CAP_HZ, (frameNs - lastCamMoveNs) / 1e6, (frameNs - lastDrawnNs) / 1e6)
        return if (wait <= 1.0) null else if (wait - FRAME_EARLY_MS < REST_MIN_MS) 0L else (wait - FRAME_EARLY_MS).toLong()
    }

    private fun sameCamera(c: org.maplibre.android.camera.CameraPosition): Boolean {
        val t = c.target ?: return false
        return t.latitude == emptyCam[0] && t.longitude == emptyCam[1] && c.zoom == emptyCam[2] && c.bearing == emptyCam[3] && c.tilt == emptyCam[4]
    }

    private fun keepCamera(c: org.maplibre.android.camera.CameraPosition) {
        val t = c.target ?: return
        emptyCam[0] = t.latitude; emptyCam[1] = t.longitude; emptyCam[2] = c.zoom; emptyCam[3] = c.bearing; emptyCam[4] = c.tilt
    }

    /** The map's camera as a projection of local meters; it costs five calls into the map, so only a camera, padding or size that changed is fitted again. */
    private fun fitCamera(m: MapLibreMap, w: Int, h: Int): Boolean {
        val cam = m.cameraPosition
        val tgt = cam.target ?: return false
        val k = gcKeyNew
        k[0] = tgt.latitude; k[1] = tgt.longitude; k[2] = cam.zoom; k[3] = cam.bearing; k[4] = cam.tilt
        val pad = cam.padding
        for (i in 0..3) k[5 + i] = if (pad != null && pad.size > i) pad[i] else 0.0
        k[9] = w.toDouble(); k[10] = h.toDouble()
        if (gcValid && k.contentEquals(gcKey)) return true
        gcValid = false
        gc.setOrigin(tgt.latitude, tgt.longitude)
        if (!gc.update(m, w.toFloat(), h.toFloat(), 1f, false)) return false
        proj[0] = gc.h[0]; proj[1] = gc.h[1]; proj[2] = gc.v[0]; proj[3] = gc.h[2]
        proj[4] = gc.h[3]; proj[5] = gc.h[4]; proj[6] = gc.v[1]; proj[7] = gc.h[5]
        proj[8] = gc.h[6]; proj[9] = gc.h[7]; proj[10] = gc.v[2]; proj[11] = gc.h[8]
        val near = groundDepth(w / 2.0, h.toDouble()) ?: return false
        gcNear = near * 0.25
        gcFar = Math.max(groundDepth(w / 2.0, 0.0)?.let { it * 1.6 } ?: (near * 80.0), near * 4.0)
        System.arraycopy(k, 0, gcKey, 0, 11)
        gcValid = true
        return true
    }

    /** Puts every car of every vehicle into the frame, sets [changed] when one moved enough, and draws the ring around the picked one. */
    private fun placeCars(f: T3Frame, n0: Int, picked: Int, sel: LiveVehicles.SelectedVehicle?, mppPx: Double, moveMpp: Double, nowMs: Long) {
        carN = 0
        hitVehN = 0
        if (hitVid.size < n0) { hitVid = arrayOfNulls(n0 * 2); hitBadge = FloatArray(n0 * 8); hitHas = BooleanArray(n0 * 2) }
        val meshes = meshes ?: return
        pickedDrawn = false
        for (i in 0 until n0) {
            val fvh = fv[i]
            if (fvh.lat.isNaN()) continue
            val look = fvh.look
            val st = states[look.vid] ?: continue
            val cars = Transit3dPlace.consist(look.kind3d, textures)
            val total = Transit3dPlace.consistLength(cars, lengths, gaps)
            val scale = Transit3dPlace.legibility(total, mppPx, MIN_LEN_DP * density, MAX_LEGIBILITY)
            val isPick = i == picked
            val dim = sel != null && !isPick && VehicleFocus.dimmed(sel.id, sel.line, sel.color, look.vid, look.label, look.color)
            // The body in the route's color with a white stripe; white with a gray stripe when the feed gave no color.
            val hasColor = !look.color.equals(VehicleColors.UNKNOWN_COLOR, ignoreCase = true)
            val accent = if (hasColor) STRIPE_WHITE else rgb(look.color)
            val body = if (hasColor) bodyTint(look.color) else BODY_WHITE
            // A train's cars ride the track rounded to a real curve, so they do not fold into a V at a corner of the shape.
            var tPts = fvh.pts; var tCum = fvh.cum; var tTotal = fvh.total; var tD = fvh.d
            val onTrack = tPts != null && !fvh.d.isNaN() && tPts.size >= 2 && tCum != null
            if (onTrack && cars.size > 1) {
                if (st.smSrc !== fvh.pts) { st.smSrc = fvh.pts; st.sm = Transit3dTrack.smooth(fvh.pts!!, fvh.cum!!) }
                st.sm?.let { sm -> tPts = sm.pts; tCum = sm.cum; tTotal = sm.total; tD = sm.mapD(fvh.d) }
            }
            var off = 0.0
            var firstX = Double.NaN; var firstY = 0.0; var lastX = 0.0; var lastY = 0.0
            for (k in cars.indices) {
                val car = cars[k]
                val len = lengths[car.mesh].toDouble()
                val carOff = off
                off += len + gaps[car.mesh] // the next car's slot, drawn or not
                val mesh = meshes[car.mesh] ?: continue
                val aF = if (car.reversed) -mesh.anchorRear.toDouble() else mesh.anchorFront.toDouble()
                val aR = if (car.reversed) -mesh.anchorFront.toDouble() else mesh.anchorRear.toDouble()
                if (onTrack) {
                    if (!Transit3dPlace.placeOnTrack(tPts!!, tCum!!, tTotal, tD + total * scale / 2 - carOff * scale, len / 2, aF, aR, scale, place, pbuf)) continue
                } else {
                    val along = (total / 2 - carOff - len / 2) * scale
                    val r = Math.toRadians(fvh.hd)
                    place[0] = fvh.lat + Math.cos(r) * along / Transit3dPlace.M_PER_DEG
                    place[1] = fvh.lng + Math.sin(r) * along / (Transit3dPlace.M_PER_DEG * Math.cos(Math.toRadians(fvh.lat)))
                    place[2] = fvh.hd
                }
                val x = gc.localX(place[1])
                val y = gc.localY(place[0])
                val hdDeg = if (car.reversed) place[2] + 180.0 else place[2]
                val lamps = lampCodes(car.reversed, k == 0, k == cars.size - 1)
                addCar(car.mesh, x, y, hdDeg, scale, body, accent, dim, isPick, lamps, hitVehN)
                if (k == 0) {
                    track(st, x, y, hdDeg, moveMpp, nowMs)
                    if (isPick) { VehicleFocus.lat = place[0]; VehicleFocus.lng = place[1]; VehicleFocus.headingDeg = place[2] }
                }
                if (firstX.isNaN()) { firstX = x; firstY = y }
                lastX = x; lastY = y
            }
            hitVid[hitVehN] = look.vid; hitHas[hitVehN] = false
            st.hitIdx = hitVehN
            hitVehN++
            if (isPick && !firstX.isNaN() && sel != null) {
                // A thin ring as long as the vehicle and a fifth more, never narrower than shows.
                val width = (meshes[cars[0].mesh]?.width ?: 2.6f) * scale
                Transit3dPlace.haloRadii(total * scale, width.toDouble(), HALO_MIN_HALF_DP * density * mppPx, haloR2)
                f.halo = true
                f.haloX = ((firstX + lastX) / 2).toFloat(); f.haloY = ((firstY + lastY) / 2).toFloat()
                f.haloR = haloR2[0].toFloat(); f.haloRy = haloR2[1].toFloat()
                f.haloHd = (if (Math.hypot(firstX - lastX, firstY - lastY) > 1.0) Math.atan2(firstX - lastX, firstY - lastY) else Math.toRadians(VehicleFocus.headingDeg)).toFloat()
                f.haloPad = (10.0 * density * mppPx + 0.5).toFloat()
                rgb(if (FocusStylePref.cyber.value) CyberFocus.CYAN else sel.color).copyInto(f.haloRgb)
                pickedDrawn = true
            }
        }
        // Into the frame per model: the normal ones first, the faded ones after.
        for (c in 0 until carN) { val mm = carMesh[c]; if (!carDim[c]) f.dimFrom[mm]++; f.count[mm]++ }
        fill.fill(0); dimFill.fill(0)
        for (mm in 0 until Transit3dPlace.MESHES) f.ensureInst(mm, f.count[mm])
        for (c in 0 until carN) {
            val mm = carMesh[c]
            val slot = if (!carDim[c]) fill[mm]++ else f.dimFrom[mm] + dimFill[mm]++
            System.arraycopy(carData, c * 16, f.inst[mm], slot * 16, 16)
        }
    }

    /** What the two ends of a car show: 0 nothing, 1 head lamps, 2 tail lamps; the front end's code in the low bits, the rear's times 4. */
    private fun lampCodes(reversed: Boolean, first: Boolean, last: Boolean): Int {
        val front = if (reversed) (if (last) 2 else 0) else (if (first) 1 else 0)
        val rear = if (reversed) (if (first) 1 else 0) else (if (last) 2 else 0)
        return front + rear * 4
    }

    private fun addCar(mesh: Int, x: Double, y: Double, hdDeg: Double, scale: Double, body: FloatArray, accent: FloatArray, dim: Boolean, isPick: Boolean, lamps: Int, veh: Int) {
        if (carN == carMesh.size) {
            val m = carMesh.size * 2
            carMesh = carMesh.copyOf(m); carDim = carDim.copyOf(m); carVeh = carVeh.copyOf(m); carData = carData.copyOf(m * 16)
        }
        val o = carN * 16
        val d = carData
        d[o] = x.toFloat(); d[o + 1] = y.toFloat(); d[o + 2] = Math.toRadians(hdDeg).toFloat(); d[o + 3] = scale.toFloat()
        body.copyInto(d, o + 4); d[o + 7] = if (dim) 1f else 0f
        accent.copyInto(d, o + 8); d[o + 11] = (lamps and 3).toFloat()
        d[o + 12] = (lamps shr 2).toFloat(); d[o + 13] = if (!isPick) 0f else if (FocusStylePref.cyber.value) 2f else 1f; d[o + 14] = 0f; d[o + 15] = 0f
        carMesh[carN] = mesh; carDim[carN] = dim; carVeh[carN] = veh
        carN++
    }

    /** Keeps where a vehicle's first car is now, against where it was last drawn: a slow one adds up its tenths of a pixel until a frame shows them. */
    private fun track(st: VState, x: Double, y: Double, hdDeg: Double, moveMpp: Double, nowMs: Long) {
        val vis = Transit3dCam.project(proj, x, y, 0.0, sp, 0) && ScreenGate.visible(sp[0].toDouble(), sp[1].toDouble(), viewW.toDouble(), viewH.toDouble())
        st.candVis = vis
        st.candHd = hdDeg
        val moved = vis && (changeRule.moved(Math.hypot(x - st.lastX, y - st.lastY), moveMpp) || changeRule.turned(st.lastHd, hdDeg))
        if (moved || st.lastX.isNaN() || vis != st.lastVis) changed = true
        val dt = (nowMs - st.prevMs).toDouble()
        st.speed = if (st.prevMs > 0L && dt >= 1.0 && dt <= 500.0) Math.hypot(x - st.candX, y - st.candY) / dt else Double.NaN
        st.prevMs = nowMs
        st.candX = x; st.candY = y
        st.placedNo = frameNo
    }

    /** How long until the first vehicle on screen can have moved enough for a new frame, at the speed it has; at most [REST_MAX_MS]. */
    private fun restMs(n0: Int, mppPx: Double): Long {
        val need = changeRule.movePx * mppPx
        var due = REST_MAX_MS.toDouble()
        for (i in 0 until n0) {
            if (fv[i].lat.isNaN()) continue
            val st = states[fv[i].look.vid] ?: continue
            if (st.placedNo != frameNo || !st.candVis) continue // not placed, or off screen: it cannot show
            if (st.lastX.isNaN() || st.speed.isNaN()) return 0L // not measured yet
            if (st.speed <= 1e-9) continue
            due = Math.min(due, (need - Math.hypot(st.candX - st.lastX, st.candY - st.lastY)) / st.speed)
        }
        val ms = (due - FRAME_EARLY_MS).toLong()
        return if (ms < REST_MIN_MS) 0L else ms
    }

    private fun groundDepth(sx: Double, sy: Double): Double? {
        if (!gc.unproject(sx, sy, gbuf)) return null
        return Transit3dCam.depth(proj, gbuf[0], gbuf[1], 0.0).takeIf { it > 0 }
    }

    private fun sigChanged(vararg s: Double): Boolean {
        var ch = false
        for (i in s.indices) if (lastSig[i].isNaN() || Math.abs(s[i] - lastSig[i]) > 1e-9) { ch = true; lastSig[i] = s[i] }
        return ch
    }

    /** Places the route badges (picked first, then the rest; a badge that would cover another fades out). True while one is fading. */
    private fun placeBadges(f: T3Frame, n0: Int, picked: Int, dtMs: Double, sel: LiveVehicles.SelectedVehicle?, mppPx: Double): Boolean {
        boxN = 0
        var animating = false
        f.ensureBadges(n0)
        val step = (dtMs / BADGE_FADE_MS).toFloat()
        val gap = 3f * density
        for (pass in 0..1) for (i in 0 until n0) {
            if ((pass == 0) != (i == picked)) continue
            val fvh = fv[i]
            if (fvh.lat.isNaN()) continue
            val look = fvh.look
            val st = states[look.vid] ?: continue
            if (look.label.isEmpty()) { if (st.badgeA > 0f) animating = true; st.badgeA = 0f; continue }
            val big = i == picked
            var spec = st.spec
            if (spec == null || st.specLook !== look || st.specBig != big) {
                spec = BadgeSpec(look.label, parseColor(look.color), parseColor(look.textColor), big, density)
                st.spec = spec; st.specLook = look; st.specBig = big
            }
            // Over the middle of the vehicle, above its roof.
            val cars = Transit3dPlace.consist(look.kind3d, textures)
            val meshH = meshes?.get(cars[0].mesh)?.height ?: 3.2f
            val total = Transit3dPlace.consistLength(cars, lengths, gaps)
            val scale = Transit3dPlace.legibility(total, mppPx, MIN_LEN_DP * density, MAX_LEGIBILITY)
            if (!Transit3dCam.project(proj, gc.localX(fvh.lng), gc.localY(fvh.lat), meshH * scale + 0.8, sp, 0)) { st.badgeA = 0f; continue }
            val cx = sp[0]
            val cy = sp[1] - gap - spec.heightPx / 2
            val x0 = cx - spec.widthPx / 2; val x1 = cx + spec.widthPx / 2
            val y0 = cy - spec.heightPx / 2; val y1 = cy + spec.heightPx / 2
            var free = true
            if (i != picked) {
                var b = 0
                while (b < boxN) {
                    val o = b * 4
                    if (x0 < boxes[o + 2] && x1 > boxes[o] && y0 < boxes[o + 3] && y1 > boxes[o + 1]) { free = false; break }
                    b++
                }
            }
            val target = if (free) 1f else 0f
            if (st.badgeA != target) {
                st.badgeA = if (st.badgeA < target) Math.min(target, st.badgeA + step) else Math.max(target, st.badgeA - step)
                animating = true
            }
            if (free) {
                if (boxN * 4 + 4 > boxes.size) boxes = boxes.copyOf(boxes.size * 2)
                val o = boxN * 4
                boxes[o] = x0; boxes[o + 1] = y0; boxes[o + 2] = x1; boxes[o + 3] = y1
                boxN++
            }
            if (st.badgeA <= 0.01f) continue
            val bi = f.badgeN
            f.badgeSpec[bi] = spec
            f.badgePos[bi * 3] = cx; f.badgePos[bi * 3 + 1] = cy
            f.badgePos[bi * 3 + 2] = st.badgeA * (if (sel != null && i != picked && VehicleFocus.dimmed(sel.id, sel.line, sel.color, look.vid, look.label, look.color)) 0.45f else 1f)
            f.badgeN++
            // Hit box for the badge (only one that is placed, not one fading out under another).
            val h = st.hitIdx
            if (free && h in 0 until hitVehN && hitVid[h] == look.vid) {
                hitHas[h] = true
                hitBadge[h * 4] = x0; hitBadge[h * 4 + 1] = y0; hitBadge[h * 4 + 2] = x1; hitBadge[h * 4 + 3] = y1
            }
        }
        return animating
    }

    private fun prune() {
        if (frameNo % 240L == 0L) states.values.removeAll { frameNo - it.seen > 240L }
    }

    private fun rgb(color: String): FloatArray = colorCache.getOrPut(color) {
        val c = parseColor(color)
        floatArrayOf(((c shr 16) and 255) / 255f, ((c shr 8) and 255) / 255f, (c and 255) / 255f)
    }

    private fun parseColor(s: String): Int = runCatching { android.graphics.Color.parseColor(s) }.getOrDefault(0xFF5F6368.toInt())

    /**
     * The vehicle under screen point ([x], [y]) within [rPx], from the last drawn frame: each car's
     * footprint projected through that frame's camera, and its badge. Null when none (or the
     * overlay is not drawing).
     */
    fun hit(x: Float, y: Float, rPx: Float): String? {
        if (!drawing || !hitOk) return null
        var best: String? = null
        var bestD = Double.MAX_VALUE
        val q = FloatArray(8)
        for (h in 0 until hitVehN) {
            if (!hitHas[h]) continue
            val o = h * 4
            if (x >= hitBadge[o] && x <= hitBadge[o + 2] && y >= hitBadge[o + 1] && y <= hitBadge[o + 3]) return hitVid[h]
        }
        for (c in 0 until carN) {
            val o = c * 16
            if (carVeh[c] < 0) continue
            val mesh = meshes?.get(carMesh[c]) ?: continue
            val cx = carData[o].toDouble(); val cy = carData[o + 1].toDouble()
            val hdg = carData[o + 2].toDouble(); val sc = carData[o + 3].toDouble()
            val hl = mesh.length / 2.0 * sc; val hw = mesh.width / 2.0 * sc
            val cs = Math.cos(hdg); val sn = Math.sin(hdg)
            var ok = true
            for (k in 0 until 4) {
                val lx = if (k == 0 || k == 3) -hw else hw
                val ly = if (k < 2) -hl else hl
                val wx = cx + lx * cs + ly * sn; val wy = cy - lx * sn + ly * cs
                if (!Transit3dCam.project(hitProj, wx, wy, mesh.height * sc * 0.5, q, k * 2)) { ok = false; break }
            }
            if (!ok) continue
            val d = distToQuad(x, y, q)
            if (d <= rPx && d < bestD) { bestD = d; best = hitVid.getOrNull(carVeh[c]) }
        }
        for (h in 0 until hitVehN) {
            if (!hitHas[h]) continue
            val o = h * 4
            val dx = Math.max(Math.max(hitBadge[o] - x, x - hitBadge[o + 2]), 0f)
            val dy = Math.max(Math.max(hitBadge[o + 1] - y, y - hitBadge[o + 3]), 0f)
            val d = Math.hypot(dx.toDouble(), dy.toDouble())
            if (d <= rPx * 0.5 && d < bestD) { bestD = d; best = hitVid[h] }
        }
        return best
    }

    /** Distance from (x, y) to a convex quad (0 inside). */
    internal fun distToQuad(x: Float, y: Float, q: FloatArray): Double {
        var inside = true
        var sign = 0
        var best = Double.MAX_VALUE
        for (k in 0 until 4) {
            val ax = q[k * 2]; val ay = q[k * 2 + 1]
            val bx = q[((k + 1) % 4) * 2]; val by = q[((k + 1) % 4) * 2 + 1]
            val cr = (bx - ax) * (y - ay) - (by - ay) * (x - ax)
            val s = if (cr > 0) 1 else if (cr < 0) -1 else 0
            if (s != 0) { if (sign == 0) sign = s else if (s != sign) inside = false }
            val ex = (bx - ax).toDouble(); val ey = (by - ay).toDouble()
            val l2 = ex * ex + ey * ey
            val t = if (l2 < 1e-9) 0.0 else (((x - ax) * ex + (y - ay) * ey) / l2).coerceIn(0.0, 1.0)
            val dx = x - (ax + ex * t); val dy = y - (ay + ey * t)
            best = Math.min(best, Math.hypot(dx, dy))
        }
        return if (inside && sign != 0) 0.0 else best
    }

    /** The models are drawn from this zoom, a few streets on a phone. */
    private const val MIN_ZOOM = 14.5
    /** Frames a second at most while the map stands still. */
    private const val CAP_HZ = 12.0
    /** A vehicle is at least this long on screen (dp) when zoomed out, up to [MAX_LEGIBILITY] times its real size. */
    private const val MIN_LEN_DP = 26.0
    private const val MAX_LEGIBILITY = 4.0
    /** Smallest half width of the ring on screen (dp). */
    private const val HALO_MIN_HALF_DP = 9.0
    private const val BADGE_FADE_MS = 160.0
    /** The longest rest of the loop, and the shortest worth posting. */
    private const val REST_MAX_MS = 50L
    private const val REST_MIN_MS = 6L
    /** Wake this long before a move is due: the callback runs at the frame after the delay. */
    private const val FRAME_EARLY_MS = 4.0
    private const val TAG = "VelaTransit3d"
    private val BODY_WHITE = floatArrayOf(0.94f, 0.94f, 0.93f)
    private val STRIPE_WHITE = floatArrayOf(0.96f, 0.96f, 0.95f)
    private val bodyTints = HashMap<String, FloatArray>()
    /** The route's color a little lighter, as paint: a lit model reads darker than a flat color. */
    private fun bodyTint(c: String): FloatArray = bodyTints.getOrPut(c) { rgb(VehicleShapes.lighten(c, 0.12)) }
}
