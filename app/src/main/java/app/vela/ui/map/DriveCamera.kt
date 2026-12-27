package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.ui.AppTune

// City and turn stay inside one zoom level to avoid tile layout at every stop and start.
internal class DriveCamera {
    private var fast = false

    private var nearFor: LatLng? = null
    private var nearFromM = 0.0

    fun zoom(speedMps: Double, drive: Boolean): Double {
        if (!drive || !wide()) return closeZoom(speedMps)
        fast = if (fast) speedMps > FAST_OUT_MPS else speedMps >= FAST_IN_MPS
        return if (fast) AppTune.value("driveZoomFast", ZOOM_FAST).coerceIn(13.0, 19.0)
        else AppTune.value("driveZoomCity", ZOOM_CITY).coerceIn(13.0, 19.0)
    }

    fun near(target: LatLng?, from: LatLng, speedMps: Double, drive: Boolean): Boolean {
        if (target == null || !drive || !wide() || !AppTune.on("driveTurnView", true)) {
            nearFor = null
            return false
        }
        return nearAt(target, from.distanceTo(target), speedMps)
    }

    internal fun nearAt(target: LatLng, distM: Double, speedMps: Double): Boolean {
        // Hold the original reach as the car slows down for this maneuver.
        val same = nearFor === target
        if (!same) nearFromM = nearReachM(speedMps)
        val near = distM <= if (same) nearFromM * NEAR_KEEP else nearFromM
        nearFor = if (near) target else null
        return near
    }

    fun reset() {
        fast = false
        nearFor = null
    }

    companion object {
        const val ZOOM_CITY = 16.05
        const val ZOOM_FAST = 15.45
        const val ZOOM_TURN = 16.4
        const val TILT_TURN_DEG = 25.0
        const val FAST_IN_MPS = 22.5
        const val FAST_OUT_MPS = 17.0
        const val NEAR_S = 20.0
        const val NEAR_MIN_M = 200.0
        const val NEAR_MAX_M = 500.0
        const val NEAR_KEEP = 1.3

        fun nearReachM(speedMps: Double): Double = (speedMps * NEAR_S).coerceIn(NEAR_MIN_M, NEAR_MAX_M)

        fun wide(): Boolean = AppTune.on("driveWide", true)

        fun turnZoom(): Double = AppTune.value("driveZoomTurn", ZOOM_TURN).coerceIn(13.0, 19.0)

        fun closeZoom(speedMps: Double): Double = 18.5 - (speedMps.coerceIn(0.0, 30.0) / 30.0) * (18.5 - 15.8)
    }
}
