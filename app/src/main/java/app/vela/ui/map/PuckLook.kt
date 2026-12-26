package app.vela.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import org.maplibre.android.style.expressions.Expression
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * How the browse map's location dot looks: a blue core in a white ring, a soft glow, a solid
 * arrowhead beside the ring where the phone points, and the fix's true accuracy radius. All of it
 * lies on the ground, so it flattens as the map tilts. Sizes are for MapLibre's circle shader,
 * whose anti-aliasing takes half a pixel off every edge.
 */
internal object PuckLook {
    const val BLUE = "#4285F4"
    const val STALE = "#9AA0A6"

    /** The blue core's radius and the white ring's width. */
    const val CORE_RADIUS_DP = 8.12f
    const val RING_DP = 1.69f

    /** The glow around the ring. */
    const val GLOW_RADIUS_DP = 16.4f
    const val GLOW_BLUR = 0.5f
    const val GLOW_ALPHA = 0.19f

    /** The arrowhead's tip, from the dot's center. */
    const val ARROW_TIP_DP = 24.6f

    /** The arrowhead's back is an arc around the dot's center, clear of the ring, and its corners
     *  sit on that arc this far to each side of its axis. */
    const val ARROW_BACK_DP = 14f
    const val ARROW_HALF_DEG = 31.5

    /** Size of the whole dot by zoom: full from street zoom up, about three quarters far out. */
    val ZOOM_SCALE: List<Pair<Double, Float>> = listOf(10.0 to 0.735f, 12.0 to 0.79f, 14.0 to 0.93f, 15.0 to 1f)

    const val ACCURACY_FILL_ALPHA = 0.136f
    const val ACCURACY_EDGE_ALPHA = 0.53f
    const val ACCURACY_EDGE_DP = 0.57f

    /** No accuracy circle up to this radius on screen, where the dot's glow ends. */
    const val ACCURACY_MIN_DP = 14.5

    /** Up to here (m) the accuracy circle is drawn from the dot's own point and moves with it. A
     *  circle goes out of sight together with the map tile its center is on, so a wider one (an
     *  approximate location) is a polygon in meters. */
    const val ACCURACY_CIRCLE_MAX_M = 150f

    /** [base] scaled with the zoom the way the whole dot is. */
    fun byZoom(base: Float): Expression = Expression.interpolate(
        Expression.linear(), Expression.zoom(),
        *ZOOM_SCALE.map { (z, k) -> Expression.stop(z, base * k) }.toTypedArray(),
    )

    /** The arrowhead for [headingDeg] (0 = up, clockwise): tip, right corner, left corner, in dp
     *  from the dot's center (x right, y down). */
    fun arrowhead(headingDeg: Double): List<Pair<Double, Double>> =
        listOf(ARROW_TIP_DP to 0.0, ARROW_BACK_DP to ARROW_HALF_DEG, ARROW_BACK_DP to -ARROW_HALF_DEG).map { (r, off) ->
            val a = Math.toRadians(headingDeg + off)
            r * sin(a) to -r * cos(a)
        }

    /** The arrowhead as an image, pointing up, in a square around the dot's center, so that
     *  `iconRotate` turns it about the dot. */
    fun arrowheadBitmap(): Bitmap {
        val density = android.content.res.Resources.getSystem().displayMetrics.density
        val size = 2 * ceil(ARROW_TIP_DP * density.toDouble()).toInt() + 2
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = size / 2f
        val (tip, right, _) = arrowhead(0.0)
        val back = ARROW_BACK_DP * density
        val half = ARROW_HALF_DEG.toFloat()
        val path = Path().apply {
            moveTo(c + tip.first.toFloat() * density, c + tip.second.toFloat() * density)
            lineTo(c + right.first.toFloat() * density, c + right.second.toFloat() * density)
            arcTo(android.graphics.RectF(c - back, c - back, c + back, c + back), -90f + half, -2f * half) // to the left corner
            close()
        }
        Canvas(bmp).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.parseColor(BLUE) })
        return bmp
    }

    /** The true accuracy radius on screen (dp) at MapLibre zoom [zoom], with no minimum. */
    fun accuracyRadiusDp(accuracyM: Float, zoom: Double, latDeg: Double): Double =
        accuracyM / (40_075_016.686 * cos(Math.toRadians(latDeg)) / (512.0 * 2.0.pow(zoom)))

    /** The zoom from which the accuracy circle shows outside the dot. */
    fun accuracyFromZoom(accuracyM: Float, latDeg: Double): Double =
        ln(ACCURACY_MIN_DP / accuracyRadiusDp(accuracyM, 0.0, latDeg)) / ln(2.0)

    /** Whether the circle needs a new radius: it appears, goes, or differs by 5% (at least half a
     *  meter). Every change draws a frame. */
    fun accuracyChanged(oldM: Float?, newM: Float?): Boolean =
        if (oldM == null || newM == null) oldM != newM else abs(newM - oldM) > maxOf(0.5f, oldM * 0.05f)
}
