package app.vela.ui.map

import app.vela.ui.AppTune
import kotlin.math.floor
import kotlin.math.max

// Slow down after a quiet second. Resume immediately when movement exceeds the higher threshold.
internal class DriveFramePacer {
    var slow = false
        private set
    private var calmS = 0.0

    fun moved(pxPerS: Double, dtS: Double) {
        val limit = AppTune.value("driveSlowPx", SLOW_PX).coerceIn(0.0, 200.0)
        when {
            pxPerS > limit * SLOW_OUT -> reset()
            pxPerS < limit -> { calmS += dtS; if (calmS >= SLOW_AFTER_S) slow = true }
            else -> calmS = 0.0
        }
    }

    fun stepNs(hz: Float, warm: Boolean, hand: Boolean = false): Long {
        if (hand) return stepNs(hz, AppTune.value("pinchFps", FPS_PINCH).coerceIn(0.0, 240.0))
        val full = AppTune.value("driveFps", FPS).coerceIn(0.0, 240.0)
        if (full < 1.0) return 0L
        val fps = if (slow || warm) minOf(full, AppTune.value("driveFpsSlow", FPS_SLOW).coerceIn(15.0, 240.0)) else full
        return stepNs(hz, fps)
    }

    fun reset() {
        slow = false
        calmS = 0.0
    }

    companion object {
        const val FPS = 60.0
        const val FPS_SLOW = 30.0
        const val FPS_PINCH = 60.0
        const val SLOW_PX = 45.0
        const val SLOW_OUT = 1.3
        const val SLOW_AFTER_S = 1.0

        fun refreshes(hz: Float, fps: Double) = max(1, floor(hz / fps + 0.05).toInt())

        fun stepNs(hz: Float, fps: Double): Long =
            if (hz <= 0f || fps < 1.0) 0L else (refreshes(hz, fps) * 1e9 / hz).toLong()

        // Allow half a display frame of timing jitter.
        fun due(sinceNs: Long, stepNs: Long, hz: Float): Boolean = sinceNs >= stepNs - (0.5e9 / hz).toLong()
    }
}
