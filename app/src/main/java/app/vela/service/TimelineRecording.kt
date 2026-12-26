package app.vela.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.timeline.RecorderPolicy
import app.vela.core.timeline.SamplingPlan
import app.vela.core.timeline.TimelineHealth
import app.vela.ui.Timeline
import java.io.File

/** Where the phone was last confirmed still: the stay the next departure anchor belongs to. */
data class Stay(val tMs: Long, val lat: Double, val lng: Double)

/** What the timeline recorder keeps between runs: the stay it is at and its status log. */
object TimelineState {
    private const val PREFS = "vela_timeline_rec"

    fun health(context: Context) = TimelineHealth(File(context.applicationContext.filesDir, "timeline-health.log"))

    fun has(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Whether the recorder may start with Vela closed: precise location, and "Allow all the time" on Android 10 and later. */
    fun mayStartClosed(context: Context) = has(context, Manifest.permission.ACCESS_FINE_LOCATION) &&
        (Build.VERSION.SDK_INT < 29 || has(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION))

    fun stay(context: Context): Stay? {
        val sp = prefs(context)
        if (!sp.getBoolean("at_stay", false)) return null
        return Stay(sp.getLong("stay_t", 0L), java.lang.Double.longBitsToDouble(sp.getLong("stay_lat", 0L)), java.lang.Double.longBitsToDouble(sp.getLong("stay_lng", 0L)))
    }

    fun saveStay(context: Context, s: Stay) {
        prefs(context).edit().putBoolean("at_stay", true).putLong("stay_t", s.tMs)
            .putLong("stay_lat", java.lang.Double.doubleToRawLongBits(s.lat)).putLong("stay_lng", java.lang.Double.doubleToRawLongBits(s.lng)).apply()
    }

    fun clearStay(context: Context) {
        prefs(context).edit().putBoolean("at_stay", false).apply()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Starts the recorder again after a reboot or an update of the app, when the timeline is on and Android allows it. */
class TimelineBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Timeline.isOn(context)) return
        val health = TimelineState.health(context)
        health.log(TimelineHealth.BOOT, intent.action ?: "boot")
        if (!TimelineState.mayStartClosed(context)) {
            health.log(TimelineHealth.PERM, "recorder not started: needs precise location, all the time")
            return
        }
        try {
            ContextCompat.startForegroundService(context, Intent(context, TimelineService::class.java))
        } catch (t: Throwable) {
            health.log(TimelineHealth.START, "refused: ${t.javaClass.simpleName}")
        }
    }
}

/**
 * The recorder's location and motion source: the phone's own GPS and passive feeds, asked only while the phone moves. The stationary sensor
 * says it stopped and the significant-motion sensor that it moved again; both are one-shot triggers that cost next to nothing while they
 * wait. A phone without the motion sensor looks where it is every few minutes at a stay instead.
 */
internal class RecorderSensors(
    context: Context,
    private val handler: Handler,
    private val onFix: (Location) -> Unit,
    private val onMoved: () -> Unit,
    private val onStationary: () -> Unit,
) {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val significant: Sensor? = sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
    private val stationary: Sensor? = sm.getDefaultSensor(Sensor.TYPE_STATIONARY_DETECT)
    private var slowListener: LocationListener? = null

    // Explicit object, never the SAM lambda: Android 10 and below call onProviderDisabled on it.
    private val listener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = onFix(loc)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }
    private val movedTrigger = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            handler.post { onMoved() }
        }
    }
    private val stillTrigger = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            handler.post { onStationary() }
        }
    }

    @SuppressLint("MissingPermission")
    fun sample(plan: SamplingPlan) {
        runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, plan.intervalMs, plan.minDistanceM, listener, handler.looper) }
        runCatching { lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, plan.intervalMs, plan.minDistanceM, listener, handler.looper) }
        stationary?.let { runCatching { sm.requestTriggerSensor(stillTrigger, it) } }
    }

    fun pause() {
        runCatching { lm.removeUpdates(listener) }
        stationary?.let { runCatching { sm.cancelTriggerSensor(stillTrigger, it) } }
    }

    /**
     * Where the phone is, on the recorder's handler: the newest fix any provider has, if it is no older than [FRESH_MS], else one asked of the
     * network, which gives up after half a minute. Null when there is none.
     */
    @SuppressLint("MissingPermission")
    fun oneFix(callback: (Location?) -> Unit) {
        val now = SystemClock.elapsedRealtimeNanos()
        val loc = listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { now - it.elapsedRealtimeNanos < FRESH_MS * 1_000_000L }
            .maxByOrNull { it.elapsedRealtimeNanos }
        val asked = loc == null && runCatching {
            LocationManagerCompat.getCurrentLocation(lm, LocationManager.NETWORK_PROVIDER, null as CancellationSignal?, { handler.post(it) }) { callback(it) }
        }.isSuccess
        if (!asked) handler.post { callback(loc) }
    }

    /** Asks again for the one-shot stationary trigger, which may have fired. */
    fun keepWatching() {
        stationary?.let { runCatching { sm.requestTriggerSensor(stillTrigger, it) } }
    }

    /** Calls [onMoved] once the phone leaves [stay], or, where it is still but nobody knows where, once it moves or anything gives a fix. */
    @SuppressLint("MissingPermission")
    fun watchStay(stay: LatLng?) {
        if (significant != null && runCatching { sm.requestTriggerSensor(movedTrigger, significant) }.getOrDefault(false)) return
        val slow = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                val slack = if (loc.hasAccuracy()) loc.accuracy else 0f
                if (stay == null || LatLng(loc.latitude, loc.longitude).distanceTo(stay) > RecorderPolicy.STAY_RADIUS_M + slack) onMoved()
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        slowListener = slow
        for (p in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            runCatching { lm.requestLocationUpdates(p, SLOW_MS, 0f, slow, handler.looper) }
        }
    }

    fun unwatchStay() {
        significant?.let { runCatching { sm.cancelTriggerSensor(movedTrigger, it) } }
        slowListener?.let { runCatching { lm.removeUpdates(it) } }
        slowListener = null
    }

    fun close() {
        pause()
        unwatchStay()
    }

    private companion object {
        /** How often a phone without the motion sensor looks where it is at a stay. */
        const val SLOW_MS = 5 * 60_000L
        /** An older fix does not say where the phone is now. */
        const val FRESH_MS = 10 * 60_000L
    }
}
