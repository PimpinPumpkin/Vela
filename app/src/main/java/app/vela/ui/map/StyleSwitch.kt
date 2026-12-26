package app.vela.ui.map

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import java.lang.ref.WeakReference
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.TransitionOptions

/**
 * Between light and dark the map loads its style anew, and for about 0.6 s MapLibre draws the old style's road shapes in the new one's
 * colors. A layer whose color hangs on the road itself in one of the two has no fitting shape then and comes out black or in the old color. So
 * the last picture of the old style stands over the map until the new one is drawn, and goes in a short fade. The same holds when satellite
 * comes or goes. A finger on the map takes it away at once, and nothing holds it longer than [LONGEST_MS].
 *
 * The picture is of the whole window where it can be, so the buttons and cards turn together with the map. A drive's map never rests, so there
 * the picture goes when the route, its arrows and the signs are drawn again, and a moving car waits [MOVING_MS] at most.
 */
internal object StyleSwitch {
    private const val TAG = "VelaStyle"
    private const val LONGEST_MS = 2_500L
    private const val MOVING_MS = 600L
    private const val FADE_MS = 250L
    private const val POLL_MS = 100L
    /** MapLibre's own fade of colors and labels. */
    private const val STYLE_FADE_MS = 300L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val late = Runnable { lift() }
    private var cover: ImageView? = null
    private var style: WeakReference<Style>? = null

    /** What a drive's picture shows beside the ground, by the beginning of its layers' names: the route, the turn arrows and bubble,
     *  crosswalks, lights and stop signs. */
    private val PARTS = listOf("vela-route", "vela-turn-arrows", "vela-nav-turn-bubble", "vela-paint-zebra", "vela-controls")
    internal fun partOf(layer: String): String? = PARTS.firstOrNull { layer == it || layer.startsWith("$it-") }
    private var parts: Set<String> = emptySet()
    private var drive: WeakReference<MapLibreMap>? = null
    private var movingCar = false

    private val THEME = Regex("""\|(dark|amoled)=(true|false)""")
    /** Whether two style keys differ in the theme and in nothing else. */
    fun onlyTheme(old: String?, new: String): Boolean = old != null && old != new && old.replace(THEME, "") == new.replace(THEME, "")

    private val SAT = Regex("""\|sat=(true|false)""")
    /** The theme changes, or satellite comes or goes, and nothing else: the same place, drawn anew. */
    fun sameView(old: String?, new: String): Boolean = onlyTheme(old, new) || old != null && old != new && old.replace(SAT, "") == new.replace(SAT, "")

    /** Which of the [parts] the map has drawn on the screen. */
    private fun drawn(map: MapLibreMap, s: Style, parts: Collection<String>): Set<String> {
        val ids = s.layers.map { it.id }.groupBy(::partOf)
        val screen = RectF(0f, 0f, map.width, map.height)
        return parts.filterTo(HashSet()) { p -> ids[p]?.let { l -> map.queryRenderedFeatures(screen, *l.toTypedArray()).isNotEmpty() } == true }
    }

    /** Right before the new style is set; [old] and [new] are the style keys. [moving] is a car under way in a drive. */
    fun begin(mv: MapView, map: MapLibreMap, old: String?, new: String, nav: Boolean, moving: Boolean) {
        movingCar = nav && moving
        style = null
        if (cover != null) { main.removeCallbacks(late); main.postDelayed(late, LONGEST_MS); return } // switched back and forth: the picture up is still the last good one
        if (!sameView(old, new)) return
        drive = if (nav) WeakReference(map) else null
        parts = if (nav) runCatching { drawn(map, map.style!!, PARTS) }.getOrDefault(emptySet()) else emptySet()
        runCatching {
            val from: View = mv.renderView ?: return
            if (from.width <= 0 || from.height <= 0) return
            val v = ImageView(mv.context)
            v.scaleType = ImageView.ScaleType.FIT_XY
            v.setOnTouchListener { _, _ -> lift(); false } // the touch itself goes on to what lies under it
            if (from is TextureView) v.setImageBitmap(from.bitmap ?: return)
            else {
                val b = Bitmap.createBitmap(from.width, from.height, Bitmap.Config.ARGB_8888)
                // The copy is made of the frame on the screen, before the new style can draw one.
                PixelCopy.request(from as SurfaceView, b, { code -> if (code == PixelCopy.SUCCESS) v.invalidate() else lift() }, main)
                v.setImageBitmap(b)
            }
            val size = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            val whole = (v.drawable as? BitmapDrawable)?.takeIf { from is SurfaceView && onlyTheme(old, new) }?.let { shot -> runCatching { withScreen(mv, from, shot.bitmap, v) }.getOrNull() }
            if (whole != null) whole.addView(v, size) else mv.addView(v, mv.indexOfChild(from) + 1, size)
            cover = v
            main.postDelayed(late, LONGEST_MS)
        }.onFailure { Log.w(TAG, "no picture: $it") }
    }

    /** The buttons turn dark in the very frame of the switch and the map half a second later: with a picture of the whole window over it they turn
     *  together. Makes [v] that picture and gives the view it goes on; null when the window's picture has no hole where the map shows through,
     *  then it stands over the map alone. */
    private fun withScreen(mv: MapView, from: View, shot: Bitmap, v: ImageView): ViewGroup? {
        val window = generateSequence(mv.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window ?: return null
        val deco = window.decorView as? ViewGroup ?: return null
        if (!mv.hasWindowFocus() || deco.width <= 0 || deco.height <= 0) return null // a sheet or dialog of its own window is up
        val at = IntArray(2); from.getLocationInWindow(at)
        val top = Bitmap.createBitmap(deco.width, deco.height, Bitmap.Config.ARGB_8888)
        fun open() = (1..9).any { i -> // the search bar, a pin or a button may cover some of these
            val x = at[0] + from.width * i / 10; val y = at[1] + from.height * i / 10
            x in 0 until top.width && y in 0 until top.height && Color.alpha(top.getPixel(x, y)) == 0
        }
        PixelCopy.request(window, top, { code ->
            if (v.drawable is LayerDrawable) { if (code == PixelCopy.SUCCESS && open()) v.invalidate() else lift() }
        }, main)
        if (!open()) return null
        val both = LayerDrawable(arrayOf(BitmapDrawable(mv.resources, shot), BitmapDrawable(mv.resources, top)))
        both.setLayerInset(0, at[0], at[1], deco.width - at[0] - from.width, deco.height - at[1] - from.height)
        v.setImageDrawable(both)
        return deco
    }

    /** Looks ten times a second whether a drive's map stands again: it never says it is at rest while the camera follows the car. */
    private val poll = object : Runnable {
        override fun run() {
            if (cover == null) return
            val map = drive?.get() ?: return
            val s = style?.get()
            val stands = s?.isFullyLoaded == true && runCatching { drawn(map, s, parts).containsAll(parts) }.getOrDefault(true)
            if (stands) lift() else main.postDelayed(this, POLL_MS)
        }
    }

    /** The new style is there, not painted yet. Under the picture nothing needs to fade. */
    fun loaded(s: Style) {
        if (cover == null) return
        style = WeakReference(s)
        // The car stands still while the main thread sets up the new style, picture or not: its time counts from here.
        if (movingCar) { main.removeCallbacks(late); main.postDelayed(late, MOVING_MS) }
        fade(s, 0L)
        if (drive != null) { main.removeCallbacks(poll); main.postDelayed(poll, POLL_MS) }
    }

    /** The map has drawn all it has. */
    fun rests() { if (cover != null && drive == null && style?.get()?.isFullyLoaded == true) lift() }

    /** A finger moves the map. */
    fun touched() { if (cover != null) lift() }

    private fun lift() {
        main.removeCallbacks(late)
        val v = cover ?: return
        cover = null; drive = null
        v.animate().alpha(0f).setDuration(FADE_MS).withEndAction { (v.parent as? ViewGroup)?.removeView(v); v.setImageDrawable(null) }.start()
        style?.get()?.let { if (it.isFullyLoaded) fade(it, STYLE_FADE_MS) }
        style = null
    }

    /** With no fade the engine also places symbols with every frame, not each 0.3 s: under the picture they stand as soon as they are laid out. */
    private fun fade(s: Style, ms: Long) { runCatching { s.transition = TransitionOptions(ms, 0L, ms > 0L) } }
}
