package app.vela.ui.map.walker

import kotlin.math.cos
import kotlin.math.sin

/**
 * The walk/idle playback math for the 3D walking person. Pure logic, no Android,
 * so it is unit tested. The walk clip is one in-place cycle that moves the feet
 * [strideM] meters per cycle; the app advances its phase at walking speed / stride.
 */
internal object WalkerAnim {
    /** Below this the walk fades out, above [HI] it is full. Under ~0.3 m/s blend. */
    const val BLEND_LO_MPS = 0.1
    const val BLEND_HI_MPS = 0.3

    /** Walk cycles per second at [speedMps] with a [strideM] meter stride. */
    fun cyclesPerSec(speedMps: Double, strideM: Double): Double {
        if (strideM <= 0.0) return 0.0
        return speedMps.coerceAtLeast(0.0) / strideM
    }

    /** 0 = idle, 1 = full walk, smooth between [BLEND_LO_MPS] and [BLEND_HI_MPS]. */
    fun walkWeight(speedMps: Double): Float {
        val t = ((speedMps - BLEND_LO_MPS) / (BLEND_HI_MPS - BLEND_LO_MPS)).coerceIn(0.0, 1.0)
        return (t * t * (3.0 - 2.0 * t)).toFloat()
    }

    /** Advances a 0..1 loop phase by [dtS] at [speedMps] over [strideM]. Wraps. */
    fun advancePhase(phase: Double, dtS: Double, speedMps: Double, strideM: Double): Double {
        if (dtS <= 0.0 || strideM <= 0.0) return phase
        val p = phase + dtS * cyclesPerSec(speedMps, strideM)
        return p - kotlin.math.floor(p)
    }

    /** Advances a timed loop (idle breathe) at 1x. Wraps. */
    fun advanceTimed(phase: Double, dtS: Double, durationS: Double): Double {
        if (dtS <= 0.0 || durationS <= 0.0) return phase
        val p = phase + dtS / durationS
        return p - kotlin.math.floor(p)
    }

    /** Y-up model to the Z-up map world: +90 deg about X (up stays up, +Z now faces south). */
    const val MODEL_TILT_X_DEG = 90f
    /** Extra yaw: the tilt leaves the model's +Z facing map south, so north needs +180. */
    const val HEADING_OFFSET_DEG = 180f

    /** Yaw the renderer turns the converted model, CCW about map up, for a map bearing. */
    fun yawForHeading(headingDeg: Float): Float = HEADING_OFFSET_DEG - headingDeg

    /** Model forward (+Z) in map world (X east, Y north, Z up) at [headingDeg] clockwise from north. */
    fun forwardWorld(headingDeg: Float): FloatArray {
        val a = Math.toRadians(yawForHeading(headingDeg).toDouble())
        return floatArrayOf(sin(a).toFloat(), -cos(a).toFloat(), 0f)
    }

    /** Model up (+Y) in map world: map up at any heading. */
    fun upWorld(): FloatArray = floatArrayOf(0f, 0f, 1f)
}
