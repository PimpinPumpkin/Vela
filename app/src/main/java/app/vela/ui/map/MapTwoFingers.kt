package app.vela.ui.map

import android.animation.ValueAnimator
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.MotionEvent
import android.view.VelocityTracker
import org.maplibre.android.gestures.MoveGestureDetector
import org.maplibre.android.gestures.MultiFingerTapGestureDetector
import org.maplibre.android.gestures.RotateGestureDetector
import org.maplibre.android.gestures.ShoveGestureDetector
import org.maplibre.android.gestures.StandardScaleGestureDetector
import org.maplibre.android.gestures.engineMoves
import org.maplibre.android.gestures.engineRotates
import org.maplibre.android.gestures.engineScales
import org.maplibre.android.gestures.engineShoves
import org.maplibre.android.gestures.engineTwoFingerTaps
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln

/** The curves of [MapTwoFingers], free of Android. The numbers were read from recorded gestures on a 720 x 1,604 px phone of density 1.75. */
internal object TwoFingerMath {
    /** A two-finger tap: one level out in this time. */
    const val TAP_MS = 300

    /** Zoom progress of a tap at each tenth of [TAP_MS]. */
    private val TAP_CURVE = doubleArrayOf(0.0, .09, .28, .56, .76, .83, .91, .95, .97, .99, 1.0)

    /**
     * Pinch release: the zoom goes on by velocity (levels a second) x [PINCH_GAIN_S], at most [PINCH_MAX_LEVELS], in [PINCH_MS]
     * along 1 - (1 - t)^[PINCH_POWER]. Fitted to one fast pinch: 20.2 levels a second went on by 3.08 levels.
     */
    const val PINCH_GAIN_S = 0.1525
    const val PINCH_MS = 760
    const val PINCH_POWER = 2.5
    const val PINCH_MAX_LEVELS = 3.1 // nothing faster was measured
    const val PINCH_MIN_LEVELS_S = 1.0 // slower than this the fingers had stopped

    /** Two-finger tilt, degrees per dp of travel. MapLibre's own rate is [ENGINE_TILT] per px, so it differed by screen density. */
    const val TILT_PER_DP = 0.4375f
    private const val ENGINE_TILT = 0.1f
    fun tiltGain(density: Float): Float = TILT_PER_DP / (ENGINE_TILT * density)

    /** After a pinch, twist or tilt the last finger must drag alone this long before its lift can throw the map. */
    const val ALONE_MS = 100L

    fun tapProgress(f: Double): Double {
        val x = f.coerceIn(0.0, 1.0) * 10.0
        val i = x.toInt().coerceAtMost(9)
        val t = x - i
        val c = TAP_CURVE
        val m0 = if (i == 0) 0.0 else (c[i + 1] - c[i - 1]) / 2.0
        val m1 = if (i == 9) 0.0 else (c[i + 2] - c[i]) / 2.0
        val u = 1.0 - t
        return c[i] * (1 + 2 * t) * u * u + m0 * t * u * u + c[i + 1] * t * t * (3 - 2 * t) - m1 * t * t * u
    }

    fun pinchProgress(f: Double): Double = 1.0 - Math.pow(1.0 - f.coerceIn(0.0, 1.0), PINCH_POWER)

    /** Levels a pinch goes on by after a release at [levelsPerS]; 0 = none. */
    fun pinchLevels(levelsPerS: Double): Double =
        if (abs(levelsPerS) < PINCH_MIN_LEVELS_S) 0.0 else (levelsPerS * PINCH_GAIN_S).coerceIn(-PINCH_MAX_LEVELS, PINCH_MAX_LEVELS)

    /** Zoom velocity (levels a second) of two fingers [dx], [dy] apart that move at [dvx], [dvy] px/s relative to each other. */
    fun zoomVelocity(dx: Double, dy: Double, dvx: Double, dvy: Double): Double {
        val span2 = dx * dx + dy * dy
        return if (span2 < 1.0) 0.0 else (dx * dvx + dy * dvy) / (span2 * ln(2.0))
    }

    fun flingAllowed(twoFingerGesture: Boolean, sinceLiftMs: Long): Boolean = !twoFingerGesture || sinceLiftMs >= ALONE_MS
}

/**
 * What two fingers mean: zoom or turn, whichever the fingers do more of after 8 dp. A zoom locks the turn out, a turn locks the zoom
 * out until the twist rests. Both need some speed, taken over the 8 dp and not between two touch events, so the same movement always
 * does the same.
 * While the map follows the dot, a twist needs no speed, but beside a spread it does nothing before 40 degrees; the zoom starts at 14 dp.
 *
 * Travel is per finger, half of what the two change toward each other, and counted from the start of a leg: a new leg begins whenever the
 * fingers went 8 dp and that was no start, so a later pinch does not have to outweigh all that came before.
 */
internal class TwoFingers(private val dp: Float) {
    var known = false // false: not two fingers, or their start was not seen
        private set
    var following = false // the camera follows the dot
    var mayTurn = true // false: "Keep north up", so any spread is a zoom
    var zooming = false
        private set
    var turning = false
        private set
    private var aimed = false // the first 8 dp were a zoom's
    var travel = 0f // of the middle, since they came down
        private set
    private var change = 0f // how far one moved against the other since then
    private val from = FloatArray(4) // x, y, x, y
    private val leg = FloatArray(4)
    private var legMs = 0L // the leg's first real move ...
    private var legTurn = 0f // ... and the angle and
    private var legGrowth = 0f // the logarithm of the spread there

    fun lost() { known = false; zooming = false; turning = false; aimed = false }

    fun down(ax: Float, ay: Float, bx: Float, by: Float, ms: Long) {
        lost()
        known = true
        newLeg(ax, ay, bx, by, ms)
        leg.copyInto(from)
        travel = 0f
        change = 0f
    }

    private fun newLeg(ax: Float, ay: Float, bx: Float, by: Float, ms: Long) {
        leg[0] = ax; leg[1] = ay; leg[2] = bx; leg[3] = by
        legMs = ms
        legTurn = 0f
        legGrowth = 0f
    }

    private fun span(p: FloatArray): Float = hypot(p[2] - p[0], p[3] - p[1]).coerceAtLeast(1f)

    /** Radians from the fingers' line at [p] to [dx], [dy]. */
    private fun turned(p: FloatArray, dx: Float, dy: Float): Float {
        val x = p[2] - p[0]
        val y = p[3] - p[1]
        return abs(atan2(x * dy - y * dx, x * dx + y * dy))
    }

    private fun middle(p: FloatArray, ax: Float, ay: Float, bx: Float, by: Float): Float = hypot(ax + bx - p[0] - p[2], ay + by - p[1] - p[3]) / 2

    fun move(ax: Float, ay: Float, bx: Float, by: Float, ms: Long) {
        val dx = bx - ax
        val dy = by - ay
        val now = hypot(dx, dy).coerceAtLeast(1f)
        travel = middle(from, ax, ay, bx, by)
        change = hypot(dx - from[2] + from[0], dy - from[3] + from[1])
        val whole = turned(from, dx, dy)
        val late = mayTurn && following && whole >= LATE_RAD
        if (zooming) { turning = turning || late; return }
        val span = span(leg)
        val spread = abs(now - span) / 2
        val round = abs((leg[2] - leg[0]) * dy - (leg[3] - leg[1]) * dx) / span / 2
        val aUp = ay - leg[1]
        val bUp = by - leg[3]
        // Both fingers up or down is a tilt or a drag, never a zoom. Both sideways may zoom.
        val apart = (if (aUp * bUp > 0f) minOf(abs(aUp), abs(bUp)) else 0f) <= MAX_UP * spread
        if (turning) {
            if (maxOf(spread, round) < REST_DP * dp) return
            zooming = abs(now - span(from)) / 2 >= LATE_DP * dp && round <= MAX_REST * spread && apart
            newLeg(ax, ay, bx, by, ms)
            return
        }
        val along = middle(leg, ax, ay, bx, by)
        val angle = turned(leg, dx, dy)
        val growth = abs(ln(now / span))
        if (maxOf(spread, round, along) < 2 * dp) { legMs = ms; legTurn = angle; legGrowth = growth }
        val least = MIN_PER_MS * (ms - legMs)
        val spreads = spread >= SLOP_DP * dp
        val fast = growth - legGrowth >= least
        aimed = aimed || spreads && fast && (!mayTurn || round <= MAX_ROUND * spread) && apart
        if (aimed) { zooming = !following || spread >= LATE_DP * dp; return }
        val goesRound = round >= SLOP_DP * dp && round > MAX_ROUND * spread
        val twists = if (following) round >= 2 * spread else angle - legTurn >= least
        turning = late || mayTurn && goesRound && twists && (round >= MIN_ROUND * along || whole >= DRAG_RAD)
        val upTogether = aUp * bUp > 0f && minOf(abs(aUp), abs(bUp)) >= SLOP_DP * dp
        if (goesRound || upTogether || spreads && !fast) newLeg(ax, ay, bx, by, ms)
    }

    /** Two fingers that moved [upPx] up or down tilt the map unless they moved nearly as far against each other. */
    fun tilts(upPx: Float): Boolean = change <= 0.8f * abs(upPx)

    private companion object {
        const val SLOP_DP = 8f
        const val LATE_DP = 14f // a zoom while the map follows, or after a turn
        const val MAX_ROUND = 0.72f // a spread of 2.3 times with 40 degrees of twist (.61) zooms, with 50 (.76) it turns
        const val MAX_UP = 0.4f // radius 60 to 260 px over 200 px down (.52) only drags
        const val MIN_ROUND = 0.85f // one finger round the other (1) turns; 45 degrees over a 170 px drag (.69) at first only drags ...
        const val DRAG_RAD = 0.26f // ... and turns from 16 degrees on
        const val LATE_RAD = 0.69f // 39.5 degrees: while following, only a twist past this turns the map beside a spread
        const val MIN_PER_MS = 0.00053f // radians of twist, or the logarithm of the spread, per millisecond
        const val REST_DP = 3f // the twist rests: this much spread ...
        const val MAX_REST = 0.3f // ... with less twist than this beside it
    }
}

/**
 * Two fingers on the map: zoom, turn, both one after the other, tilt, the two-finger tap, and how a quick pinch glides on. With one
 * finger the map is MapLibre's (drag, double tap) and [MapZoomGestures]' (tap and drag, fling).
 *
 * It wraps the listeners MapLibre put on its own gesture detectors: [TwoFingers] decides whether a pinch or a turn begins, and
 * MapLibre moves the camera under the fingers. The glides run on the display's clock, so the system's animator scale does not
 * shorten them, but "Remove animations" lands them at once.
 *
 * While the browse map follows the location dot, the dot is the center of the zoom and of the turn, so it stays where it is on the
 * screen and the follow goes on. Two fingers that drag the map [FOLLOW_DRAG_DP] end the follow.
 */
internal class MapTwoFingers(private val map: MapLibreMap, private val view: MapView, private val host: Host) : Choreographer.FrameCallback {
    interface Host {
        /** Where the followed dot is on the screen; null when the browse camera does not follow it. */
        fun followedDot(): PointF?

        /** Two fingers begin to turn the map, and MapLibre's rotate listeners were not told. */
        fun turnStarted()

        /** A pinch MapLibre's scale listeners were not told of, a two-finger tap or a pinch glide takes the camera. */
        fun zoomStarted()

        /** The glide or the tap moved the zoom. */
        fun zoomed()

        /** ... and gives it back. */
        fun zoomEnded()
    }

    private enum class Glide { NONE, TAP, PINCH }

    private val ui = map.uiSettings
    private val gestures = map.gesturesManager
    private val moves = gestures.engineMoves()
    private val scales = gestures.engineScales()
    private val rotates = gestures.engineRotates()
    private val shoves = gestures.engineShoves()
    private val taps = gestures.engineTwoFingerTaps()
    private val handler = Handler(Looper.getMainLooper())
    private val density = view.resources.displayMetrics.density
    private val tiltGain = TwoFingerMath.tiltGain(density)
    private val hadSpanThreshold = gestures.standardScaleGestureDetector.spanSinceStartThreshold
    private val hadAngleThreshold = gestures.rotateGestureDetector.angleThreshold
    private val hadScaleGlide = ui.isScaleVelocityAnimationEnabled
    private val hadTurnGlide = ui.isRotateVelocityAnimationEnabled

    private var glide = Glide.NONE
    private var framePosted = false
    private var firstFrame = false
    private var startNanos = 0L
    private var writing = false // the camera change in progress is ours
    private var zooming = false // host.zoomStarted without its zoomEnded

    private val focal = PointF()
    private var fromZoom = 0.0
    private var toZoom = 0.0

    private var tracker: VelocityTracker? = null
    private var lifting = false // a second finger is leaving in this very event
    private var liftAtMs = 0L
    private var twoFingerGesture = false
    private val fingers = TwoFingers(density)
    private var midX = 0f
    private var midY = 0f
    private var liftVelocity = 0.0
    private var pendingLevels = 0.0 // a pinch release waiting for the last finger
    private var movesOff = false

    /** The last finger stayed down after a pinch: no glide, and it may drag the map again. */
    private val lastFingerStays = Runnable { dropPending(); dragOn() }

    /** Runs before the idle event MapLibre queued while it handled the same touch event, so a glide is not announced as the end of the gesture. */
    private val stayAwake = Runnable { if (glide != Glide.NONE || pendingLevels != 0.0) announce() }

    /** Called at the start of every camera change, whoever makes it: a flight, the follow, a key press ends the glide. */
    private val otherMove = MapView.OnCameraWillChangeListener {
        if (!writing && glide != Glide.NONE) { glide = Glide.NONE; giveZoom() }
    }

    init {
        ui.isScaleVelocityAnimationEnabled = false
        ui.isRotateVelocityAnimationEnabled = false
        gestures.standardScaleGestureDetector.spanSinceStartThreshold = 4f * density // below any start: TwoFingers decides
        gestures.rotateGestureDetector.angleThreshold = 2f
        gestures.setMoveGestureListener(object : MoveGestureDetector.OnMoveGestureListener by moves {
            override fun onMoveBegin(detector: MoveGestureDetector): Boolean {
                // While following, a pinch that moves the middle a little must not count as a drag first: that ends the follow.
                if (ui.focalPoint != null && detector.pointersCount == 2 && fingers.known && fingers.travel < FOLLOW_DRAG_DP * density) return false
                stop()
                return moves.onMoveBegin(detector)
            }
        })
        gestures.setShoveGestureListener(object : ShoveGestureDetector.OnShoveGestureListener by shoves {
            override fun onShoveBegin(detector: ShoveGestureDetector): Boolean {
                if (fingers.known && !fingers.tilts(detector.getDeltaPixelsSinceStart())) return false
                stop()
                return shoves.onShoveBegin(detector)
            }
            override fun onShove(detector: ShoveGestureDetector, deltaPixelsSinceLast: Float, deltaPixelsSinceStart: Float): Boolean =
                shoves.onShove(detector, deltaPixelsSinceLast * tiltGain, deltaPixelsSinceStart)
        })
        gestures.setRotateGestureListener(object : RotateGestureDetector.OnRotateGestureListener by rotates {
            override fun onRotateBegin(detector: RotateGestureDetector): Boolean {
                if (!fingers.turning) return false
                // MapLibre refuses by the speed between two events, which is noise.
                return rotates.onRotateBegin(detector) || ui.isRotateGesturesEnabled.also { if (it) host.turnStarted() }
            }
        })
        gestures.setStandardScaleGestureListener(object : StandardScaleGestureDetector.StandardOnScaleGestureListener by scales {
            override fun onScaleBegin(detector: StandardScaleGestureDetector): Boolean {
                if (detector.pointersCount < 2) return false // the one-finger zoom is MapZoomGestures'
                stop()
                // MapLibre refuses by the speed between two events here too. Its zoom steps go from event to event, so a late start does not jump.
                val begun = if (!fingers.known) scales.onScaleBegin(detector)
                else fingers.zooming && (scales.onScaleBegin(detector) || ui.isZoomGesturesEnabled.also { if (it) host.zoomStarted() })
                // While following, the pinch zooms about the dot. The fingers' drift must not push the dot aside, or it slides back afterwards.
                if (begun && ui.focalPoint != null) dragOff()
                return begun
            }
            override fun onScaleEnd(detector: StandardScaleGestureDetector, velocityX: Float, velocityY: Float) {
                scales.onScaleEnd(detector, velocityX, velocityY)
                if (!lifting) return
                // Two fingers never leave in one event. What the last one does in between is no drag.
                dragOff()
                handler.postDelayed(lastFingerStays, LAST_FINGER_MS)
                pendingLevels = TwoFingerMath.pinchLevels(liftVelocity)
                if (pendingLevels != 0.0) { takeZoom(); keepAwake() }
            }
        })
        gestures.setMultiFingerTapGestureListener(MultiFingerTapGestureDetector.OnMultiFingerTapGestureListener { _, count ->
            (count == 2 && ui.isZoomGesturesEnabled).also { if (it) zoomTo(Glide.TAP, map.zoom - 1.0, midX, midY) }
        })
        view.addOnCameraWillChangeListener(otherMove)
    }

    /** Puts MapLibre's own two-finger gestures back. */
    fun release() {
        handler.removeCallbacks(lastFingerStays)
        handler.removeCallbacks(stayAwake)
        Choreographer.getInstance().removeFrameCallback(this)
        framePosted = false
        glide = Glide.NONE
        pendingLevels = 0.0
        zooming = false
        dragOn()
        view.removeOnCameraWillChangeListener(otherMove)
        gestures.setMoveGestureListener(moves)
        gestures.setShoveGestureListener(shoves)
        gestures.setRotateGestureListener(rotates)
        gestures.setStandardScaleGestureListener(scales)
        gestures.setMultiFingerTapGestureListener(taps)
        gestures.standardScaleGestureDetector.spanSinceStartThreshold = hadSpanThreshold
        gestures.rotateGestureDetector.angleThreshold = hadAngleThreshold
        ui.isScaleVelocityAnimationEnabled = hadScaleGlide
        ui.isRotateVelocityAnimationEnabled = hadTurnGlide
        ui.focalPoint = null
        tracker?.recycle()
        tracker = null
    }

    /** Whether the lift at [ms] may throw the map: not after a pinch, turn or tilt whose last finger did not drag on alone. */
    fun allowsFling(ms: Long): Boolean = glide == Glide.NONE && TwoFingerMath.flingAllowed(twoFingerGesture, ms - liftAtMs)

    /** Every touch event on the map, before MapLibre handles it. */
    fun onTouch(ev: MotionEvent) {
        if (ev.buttonState != 0 && ev.buttonState != MotionEvent.BUTTON_PRIMARY) return
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            if (glide != Glide.TAP) stop() // a tap's zoom goes on under the next touch
            twoFingerGesture = false
            tracker = tracker?.apply { clear() } ?: VelocityTracker.obtain()
        }
        tracker?.addMovement(ev)
        lifting = false
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                handler.removeCallbacks(lastFingerStays)
                lastFingerStays.run()
                readMiddle(ev)
                fingers.mayTurn = ui.isRotateGesturesEnabled
                if (ev.pointerCount == 2) fingers.down(ev.getX(0), ev.getY(0), ev.getX(1), ev.getY(1), ev.eventTime) else fingers.lost()
                ui.focalPoint = if (ev.pointerCount >= 2) dotInView() else null
                fingers.following = ui.focalPoint != null
            }
            MotionEvent.ACTION_MOVE -> {
                if (ev.pointerCount == 2) {
                    if (fingers.known) fingers.move(ev.getX(0), ev.getY(0), ev.getX(1), ev.getY(1), ev.eventTime)
                    else fingers.down(ev.getX(0), ev.getY(0), ev.getX(1), ev.getY(1), ev.eventTime) // a third finger left
                }
                // A drag ended the follow: from here the map goes with the fingers.
                if (ui.focalPoint != null && host.followedDot() == null) { ui.focalPoint = null; dragOn() }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                lifting = true
                liftAtMs = ev.eventTime
                twoFingerGesture = twoFingerGesture || gestures.standardScaleGestureDetector.isInProgress ||
                    gestures.rotateGestureDetector.isInProgress || gestures.shoveGestureDetector.isInProgress
                readMiddle(ev)
                liftVelocity = readZoomVelocity(ev)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(lastFingerStays)
                val levels = pendingLevels
                pendingLevels = 0.0
                if (levels != 0.0) { if (action == MotionEvent.ACTION_UP) zoomTo(Glide.PINCH, map.zoom + levels, midX, midY) else finish() }
                ui.focalPoint = null
                dragOn()
                tracker?.recycle()
                tracker = null
            }
        }
        if (action != MotionEvent.ACTION_MOVE && glide != Glide.NONE) handler.postAtFrontOfQueue(stayAwake)
    }

    /** Ends whatever runs, where it is. */
    private fun stop() { if (glide != Glide.NONE) finish() else dropPending() }

    private fun zoomTo(kind: Glide, zoom: Double, x: Float, y: Float) {
        dotInView().let { dot -> if (dot != null) focal.set(dot) else focal.set(x, y) }
        fromZoom = map.zoom
        toZoom = zoom.coerceIn(map.minZoomLevel, map.maxZoomLevel)
        takeZoom()
        map.cancelTransitions() // a flight in the air ends here, as under a finger
        glide = kind
        firstFrame = true
        startNanos = System.nanoTime()
        keepAwake()
        if (!ValueAnimator.areAnimatorsEnabled()) { setZoom(toZoom); finish(); return } // "Remove animations"
        postFrame()
    }

    private fun postFrame() {
        if (framePosted) return
        framePosted = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        framePosted = false
        if (glide == Glide.NONE) return
        if (!view.isAttachedToWindow) { glide = Glide.NONE; giveZoom(); return }
        if (firstFrame) { firstFrame = false; startNanos = maxOf(startNanos, frameTimeNanos - 17_000_000L) } // a late first frame does not eat the start
        val ms = if (glide == Glide.TAP) TwoFingerMath.TAP_MS else TwoFingerMath.PINCH_MS
        val f = ((frameTimeNanos - startNanos) / 1e6 / ms).coerceIn(0.0, 1.0)
        val p = if (glide == Glide.TAP) TwoFingerMath.tapProgress(f) else TwoFingerMath.pinchProgress(f)
        setZoom(fromZoom + (toZoom - fromZoom) * p)
        if (glide == Glide.NONE) return
        if (f < 1.0) postFrame() else finish()
    }

    /** The host's part may write the camera too (a drive flattens as it zooms out): that is no other move. */
    private fun setZoom(zoom: Double) { writing = true; map.setZoom(zoom, focal, 0); host.zoomed(); writing = false }

    private fun finish() {
        glide = Glide.NONE
        moves.onMoveEnd(gestures.moveGestureDetector, 0f, 0f) // the camera's idle event
        giveZoom()
    }

    private fun dropPending() { if (pendingLevels != 0.0) { pendingLevels = 0.0; finish() } }

    private fun takeZoom() { if (!zooming) { zooming = true; host.zoomStarted() } }

    private fun giveZoom() { if (zooming) { zooming = false; host.zoomEnded() } }

    private fun keepAwake() { announce(); handler.postAtFrontOfQueue(stayAwake) }

    /** "The user moves the camera", through MapLibre's own drag (it has no other door to that event), by nothing one could see. */
    private fun announce() { writing = true; moves.onMove(gestures.moveGestureDetector, 1e-6f, 0f); writing = false }

    private fun dragOff() { movesOff = true; gestures.moveGestureDetector.isEnabled = false }

    private fun dragOn() { if (movesOff) { movesOff = false; gestures.moveGestureDetector.isEnabled = true } }

    private fun dotInView(): PointF? = host.followedDot()?.takeIf { it.x >= 0f && it.y >= 0f && it.x <= view.width && it.y <= view.height }

    private fun readMiddle(ev: MotionEvent) {
        if (ev.pointerCount != 2) return
        midX = (ev.getX(0) + ev.getX(1)) / 2f
        midY = (ev.getY(0) + ev.getY(1)) / 2f
    }

    private fun readZoomVelocity(ev: MotionEvent): Double {
        val t = tracker ?: return 0.0
        if (ev.pointerCount != 2) return 0.0
        t.computeCurrentVelocity(1000)
        val a = ev.getPointerId(0)
        val b = ev.getPointerId(1)
        return TwoFingerMath.zoomVelocity(
            (ev.getX(1) - ev.getX(0)).toDouble(), (ev.getY(1) - ev.getY(0)).toDouble(),
            (t.getXVelocity(b) - t.getXVelocity(a)).toDouble(), (t.getYVelocity(b) - t.getYVelocity(a)).toDouble(),
        )
    }

    private companion object {
        const val LAST_FINGER_MS = 150L
        const val FOLLOW_DRAG_DP = 22f
    }
}
