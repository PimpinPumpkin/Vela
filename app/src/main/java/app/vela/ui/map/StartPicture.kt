package app.vela.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import app.vela.core.model.LatLng
import org.json.JSONObject
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/**
 * The picture a start opens with, so that the map is whole in the first frame and never builds up piece by piece. The view a plain
 * start opens on (the user in the middle at the opening zoom) is the same from start to start: once it stands it is copied, without
 * the user's dot, and the next start shows the copy over the map, laid where its ground lies now, until the live map has drawn all
 * of its own, a finger touches it, or [LONGEST_MS] is over.
 *
 * Only for the plain map: no link, search, place, route, drive, satellite, traffic, transit or relief; the same look, language,
 * screen size and app version; the user within [MOST_SHIFT] of the screen's width of where it was taken; not older than
 * [MOST_AGE_MS]. One file in the app's cache, gone with "Clear recents" and with Android's "Clear cache".
 */
internal object StartPicture {
    private const val TAG = "VelaStart"
    private const val DIR = "start_view"
    private const val MOST_AGE_MS = 24 * 3_600_000L
    /** The strip a shifted picture leaves open at an edge is no wider than this share of the screen's width. */
    private const val MOST_SHIFT = 0.07
    /** How long the start waits for the file to be read. */
    private const val WAIT_MS = 120L
    /** A picture younger than this is not taken again. */
    private const val RENEW_MS = 30 * 60_000L
    private const val ZOOM_OFF = 0.02
    private const val LONGEST_MS = 5_000L
    /** The picture stays this long after the map's first rest: places and layers added after the style are drawn by then. */
    private const val SETTLE_MS = 400L
    /** The copy for the next start is taken this long after the map's first rest, so that late pins are in it. */
    private const val KEEP_MS = 3_000L
    private const val FADE_MS = 250L
    /** A camera this close (degrees) has not moved, and a tilt or bearing this small is none. */
    private const val SAME_DEG = 1e-7
    private const val NO_TURN = 0.01
    /** So many copies that fail after the view passed, then no more in this process. */
    private const val MOST_TRIES = 3

    /** [at] lay at [x], [y] of the map's surface, at [zoom], north up. */
    class Shot(val key: String, val at: LatLng, val zoom: Double, val x: Float, val y: Float, val takenAt: Long, val map: Bitmap?)

    private val main = Handler(Looper.getMainLooper())
    private var read: CompletableFuture<Shot?>? = null
    private var up: Shot? = null
    private var view: ImageView? = null
    /** No copy is taken (any more) in this process. */
    private var done = false
    private var tries = 0
    /** Why no copy was taken, as last logged. */
    private var said = ""
    /** The zoom this start opened at; none for a start that did not open at the user. */
    private var opening = Double.NaN
    private var liftDue = false
    private var takeDue = false
    /** The map shows nothing but itself, in the look [key] names. Set by [pass]. */
    private var plain = false
    private var key = ""
    private var installedAt = 0L

    /**
     * Everything a copy of the map hangs on beside its place. Read outside the composition's own snapshot: a switch whose holder
     * another thread has made since that snapshot was taken may not be read in it.
     */
    fun keyOf(c: Context, dark: Boolean, amoled: Boolean): String = androidx.compose.runtime.snapshots.Snapshot.global {
        val q = c.resources.configuration
        val d = c.resources.displayMetrics
        "${installed(c)}|$dark|$amoled|${app.vela.ui.MapLook.style.value.key}|${app.vela.ui.MapColors.current()}|${app.vela.ui.AppLocale.effective()}" +
            "|${q.screenWidthDp}x${q.screenHeightDp}|${d.density}|${q.fontScale}|${app.vela.ui.MapPoiPrefs.showPois.value}" +
            "|${app.vela.ui.HouseNumbers.level.value}|${app.vela.ui.MapNames.mode.value}"
    }

    /** A new version of the app may draw another map. */
    private fun installed(c: Context): Long {
        if (installedAt == 0L) installedAt = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime }.getOrDefault(1L)
        return installedAt
    }

    private fun dir(c: Context) = File(c.cacheDir, DIR)

    /** At a plain start of the screen: the picture is read while the rest gets ready. Main thread. */
    fun load(c: Context) {
        val app = c.applicationContext
        val f = CompletableFuture<Shot?>()
        read = f
        opening = Double.NaN
        Thread({
            var got: Shot? = null
            runCatching {
                val j = JSONObject(File(dir(app), "view.json").readText())
                val age = System.currentTimeMillis() - j.getLong("t")
                if (age in 0..MOST_AGE_MS) {
                    val map = BitmapFactory.decodeFile(File(dir(app), "view.img").path, BitmapFactory.Options().apply { inScaled = false })
                    got = Shot(
                        j.getString("key"), LatLng(j.getDouble("lat"), j.getDouble("lng")), j.getDouble("zoom"),
                        j.getDouble("x").toFloat(), j.getDouble("y").toFloat(), j.getLong("t"), map,
                    )
                }
            }
            f.complete(got)
        }, "start-picture").start()
    }

    private fun worldX(lng: Double) = (lng + 180.0) / 360.0
    private fun worldY(lat: Double) = 0.5 - ln(tan(PI / 4 + Math.toRadians(lat) / 2)) / (2 * PI)

    /** Where [to] lies from [from] on a north up map at [zoom], in pixels right and down. */
    internal fun shift(from: LatLng, to: LatLng, zoom: Double, density: Float): FloatArray {
        val world = 512.0 * 2.0.pow(zoom) * density
        return floatArrayOf(((worldX(to.lng) - worldX(from.lng)) * world).toFloat(), ((worldY(to.lat) - worldY(from.lat)) * world).toFloat())
    }

    /** Whether [s] may stand for a start that opens at [at] and [zoom] in the look [key], on a screen [width] wide. */
    internal fun fits(s: Shot, key: String, at: LatLng, zoom: Double, density: Float, width: Int): Boolean =
        s.key == key && abs(s.zoom - zoom) < ZOOM_OFF && shift(s.at, at, zoom, density).let { hypot(it[0], it[1]) } <= width * MOST_SHIFT

    /** Lays the picture over the map view just made, which opens at [at] and [zoom]. Main thread, before the first frame. */
    fun open(mv: MapView, key: String, at: LatLng, zoom: Double) {
        opening = zoom
        val f = read ?: return
        read = null // once a start
        val s = runCatching { f.get(WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull() ?: return
        val map = s.map ?: return
        val dm = mv.resources.displayMetrics
        if (view != null || !fits(s, key, at, zoom, dm.density, dm.widthPixels)) return
        val render = mv.renderView ?: return
        val v = ImageView(mv.context)
        v.scaleType = ImageView.ScaleType.MATRIX // one to one, never stretched
        v.setImageBitmap(map)
        val off = shift(at, s.at, zoom, dm.density)
        v.translationX = off[0]
        v.translationY = off[1]
        v.setOnTouchListener { _, _ -> touched(); false } // the touch itself goes on to the map
        mv.addView(v, mv.indexOfChild(render) + 1, full())
        mv.foreground = null // the plain ground the map view lies under until its first frame would hide the picture
        up = s
        view = v
        done = System.currentTimeMillis() - s.takenAt < RENEW_MS
        main.postDelayed(lift, LONGEST_MS)
        Log.i(TAG, "start picture up, ${(System.currentTimeMillis() - s.takenAt) / 60_000} min old")
    }

    /** Listens to the map under the picture, and takes the next start's copy when it stands. Call once per map. */
    fun watch(mv: MapView, map: MapLibreMap) {
        map.addOnCameraMoveStartedListener { if (it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) touched() }
        map.addOnCameraMoveListener { moved(map) }
        // A still map may say this at every frame its location dot draws: only the first counts.
        mv.addOnDidBecomeIdleListener {
            if (view != null) {
                if (!liftDue) { liftDue = true; main.postDelayed(lift, SETTLE_MS) }
            } else if (!done && !takeDue) {
                takeDue = true
                main.postDelayed({ takeDue = false; if (!mv.isDestroyed) take(mv, map) }, KEEP_MS)
            }
        }
    }

    /** Every pass of the map: whether it shows nothing but itself, and in which look. A picture of another view goes. */
    fun pass(plain: Boolean, key: String) {
        this.plain = plain
        this.key = key
        val s = up ?: return
        if (!plain || key != s.key) lift.run()
    }

    /** A step of the camera under the picture: it stays on its ground; another zoom, a turn or a tilt ends it. */
    private fun moved(map: MapLibreMap) {
        val s = up ?: return
        val v = view ?: return
        val cam = map.cameraPosition
        if (abs(cam.zoom - s.zoom) > ZOOM_OFF || cam.tilt > 0.5 || abs((cam.bearing + 180) % 360 - 180) > 0.5) { lift.run(); return }
        val p = map.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(s.at.lat, s.at.lng))
        if (hypot(p.x - s.x, p.y - s.y) > map.width * 2 * MOST_SHIFT) { lift.run(); return }
        v.translationX = p.x - s.x
        v.translationY = p.y - s.y
    }

    /** A finger on the map: what it shows from now on is not the opening view. */
    private fun touched() {
        done = true
        lift.run()
    }

    private val lift = Runnable {
        liftDue = false
        val v = view ?: return@Runnable
        view = null
        up = null
        v.animate().alpha(0f).setDuration(FADE_MS).withEndAction { (v.parent as? ViewGroup)?.removeView(v); v.setImageDrawable(null) }.start()
    }

    /** What keeps the view on the screen from being copied, or null. [zoomOff]: from the zoom the start opened at (NaN: it did not open on the user). */
    internal fun whyNot(plain: Boolean, keyKnown: Boolean, covered: Boolean, zoomOff: Double, tilt: Double, bearing: Double): String? = when {
        !plain -> "not the plain map"
        !keyKnown -> "no look yet"
        covered -> "a picture is still up"
        zoomOff.isNaN() -> "the start did not open on the user"
        abs(zoomOff) >= ZOOM_OFF -> "not at the opening zoom"
        tilt > NO_TURN -> "tilted"
        abs((bearing + 180) % 360 - 180) > NO_TURN -> "turned"
        else -> null
    }

    private fun skipped(why: String) {
        if (why != said) Log.i(TAG, "start picture not taken: $why")
        said = why
    }

    /**
     * The opening view stands: it is copied for the next start, once a process. The user's dot is off the map for the few frames
     * that takes, under a picture of the map with it, so nothing is seen of it. Only the usual surface view can be copied.
     */
    private fun take(mv: MapView, map: MapLibreMap) {
        if (done) return
        val style = map.style?.takeIf { it.isFullyLoaded } ?: return skipped("the style is not loaded")
        val from = mv.renderView as? SurfaceView ?: return skipped("no surface view")
        val cam = map.cameraPosition
        val at = cam.target ?: return skipped("no camera target")
        whyNot(plain, key.isNotEmpty(), view != null, cam.zoom - opening, cam.tilt, cam.bearing)?.let { return skipped(it) }
        if (from.width <= 0 || !from.holder.surface.isValid) return skipped("the surface is not up")
        if (++tries >= MOST_TRIES) done = true
        val where = LatLng(at.latitude, at.longitude)
        val spot = map.projection.toScreenLocation(at)
        val name = key
        runCatching {
            val first = Bitmap.createBitmap(from.width, from.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(from, first, { code ->
                if (code != PixelCopy.SUCCESS) return@request skipped("screen copy failed ($code)")
                if (!style.isFullyLoaded || mv.isDestroyed) return@request skipped("the map went away")
                val dots = style.layers.filter { it.id.startsWith(DOT) && it.visibility.value != Property.NONE }
                val blank = ImageView(mv.context)
                blank.setImageBitmap(first)
                mv.addView(blank, mv.indexOfChild(from) + 1, full())
                fun over() {
                    if (style.isFullyLoaded) dots.forEach { it.setProperties(PropertyFactory.visibility(Property.VISIBLE)) }
                    frames(FRAMES) { mv.removeView(blank) }
                }
                frames(2) { if (style.isFullyLoaded) dots.forEach { it.setProperties(PropertyFactory.visibility(Property.NONE)) } }
                frames(FRAMES + 2) {
                    val b = Bitmap.createBitmap(from.width, from.height, Bitmap.Config.ARGB_8888)
                    val c = map.cameraPosition
                    val now = c.target
                    if (!from.holder.surface.isValid || now == null || abs(now.latitude - at.latitude) > SAME_DEG ||
                        abs(now.longitude - at.longitude) > SAME_DEG || abs(c.zoom - cam.zoom) > SAME_DEG
                    ) {
                        over()
                        return@frames skipped("the view moved while it was copied")
                    }
                    runCatching {
                        PixelCopy.request(from, b, { result ->
                            over()
                            if (result != PixelCopy.SUCCESS) return@request skipped("screen copy failed ($result)")
                            done = true
                            keep(mv.context.applicationContext, Shot(name, where, cam.zoom, spot.x, spot.y, System.currentTimeMillis(), b))
                        }, main)
                    }.onFailure { over(); skipped("screen copy failed ($it)") } // the surface went away in between
                }
            }, main)
        }.onFailure { Log.w(TAG, "no start picture: $it") }
    }

    /** The layers of the location dot, its cone and its accuracy circle. */
    private const val DOT = "vela-me"
    /** The engine draws on a thread of its own: so many frames until a change is surely on the screen. */
    private const val FRAMES = 4

    private fun frames(n: Int, then: () -> Unit) {
        if (n <= 0) then() else Choreographer.getInstance().postFrameCallback { frames(n - 1, then) }
    }

    private fun full() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun keep(c: Context, s: Shot) {
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runCatching {
                val t0 = SystemClock.uptimeMillis()
                val d = dir(c)
                d.mkdirs()
                val meta = File(d, "view.json")
                meta.delete() // a half written picture is none
                val part = File(d, "part")
                part.outputStream().use {
                    s.map!!.compress(if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.PNG, 0, it)
                }
                val img = File(d, "view.img")
                if (!part.renameTo(img)) {
                    img.delete()
                    check(part.renameTo(img))
                }
                meta.writeText(
                    JSONObject().put("key", s.key).put("lat", s.at.lat).put("lng", s.at.lng).put("zoom", s.zoom)
                        .put("x", s.x.toDouble()).put("y", s.y.toDouble()).put("t", s.takenAt).toString(),
                )
                Log.i(TAG, "start picture kept, ${img.length() / 1024} KB, ${SystemClock.uptimeMillis() - t0} ms")
            }.onFailure { Log.w(TAG, "start picture not kept: $it") }
            s.map?.recycle()
        }, "start-picture").start()
    }

    /** The user deleted what the app remembers. */
    fun forget(c: Context) {
        runCatching { dir(c.applicationContext).listFiles()?.forEach { it.delete() } }
    }
}
