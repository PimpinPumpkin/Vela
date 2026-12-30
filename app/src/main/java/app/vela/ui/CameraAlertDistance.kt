package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf

/**
 * Warning trigger distances for speed and plate (Flock) cameras (issue #229).
 *
 * - [DYNAMIC] (0): speed-scaled lead (`CameraAlerts.LEAD_SECONDS`, 150-600 m), the default.
 * - Positive integer: fixed lead distance in meters ([MIN_CUSTOM_M]..[MAX_CUSTOM_M]).
 */
object CameraAlertDistance {
    const val DYNAMIC = 0
    const val MIN_CUSTOM_M = 50
    const val MAX_CUSTOM_M = 3000

    val PRESET_METERS = listOf(200, 300, 500, 750, 1000, 1500)

    val speedCamMeters = mutableIntStateOf(DYNAMIC)
    val flockMeters = mutableIntStateOf(DYNAMIC)

    fun init(context: Context) {
        val p = prefs(context)
        speedCamMeters.intValue = sanitize(p.getInt(KEY_SPEED_CAM, DYNAMIC))
        flockMeters.intValue = sanitize(p.getInt(KEY_FLOCK, DYNAMIC))
    }

    fun setSpeedCam(context: Context, meters: Int) {
        val clean = sanitize(meters)
        speedCamMeters.intValue = clean
        prefs(context).edit().putInt(KEY_SPEED_CAM, clean).apply()
    }

    fun setFlock(context: Context, meters: Int) {
        val clean = sanitize(meters)
        flockMeters.intValue = clean
        prefs(context).edit().putInt(KEY_FLOCK, clean).apply()
    }

    fun speedCamLeadM(): Double? = leadMeters(speedCamMeters.intValue)
    fun flockLeadM(): Double? = leadMeters(flockMeters.intValue)

    internal fun leadMeters(meters: Int): Double? = meters.takeIf { it > 0 }?.toDouble()

    internal fun sanitize(meters: Int): Int =
        if (meters <= 0) DYNAMIC else meters.coerceIn(MIN_CUSTOM_M, MAX_CUSTOM_M)

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_SPEED_CAM = "speed_cam_alert_dist_m"
    private const val KEY_FLOCK = "flock_alert_dist_m"
}
