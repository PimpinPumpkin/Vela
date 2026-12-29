package app.vela.ui.map

import android.opengl.EGL14
import android.opengl.EGLExt
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.Choreographer
import android.view.Display
import android.view.Surface
import android.view.SurfaceView
import app.vela.ui.AppTune
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.ceil
import kotlin.math.max
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.renderer.MapRenderer

// MapLibre requests extra frames for fades and label placement. After the frame is presented,
// wait on the render queue for the next camera step, up to WAIT_STEPS so tiles still finish.
// Let synchronous feature queries through. Stamp the presentation time separately to
// absorb variations in draw time (SPEC 4.7, Frame rate).
internal class MapDrawGate {
    private val lock = ReentrantLock()
    private val opened = lock.newCondition()
    private var pending = false // Only the latest camera step can be presented.
    private var querying = false
    private var goNs = System.nanoTime()
    private var stepShowNs = 0L

    // Owned by the render thread. Clear the EGL timestamp after the last paced frame.
    private var showNs = AT_ONCE
    private var stamped = false

    private var drawing = false

    private var phaseNs = 0L
    private var refreshNs = 0L

    private var surfaceView: SurfaceView? = null
    private var askedOf: Surface? = null
    private var askedHz = 0f

    @Volatile private var holdNs = 0L
    private var stepNs = 0L // the drive camera's step
    private var handNs = 0L // a gesture's step, on a map no drive camera moves

    val underHand get() = handNs > 0L

    // Drain any in-flight report before the UI closes its hint session.
    var drew: ((Long) -> Unit)? = null
        set(value) = lock.withLock { field = value }

    fun attach(mapView: MapView): Boolean = runCatching {
        surfaceView = mapView.renderView as? SurfaceView
        // A private field, found by its type: the shrinker renames it.
        val field = MapView::class.java.declaredFields.first { MapRenderer::class.java.isAssignableFrom(it.type) }
        field.isAccessible = true
        val renderer = field.get(mapView) as MapRenderer
        val wait = Runnable { await() }
        // Runs after the frame is drawn and before it is handed to the screen.
        val afterFrame = MapLibreMap.OnFpsChangedListener {
            stamp()
            if (holdNs > 0L) renderer.queueEvent(wait)
        }
        renderer.queueEvent(Runnable { renderer.setOnFpsChangedListener(afterFrame) })
    }.isSuccess

    fun hold(stepNs: Long) {
        this.stepNs = stepNs
        if (stepNs == 0L && askedHz != 0f) askHz(0f)
        setHold()
    }

    fun holdHand(stepNs: Long) {
        handNs = stepNs
        setHold()
    }

    private fun setHold() {
        val interval = when {
            stepNs == 0L -> handNs
            AppTune.on("driveGate", true) -> stepNs
            else -> 0L
        }
        val ns = (interval * WAIT_STEPS).toLong()
        if (ns == holdNs) return
        holdNs = ns
        lock.withLock { opened.signalAll() }
    }

    private fun askHz(hz: Float) {
        if (Build.VERSION.SDK_INT < 30) return
        val surface = surfaceView?.holder?.surface?.takeIf { it.isValid } ?: return
        if (hz == askedHz && surface === askedOf) return
        if (runCatching { surface.setFrameRate(hz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT) }.isSuccess) {
            askedHz = hz
            askedOf = surface
        }
    }

    fun readScreen(display: Display?, hz: Float) {
        if (stepNs > 0L) askHz(AppTune.value("driveScreenHz", SCREEN_HZ).coerceIn(0.0, 240.0).toFloat())
        refreshNs = (1e9 / hz).toLong()
        if (Build.VERSION.SDK_INT >= 33) {
            Choreographer.getInstance().postVsyncCallback { d ->
                phaseNs = d.preferredFrameTimeline.expectedPresentationTimeNanos - d.frameTimeNanos
            }
        } else {
            phaseNs = -(display?.appVsyncOffsetNanos ?: 0L)
        }
    }

    fun stepped(frameNs: Long) {
        if (holdNs == 0L) return
        val roomMs = if (stepNs > 0L) AppTune.value("driveShowMs", SHOW_MS) else AppTune.value("gestureShowMs", HAND_SHOW_MS)
        val roomNs = (roomMs.coerceIn(0.0, 100.0) * 1e6).toLong()
        val lag = if (roomNs > 0L) (if (stepNs > 0L) stepNs else handNs) + roomNs else 0L
        val show = showAtNs(frameNs, phaseNs, refreshNs, lag)
        // Run just after MapLibre hands this camera move to its renderer.
        val msg = Message.obtain(main) { open(show) }
        msg.isAsynchronous = true // a pending layout pass does not hold it
        main.sendMessageAtFrontOfQueue(msg)
    }

    fun open(showAtNs: Long = AT_ONCE) = lock.withLock {
        pending = true
        stepShowNs = showAtNs
        opened.signalAll()
    }

    // Main thread only. The next step cannot arrive while this thread waits for the renderer.
    // A query can land just before await() or during the wait. It never supplies a camera step.
    fun <T> query(block: () -> T): T {
        if (holdNs == 0L) return block()
        lock.withLock { querying = true; opened.signalAll() }
        return try { block() } finally { lock.withLock { querying = false } }
    }

    // Count drawing time against the wait. A step that arrived during drawing is already pending.
    fun await() = lock.withLock {
        if (drawing) drew?.invoke(System.nanoTime() - goNs)
        try {
            while (!pending && !querying) {
                val left = goNs + holdNs - System.nanoTime()
                if (holdNs == 0L || left <= 0L) break
                opened.awaitNanos(left)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        drawing = pending
        showNs = if (drawing) stepShowNs else AT_ONCE
        pending = false
        goNs = System.nanoTime()
    }

    private fun stamp() {
        val at = if (holdNs > 0L) showNs else AT_ONCE
        if (at == AT_ONCE && !stamped) return
        val surface = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        if (surface == null || surface == EGL14.EGL_NO_SURFACE) return
        EGLExt.eglPresentationTimeANDROID(EGL14.eglGetCurrentDisplay(), surface, at)
        stamped = at != AT_ONCE
    }

    companion object {
        const val WAIT_STEPS = 1.5
        const val SHOW_MS = 16.6
        const val HAND_SHOW_MS = 4.0
        const val SCREEN_HZ = 60.0
        const val AT_ONCE = Long.MIN_VALUE // NATIVE_WINDOW_TIMESTAMP_AUTO

        // Target the first refresh after the lag, with half a refresh of tolerance.
        fun showAtNs(frameNs: Long, phaseNs: Long, refreshNs: Long, lagNs: Long): Long {
            if (refreshNs <= 0L || lagNs <= 0L) return AT_ONCE
            val frames = max(0.0, ceil((lagNs - phaseNs).toDouble() / refreshNs - 0.05)).toLong()
            return frameNs + phaseNs + frames * refreshNs - refreshNs / 2
        }

        private val main by lazy { Handler(Looper.getMainLooper()) }
    }
}
