package app.vela.ui.map

import kotlin.math.abs
import kotlin.math.hypot
import org.maplibre.android.camera.CameraPosition

/**
 * A drive's map that has left the car and stands still (SPEC 4.7, Frame rate): the places of the stop
 * search, the overview, a map panned away and let go. Only the arrow and the driven line move on it, and
 * far out they move a pixel a second. Drawn on every display frame, that is the same picture 120 times.
 */
internal class RestingView {
    private val seen = DoubleArray(7) { Double.NaN }
    private var movedNs = 0L
    private var x = Float.NaN
    private var y = Float.NaN
    private var bearing = 0.0
    private var writtenNs = 0L

    /** Whether the camera has stood still for [REST_NS]. Asked on every display frame. */
    fun still(cam: CameraPosition?, nowNs: Long): Boolean {
        val at = cam?.target ?: run { movedNs = nowNs; return false }
        return still(at.latitude, at.longitude, cam.zoom, cam.bearing, cam.tilt, cam.padding?.getOrNull(1) ?: 0.0, cam.padding?.getOrNull(3) ?: 0.0, nowNs)
    }

    fun still(lat: Double, lng: Double, zoom: Double, bearing: Double, tilt: Double, padTop: Double, padBottom: Double, nowNs: Long): Boolean {
        // Written so that the NaN it starts with counts as moved.
        val same = abs(lat - seen[0]) < 1e-7 && abs(lng - seen[1]) < 1e-7 && abs(zoom - seen[2]) < 1e-4 &&
            abs(bearing - seen[3]) < 0.01 && abs(tilt - seen[4]) < 0.01 && abs(padTop - seen[5]) < 0.5 && abs(padBottom - seen[6]) < 0.5
        if (!same) {
            seen[0] = lat; seen[1] = lng; seen[2] = zoom; seen[3] = bearing; seen[4] = tilt; seen[5] = padTop; seen[6] = padBottom
            movedNs = nowNs
        }
        return nowNs - movedNs >= REST_NS
    }

    fun stillMs(nowNs: Long) = (nowNs - movedNs) / 1_000_000L

    /** Whether the arrow at [x], [y] on screen, heading [bearing], is to be written again: it has moved so
     *  far that it shows, or was last written [WRITE_NS] ago (its look may have changed). */
    fun arrowDue(x: Float, y: Float, bearing: Double, nowNs: Long): Boolean {
        val turned = abs(((bearing - this.bearing + 540.0) % 360.0) - 180.0)
        if (hypot(x - this.x, y - this.y) < MOVE_PX && turned < TURN_DEG && nowNs - writtenNs < WRITE_NS) return false
        this.x = x
        this.y = y
        this.bearing = bearing
        writtenNs = nowNs
        return true
    }

    companion object {
        /** A gesture, a fling or a camera flight that pauses this long is over. */
        const val REST_NS = 300_000_000L
        const val WRITE_NS = 1_000_000_000L
        const val MOVE_PX = 1f
        const val TURN_DEG = 1.0

        /** The most meters the driven line may trail the arrow, far out; it lies under it. */
        const val CUT_STEP_M = 40.0
    }
}
