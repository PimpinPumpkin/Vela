package app.vela.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import app.vela.core.timeline.TimelineHealth
import app.vela.core.timeline.TimelineStore
import app.vela.service.TimelineMotion
import app.vela.service.TimelineService
import java.io.File

/**
 * The offline timeline switch (2026-10-05, pref `timeline_on` in vela_settings, OFF until the user
 * turns it on): where you go, saved on the phone only, shown by day on the You page's Timeline.
 * While on, [TimelineService] records with a notification while the phone moves. It is started from the
 * foreground by [set] and by the activity resuming ([ensureRunning]), and from the background only by
 * a Play services movement event ([TimelineMotion]); a still phone runs nothing.
 */
object Timeline {
    private const val KEY = "timeline_on"
    val on = mutableStateOf(false)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
    }

    /** The switch read straight from the prefs, for receivers that may run before [init]. */
    fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    /** The recorder's status log (no coordinates), read by the Timeline settings status line. */
    fun health(context: Context): TimelineHealth = TimelineMotion.health(context)

    fun set(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY, value).apply()
        on.value = value
        if (value) {
            ensureRunning(context, force = true)
        } else {
            runCatching { context.stopService(Intent(context, TimelineService::class.java)) }
            TimelineMotion.disarm(context)
        }
    }

    /**
     * With the timeline on and precise location granted: (re)arms the motion triggers (Play services
     * forgets them on a reboot or an update; unless [force] this only acts about once a day) and, when
     * the phone is not known to be at a stay, starts the recorder from the foreground so it records
     * until it proves still. At a known stay with the triggers armed nothing is started: the
     * transition or the geofence wakes the recorder when the phone moves.
     */
    fun ensureRunning(context: Context, force: Boolean = false) {
        if (!on.value) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val armed = TimelineMotion.rearm(context, force)
        if (TimelineService.instance != null) return
        if (armed && TimelineMotion.stay(context) != null) return
        runCatching { ContextCompat.startForegroundService(context, Intent(context, TimelineService::class.java)) }
    }

    fun store(context: Context) = TimelineStore(File(context.filesDir, "timeline"))

    private fun prefs(context: Context) = context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}
