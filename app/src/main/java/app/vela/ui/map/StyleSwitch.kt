package app.vela.ui.map

import android.graphics.Bitmap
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
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.TransitionOptions

/**
 * Between light and dark the map loads its style anew, and for about 0.6 s MapLibre draws the old style's road shapes in the new one's
 * colors. A layer whose color hangs on the road itself in one of the two has no fitting shape then and comes out black or in the old color. So
 * the last picture of the old style stands over the map until the new one has come to rest, and goes in a short fade. A finger that moves
 * the map takes it away at once, and nothing holds it longer than [LONGEST_MS].
 */
internal object StyleSwitch {
    private const val LONGEST_MS = 1_500L
    private const val FADE_MS = 120L
    /** MapLibre's own fade of colors and labels. */
    private const val STYLE_FADE_MS = 300L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val late = Runnable { lift() }
    private var cover: ImageView? = null
    private var style: WeakReference<Style>? = null

    private val THEME = Regex("""\|(dark|amoled)=(true|false)""")
    /** Whether two style keys differ in the theme and in nothing else. */
    fun onlyTheme(old: String?, new: String): Boolean = old != null && old != new && old.replace(THEME, "") == new.replace(THEME, "")

    /** Right before the new style is set; [old] and [new] are the style keys. A drive goes on without the picture: it would stand still. */
    fun begin(mv: MapView, old: String?, new: String, nav: Boolean) {
        style = null
        if (cover != null) { main.removeCallbacks(late); main.postDelayed(late, LONGEST_MS); return } // switched back and forth: the picture up is still the last good one
        if (nav || !onlyTheme(old, new)) return
        runCatching {
            val from: View = mv.renderView ?: return
            if (from.width <= 0 || from.height <= 0) return
            val v = ImageView(mv.context)
            v.scaleType = ImageView.ScaleType.FIT_XY
            if (from is TextureView) v.setImageBitmap(from.bitmap ?: return)
            else {
                val b = Bitmap.createBitmap(from.width, from.height, Bitmap.Config.ARGB_8888)
                // The copy is made of the frame on the screen, before the new style can draw one.
                PixelCopy.request(from as SurfaceView, b, { code -> if (code == PixelCopy.SUCCESS) v.invalidate() else lift() }, main)
                v.setImageBitmap(b)
            }
            mv.addView(v, mv.indexOfChild(from) + 1, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            cover = v
            main.postDelayed(late, LONGEST_MS)
        }.onFailure { Log.w("VelaStyle", "no picture: $it") }
    }

    /** The new style is there. Under the picture nothing needs to fade. */
    fun loaded(s: Style) {
        if (cover == null) return
        style = WeakReference(s)
        fade(s, 0L)
    }

    /** The map has drawn all it has. */
    fun rests() { if (cover != null && style?.get()?.isFullyLoaded == true) lift() }

    /** A finger moves the map. */
    fun touched() { if (cover != null) lift() }

    private fun lift() {
        main.removeCallbacks(late)
        val v = cover ?: return
        cover = null
        v.animate().alpha(0f).setDuration(FADE_MS).withEndAction { (v.parent as? ViewGroup)?.removeView(v) }.start()
        style?.get()?.let { if (it.isFullyLoaded) fade(it, STYLE_FADE_MS) }
        style = null
    }

    private fun fade(s: Style, ms: Long) { runCatching { s.transition = TransitionOptions(ms, 0L, true) } }
}
