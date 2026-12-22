package app.vela.ui.map

import android.graphics.PointF
import android.view.Choreographer
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.Scroller
import app.vela.ui.AppTune
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The map's one-finger zoom (tap, touch again and drag: down zooms in, up zooms out) and its fling, in place of MapLibre's.
 * MapLibre keeps the pan and the double tap; two fingers are [MapTwoFingers]'.
 *
 * MapLibre's own one-finger zoom stops dead at the lift. This one moves [QUICK_LEVELS_PER_HEIGHT] levels per map height about the
 * screen center, after [QUICK_DEAD_DP].
 *
 * The finger adds to a pending zoom `a`. Each frame the camera takes `sign(a) min(|a|, 10 a^2)` of it ([DRAIN_GAIN]): a large
 * change goes through at once and a small one eases in. After the lift the map flings on the curve of Android's [Scroller], the
 * deceleration of a list fling on the same phone. MapLibre keeps the drag and its own fling is off. The zoom's release speed is
 * the finger's vertical speed: [FLING_LEVEL_OF_SCREEN] of the screen height counts as one level, at most [FLING_MAX_LEVELS] in
 * all and [FLING_MAX_LEVELS_PER_S]. The pan's is the fingers' average velocity, uncapped; with several fingers it is taken when
 * the first one lifts if the last follows within [LIFT_SNAPSHOT_MS]. A one-finger zoom does not pan, and [allowsFling] says when a
 * pinch, a turn or a tilt before the lift rules the fling out. While the fling runs the pending zoom is applied in full.
 *
 * The camera moves through [MapLibreMap.setZoom], as MapLibre's own gestures move it, so a frame
 * fires no camera idle. When a zoom and its fling end, [Listener.onZoomEnd] runs and then one
 * [MapLibreMap.moveCamera] of [SETTLE_ZOOM] fires the move-started and idle pair the map view
 * waits on. The listener marks that move as the user's.
 */
internal class MapZoomGestures(
    private val map: MapLibreMap,
    private val view: View,
    private val listener: Listener,
    private val allowsFling: (Long) -> Boolean,
) {
    interface Listener {
        fun onZoomBegin()
        fun onZoom()
        fun onZoomEnd()
        /** The camera move that closes a gesture or its fling is on its way, and is the user's. */
        fun onSettle()
    }

    /** SETTLE: the finger is up and the pending zoom or the fling is still running. */
    private enum class Mode { IDLE, QUICK, SETTLE }

    private var mode = Mode.IDLE
    private val gestures = map.gesturesManager
    private val density = view.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    private val doubleTapSlop = ViewConfiguration.get(view.context).scaledDoubleTapSlop.toFloat()

    // The one-finger zoom: the last tap's lift, and the finger that is down now.
    private var tapUpMs = Long.MIN_VALUE / 2
    private var tapX = 0f
    private var tapY = 0f
    private var downMs = 0L
    private var downX = 0f
    private var downY = 0f
    private var tapping = false // one finger down that has not moved past the touch slop
    private var quickArmed = false
    private var lastY = 0f
    // MapLibre was handed a cancel for this touch: every event up to the last lift is ours.
    private var owned = false

    private val focal = PointF()

    // Dials, read when a zoom begins.
    private var quickPxPerLevel = 1f
    private var quickDeadPx = 0f

    private var target = 0.0 // the camera zoom plus the pending zoom
    private var framePosted = false
    private val frame = Choreographer.FrameCallback { step() }

    private val velocity = VelocityTracker.obtain()
    private val driver = Scroller(view.context, null, false) // no flywheel: a new fling never adds to the last
    private val flingPxPerLevel = FLING_LEVEL_OF_SCREEN * view.resources.displayMetrics.heightPixels
    private var flinging = false
    private var lastFraction = 0f
    private var flingPanX = 0f // the fling's whole travel, in screen px and zoom levels
    private var flingPanY = 0f
    private var flingZoom = 0.0
    private var zoomActive = false // onZoomBegin was told and onZoomEnd is owed

    // What this touch did, for the pan fling at the last lift.
    private var panned = false
    private var liftMs = 0L
    private var snapVx = 0f
    private var snapVy = 0f
    private var hasSnap = false

    init {
        map.uiSettings.isFlingVelocityAnimationEnabled = false
    }

    /** Puts MapLibre's own zoom gestures back. */
    fun release() {
        stopFrames()
        velocity.recycle()
        mode = Mode.IDLE
        map.uiSettings.isFlingVelocityAnimationEnabled = true
        gestures.shoveGestureDetector.isEnabled = true
        gestures.multiFingerTapGestureDetector.isEnabled = true
    }

    /** True when the event is taken and MapLibre must not see it. */
    fun onTouch(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) velocity.clear()
        velocity.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (mode == Mode.SETTLE) end() // a touch stops the fling
                // A zoom set these aside until its fingers lifted.
                gestures.shoveGestureDetector.isEnabled = true
                gestures.multiFingerTapGestureDetector.isEnabled = true
                owned = false
                panned = false
                liftMs = 0L; hasSnap = false
                downMs = ev.eventTime; downX = ev.x; downY = ev.y
                tapping = true
                quickArmed = zoomAllowed() &&
                    ev.eventTime - tapUpMs <= ViewConfiguration.getDoubleTapTimeout() &&
                    hypot(ev.x - tapX, ev.y - tapY) <= doubleTapSlop
                if (quickArmed) quickDeadPx = (AppTune.value("quickZoomDeadDp", QUICK_DEAD_DP.toDouble()).coerceIn(0.0, 80.0).toFloat() * density).roundToInt().toFloat()
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                tapping = false
                quickArmed = false
                if (owned) {
                    if (mode == Mode.QUICK) lift()
                    return true
                }
                liftMs = 0L
                if (mode == Mode.SETTLE) end()
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (tapping && hypot(ev.x - downX, ev.y - downY) > touchSlop) tapping = false
                if (!owned && gestures.moveGestureDetector.isInProgress) panned = true
                when {
                    owned -> if (mode == Mode.QUICK) quickMove(ev)
                    ev.pointerCount >= 2 -> {}
                    quickArmed && abs(ev.y - downY).roundToInt() > maxOf(touchSlop, quickDeadPx) -> startQuick(ev)
                }
                return owned
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (owned) return true
                liftMs = ev.eventTime
                averageVelocity(ev).let { (vx, vy) -> snapVx = vx; snapVy = vy; hasSnap = true } // the lifting finger counts
                return false
            }
            MotionEvent.ACTION_UP -> {
                val took = owned
                owned = false
                if (!took && gestures.moveGestureDetector.isInProgress) panned = true // a flick of a few events
                var zoomSpeed = 0.0
                if (mode == Mode.QUICK) {
                    velocity.computeCurrentVelocity(1000)
                    zoomSpeed = quickLevelsPerHeight() * velocity.getYVelocity(ev.getPointerId(0)) / view.height
                    focal.set(view.width / 2f, view.height / 2f)
                }
                val (panVx, panVy) = if (!took && panned && map.uiSettings.isScrollGesturesEnabled && allowsFling(ev.eventTime)) {
                    if (hasSnap && ev.eventTime <= liftMs + LIFT_SNAPSHOT_MS) snapVx to snapVy else averageVelocity(ev)
                } else 0f to 0f
                if (mode == Mode.QUICK) lift()
                fling(panVx, panVy, zoomSpeed)
                // A single tap arms the one-finger zoom for the next touch. The second tap of a
                // double tap does not, or a third tap would arm it again.
                tapUpMs = if (tapping && !quickArmed && !took &&
                    ev.eventTime - downMs < ViewConfiguration.getLongPressTimeout()
                ) ev.eventTime else Long.MIN_VALUE / 2
                tapX = ev.x; tapY = ev.y
                tapping = false
                quickArmed = false
                return took
            }
            MotionEvent.ACTION_CANCEL -> {
                val took = owned
                owned = false
                if (mode == Mode.QUICK) lift()
                tapUpMs = Long.MIN_VALUE / 2
                tapping = false
                quickArmed = false
                return took
            }
        }
        return owned
    }

    private fun zoomAllowed() = map.uiSettings.isZoomGesturesEnabled

    private fun quickLevelsPerHeight() = AppTune.value("quickZoomPerHeight", QUICK_LEVELS_PER_HEIGHT).coerceIn(1.0, 10.0)

    private fun startQuick(ev: MotionEvent) {
        owned = true
        val cancel = MotionEvent.obtain(ev)
        cancel.action = MotionEvent.ACTION_CANCEL
        view.onTouchEvent(cancel)
        cancel.recycle()
        focal.set(view.width / 2f, view.height / 2f)
        lastY = ev.y // the zoom counts from where the dead zone was crossed
        begin()
    }

    private fun quickMove(ev: MotionEvent) {
        zoomBy(((ev.y - lastY) / quickPxPerLevel).toDouble())
        lastY = ev.y
    }

    private fun begin() {
        mode = Mode.QUICK
        quickPxPerLevel = view.height / quickLevelsPerHeight().toFloat()
        gestures.shoveGestureDetector.isEnabled = false
        gestures.multiFingerTapGestureDetector.isEnabled = false
        if (!gestures.moveGestureDetector.isInProgress) map.cancelTransitions()
        target = map.zoom
        zoomActive = true
        listener.onZoomBegin()
    }

    private fun zoomBy(levels: Double) {
        if (levels == 0.0 || levels.isNaN()) return
        target = (target + levels).coerceIn(map.minZoomLevel, map.maxZoomLevel)
        postFrame()
    }

    /** The finger is up: finish the pending zoom. */
    private fun lift() {
        mode = Mode.SETTLE
        postFrame()
    }

    /** The fingers' average velocity in px a second, uncapped. */
    private fun averageVelocity(ev: MotionEvent): Pair<Float, Float> {
        velocity.computeCurrentVelocity(1000)
        var vx = 0f
        var vy = 0f
        for (i in 0 until ev.pointerCount) {
            val id = ev.getPointerId(i)
            vx += velocity.getXVelocity(id); vy += velocity.getYVelocity(id)
        }
        return vx / ev.pointerCount to vy / ev.pointerCount
    }

    /** Where a Scroller fling at [v] px a second, held to [min]..[max], comes to rest. */
    private fun flingDistance(v: Int, min: Int, max: Int): Int =
        Scroller(view.context, null, false).run { fling(0, 0, v, 0, min, max, 0, 0); finalX }

    /** One fling for the pan ([panVx], [panVy], the fingers' px a second) and the zoom ([zoomSpeed] levels a second). */
    private fun fling(panVx: Float, panVy: Float, zoomSpeed: Double) {
        var vx = panVx
        var vy = panVy
        var vz = zoomSpeed
        if (abs(vz) > FLING_MAX_LEVELS_PER_S) {
            val k = FLING_MAX_LEVELS_PER_S / abs(vz)
            vx *= k.toFloat(); vy *= k.toFloat(); vz *= k
        }
        val panSpeed = hypot(vx, vy).roundToInt()
        val zoomPx = (vz * flingPxPerLevel).roundToInt()
        if (panSpeed == 0 && zoomPx == 0) return
        val zoomMax = (FLING_MAX_LEVELS * flingPxPerLevel).toInt()
        val panTravel = if (panSpeed == 0) 0 else flingDistance(panSpeed, Int.MIN_VALUE, Int.MAX_VALUE)
        flingPanX = if (panSpeed == 0) 0f else panTravel * vx / panSpeed
        flingPanY = if (panSpeed == 0) 0f else panTravel * vy / panSpeed
        flingZoom = if (zoomPx == 0) 0.0 else flingDistance(zoomPx, -zoomMax, zoomMax) / flingPxPerLevel.toDouble()
        if (mode == Mode.IDLE) target = map.zoom
        mode = Mode.SETTLE
        driver.forceFinished(true)
        if (panSpeed >= abs(zoomPx)) driver.fling(0, 0, panSpeed, 0, Int.MIN_VALUE, Int.MAX_VALUE, 0, 0)
        else driver.fling(0, 0, abs(zoomPx), 0, 0, zoomMax, 0, 0)
        lastFraction = 0f
        flinging = true
        postFrame()
    }

    private fun postFrame() {
        if (framePosted) return
        framePosted = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun stopFrames() {
        if (flinging) { driver.forceFinished(true); flinging = false }
        Choreographer.getInstance().removeFrameCallback(frame)
        framePosted = false
    }

    /** One frame: advance the fling, then hand the camera its share of the pending zoom. */
    private fun step() {
        framePosted = false
        if (mode == Mode.IDLE) return
        if (flinging) {
            if (driver.computeScrollOffset()) {
                val fraction = if (driver.finalX == 0) 1f else driver.currX.toFloat() / driver.finalX
                val d = fraction - lastFraction
                lastFraction = fraction
                if (flingPanX != 0f || flingPanY != 0f) map.scrollBy(flingPanX * d, flingPanY * d)
                if (flingZoom != 0.0) target = (target + flingZoom * d).coerceIn(map.minZoomLevel, map.maxZoomLevel)
            } else flinging = false
        }
        val z = map.zoom
        val a = target - z
        if (abs(a) > SETTLED_LEVELS) {
            val move = when {
                flinging || abs(a) <= SNAP_LEVELS -> a
                a < 0 -> maxOf(a, -DRAIN_GAIN * a * a)
                else -> minOf(a, DRAIN_GAIN * a * a)
            }
            map.setZoom(z + move, focal, 0)
            listener.onZoom()
        }
        when {
            flinging || abs(a) > SETTLED_LEVELS -> postFrame()
            mode == Mode.SETTLE -> end()
            // else the finger is holding still: the next move posts a frame
        }
    }

    private fun end() {
        stopFrames()
        mode = Mode.IDLE
        if (zoomActive) { zoomActive = false; listener.onZoomEnd() }
        listener.onSettle()
        runCatching { map.moveCamera(CameraUpdateFactory.zoomBy(SETTLE_ZOOM)) }
    }

    private companion object {
        /** One-finger zoom levels per map height of drag. Google Maps measures the same on a 1,080 x
         *  2,340 px phone at 480 dpi (0.168 to 0.170 levels per 100 px while the finger moves, Davis
         *  at z15), at any drag speed from 0.25 to 2.5 s per 800 px and from z11 to z15. Dial
         *  `quickZoomPerHeight`. */
        const val QUICK_LEVELS_PER_HEIGHT = 4.0
        /** Drag before the one-finger zoom starts. Google Maps on the same phone ignores the first
         *  65 px. Dial `quickZoomDeadDp`. */
        const val QUICK_DEAD_DP = 20f
        /** The share of the pending zoom `a` a frame takes: `min(|a|, DRAIN_GAIN a^2)`. */
        const val DRAIN_GAIN = 10.0
        /** A pending zoom this small is taken whole; at 10 a^2 a frame its tail would crawl. */
        const val SNAP_LEVELS = 0.002
        const val SETTLED_LEVELS = 0.0005
        /** The fling counts this share of the screen height as one zoom level. */
        const val FLING_LEVEL_OF_SCREEN = 0.125f
        const val FLING_MAX_LEVELS_PER_S = 15.0
        const val FLING_MAX_LEVELS = 4
        /** A several-finger release takes the velocity from the first lift when the last follows within this. */
        const val LIFT_SNAPSHOT_MS = 100L
        /** Small enough not to show, large enough that MapLibre does not drop it as no change. */
        const val SETTLE_ZOOM = 1e-6
    }
}
