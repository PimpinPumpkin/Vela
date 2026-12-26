package app.vela.ui.map.transit3d

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.widget.FrameLayout

/**
 * The transparent full-map layer every live vehicle is drawn into, on its own GL thread
 * (OpenGL ES 3.0, 4x MSAA where the driver gives it, depth). It is a child of the MapView, above
 * the map's surface and under every Compose control, and never takes a touch (map gestures go
 * straight through to the MapView). The UI thread fills a pooled [T3Frame] and [submit]s it; the
 * GL thread draws the newest one, so a slow frame is dropped, never queued. Never eglTerminate:
 * the default display is shared with the map's own GL thread.
 *
 * Over a SurfaceView map ([surfaceMode]) the layer is a media-overlay SurfaceView: the compositor
 * stacks it between the map and the window, so a vehicle frame costs no redraw of the app's UI
 * (a TextureView redrew the whole window on every vehicle frame, ~120 UI frames a second while a
 * bus moved). Over a TextureView map (texture rendering) a SurfaceView would cover the controls,
 * so the layer is a TextureView like the map.
 */
internal class Transit3dView(context: Context, private val meshes: Array<VehicleMesh?>, val surfaceMode: Boolean) :
    FrameLayout(context), TextureView.SurfaceTextureListener, SurfaceHolder.Callback {
    private val thread = HandlerThread("VelaTransit3d").also { it.start() }
    private val gl = Handler(thread.looper)
    private val lock = Any()
    private val pool = ArrayDeque<T3Frame>().apply { repeat(3) { add(T3Frame()) } }
    private var pending: T3Frame? = null
    private var posted = false

    private var egl: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var config: EGLConfig? = null
    private var renderer: Transit3dRenderer? = null
    @Volatile var surfaceW = 0
        private set
    @Volatile var surfaceH = 0
        private set
    /** True once the GL side has drawn a frame (the GeoJSON vehicles may step aside). */
    @Volatile var ready = false
        private set
    @Volatile private var released = false
    /** A GL failure: nothing more is drawn by this view (the controller removes it). */
    @Volatile private var dead = false

    var onFailed: ((String) -> Unit)? = null

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val content = if (surfaceMode) {
            SurfaceView(context).apply {
                setZOrderMediaOverlay(true)
                holder.setFormat(PixelFormat.TRANSLUCENT)
                holder.addCallback(this@Transit3dView)
            }
        } else {
            TextureView(context).apply { isOpaque = false; surfaceTextureListener = this@Transit3dView }
        }
        content.isClickable = false
        content.isFocusable = false
        content.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** A free frame to fill (UI thread), or null when the GL thread still holds all three. */
    fun obtain(): T3Frame? = synchronized(lock) { pool.removeFirstOrNull() }?.also { it.reset() }

    /** Hands a filled frame to the GL thread; an older pending one goes back to the pool. */
    fun submit(f: T3Frame) {
        val post: Boolean
        synchronized(lock) {
            pending?.let { pool.addLast(it) }
            pending = f
            post = !posted
            posted = true
        }
        if (post) gl.post(drawTask)
    }

    /** Returns a frame that was obtained but not submitted. */
    fun giveBack(f: T3Frame) { synchronized(lock) { pool.addLast(f) } }

    private val drawTask = Runnable {
        val f: T3Frame?
        synchronized(lock) { posted = false; f = pending; pending = null }
        if (f != null) {
            try { drawNow(f) } finally { synchronized(lock) { pool.addLast(f) } }
        }
    }

    private fun drawNow(f: T3Frame) {
        val r = renderer ?: return
        if (surface == EGL14.EGL_NO_SURFACE || dead || released) return
        if (!EGL14.eglMakeCurrent(egl, surface, surface, ctx)) { fail("makeCurrent ${EGL14.eglGetError()}"); return }
        runCatching { r.draw(f) }.onFailure { fail("draw: ${it.message}"); return }
        if (!EGL14.eglSwapBuffers(egl, surface)) { fail("swap ${EGL14.eglGetError()}"); return }
        if (!released) ready = true
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = surfaceUp(st, w, h)

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) { surfaceW = w; surfaceH = h }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { surfaceDown(); return true }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
        if (surfaceW == w && surfaceH == h && surfaceObj === holder.surface) return
        if (surfaceObj != null) surfaceDown() // a new size or surface: a fresh EGL window surface
        surfaceUp(holder.surface, w, h)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) = surfaceDown()

    /** The SurfaceTexture or Surface the EGL window surface is made on (UI thread). */
    private var surfaceObj: Any? = null

    private fun surfaceUp(win: Any, w: Int, h: Int) {
        surfaceW = w; surfaceH = h
        surfaceObj = win
        gl.post {
            if (released) return@post
            if (!initEgl(win)) return@post
        }
    }

    /** The surface goes away: the GL side lets go of it before this returns (or after 500 ms at worst). */
    private fun surfaceDown() {
        ready = false
        surfaceObj = null
        surfaceW = 0; surfaceH = 0
        val done = java.util.concurrent.CountDownLatch(1)
        // After release() the GL thread is gone and the post is refused: nothing to wait for (it used to stall the UI thread 500 ms).
        if (gl.post { releaseEgl(); done.countDown() }) runCatching { done.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    private var lastError = ""

    private fun initEgl(st: Any): Boolean {
        if (tryInit(st, 4)) return true
        releaseEgl()
        if (tryInit(st, 0)) return true
        fail("init: $lastError")
        return false
    }

    private fun tryInit(st: Any, samples: Int): Boolean = runCatching {
        if (egl == EGL14.EGL_NO_DISPLAY) {
            egl = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            check(EGL14.eglInitialize(egl, v, 0, v, 1)) { "eglInitialize" }
        }
        if (ctx == EGL14.EGL_NO_CONTEXT) {
            config = chooseConfig(samples, 24) ?: chooseConfig(samples, 16) ?: error("no EGL config ($samples samples)")
            ctx = EGL14.eglCreateContext(egl, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            check(ctx != EGL14.EGL_NO_CONTEXT) { "eglCreateContext ${EGL14.eglGetError()}" }
        }
        surface = EGL14.eglCreateWindowSurface(egl, config, st, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface ${EGL14.eglGetError()}" }
        check(EGL14.eglMakeCurrent(egl, surface, surface, ctx)) { "eglMakeCurrent ${EGL14.eglGetError()}" }
        EGL14.eglSwapInterval(egl, 0)
        if (renderer == null) renderer = Transit3dRenderer(meshes).also { it.init() }
        android.util.Log.i("VelaTransit3d", "GL up: samples=$samples surface=${if (surfaceMode) "SurfaceView" else "TextureView"} ${android.opengl.GLES30.glGetString(android.opengl.GLES30.GL_RENDERER)}")
        Transit3d.gpuUp(android.opengl.GLES30.glGetString(android.opengl.GLES30.GL_RENDERER))
        true
    }.getOrElse { lastError = it.message.orEmpty(); false }

    private fun chooseConfig(samples: Int, depth: Int): EGLConfig? {
        val attrs = mutableListOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, depth, EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */,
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
        ready = false
        if (egl == EGL14.EGL_NO_DISPLAY) return
        if (surface != EGL14.EGL_NO_SURFACE && ctx != EGL14.EGL_NO_CONTEXT) {
            runCatching { if (EGL14.eglMakeCurrent(egl, surface, surface, ctx)) renderer?.release() }
        }
        renderer = null
        EGL14.eglMakeCurrent(egl, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) { EGL14.eglDestroySurface(egl, surface); surface = EGL14.EGL_NO_SURFACE }
        if (ctx != EGL14.EGL_NO_CONTEXT) { EGL14.eglDestroyContext(egl, ctx); ctx = EGL14.EGL_NO_CONTEXT }
    }

    /** Ends the GL thread; called when the view leaves the MapView. */
    fun release() {
        released = true
        ready = false
        gl.removeCallbacksAndMessages(null)
        gl.post { releaseEgl(); runCatching { EGL14.eglReleaseThread() } }
        thread.quitSafely()
    }

    private fun fail(why: String) {
        if (dead) return
        dead = true
        android.util.Log.w("VelaTransit3d", "3D vehicles off, the flat vehicles take over: $why")
        ready = false
        android.os.Handler(android.os.Looper.getMainLooper()).post { onFailed?.invoke(why) }
    }
}
