package app.vela.ui.map.walker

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
import android.view.View

/**
 * Transparent TextureView the walking person is drawn into on its own GL thread,
 * placed at the same point as the arrow so it cannot swim against the road. A Choreographer
 * callback redraws at display rate while the view is on screen (walking and idle),
 * so the walk phase and the idle breathe advance on real frame time even when the
 * pose feed idles; the callback stops when hidden or backgrounded.
 * Any GL failure sets [failed] and the caller falls back to the 2D puck for the
 * rest of the process.
 */
internal class WalkerGlView(context: Context, private val model: WalkerModel, private val texName: String, private val speedMps: () -> Double) : TextureView(context), TextureView.SurfaceTextureListener {
    private val thread = HandlerThread("VelaWalker").also { it.start() }
    private val gl = Handler(thread.looper)

    @Volatile private var pending: WalkerPose? = null
    @Volatile private var pendingSpeed = 0.0
    private var posted = false
    private val lock = Any()
    private var framesOn = false

    private var egl: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var config: EGLConfig? = null
    private var renderer: WalkerRenderer? = null
    private var width = 0
    private var height = 0

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun setPose(pose: WalkerPose) {
        pending = pose
        pendingSpeed = speedMps()
        updateLoop()
        schedule()
    }

    private fun schedule() {
        synchronized(lock) {
            if (posted) return
            posted = true
        }
        gl.post(drawTask)
    }

    private val drawTask = Runnable {
        synchronized(lock) { posted = false }
        drawNow()
    }

    // Display-rate frames independent of the pose, which does not change standing still: every vsync posts one GL draw, so
    // the walk phase and the idle breathe advance on real frame time. UI thread only.
    private val frameCb = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!shouldRun()) {
                synchronized(lock) { framesOn = false }
                return
            }
            pendingSpeed = speedMps()
            schedule()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun shouldRun(): Boolean {
        if (failed || !isAttachedToWindow || !isShown || !hasWindowFocus()) return false
        return true
    }

    private fun updateLoop() {
        val want = shouldRun()
        synchronized(lock) {
            if (want == framesOn) return
            framesOn = want
        }
        val c = Choreographer.getInstance()
        if (want) c.postFrameCallback(frameCb) else c.removeFrameCallback(frameCb)
    }

    private fun drawNow() {
        val pose = pending ?: return
        val r = renderer ?: return
        if (surface == EGL14.EGL_NO_SURFACE) return
        val speed = pendingSpeed
        if (!EGL14.eglMakeCurrent(egl, surface, surface, ctx)) { fail("makeCurrent ${EGL14.eglGetError()}"); return }
        runCatching { r.draw(pose, speed, SystemClock.uptimeMillis(), width, height) }.onFailure { fail("draw: ${it.message}"); return }
        EGL14.eglSwapBuffers(egl, surface)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateLoop()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        updateLoop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateLoop()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        updateLoop()
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        gl.post {
            width = w; height = h
            if (!initEgl(st)) return@post
            drawNow()
        }
        updateLoop()
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
        gl.post { width = w; height = h; drawNow() }
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        synchronized(lock) { framesOn = false }
        runCatching { Choreographer.getInstance().removeFrameCallback(frameCb) }
        val done = java.util.concurrent.CountDownLatch(1)
        gl.post { releaseEgl(); done.countDown() }
        runCatching { done.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    private fun initEgl(st: SurfaceTexture): Boolean {
        val msaa = if (msaaRefused) 0 else 4
        if (tryInit(st, msaa, 24)) return true
        releaseEgl()
        if (tryInit(st, msaa, 16)) return true
        if (!msaaRefused) {
            msaaRefused = true
            releaseEgl()
            if (tryInit(st, 0, 24)) return true
            releaseEgl()
            if (tryInit(st, 0, 16)) return true
        }
        fail("init: $lastError")
        return false
    }

    private var msaaRefused = false
    private var lastError = ""

    private fun tryInit(st: SurfaceTexture, samples: Int, depth: Int): Boolean = runCatching {
        if (egl == EGL14.EGL_NO_DISPLAY) {
            egl = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            check(EGL14.eglInitialize(egl, v, 0, v, 1)) { "eglInitialize" }
        }
        if (ctx == EGL14.EGL_NO_CONTEXT) {
            config = chooseConfig(samples, depth) ?: error("no EGL config ($samples samples, $depth depth)")
            ctx = EGL14.eglCreateContext(egl, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(ctx != EGL14.EGL_NO_CONTEXT) { "eglCreateContext ${EGL14.eglGetError()}" }
        }
        surface = EGL14.eglCreateWindowSurface(egl, config, st, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface ${EGL14.eglGetError()}" }
        check(EGL14.eglMakeCurrent(egl, surface, surface, ctx)) { "eglMakeCurrent ${EGL14.eglGetError()}" }
        EGL14.eglSwapInterval(egl, 0)
        if (renderer == null) renderer = WalkerRenderer(context.applicationContext, model, texName).also { it.init() }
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

    fun release() {
        synchronized(lock) { framesOn = false }
        runCatching { Choreographer.getInstance().removeFrameCallback(frameCb) }
        gl.removeCallbacksAndMessages(null)
        gl.post { releaseEgl() }
        thread.quitSafely()
    }

    private fun fail(why: String) {
        android.util.Log.w("VelaWalker", "GL walker off, falling back to the 2D puck: $why")
        failed = true
        post { updateLoop() }
        onFailed?.invoke()
    }

    var onFailed: (() -> Unit)? = null

    companion object {
        @Volatile var failed = false
    }
}
