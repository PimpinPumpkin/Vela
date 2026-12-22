package app.vela.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import app.vela.core.timeline.TimelineStore
import app.vela.service.TimelineService
import app.vela.service.TimelineState
import java.io.File

/**
 * The timeline (SPEC 5.12): where you go, saved on the phone only. OFF until the user turns it on. While it is on, [TimelineService]
 * records with a notification, asking for location only while the phone moves. It is started with Vela on screen ([set], [ensureRunning]) and
 * after a restart of the phone.
 */
object Timeline {
    private const val KEY = "timeline_on"
    val on = mutableStateOf(false)

    fun init(context: Context) { on.value = isOn(context) }

    /** The switch read straight from the prefs, for a receiver that may run before [init]. */
    fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    fun set(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY, value).apply()
        on.value = value
        if (value) ensureRunning(context) else {
            runCatching { context.stopService(Intent(context, TimelineService::class.java)) }
            TimelineState.clearStay(context)
        }
    }

    /** Starts the recorder when the timeline is on and precise location is granted, unless it is up. */
    fun ensureRunning(context: Context) {
        if (!on.value || TimelineService.running || !TimelineState.has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return
        runCatching { ContextCompat.startForegroundService(context, Intent(context, TimelineService::class.java)) }
    }

    fun store(context: Context) = TimelineStore(File(context.filesDir, "timeline"))

    private fun prefs(context: Context) = context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}
