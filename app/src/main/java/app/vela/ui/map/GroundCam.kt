package app.vela.ui.map

import android.graphics.PointF
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/** MapLibre's focal length as a share of the view's height (its field of view is fixed). */
private const val FOCAL_PER_HEIGHT = 1.5

/**
 * The map camera as a ground-plane homography plus the vertical axis, refitted every frame:
 * local meters (x east, y north, z up, from [lat0]/[lng0]) to screen pixels.
 */
internal class GroundCam {
    var lat0 = 0.0
    var lng0 = 0.0
    private var kx = 1.0
    private var ky = 1.0
    internal val h = DoubleArray(9)
    internal val hi = DoubleArray(9)
    internal val v = DoubleArray(3)
    var ok = false
        private set
    /** Distance from the origin to the ground line under the camera plane (points past it are behind the eye). */
    var behindM = 1e9
    var focalEst = Double.NaN
    var focalUsed = Double.NaN
    private val a = Array(8) { DoubleArray(9) }
    private val sx = DoubleArray(4)
    private val sy = DoubleArray(4)
    private val gx = DoubleArray(4)
    private val gy = DoubleArray(4)

    fun setOrigin(lat: Double, lng: Double) {
        lat0 = lat; lng0 = lng
        ky = PI * 6378137.0 / 180.0
        kx = ky * cos(Math.toRadians(lat))
    }

    fun localX(lng: Double) = (lng - lng0) * kx
    fun localY(lat: Double) = (lat - lat0) * ky

    /** Refit from the live map; false when the projection is unusable this frame. */
    fun update(map: MapLibreMap, w: Float, hgt: Float, zScale: Float, fovFocal: Boolean): Boolean {
        ok = false
        val proj = runCatching { map.projection }.getOrNull() ?: return false
        val cam = runCatching { map.cameraPosition }.getOrNull() ?: return false
        val tgt = cam.target ?: return false
        // Four screen points over the lower two thirds (always ground, in front of the eye).
        val fx = floatArrayOf(0.15f, 0.85f, 0.85f, 0.15f)
        val fy = floatArrayOf(0.38f, 0.38f, 0.92f, 0.92f)
        for (i in 0 until 4) {
            sx[i] = (fx[i] * w).toDouble(); sy[i] = (fy[i] * hgt).toDouble()
            val ll = runCatching { proj.fromScreenLocation(PointF(sx[i].toFloat(), sy[i].toFloat())) }.getOrNull() ?: return false
            gx[i] = localX(ll.longitude); gy[i] = localY(ll.latitude)
            if (gx[i].isNaN() || gy[i].isNaN()) return false
        }
        if (!solveHomography()) return false
        // Principal point: the camera target sits on the optical axis (padding shifts both).
        val pp = runCatching { proj.toScreenLocation(LatLng(tgt.latitude, tgt.longitude)) }.getOrNull() ?: return false
        val cx = pp.x.toDouble(); val cy = pp.y.toDouble()
        // The focal length from the homography's own orthogonality (both rotation columns unit and
        // perpendicular), else MapLibre's default field of view.
        val fForm = FOCAL_PER_HEIGHT * hgt
        val a0 = h[0] - cx * h[6]; val b0 = h[3] - cy * h[6]; val c0 = h[6]
        val a1 = h[1] - cx * h[7]; val b1 = h[4] - cy * h[7]; val c1 = h[7]
        val p1 = a0 * a1 + b0 * b1; val p0 = c0 * c1
        val q1 = a0 * a0 + b0 * b0 - a1 * a1 - b1 * b1; val q0 = c0 * c0 - c1 * c1
        val inv = -(p1 * p0 + q1 * q0) / (p1 * p1 + q1 * q1)
        focalEst = if (inv > 0 && !inv.isInfinite()) 1.0 / sqrt(inv) else Double.NaN
        val f = if (!fovFocal && !focalEst.isNaN() && focalEst in fForm * 0.6..fForm * 1.6) focalEst else fForm
        focalUsed = f
        // K^-1 H = s [r1 r2 t]; the vertical column of the camera matrix is s K (r1 x r2).
        val r1x = a0 / f; val r1y = b0 / f; val r1z = c0
        val r2x = a1 / f; val r2y = b1 / f; val r2z = c1
        val n1 = sqrt(r1x * r1x + r1y * r1y + r1z * r1z)
        val n2 = sqrt(r2x * r2x + r2y * r2y + r2z * r2z)
        if (n1 < 1e-12 || n2 < 1e-12) return false
        val s = sqrt(n1 * n2)
        var ux = (r1y / n1) * (r2z / n2) - (r1z / n1) * (r2y / n2)
        var uy = (r1z / n1) * (r2x / n2) - (r1x / n1) * (r2z / n2)
        var uz = (r1x / n1) * (r2y / n2) - (r1y / n1) * (r2x / n2)
        val un = sqrt(ux * ux + uy * uy + uz * uz)
        if (un < 1e-9) return false
        ux /= un; uy /= un; uz /= un
        val k = s * zScale
        v[0] = k * (f * ux + cx * uz); v[1] = k * (f * uy + cy * uz); v[2] = k * uz
        // Safety net for the sign: a roof lies farther from the nadir (where verticals converge)
        // than its footprint, tilted or straight down; flip the axis if the fit says otherwise.
        if (abs(v[2]) > 1e-15) {
            val nx = v[0] / v[2]; val ny = v[1] / v[2]
            val gcx = gx.average(); val gcy = gy.average()
            val w0 = h[6] * gcx + h[7] * gcy + h[8]
            val x0 = (h[0] * gcx + h[1] * gcy + h[2]) / w0; val y0 = (h[3] * gcx + h[4] * gcy + h[5]) / w0
            val w1 = w0 + 10 * v[2]
            val x1 = (h[0] * gcx + h[1] * gcy + h[2] + 10 * v[0]) / w1; val y1 = (h[3] * gcx + h[4] * gcy + h[5] + 10 * v[1]) / w1
            if (w1 <= 0 || hypot(x1 - nx, y1 - ny) < hypot(x0 - nx, y0 - ny)) { v[0] = -v[0]; v[1] = -v[1]; v[2] = -v[2] }
        }
        val hn = hypot(h[6], h[7])
        behindM = if (hn > 1e-15) abs(h[8]) / hn else 1e9
        invert()
        ok = true
        return true
    }

    /** Screen point of local (x, y, z) into [out] at [i]; false when it is behind the eye. */
    fun project(x: Double, y: Double, z: Double, out: FloatArray, i: Int): Boolean {
        val wv = h[6] * x + h[7] * y + h[8] + z * v[2]
        if (wv <= 1e-9) return false
        out[i] = ((h[0] * x + h[1] * y + h[2] + z * v[0]) / wv).toFloat()
        out[i + 1] = ((h[3] * x + h[4] * y + h[5] + z * v[1]) / wv).toFloat()
        return true
    }

    /** Local ground point under screen (u, v) into [out]; false when the ray misses the ground. */
    fun unproject(u: Double, vv: Double, out: DoubleArray): Boolean {
        val wv = hi[6] * u + hi[7] * vv + hi[8]
        if (abs(wv) < 1e-15) return false
        out[0] = (hi[0] * u + hi[1] * vv + hi[2]) / wv
        out[1] = (hi[3] * u + hi[4] * vv + hi[5]) / wv
        // The ground point must be in front of the eye.
        return h[6] * out[0] + h[7] * out[1] + h[8] > 1e-9
    }

    /** Four ground-to-screen pairs, h22 = 1 (direct linear transform, Gaussian elimination). */
    private fun solveHomography(): Boolean {
        for (i in 0 until 4) {
            val x = gx[i]; val y = gy[i]; val u = sx[i]; val vv = sy[i]
            val r0 = a[2 * i]; val r1 = a[2 * i + 1]
            r0[0] = x; r0[1] = y; r0[2] = 1.0; r0[3] = 0.0; r0[4] = 0.0; r0[5] = 0.0; r0[6] = -u * x; r0[7] = -u * y; r0[8] = u
            r1[0] = 0.0; r1[1] = 0.0; r1[2] = 0.0; r1[3] = x; r1[4] = y; r1[5] = 1.0; r1[6] = -vv * x; r1[7] = -vv * y; r1[8] = vv
        }
        for (c in 0 until 8) {
            var p = c
            for (r in c + 1 until 8) if (abs(a[r][c]) > abs(a[p][c])) p = r
            if (abs(a[p][c]) < 1e-12) return false
            if (p != c) { val t = a[p]; a[p] = a[c]; a[c] = t }
            for (r in 0 until 8) {
                if (r == c) continue
                val f = a[r][c] / a[c][c]
                if (f == 0.0) continue
                for (k in c until 9) a[r][k] -= f * a[c][k]
            }
        }
        for (i in 0 until 8) h[i] = a[i][8] / a[i][i]
        h[8] = 1.0
        return h.all { !it.isNaN() && !it.isInfinite() }
    }

    private fun invert() {
        val (m0, m1, m2) = Triple(h[0], h[1], h[2])
        val (m3, m4, m5) = Triple(h[3], h[4], h[5])
        val (m6, m7, m8) = Triple(h[6], h[7], h[8])
        hi[0] = m4 * m8 - m5 * m7; hi[1] = m2 * m7 - m1 * m8; hi[2] = m1 * m5 - m2 * m4
        hi[3] = m5 * m6 - m3 * m8; hi[4] = m0 * m8 - m2 * m6; hi[5] = m2 * m3 - m0 * m5
        hi[6] = m3 * m7 - m4 * m6; hi[7] = m1 * m6 - m0 * m7; hi[8] = m0 * m4 - m1 * m3
    }
}
