package app.vela.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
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
import android.os.Handler
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.vela.core.timeline.Motion
import app.vela.core.timeline.MotionEvent
import app.vela.core.timeline.RecorderPolicy
import app.vela.core.timeline.SamplingPlan
import app.vela.core.timeline.TimelineHealth
import app.vela.ui.Timeline
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.io.File

/** Where the phone was last confirmed still: the stay the next departure anchor belongs to. */
data class Stay(val tMs: Long, val lat: Double, val lng: Double)

/**
 * The timeline recorder's triggers (TL-2). With Google Play services the recorder sleeps while the
 * phone is still: Play services' own activity-recognition hub raises a transition when it starts
 * moving, a 150 m geofence around the stay is the backstop, and this app runs nothing and asks for no
 * location in between. Without Play services ([playAvailable] false) the AOSP motion sensors
 * (significant motion, stationary detect) gate the old GPS recorder instead; that path keeps the
 * service alive idle, since nothing else can wake it.
 */
object TimelineMotion {
    const val ACTION_TRANSITION = "app.vela.timeline.TRANSITION"
    const val ACTION_GEOFENCE = "app.vela.timeline.GEOFENCE"
    const val ACTION_EVENTS = "app.vela.timeline.EVENTS"
    const val ACTION_HINT = "app.vela.timeline.HINT"
    const val EXTRA_CODES = "codes"
    const val EXTRA_TIMES = "times"
    const val EXTRA_T = "t"

    private const val PREFS = "vela_timeline_rec"
    private const val GEOFENCE_ID = "vela-stay"
    /** The registration lives in Play services and is lost on a reboot or an update; this is the daily re-check. */
    private const val REARM_EVERY_MS = 20 * 3_600_000L

    /** True when Google Play services can serve activity transitions, geofences and fused location. */
    fun playAvailable(context: Context): Boolean =
        runCatching { GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS }
            .getOrDefault(false)

    fun health(context: Context) = TimelineHealth(File(context.applicationContext.filesDir, "timeline-health.log"))

    fun has(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    // ---- the stay -------------------------------------------------------------------------------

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

    // ---- arming ---------------------------------------------------------------------------------

    /**
     * Asks Play services for the activity transitions (ENTER and EXIT of vehicle, bicycle, running,
     * walking, still) and, when the phone is at a stay, puts its geofence back. Safe to call often:
     * unless [force], it does nothing within [REARM_EVERY_MS] of the last successful arm. Returns
     * whether the transitions are (now or recently) armed; false without Play services or the
     * activity-recognition permission (the reason goes to the health log).
     */
    fun rearm(context: Context, force: Boolean = false, done: (() -> Unit)? = null): Boolean {
        val app = context.applicationContext
        val h = health(app)
        if (!playAvailable(app)) {
            h.log(TimelineHealth.ARM, "no Play services: motion sensors instead")
            done?.invoke()
            return false
        }
        if (Build.VERSION.SDK_INT >= 29 && !has(app, Manifest.permission.ACTIVITY_RECOGNITION)) {
            h.log(TimelineHealth.PERM, "activity recognition not granted")
            done?.invoke()
            return false
        }
        stay(app)?.let { watchStay(app, it.lat, it.lng) }
        val sp = prefs(app)
        // A reboot wipes the registration; the boot receiver can be missed, so the boot count says it too.
        val boot = runCatching { android.provider.Settings.Global.getInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT) }.getOrDefault(0)
        val sameBoot = sp.getInt("armed_boot", -1) == boot
        if (!force && sameBoot && System.currentTimeMillis() - sp.getLong("armed_ms", 0L) < REARM_EVERY_MS) {
            done?.invoke()
            return true
        }
        return runCatching {
            ActivityRecognition.getClient(app).requestActivityTransitionUpdates(ActivityTransitionRequest(transitions()), pending(app, ACTION_TRANSITION, 20))
                .addOnSuccessListener {
                    sp.edit().putLong("armed_ms", System.currentTimeMillis()).putInt("armed_boot", boot).apply()
                    h.log(TimelineHealth.ARM, "transitions armed")
                }
                .addOnFailureListener { h.log(TimelineHealth.ARM, "arm failed: ${it.javaClass.simpleName} ${it.message}") }
                .addOnCompleteListener { done?.invoke() }
            true
        }.getOrElse {
            h.log(TimelineHealth.ARM, "arm threw: ${it.javaClass.simpleName}")
            done?.invoke()
            false
        }
    }

    /**
     * Whether a location service started now, from an event, would get location. Android 11+ gives a
     * location service started while Vela is in the background no location without "Allow all the
     * time" (Android 14 refuses the start with a SecurityException); with Vela on screen it is fine.
     */
    private fun backgroundStartUseful(app: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30 || has(app, Manifest.permission.ACCESS_BACKGROUND_LOCATION)) return true
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        runCatching { android.app.ActivityManager.getMyMemoryState(info) }
        return info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    /** Turning the timeline off: the transitions and the stay geofence go, and the stay is forgotten. */
    fun disarm(context: Context) {
        val app = context.applicationContext
        runCatching { ActivityRecognition.getClient(app).removeActivityTransitionUpdates(pending(app, ACTION_TRANSITION, 20)) }
        unwatchStay(app)
        clearStay(app)
        prefs(app).edit().remove("armed_ms").apply()
    }

    @SuppressLint("MissingPermission")
    fun watchStay(context: Context, lat: Double, lng: Double): Boolean {
        val app = context.applicationContext
        val h = health(app)
        if (!playAvailable(app)) return false
        if (Build.VERSION.SDK_INT >= 29 && !has(app, Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
            h.log(TimelineHealth.PERM, "stay geofence needs Allow all the time")
            return false
        }
        return runCatching {
            val g = Geofence.Builder().setRequestId(GEOFENCE_ID)
                .setCircularRegion(lat, lng, RecorderPolicy.STAY_RADIUS_M)
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
                .setNotificationResponsiveness(RecorderPolicy.GEOFENCE_RESPONSIVENESS_MS)
                .build()
            val req = GeofencingRequest.Builder().setInitialTrigger(0).addGeofence(g).build()
            LocationServices.getGeofencingClient(app).addGeofences(req, pending(app, ACTION_GEOFENCE, 21))
                .addOnFailureListener { h.log(TimelineHealth.STAY, "geofence failed: ${it.javaClass.simpleName} ${it.message}") }
            true
        }.getOrDefault(false)
    }

    fun unwatchStay(context: Context) {
        val app = context.applicationContext
        runCatching { LocationServices.getGeofencingClient(app).removeGeofences(pending(app, ACTION_GEOFENCE, 21)) }
    }

    private fun transitions(): List<ActivityTransition> {
        val out = ArrayList<ActivityTransition>()
        val kinds = intArrayOf(DetectedActivity.IN_VEHICLE, DetectedActivity.ON_BICYCLE, DetectedActivity.RUNNING, DetectedActivity.WALKING, DetectedActivity.STILL)
        for (k in kinds) {
            out += ActivityTransition.Builder().setActivityType(k).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
            out += ActivityTransition.Builder().setActivityType(k).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT).build()
        }
        return out
    }

    /** Explicit and mutable: Play services adds the result to the intent it fires. */
    private fun pending(context: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context, code, Intent(context, TimelineMotionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )

    /** Without Play services nothing but this start brings the recorder back after a restart of the phone, and Android
     *  allows it only with precise location all the time. */
    fun restartWithoutPlay(context: Context) {
        val app = context.applicationContext
        if (!has(app, Manifest.permission.ACCESS_FINE_LOCATION) ||
            (Build.VERSION.SDK_INT >= 29 && !has(app, Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        ) {
            health(app).log(TimelineHealth.PERM, "recorder not started: needs precise location, all the time")
            return
        }
        startService(app, Intent(app, TimelineService::class.java))
    }

    // ---- events ---------------------------------------------------------------------------------

    /** The transitions in [intent] as [MotionEvent]s at wall-clock time, oldest first. */
    fun eventsFrom(intent: Intent): List<MotionEvent> {
        val res = ActivityTransitionResult.extractResult(intent) ?: return emptyList()
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        return res.transitionEvents.mapNotNull { e ->
            val m = motionOf(e.activityType) ?: return@mapNotNull null
            val wall = nowWall - (nowElapsed - e.elapsedRealTimeNanos / 1_000_000L)
            MotionEvent(m, e.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER, minOf(wall, nowWall))
        }.sortedBy { it.tMs }
    }

    private fun motionOf(activityType: Int): Motion? = when (activityType) {
        DetectedActivity.IN_VEHICLE -> Motion.VEHICLE
        DetectedActivity.ON_BICYCLE -> Motion.CYCLING
        DetectedActivity.RUNNING -> Motion.RUNNING
        DetectedActivity.WALKING -> Motion.WALKING
        DetectedActivity.STILL -> Motion.STILL
        else -> null
    }

    /**
     * Hands events to the recorder. A running recorder gets them directly; otherwise the service is
     * started from here ONLY for an event that starts movement, the case Android allows a location
     * service to start from the background (and only with "Allow all the time"). A refusal goes to
     * the health log, which is how a phone test sees it.
     */
    fun deliver(context: Context, events: List<MotionEvent>, source: String) {
        val app = context.applicationContext
        if (events.isEmpty()) return
        val h = health(app)
        if (!has(app, Manifest.permission.ACCESS_FINE_LOCATION)) {
            h.log(TimelineHealth.PERM, "event ignored: precise location not granted")
            return
        }
        h.log(TimelineHealth.EVENT, source + ": " + events.joinToString(" ") { it.motion.name.lowercase() + (if (it.enter) "+" else "-") })
        TimelineService.instance?.let { it.post(events); return }
        if (events.none { it.startsMovement }) return
        if (!backgroundStartUseful(app)) {
            h.log(TimelineHealth.PERM, "recorder not started: needs location Allow all the time")
            return
        }
        startService(
            app,
            Intent(app, TimelineService::class.java).setAction(ACTION_EVENTS)
                .putExtra(EXTRA_CODES, IntArray(events.size) { events[it].motion.ordinal * 2 + (if (events[it].enter) 1 else 0) })
                .putExtra(EXTRA_TIMES, LongArray(events.size) { events[it].tMs }),
        )
    }

    /** A geofence EXIT (or any "it moved" hint): starts the recorder with the mode left to the fixes. */
    fun deliverHint(context: Context, tMs: Long, source: String) {
        val app = context.applicationContext
        if (!has(app, Manifest.permission.ACCESS_FINE_LOCATION)) {
            health(app).log(TimelineHealth.PERM, "event ignored: precise location not granted")
            return
        }
        health(app).log(TimelineHealth.EVENT, "$source: moved")
        TimelineService.instance?.let { it.postHint(tMs); return }
        if (!backgroundStartUseful(app)) {
            health(app).log(TimelineHealth.PERM, "recorder not started: needs location Allow all the time")
            return
        }
        startService(app, Intent(app, TimelineService::class.java).setAction(ACTION_HINT).putExtra(EXTRA_T, tMs))
    }

    fun decode(intent: Intent): List<MotionEvent> {
        val codes = intent.getIntArrayExtra(EXTRA_CODES) ?: return emptyList()
        val times = intent.getLongArrayExtra(EXTRA_TIMES) ?: return emptyList()
        val all = Motion.values()
        return codes.indices.mapNotNull { i ->
            val m = all.getOrNull(codes[i] / 2) ?: return@mapNotNull null
            MotionEvent(m, codes[i] % 2 == 1, times.getOrElse(i) { System.currentTimeMillis() })
        }
    }

    private fun startService(app: Context, intent: Intent) {
        try {
            ContextCompat.startForegroundService(app, intent)
        } catch (t: Throwable) {
            health(app).log(TimelineHealth.START, "refused: ${t.javaClass.simpleName}")
        }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Play services' activity-transition and geofence events, delivered with the app closed. */
class TimelineMotionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Timeline.isOn(context)) return
        when (intent.action) {
            TimelineMotion.ACTION_TRANSITION ->
                if (ActivityTransitionResult.hasResult(intent)) TimelineMotion.deliver(context, TimelineMotion.eventsFrom(intent), "transition")
            TimelineMotion.ACTION_GEOFENCE -> {
                val ev = GeofencingEvent.fromIntent(intent) ?: return
                if (ev.hasError()) {
                    TimelineMotion.health(context).log(TimelineHealth.STAY, "geofence error ${ev.errorCode}")
                } else if (ev.geofenceTransition == Geofence.GEOFENCE_TRANSITION_EXIT) {
                    TimelineMotion.deliverHint(context, System.currentTimeMillis(), "geofence")
                }
            }
        }
    }
}

/** A reboot or an app update wipes the Play services registrations: put them back. */
class TimelineBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Timeline.isOn(context)) return
        TimelineMotion.health(context).log(TimelineHealth.BOOT, intent.action ?: "boot")
        if (!TimelineMotion.playAvailable(context)) {
            TimelineMotion.restartWithoutPlay(context)
            return
        }
        // Held until Play services answers (at most ~10 s): right after boot the process would
        // otherwise be cached, and frozen or killed, before the request reached Play services.
        val pending = goAsync()
        val once = java.util.concurrent.atomic.AtomicBoolean(false)
        val finish = { if (once.compareAndSet(false, true)) runCatching { pending.finish() } }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ finish() }, 9_000L)
        TimelineMotion.rearm(context, force = true) { finish() }
    }
}

/** What the recorder service needs from a location source, so the Play and the AOSP paths share one service. */
internal interface RecorderBackend {
    /** (Re)start continuous updates in [plan]. */
    fun sample(plan: SamplingPlan)

    /** Stop continuous updates (the stay's anchor is written; nothing is requested while still). */
    fun pause()

    /** One fix at the stay, or null when none came. Answers on the recorder's handler thread. */
    fun oneFix(callback: (Location?) -> Unit)

    /**
     * Wake the recorder when the phone leaves this stay (the Play path uses the geofence, the AOSP path
     * significant motion). False when nothing could be armed, so the caller must not stop the service.
     */
    fun watchStay(lat: Double, lng: Double): Boolean

    /** Re-asks for a one-shot trigger that has already fired (AOSP stationary detect); nothing to do on the Play path. */
    fun keepWatching() {}

    fun unwatchStay()

    /** The service is going away: drop what dies with it (the stay geofence survives). */
    fun close()
}

/** Fused location from Play services: batched, one wake a minute at most while moving. */
internal class FusedBackend(
    private val context: Context,
    private val handler: Handler,
    private val onFix: (Location) -> Unit,
) : RecorderBackend {
    private val client = LocationServices.getFusedLocationProviderClient(context)
    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            for (loc in result.locations) onFix(loc)
        }
    }

    @SuppressLint("MissingPermission")
    override fun sample(plan: SamplingPlan) {
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, plan.intervalMs)
            .setMinUpdateIntervalMillis(plan.minIntervalMs)
            .setMinUpdateDistanceMeters(plan.minDistanceM)
            .setMaxUpdateDelayMillis(plan.maxDelayMs)
            .build()
        client.requestLocationUpdates(req, callback, handler.looper)
    }

    override fun pause() {
        client.removeLocationUpdates(callback)
    }

    @SuppressLint("MissingPermission")
    override fun oneFix(done: (Location?) -> Unit) {
        val req = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
            .setDurationMillis(20_000L)
            .setMaxUpdateAgeMillis(60_000L)
            .build()
        client.getCurrentLocation(req, CancellationTokenSource().token)
            .addOnSuccessListener { loc -> handler.post { done(loc) } }
            .addOnFailureListener { handler.post { done(null) } }
    }

    override fun watchStay(lat: Double, lng: Double): Boolean = TimelineMotion.watchStay(context, lat, lng)

    override fun unwatchStay() {
        TimelineMotion.unwatchStay(context)
    }

    override fun close() {
        pause()
    }
}

/**
 * The no-Play-services recorder: the plain AOSP GPS and passive feeds, but only while the phone moves.
 * The stationary-detect trigger says it stopped; the significant-motion trigger says it moved again.
 * Both are one-shot sensor triggers that cost nothing while they wait.
 */
internal class AospBackend(
    context: Context,
    private val handler: Handler,
    private val onFix: (Location) -> Unit,
    private val onMoved: () -> Unit,
    private val onStationary: () -> Unit,
) : RecorderBackend {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val significant: Sensor? = sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
    private val stationary: Sensor? = sm.getDefaultSensor(Sensor.TYPE_STATIONARY_DETECT)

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
    override fun sample(plan: SamplingPlan) {
        runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, plan.intervalMs, plan.minDistanceM, listener, handler.looper) }
        runCatching { lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, plan.intervalMs, plan.minDistanceM, listener, handler.looper) }
        stationary?.let { runCatching { sm.requestTriggerSensor(stillTrigger, it) } }
    }

    override fun pause() {
        runCatching { lm.removeUpdates(listener) }
        stationary?.let { runCatching { sm.cancelTriggerSensor(stillTrigger, it) } }
    }

    @SuppressLint("MissingPermission")
    override fun oneFix(callback: (Location?) -> Unit) {
        // The newest fix any provider has (the recorder was just sampling GPS and the passive feed).
        val loc = listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
        handler.post { callback(loc) }
    }

    override fun keepWatching() {
        stationary?.let { runCatching { sm.requestTriggerSensor(stillTrigger, it) } }
    }

    override fun watchStay(lat: Double, lng: Double): Boolean =
        significant?.let { runCatching { sm.requestTriggerSensor(movedTrigger, it) }.getOrDefault(false) } ?: false

    override fun unwatchStay() {
        significant?.let { runCatching { sm.cancelTriggerSensor(movedTrigger, it) } }
    }

    override fun close() {
        pause()
        unwatchStay()
    }
}
