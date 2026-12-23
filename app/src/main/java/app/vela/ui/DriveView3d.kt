package app.vela.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf

/**
 * The 3D drive view (SPEC 4.7c): full-height buildings, wider roads, raised overpasses and a camera that moves in before
 * turns and exits. The button in the drive's column and Settings > Navigation switch it. It lasts for one drive:
 * `NavController` switches it off again when the drive ends, since it draws more and uses more battery.
 */
object DriveView3d {
    val on = mutableStateOf(false)

    /** When it last came on (uptime ms): the ring that runs out from the car plays then. */
    val switchedAt = mutableLongStateOf(0L)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        if (value) switchedAt.longValue = SystemClock.uptimeMillis()
        if (on.value == value) return
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "drive_view_3d"
}
