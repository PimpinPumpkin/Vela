package app.vela.ui.map

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The ground projections of the Cyber focus overlay, kept apart from the drawing so they are
 * checked against a synthetic pinhole camera (CyberFocusGroundTest): a ring is a circle of meters on the road, a pillar stands on its stop.
 */
internal object CyberGround {
    /** A circle of [r] meters around local ([x], [y]) on the ground into [out] ([n] + 1 points, the first repeated); false when a point is behind the eye. */
    fun circle(cam: GroundCam, x: Double, y: Double, r: Double, out: FloatArray, n: Int): Boolean {
        for (i in 0..n) {
            val a = 2.0 * PI * (i % n) / n
            if (!cam.project(x + r * cos(a), y + r * sin(a), 0.0, out, 2 * i)) return false
        }
        return true
    }

    /** What [pillar] leaves in its output: base center, top center, half width of the base on screen, and the highest ring point. */
    const val CX = 0
    const val BY = 1
    const val TX = 2
    const val TY = 3
    const val RPX = 4
    const val RING_TOP = 5

    /**
     * A pillar of [radiusM] and [heightM] standing at local ([x], [y]): its base ring into [ring]
     * (as [circle]) and the screen numbers into [out] (6 floats, indexes above). The top center is
     * the point [heightM] straight up, so a tilted map leans it the way a building leans. False
     * when any part is behind the eye.
     */
    fun pillar(cam: GroundCam, x: Double, y: Double, radiusM: Double, heightM: Double, ring: FloatArray, n: Int, out: FloatArray): Boolean {
        if (!circle(cam, x, y, radiusM, ring, n)) return false
        if (!cam.project(x, y, 0.0, out, 0)) return false
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        for (j in 0 until n) { minX = min(minX, ring[2 * j]); maxX = max(maxX, ring[2 * j]); minY = min(minY, ring[2 * j + 1]) }
        out[RPX] = (maxX - minX) / 2f
        out[RING_TOP] = minY
        if (heightM > 0.0 && cam.project(x, y, heightM, out, 2)) return true
        out[TX] = out[CX]; out[TY] = minY
        return true
    }

    /** The two ends of a line across a vehicle at [alongM] from its center, [halfW] meters each side, at height [z]: heading [headingDeg] clockwise from north. Into [out] (4 floats); false when behind the eye. */
    fun crossLine(cam: GroundCam, headingDeg: Double, alongM: Double, halfW: Double, z: Double, out: FloatArray): Boolean {
        val hd = Math.toRadians(headingDeg)
        val ex = sin(hd); val ny = cos(hd)
        val lx = -ny; val ly = ex
        val cx = ex * alongM; val cy = ny * alongM
        return cam.project(cx + lx * halfW, cy + ly * halfW, z, out, 0) && cam.project(cx - lx * halfW, cy - ly * halfW, z, out, 2)
    }
}
