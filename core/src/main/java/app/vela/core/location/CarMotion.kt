package app.vela.core.location

import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The phone's motion over one second, for a trip's `I` lines (SPEC 4.10): the level part of the
 * acceleration along two axes fixed to the phone, how much it shook, and the rate of turn. The axes
 * are the phone's own side (or its top, when the side stands upright) laid level, and the level
 * direction square to it, so in a mount they keep one angle to the car and no compass is involved.
 * Which way the car points between them is learned later from the GPS speed. Not thread safe: one
 * sensor listener feeds it.
 */
class CarMotion {
    private var side: Boolean? = null
    private var n = 0
    private var across = 0.0
    private var ahead = 0.0
    private var size = 0.0
    private var size2 = 0.0
    private var turns = 0
    private var turn = 0.0

    /** One accelerometer reading [a], gravity included, with which way is up, both in the phone's axes. */
    fun accel(a: FloatArray, up: FloatArray) {
        val useSide = side ?: (abs(up[0]) <= UPRIGHT).also { side = it }
        val along = if (useSide) up[0].toDouble() else up[1].toDouble()
        val r = DoubleArray(3) { i -> (if (i == (if (useSide) 0 else 1)) 1.0 else 0.0) - along * up[i] }
        val len = sqrt(r[0] * r[0] + r[1] * r[1] + r[2] * r[2])
        if (len < 0.2) { side = !useSide; return } // the phone was turned: the other axis is level now
        for (i in 0..2) r[i] /= len
        val f0 = up[1] * r[2] - up[2] * r[1]
        val f1 = up[2] * r[0] - up[0] * r[2]
        val f2 = up[0] * r[1] - up[1] * r[0]
        across += a[0] * r[0] + a[1] * r[1] + a[2] * r[2]
        ahead += a[0] * f0 + a[1] * f1 + a[2] * f2
        val m = sqrt((a[0] * a[0] + a[1] * a[1] + a[2] * a[2]).toDouble())
        size += m
        size2 += m * m
        n++
    }

    /** One rate of turn, degrees per second, clockwise seen from above. */
    fun turn(dps: Double) {
        turn += dps
        turns++
    }

    /** The second's line, `<across>,<ahead>,<shake>,<turn>,<axis>` in m/s² and degrees per second, and a new second. */
    fun second(): String? {
        val k = n
        val out = if (k == 0) null else String.format(
            Locale.US, "%.3f,%.3f,%.3f,%s,%s", across / k, ahead / k,
            sqrt((size2 / k - (size / k) * (size / k)).coerceAtLeast(0.0)),
            if (turns == 0) "" else String.format(Locale.US, "%.2f", turn / turns), if (side == true) "x" else "y",
        )
        n = 0; across = 0.0; ahead = 0.0; size = 0.0; size2 = 0.0; turns = 0; turn = 0.0
        return out
    }

    private companion object {
        /** A side axis steeper than this points up or down, as in a mount that holds the phone on its side. */
        const val UPRIGHT = 0.7f
    }
}
