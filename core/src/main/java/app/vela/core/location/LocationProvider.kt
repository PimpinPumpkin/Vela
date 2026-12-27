package app.vela.core.location

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.getSystemService
import app.vela.core.model.LatLng
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Provider name on a fix that stands for the simulated position. */
const val SIM_PROVIDER = "sim"
/** Provider name on a fix from a demo drive or a trip replay. */
const val REPLAY_PROVIDER = "replay"

/** One point of a recorded trip, replayed as a synthetic [Location]. */
data class ReplayFix(val lat: Double, val lng: Double, val t: Long, val bearing: Float, val speed: Float)

/**
 * Location, the degoogled way.
 *
 * Uses AOSP [LocationManager] — NOT FusedLocationProviderClient, which lives in
 * Play Services and is absent on GrapheneOS/Calyx/etc. The GPS is asked all the time; the
 * NETWORK provider (on GrapheneOS backed by its own BeaconDB service) only while
 * [NetworkFixGate] says so: before the first good GPS fix, as a fast coarse seed, and once the
 * GPS has been quiet. Every collector of [updates] shares one registration, so the phone's map,
 * the car screen's session and its map renderer do not each ask the system for their own.
 *
 * Cold-fix strategy (see also the PSDS tip the UI shows): we cache the last
 * known location and expose [cachedLatLng]/[lastKnown] so the map can recenter
 * instantly on launch instead of staring at null while GPS locks. Callers
 * should start collecting [updates] as early as possible (onCreate) to pre-warm.
 */
@Singleton
class LocationProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val diag: app.vela.core.diag.DiagLog,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("vela_location", Context.MODE_PRIVATE)

    private val lm: LocationManager? = context.getSystemService()

    /** The one thread the GNSS status callback is registered and let go on ([GnssWatch]). */
    private val gnssCalls by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "VelaGnss").apply { isDaemon = true } }
    }

    /** Cached last-known coordinate from a previous session, if any. */
    fun cachedLatLng(): LatLng? {
        val lat = prefs.getFloat(KEY_LAT, Float.NaN)
        val lng = prefs.getFloat(KEY_LNG, Float.NaN)
        return if (lat.isNaN() || lng.isNaN()) null else LatLng(lat.toDouble(), lng.toDouble())
    }

    /** Most recent OS last-known across providers, falling back to our cache. */
    @SuppressLint("MissingPermission")
    fun lastKnown(): LatLng? {
        pinned?.let { return it }
        val mgr = lm ?: return cachedLatLng()
        val best = PROVIDERS
            .filter { mgr.allProviders.contains(it) }
            .mapNotNull { runCatching { mgr.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
        return best?.let { LatLng(it.latitude, it.longitude) } ?: cachedLatLng()
    }

    /** Where a drive started now starts from ([StartFix]): the simulated position, else the
     *  newest of the system's last fixes that is fresh and good, with its course while moving.
     *  Null when none is, never the cache from a previous session. */
    @SuppressLint("MissingPermission")
    fun startFix(): StartFix.Fix? {
        pinned?.let { return StartFix.Fix(it, null) }
        val mgr = lm ?: return null
        val now = android.os.SystemClock.elapsedRealtimeNanos()
        val last = PROVIDERS
            .filter { mgr.allProviders.contains(it) }
            .mapNotNull { runCatching { mgr.getLastKnownLocation(it) }.getOrNull() }
        return StartFix.pick(last.map { l ->
            StartFix.Candidate(
                LatLng(l.latitude, l.longitude),
                if (l.hasAccuracy()) l.accuracy else null,
                (now - l.elapsedRealtimeNanos) / 1_000_000L,
                if (l.hasSpeed()) l.speed else null,
                if (l.hasBearing()) l.bearing else null,
            )
        })
    }

    /**
     * Cold stream of fixes from GPS + NETWORK. Caller must hold
     * ACCESS_FINE_LOCATION (checked at the UI layer before collecting).
     */
    // minDistanceM MUST stay 0: a distance filter (the old 2 m) makes LocationManager deliver
    // NOTHING while the device is stationary — so the last fix delivered while braking (with its
    // nonzero doppler speed) was the freshest data for an entire red light. The speedometer froze
    // at the braking speed, the puck's Kalman never measured 0, and the dead-reckoned puck crept
    // ahead on the stuck speed ("mph keeps going when stopped"). At 0 m the stack gets ~1 Hz
    // fixes with doppler ≈ 0 while parked and everything settles by itself; the battery delta
    // during active use is negligible (the GPS engine runs either way — the filter only gated
    // CALLBACKS, not the hardware).
    fun updates(minIntervalMs: Long = 1_000L, minDistanceM: Float = 0f): Flow<Location> = channelFlow {
        simulating.collectLatest { sim ->
            val device = if (minIntervalMs == 1_000L && minDistanceM == 0f) sharedDevice else deviceUpdates(minIntervalMs, minDistanceM)
            (if (sim) simulatedUpdates() else device).collect { send(it) }
        }
    }

    /** The one device registration every default collector of [updates] shares. It starts with
     *  the first collector and ends with the last. */
    private val sharedDevice: Flow<Location> by lazy {
        deviceUpdates(1_000L, 0f).shareIn(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), SharingStarted.WhileSubscribed())
    }

    /** A pretend position (Settings > Diagnostics > Simulate my location). While set, [lastKnown]
     *  and [updates] answer with it and the phone's own fixes are not asked for at all. The phone
     *  map applies the setting itself; this is what makes the car screens follow it too, so a
     *  demo on a head unit never shows where the phone really is. */
    var pinned: LatLng?
        get() = pinnedPoint
        set(value) { pinnedPoint = value; simulating.value = value != null || replayActive }

    @Volatile private var pinnedPoint: LatLng? = null
    @Volatile private var replayActive = false
    private val simulating = MutableStateFlow(false)
    /** Fixes of a running [replay], so every collector of [updates] follows the same drive. */
    private val mirrored = MutableSharedFlow<Location>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private fun simulatedUpdates(): Flow<Location> = channelFlow {
        launch { mirrored.collect { send(it) } }
        while (true) {
            val p = pinnedPoint
            if (p != null && !replayActive) {
                // The boot clock as well as the wall clock, as a real fix carries: the feeds time a
                // fix by elapsedRealtimeNanos and fall back to the wall clock without it, and a wall
                // clock time sorts after every real fix that follows.
                send(Location(SIM_PROVIDER).apply {
                    latitude = p.lat; longitude = p.lng; accuracy = 5f
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                })
            }
            delay(1_000)
        }
    }

    @SuppressLint("MissingPermission")
    private fun deviceUpdates(minIntervalMs: Long, minDistanceM: Float): Flow<Location> =
        callbackFlow {
            val mgr = lm ?: run { close(); return@callbackFlow }
            // An explicit object, NOT the SAM lambda: the lambda only implements
            // onLocationChanged. The provider-state callbacks have default bodies only from
            // Android 11 - on 10 and below the framework interface has none, and the OS calls
            // onProviderDisabled as soon as a registered provider is off (degoogled devices
            // often have the NETWORK provider present but disabled), so the lambda died with
            // AbstractMethodError on every launch (user report, Android 10).
            // Diagnostics (issue #362, a phone that "never" gets a fix): which providers exist
            // and are on, then how long the FIRST fix took and from which provider. No
            // coordinates are recorded.
            val startedAt = android.os.SystemClock.elapsedRealtime()
            var firstLogged = false
            fun deliver(loc: Location) {
                if (!firstLogged) {
                    firstLogged = true
                    diag.record(
                        "location",
                        "first fix from ${loc.provider} after ${(android.os.SystemClock.elapsedRealtime() - startedAt) / 1000} s",
                        "accuracy=${if (loc.hasAccuracy()) loc.accuracy.toInt().toString() + " m" else "none"} speed=${loc.hasSpeed()}",
                    )
                }
                cache(loc)
                trySend(loc)
            }
            // The network provider is asked only while the gate wants it, on its own listener so
            // it can be let go alone. All of it runs on the main looper.
            val gate = NetworkFixGate()
            val main = android.os.Handler(Looper.getMainLooper())
            var netAsked = false
            val netListener = object : LocationListener {
                override fun onLocationChanged(loc: Location) = deliver(loc)
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }
            val hasNetwork = mgr.allProviders.contains(LocationManager.NETWORK_PROVIDER)
            val hasGps = mgr.allProviders.contains(LocationManager.GPS_PROVIDER)
            var gpsAsked = false
            var askedPrecise = hasPrecise()
            lateinit var check: Runnable
            val listener = object : LocationListener {
                override fun onLocationChanged(loc: Location) {
                    deliver(loc)
                    gate.onGps(android.os.SystemClock.elapsedRealtime(), if (loc.hasAccuracy()) loc.accuracy else null)
                    check.run()
                }

                override fun onProviderEnabled(provider: String) {}

                override fun onProviderDisabled(provider: String) {}

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }
            // One provider's request, true when the system took it. The system fixes a request's
            // precision when it is made: one made with only approximate location granted stays
            // approximate (a fix every 10 minutes, moved by up to a couple of kilometers) after
            // precise is granted, and some versions refuse the GPS then. Every collector shares
            // this feed, so both requests are made again once precise is granted, and a refused
            // one is retried.
            var refusedLogged = false
            fun ask(provider: String, to: LocationListener): Boolean = runCatching {
                mgr.requestLocationUpdates(provider, minIntervalMs, minDistanceM, to, Looper.getMainLooper())
            }.onFailure {
                if (!refusedLogged) {
                    refusedLogged = true
                    diag.record("location", "$provider refused: ${it.javaClass.simpleName}", "precise=${hasPrecise()}")
                }
            }.isSuccess
            check = Runnable {
                val now = android.os.SystemClock.elapsedRealtime()
                gate.update(now)
                val precise = hasPrecise()
                if (precise != askedPrecise) {
                    askedPrecise = precise
                    if (gpsAsked) mgr.removeUpdates(listener)
                    if (netAsked) mgr.removeUpdates(netListener)
                    gpsAsked = false
                    netAsked = false
                }
                if (hasGps && !gpsAsked) gpsAsked = ask(LocationManager.GPS_PROVIDER, listener)
                val want = gate.on && hasNetwork
                if (want != netAsked) {
                    netAsked = want && ask(LocationManager.NETWORK_PROVIDER, netListener)
                    if (!want) mgr.removeUpdates(netListener)
                }
                main.removeCallbacks(check)
                val refused = (hasGps && !gpsAsked) || (want && !netAsked)
                val next = gate.nextCheckMs()?.let { (it - now).coerceAtLeast(0L) }
                listOfNotNull(next, ASK_AGAIN_MS.takeIf { refused || !precise }).minOrNull()?.let { main.postDelayed(check, it) }
            }
            diag.record(
                "location",
                "providers: " + PROVIDERS.joinToString(" ") { p ->
                    if (!mgr.allProviders.contains(p)) "$p=absent"
                    else "$p=" + (if (runCatching { mgr.isProviderEnabled(p) }.getOrDefault(false)) "on" else "off")
                },
                "all: ${mgr.allProviders.joinToString(",")} precise=${hasPrecise()}",
            )
            // The GPS, and the network provider as the gate starts: asked, until the GPS settles.
            // Run now on the main looper, where every collector of the shared feed starts it.
            if (Looper.myLooper() == Looper.getMainLooper()) check.run() else main.post(check)
            // The satellites' signal strength while the updates run (GnssSignal): it tells a fix
            // under open sky from one through a roof, which the fix's own accuracy does not.
            val gnss = object : android.location.GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: android.location.GnssStatus) {
                    val used = ArrayList<Double>()
                    for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used += status.getCn0DbHz(i).toDouble()
                    GnssSignal.update(used, android.os.SystemClock.elapsedRealtime())
                }
            }
            // Registered and let go off the main thread (GnssWatch); the status still arrives on it.
            val gnssWatch = GnssWatch(gnssCalls, register = { mgr.registerGnssStatusCallback(gnss, main) }, unregister = { mgr.unregisterGnssStatusCallback(gnss) })
            gnssWatch.start()
            awaitClose {
                main.removeCallbacks(check)
                mgr.removeUpdates(listener)
                mgr.removeUpdates(netListener)
                gnssWatch.stop()
            }
        }

    /** Replay a recorded trip as a synthetic fix stream — same shape as [updates], so
     *  the nav loop, camera and dot run exactly as if driving. Gaps between fixes are
     *  honored (divided by [speedup], capped at 2 s so a long stop doesn't stall). */
    fun replay(fixes: List<ReplayFix>, speedup: Float = 1f): Flow<Location> = replay(fixes, { speedup }, 0)

    /** A replay whose speed can change while it runs ([speed] is read before every fix; 0 = paused)
     *  and that can start partway in: fixes before [startAt] are emitted with no wait, so the
     *  consumer runs through them to arrive at that moment in the right state. */
    fun replay(fixes: List<ReplayFix>, speed: () -> Float, startAt: Int): Flow<Location> = flow {
        replayActive = true
        simulating.value = true
        try {
        var prevT: Long? = null
        for ((i, fix) in fixes.withIndex()) {
            while (i >= startAt && speed() <= 0f) delay(100)
            val gap = if (i < startAt) 0L else prevT?.let { ((fix.t - it) / speed().coerceAtLeast(0.1f)).toLong().coerceIn(0L, 2_000L) } ?: 0L
            if (gap > 0) delay(gap)
            prevT = fix.t
            val loc = Location(REPLAY_PROVIDER).apply {
                latitude = fix.lat
                longitude = fix.lng
                bearing = fix.bearing
                this.speed = fix.speed
                accuracy = 5f
                time = fix.t // recorded fix time, so consumers can compute the real inter-fix dt
            }
            if (i >= startAt) mirrored.tryEmit(loc)
            emit(loc)
        }
        } finally {
            replayActive = false
            simulating.value = pinnedPoint != null
        }
    }

    private var cachedAtMs = 0L
    private var cachedLat = Double.NaN
    private var cachedLng = Double.NaN

    /** The last-known seed for the next launch: written at most once a minute, or sooner after
     *  moving [CACHE_MOVE_M], not on every fix (each write rewrote the prefs file, ~2 a second
     *  with GPS and network both on). */
    private fun cache(loc: Location) {
        val now = android.os.SystemClock.elapsedRealtime()
        val moved = if (cachedLat.isNaN()) Float.MAX_VALUE else FloatArray(1).also {
            Location.distanceBetween(cachedLat, cachedLng, loc.latitude, loc.longitude, it)
        }[0]
        if (now - cachedAtMs < CACHE_EVERY_MS && moved < CACHE_MOVE_M) return
        cachedAtMs = now; cachedLat = loc.latitude; cachedLng = loc.longitude
        prefs.edit()
            .putFloat(KEY_LAT, loc.latitude.toFloat())
            .putFloat(KEY_LNG, loc.longitude.toFloat())
            .apply()
    }

    /** A location permission, precise or approximate, is granted. Reads the grant; asks for nothing. */
    fun hasPermission(): Boolean = PERMISSIONS.any {
        context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /** Precise location is granted, without which the system refuses the GPS. */
    private fun hasPrecise(): Boolean =
        context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Fixes can arrive: a permission is granted and a provider is switched on, or a position is
     *  being simulated. */
    fun canLocate(): Boolean = pinned != null ||
        (hasPermission() && PROVIDERS.any { p -> runCatching { lm?.isProviderEnabled(p) == true }.getOrDefault(false) })

    /** The system has a network location provider and it is on. Without one (GrapheneOS until
     *  its Network location is switched on, any phone with it off) only GPS answers, and indoors
     *  that can be never. */
    fun networkLocationOn(): Boolean =
        runCatching { lm?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true }.getOrDefault(false)

    private companion object {
        // GPS first (accurate), NETWORK second (fast coarse seed).
        val PROVIDERS = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        val PERMISSIONS = listOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        /** How often a refused provider is asked again, and the grant read while it is approximate. */
        const val ASK_AGAIN_MS = 3_000L
        const val CACHE_EVERY_MS = 60_000L
        const val CACHE_MOVE_M = 100f
        const val KEY_LAT = "last_lat"
        const val KEY_LNG = "last_lng"
    }
}
