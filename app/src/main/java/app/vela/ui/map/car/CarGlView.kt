package app.vela.ui.map.car

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Choreographer
import android.view.TextureView

/**
 * A transparent TextureView the car is drawn into by [CarRenderer] on its own GL thread. Compose
 * places the view (a graphicsLayer translation written in the same frame as the map camera, the
 * same mechanism the flat puck overlay uses, so the car cannot swim against the road); this view
 * only redraws when the pose or the lights change, plus every vsync while CarDynamics needs
 * motion frames, coalescing to the newest pose. A TextureView,
 * not a SurfaceView, so the car composites under the nav chrome like any other view.
 *
 * Any GL failure (no ES 2 context, a shader the driver refuses) sets [failed]: the caller then draws the
 * simple car instead, for the rest of the process.
 */
class CarGlView(context: Context, private val model: CarModel, private val paint: CarPaint) : TextureView(context), TextureView.SurfaceTextureListener {
    private val thread = HandlerThread("VelaCar3d").also { it.start() }
    private val gl = Handler(thread.looper)

    @Volatile private var pending: CarPose? = null
    private var drawn: CarPose? = null
    private var drawnLights: CarLights? = null
    /** The headlights' level, eased toward on/off over [GLOW_FADE_MS] so they come on at dusk. */
    private var glow = -1f
    private var glowAtMs = 0L

    // The ONLY way to a draw: one Choreographer callback (UI thread) forwarding to the GL thread.
    // A new pose, a size change or a lights timer wakes it; every wake before the next vsync shares
    // one callback, and it re-arms itself each vsync only while CarDynamics.needsFrames() holds. So
    // the car draws at most once per display frame and not at all while nothing changes.
    private val choreographer: Choreographer = Choreographer.getInstance()
    private val sched = CarDrawScheduler()
    private val drawTask = Runnable { drawNow() }
    private val frameCallback = Choreographer.FrameCallback {
        if (sched.onVsync()) gl.post(drawTask)
    }

    private fun wake() {
        if (sched.wake()) choreographer.postFrameCallback(frameCallback)
    }

    private var egl: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var config: EGLConfig? = null
    private var renderer: CarRenderer? = null
    private var width = 0
    private var height = 0

    init {
        isOpaque = false
        isClickable = false
        isLongClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        surfaceTextureListener = this
    }

    /** Never intercept touches: this TextureView sits over MapView and must pass all pan/zoom/rotate gestures through. */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean = false
    override fun onTouchEvent(event: android.view.MotionEvent?): Boolean = false

    /** Called from the UI thread with the newest pose; the next vsync draws the newest one. */
    fun setPose(pose: CarPose) {
        pending = pose
        wake()
    }

    private fun drawNow() {
        val pose = pending ?: return
        val r = renderer ?: return
        if (surface == EGL14.EGL_NO_SURFACE) return
        val lights = CarLightsState.current
        val now = SystemClock.uptimeMillis()
        val target = if (lights.headlights) 1f else 0f
        if (glow < 0f) glow = target
        val fading = glow != target
        if (fading) {
            val step = (now - glowAtMs).coerceIn(0L, 100L) / GLOW_FADE_MS.toFloat()
            glow = if (glow < target) (glow + step).coerceAtMost(target) else (glow - step).coerceAtLeast(target)
        }
        glowAtMs = now
        // Spinning wheels and a settling suspension need frames of their own.
        val animating = CarDynamics.needsFrames()
        if (!fading && !animating && pose == drawn && lights == drawnLights) {
            settle(false)
            return
        }
        if (!EGL14.eglMakeCurrent(egl, surface, surface, ctx)) { fail("makeCurrent ${EGL14.eglGetError()}"); return }
        runCatching { r.draw(pose, lights, glow, width, height) }.onFailure { fail("draw: ${it.message}"); return }
        EGL14.eglSwapBuffers(egl, surface)
        drawn = pose; drawnLights = lights
        // Fading headlights and motion ask for the next vsync; a parked car asks for nothing.
        settle(glow != target || animating)
    }

    /** Tells the scheduler whether the next vsync must draw too; posts the callback when it says so. */
    private fun settle(animating: Boolean) {
        if (sched.settle(animating)) choreographer.postFrameCallback(frameCallback)
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        gl.post {
            width = w; height = h
            if (!initEgl(st)) return@post
            drawn = null
            wake()
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
        gl.post { width = w; height = h; drawn = null; wake() }
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        // Tear down on the GL thread and wait, so the texture is not released under a draw.
        val done = java.util.concurrent.CountDownLatch(1)
        gl.post { releaseEgl(); done.countDown() }
        runCatching { done.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    private fun initEgl(st: SurfaceTexture): Boolean {
        // Four-sample MSAA where the driver gives it to a window surface, plain otherwise.
        // Depth 24 bits, 16 where the driver refuses a 24-bit config.
        if (tryInit(st, if (msaaRefused) 0 else 4)) return true
        if (!msaaRefused) {
            msaaRefused = true
            releaseEgl()
            if (tryInit(st, 0)) return true
        }
        fail("init: ${lastError}")
        return false
    }

    private var msaaRefused = false
    private var lastError = ""

    private fun tryInit(st: SurfaceTexture, samples: Int): Boolean = runCatching {
        if (egl == EGL14.EGL_NO_DISPLAY) {
            egl = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            check(EGL14.eglInitialize(egl, v, 0, v, 1)) { "eglInitialize" }
        }
        if (ctx == EGL14.EGL_NO_CONTEXT) {
            config = chooseConfig(samples, 24) ?: chooseConfig(samples, 16)
                ?: error("no EGL config ($samples samples)")
            ctx = EGL14.eglCreateContext(egl, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(ctx != EGL14.EGL_NO_CONTEXT) { "eglCreateContext ${EGL14.eglGetError()}" }
        }
        surface = EGL14.eglCreateWindowSurface(egl, config, st, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface ${EGL14.eglGetError()}" }
        check(EGL14.eglMakeCurrent(egl, surface, surface, ctx)) { "eglMakeCurrent ${EGL14.eglGetError()}" }
        EGL14.eglSwapInterval(egl, 0)
        if (renderer == null) renderer = CarRenderer(model, paint).also { it.init() }
        true
    }.getOrElse { lastError = it.message.orEmpty(); false }

    private fun chooseConfig(samples: Int, depth: Int): EGLConfig? {
        val attrs = mutableListOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, depth, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
        )
        if (samples > 0) attrs += listOf(EGL14.EGL_SAMPLE_BUFFERS, 1, EGL14.EGL_SAMPLES, samples)
        attrs += EGL14.EGL_NONE
        val out = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        val ok = EGL14.eglChooseConfig(egl, attrs.toIntArray(), 0, out, 0, 1, n, 0)
        return if (ok && n[0] > 0) out[0] else null
    }

    /** Drops the surface, the context and the renderer. Never eglTerminate: the default
     *  display is shared with the map's own GL thread in this process. */
    private fun releaseEgl() {
        if (egl == EGL14.EGL_NO_DISPLAY) return
        if (surface != EGL14.EGL_NO_SURFACE && ctx != EGL14.EGL_NO_CONTEXT) {
            runCatching { if (EGL14.eglMakeCurrent(egl, surface, surface, ctx)) renderer?.release() }
        }
        renderer = null
        EGL14.eglMakeCurrent(egl, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) { EGL14.eglDestroySurface(egl, surface); surface = EGL14.EGL_NO_SURFACE }
        if (ctx != EGL14.EGL_NO_CONTEXT) { EGL14.eglDestroyContext(egl, ctx); ctx = EGL14.EGL_NO_CONTEXT }
    }

    /** Ends the GL thread; called when Compose releases the view. */
    fun release() {
        choreographer.removeFrameCallback(frameCallback)
        sched.reset()
        gl.removeCallbacksAndMessages(null)
        gl.post { releaseEgl() }
        thread.quitSafely()
    }

    private fun fail(why: String) {
        android.util.Log.w("VelaCar3d", "detailed car off, drawing the simple one: $why")
        failed = true
        onFailed?.invoke()
    }

    /** Set by the overlay to switch to the simple car on the UI thread. */
    var onFailed: (() -> Unit)? = null

    companion object {
        /** A GL failure anywhere turns the GL car off for the rest of the process. */
        @Volatile var failed = false
        /** The headlights come on (and go off) over this long. */
        const val GLOW_FADE_MS = 1200L
    }
}
