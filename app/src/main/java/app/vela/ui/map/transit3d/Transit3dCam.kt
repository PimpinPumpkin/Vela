package app.vela.ui.map.transit3d

/**
 * The map camera as a GL matrix (pure JVM, unit tested). [fromProjection] takes the 3x4
 * projection that maps local meters (x east, y north, z up, from the frame's origin) to screen
 * pixels in homogeneous form, rows u, v, w (what [app.vela.ui.map.GroundCam] fits from the live
 * map every frame), and builds the clip-space matrix for a viewport of [width] x [height] pixels,
 * plus a depth row (GL depth needs a near and far distance the screen projection does not have).
 * The eye position in local meters falls out of the same matrix (its null space).
 */
internal object Transit3dCam {
    /**
     * [p] is row-major 3x4: (u: p0..p3, v: p4..p7, w: p8..p11). [wNear] and [wFar] are the w values
     * (the projection's depth) that map to the near and far planes. Writes a column-major 4x4 to
     * [out] and returns false when the inputs cannot make a matrix.
     */
    fun fromProjection(p: DoubleArray, width: Double, height: Double, wNear: Double, wFar: Double, out: FloatArray): Boolean {
        if (!(width > 0) || !(height > 0) || !(wNear > 0) || !(wFar > wNear) || !wFar.isFinite()) return false
        if (p.any { !it.isFinite() } || (p[8] == 0.0 && p[9] == 0.0 && p[10] == 0.0)) return false
        val b = -2.0 * wNear * wFar / (wFar - wNear)
        val a = 1.0 - b / wFar
        for (c in 0 until 4) {
            val u = p[c]; val v = p[4 + c]; val w = p[8 + c]
            out[c * 4 + 0] = (2.0 / width * u - w).toFloat()
            out[c * 4 + 1] = (w - 2.0 / height * v).toFloat()
            out[c * 4 + 2] = (a * w + (if (c == 3) b else 0.0)).toFloat()
            out[c * 4 + 3] = w.toFloat()
        }
        for (x in out) if (x.isNaN() || x.isInfinite()) return false
        return true
    }

    /** The eye in local meters: the point the 3x4 projection [p] sends to (0, 0, 0). False when singular. */
    fun eye(p: DoubleArray, out: DoubleArray): Boolean {
        val m00 = p[0]; val m01 = p[1]; val m02 = p[2]
        val m10 = p[4]; val m11 = p[5]; val m12 = p[6]
        val m20 = p[8]; val m21 = p[9]; val m22 = p[10]
        val det = m00 * (m11 * m22 - m12 * m21) - m01 * (m10 * m22 - m12 * m20) + m02 * (m10 * m21 - m11 * m20)
        if (Math.abs(det) < 1e-18) return false
        val r0 = -p[3]; val r1 = -p[7]; val r2 = -p[11]
        out[0] = (r0 * (m11 * m22 - m12 * m21) - m01 * (r1 * m22 - m12 * r2) + m02 * (r1 * m21 - m11 * r2)) / det
        out[1] = (m00 * (r1 * m22 - m12 * r2) - r0 * (m10 * m22 - m12 * m20) + m02 * (m10 * r2 - r1 * m20)) / det
        out[2] = (m00 * (m11 * r2 - r1 * m21) - m01 * (m10 * r2 - r1 * m20) + r0 * (m10 * m21 - m11 * m20)) / det
        return out[0].isFinite() && out[1].isFinite() && out[2].isFinite()
    }

    /** Screen point of local (x, y, z) through [p] into [out] at [i]; false when it is behind the eye. */
    fun project(p: DoubleArray, x: Double, y: Double, z: Double, out: FloatArray, i: Int): Boolean {
        val w = p[8] * x + p[9] * y + p[10] * z + p[11]
        if (!(w > 1e-9)) return false
        out[i] = ((p[0] * x + p[1] * y + p[2] * z + p[3]) / w).toFloat()
        out[i + 1] = ((p[4] * x + p[5] * y + p[6] * z + p[7]) / w).toFloat()
        return out[i].isFinite() && out[i + 1].isFinite()
    }

    /** The projection's w (depth) at local (x, y, z). */
    fun depth(p: DoubleArray, x: Double, y: Double, z: Double): Double = p[8] * x + p[9] * y + p[10] * z + p[11]
}
