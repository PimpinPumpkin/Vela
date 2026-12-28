package app.vela.ui.map

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.model.ManeuverType
import app.vela.core.nav.InterchangeTrigger

/**
 * Close-up at grade separated interchanges (SPEC 4.7g): near a ramp, fork, keep or merge the drive camera eases in,
 * and back out once the junction is passed. A zoom chosen by hand cancels it for that maneuver.
 */
internal object InterchangeCamSpec {
    /** Zoom levels the close-up moves in by, above the drive view. */
    const val DZOOM = 1.0
    /** The close-up's zoom, at least: the scale a freeway lane reads at. */
    const val VIEW_ZOOM = 17.8
    /** The framed zoom never moves past this. */
    const val MAX_ZOOM = 19.0
    /** Extra pitch at full close-up. */
    const val PITCH_DELTA = 3.0
    /** Spring time constant for the zoom and pitch ease. */
    const val TAU_S = 1.2
    /** Zoom never moves faster than this. */
    const val ZOOM_RATE_PER_S = 0.4
    /** Tilt never moves faster than this. */
    const val TILT_RATE_PER_S = 4.0

    /** The zoom to add to [zoom] when the close-up is [zoomDelta] of the way in: at least up to [VIEW_ZOOM]. Pure. */
    fun lift(zoomDelta: Double, zoom: Double): Double =
        maxOf(zoomDelta, (VIEW_ZOOM - zoom).coerceAtLeast(0.0) * (zoomDelta / DZOOM).coerceIn(0.0, 1.0))
}

/** The per-frame interchange close-up state. All time comes in as parameters. */
internal class InterchangeCam {
    data class Out(val zoomDelta: Double, val pitchDelta: Double)

    private val x = doubleArrayOf(0.0, 0.0)
    private val v = doubleArrayOf(0.0, 0.0)
    private var cancelStep = -1

    fun reset() {
        x.fill(0.0); v.fill(0.0); cancelStep = -1
    }

    /** A pinch or pan cancels the close-up for [step]: it stays off until the step moves on. */
    fun cancelFor(step: Int) {
        cancelStep = step
    }

    fun isCancelled(step: Int): Boolean = step == cancelStep

    fun step(
        dtS: Float,
        aheadM: Double,
        speedMps: Double,
        type: ManeuverType?,
        stepIdx: Int,
        enabled: Boolean,
    ): Out {
        val target = if (!enabled || type == null || stepIdx == cancelStep) 0.0
        else InterchangeTrigger.target(type, aheadM, speedMps)
        val dt = dtS.coerceAtLeast(0f).toDouble()
        if (dt > 0.0) {
            spring(0, InterchangeCamSpec.DZOOM * target, dt, InterchangeCamSpec.TAU_S, InterchangeCamSpec.ZOOM_RATE_PER_S)
            spring(1, InterchangeCamSpec.PITCH_DELTA * target, dt, InterchangeCamSpec.TAU_S, InterchangeCamSpec.TILT_RATE_PER_S)
        }
        return Out(x[0], x[1])
    }

    /** One critically damped (zeta = 1) spring step with an optional rate cap. */
    private fun spring(i: Int, target: Double, dt: Double, tau: Double, maxRate: Double) {
        val w = 1.0 / tau
        val before = x[i]
        v[i] += (w * w * (target - x[i]) - 2.0 * w * v[i]) * dt
        x[i] += v[i] * dt
        if (maxRate.isFinite()) {
            val dx = x[i] - before
            val cap = maxRate * dt
            if (dx > cap) { x[i] = before + cap; v[i] = cap / dt }
            else if (dx < -cap) { x[i] = before - cap; v[i] = -cap / dt }
        }
    }
}

/** Settings > Navigation "Zoom in at interchanges", on by default (pref `nav_interchange_closeup`). */
object InterchangeCloseupPref {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "nav_interchange_closeup"
}
