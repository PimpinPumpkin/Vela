package app.vela.ui.map

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * The drive view's zoom (SPEC 4.7f): [driveBaseZoom] holds streets close at any speed and stands further out on a
 * freeway. On top of it, a DELTA layer on the existing follow
 * camera in VelaMapView, which it never rewrites. The speed feel is framing only, never
 * decoration: an acceleration lean (its zoom, pitch and anchor shares are at zero). Every output eases through a critically damped spring driven by
 * the median speed of the last 3 s, so a one-sample GPS spike cannot move the glass.
 */
internal object SpeedCam {
    const val START_KMH = 40.0 // below this, no change from today
    const val FULL_KMH = 110.0 // full feel at and above this
    const val MAX_ZOOM_OUT = 0.0 // no further look-ahead zoom-out by speed: Google Maps has none ([driveBaseZoom])
    const val MIN_ZOOM = 15.0 // the framed zoom never drops past this in navigation
    // The car stays at the same screen height and pitch at every speed: the speed feel is the zoom-out alone.
    const val ANCHOR_FRAC = 0.0 // car anchor moved down this share of screen height (was 0.08)
    const val MAX_PITCH_DEG = 0.0 // extra pitch at FULL_KMH (was 6)
    const val TILT_CAP_DEG = 60.0 // never above the app's existing nav pitch cap
    const val LEAN_FRAC = 0.02 // accel lean, share of screen height at hard accel/brake
    const val LEAN_ACCEL_REF = 3.0 // m/s^2 that maps to the full lean
    const val LEAN_MIN_KMH = 15.0 // lean is off below this
    const val MAIN_TAU_S = 2.5 // spring time constant for zoom/pitch/anchor
    const val LEAN_TAU_S = 0.3 // lean spring: with the accel window above, the lean answers and
                               // settles back on about the 1.5 s scale (a zeta-1 spring needs ~5x tau)
    const val ZOOM_RATE_PER_S = 0.3 // zoom never moves faster than this
    const val TILT_RATE_PER_S = 3.0 // tilt never moves faster than this
    const val MEDIAN_WINDOW_MS = 3_000L // smoothed-speed window
    const val ACCEL_WINDOW_MS = 750L // accel window: short enough to settle fast, long enough
                                     // that one bad sample cannot move its median either
    const val MANEUVER_M = 300.0 // fade starts this far out ...
    const val MANEUVER_S = 20.0 // ... or this many seconds out, whichever is larger
    const val RECOVER_S = 3.0 // fade back in over this long after a maneuver
    const val LOG_TAG = "VelaSpeedCam"

    /** The posted limit of the road being driven, km/h, null when not known; set with each navigation state. */
    @JvmField var postedLimitKmh: Double? = null

}

/**
 * The drive zoom at [speedMps] on a road posted [limitKmh] (null: not known), as Google Maps 26.44 draws it: a street
 * holds [STREET_ZOOM] at every speed, a freeway stands at [FREEWAY_ZOOM_SLOW] in slow traffic and a little further out
 * the faster, down to [FREEWAY_ZOOM_FAST] ([freewayShare] says which). Pure.
 */
internal fun driveBaseZoom(speedMps: Double, limitKmh: Double? = null): Double {
    val t = ((speedMps - FREEWAY_SLOW_MPS) / (FREEWAY_FAST_MPS - FREEWAY_SLOW_MPS)).coerceIn(0.0, 1.0)
    val freeway = FREEWAY_ZOOM_SLOW - t * (FREEWAY_ZOOM_SLOW - FREEWAY_ZOOM_FAST)
    return STREET_ZOOM + freewayShare(speedMps, limitKmh) * (freeway - STREET_ZOOM)
}

/** How much of a freeway the road is, 0 to 1: by its posted limit, or, with none known, by a speed only a freeway
 *  is driven at. Pure. */
internal fun freewayShare(speedMps: Double, limitKmh: Double?): Double =
    if (limitKmh != null) (if (limitKmh >= FREEWAY_LIMIT_KMH) 1.0 else 0.0)
    else ((speedMps - UNPOSTED_FREEWAY_MPS) / UNPOSTED_BLEND_MPS).coerceIn(0.0, 1.0)
/** Zoom levels further out than [driveBaseZoom] at [speedMps]: Google's stopped and starting view stands wider than its slow
 *  cruise, and the camera eases in as the car rolls. Nothing from 3 m/s. Pure. */
internal fun driveStoppedZoomOut(speedMps: Double): Double {
    val t = (speedMps / STOP_BLEND_MPS).coerceIn(0.0, 1.0)
    return STOP_ZOOM_OUT * (1.0 - t * t * (3 - 2 * t))
}
private const val STOP_ZOOM_OUT = 0.35
private const val STOP_BLEND_MPS = 3.0
private const val STREET_ZOOM = 17.3
private const val FREEWAY_ZOOM_SLOW = 16.0
private const val FREEWAY_ZOOM_FAST = 15.5
private const val FREEWAY_SLOW_MPS = 8.3
private const val FREEWAY_FAST_MPS = 27.8
private const val FREEWAY_LIMIT_KMH = 90.0
private const val UNPOSTED_FREEWAY_MPS = 22.0
private const val UNPOSTED_BLEND_MPS = 5.0

/** Zoom/pitch/anchor targets at [speedKmh]: smoothstepped from 40 to 110 km/h. Pure. */
internal fun speedCamTargets(speedKmh: Double): Triple<Double, Double, Double> {
    val t = ((speedKmh - SpeedCam.START_KMH) / (SpeedCam.FULL_KMH - SpeedCam.START_KMH)).coerceIn(0.0, 1.0)
    val e = t * t * (3.0 - 2.0 * t)
    return Triple(-SpeedCam.MAX_ZOOM_OUT * e, SpeedCam.MAX_PITCH_DEG * e, SpeedCam.ANCHOR_FRAC * e)
}

/** Maneuver fade at [distM] ahead driving [speedMps]: 1 past the fade zone, 0 at the junction. Pure. */
internal fun speedCamFade(distM: Double, speedMps: Double): Double {
    if (distM.isNaN()) return 1.0
    val zone = maxOf(SpeedCam.MANEUVER_M, SpeedCam.MANEUVER_S * speedMps.coerceAtLeast(0.0))
    if (zone <= 0.0) return 0.0
    return (distM / zone).coerceIn(0.0, 1.0)
}

/**
 * The lean as a ground offset in meters at the camera: [leanPx] screen pixels TIMES [metersPerPx]
 * (meters per physical pixel, what MapLibre's getMetersPerPixelAtLatitude returns). Dividing
 * instead gave px^2/m, hundreds of meters at street zoom, and a braking car left the screen
 * (QA D36). 0 when the scale is unknown. Pure.
 */
internal fun speedCamLeanMeters(leanPx: Double, metersPerPx: Double): Double =
    if (metersPerPx.isFinite() && metersPerPx > 0.0) leanPx * metersPerPx else 0.0

/** The per-frame speed-feel state. All time comes in as parameters, so unit tests drive it. */
internal class SpeedCamera {
    data class Out(
        val zoomDelta: Double,
        val pitchDelta: Double,
        val anchorDelta: Double,
        val leanPx: Double,
        val fade: Double,
        val speedKmh: Double,
    )

    private val samples = ArrayDeque<Pair<Long, Double>>() // (trace ms, m/s)
    private val accelSamples = ArrayDeque<Pair<Long, Double>>() // (trace ms, m/s), short window
    private val accelHist = ArrayDeque<Pair<Long, Double>>() // (trace ms, window median)
    private var lastStep = -1
    private var recoverT = SpeedCam.RECOVER_S
    private val x = doubleArrayOf(0.0, 0.0, 0.0, 0.0) // zoom, pitch, anchor, lean px
    private val v = doubleArrayOf(0.0, 0.0, 0.0, 0.0)

    fun reset() {
        samples.clear(); accelSamples.clear(); accelHist.clear()
        lastStep = -1; recoverT = SpeedCam.RECOVER_S
        x.fill(0.0); v.fill(0.0)
    }

    fun step(
        dtS: Float,
        nowMs: Long,
        speedMps: Double,
        distM: Double,
        stepIdx: Int,
        heightPx: Int,
        enabled: Boolean,
    ): Out {
        while (samples.isNotEmpty() && nowMs - samples.first().first > SpeedCam.MEDIAN_WINDOW_MS) samples.removeFirst()
        if (!speedMps.isNaN()) samples.add(nowMs to speedMps)
        val sorted = samples.map { it.second }.sorted()
        val median = if (sorted.isEmpty()) 0.0
        else if (sorted.size % 2 == 1) sorted[sorted.size / 2]
        else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        val kmh = median * 3.6
        if (stepIdx != lastStep) { lastStep = stepIdx; recoverT = 0.0 }
        else recoverT = minOf(recoverT + dtS.coerceAtLeast(0f), SpeedCam.RECOVER_S)
        val fade = speedCamFade(distM, median) * (recoverT / SpeedCam.RECOVER_S).coerceIn(0.0, 1.0)
        val (zt, pt, at) = if (enabled) speedCamTargets(kmh) else Triple(0.0, 0.0, 0.0)
        while (accelSamples.isNotEmpty() && nowMs - accelSamples.first().first > SpeedCam.ACCEL_WINDOW_MS) accelSamples.removeFirst()
        if (!speedMps.isNaN()) accelSamples.add(nowMs to speedMps)
        val aSorted = accelSamples.map { it.second }.sorted()
        val aMedian = if (aSorted.isEmpty()) median
        else if (aSorted.size % 2 == 1) aSorted[aSorted.size / 2]
        else (aSorted[aSorted.size / 2 - 1] + aSorted[aSorted.size / 2]) / 2.0
        // Accel is the slope of the window median, not of raw samples, so GPS noise and a
        // one-sample spike cannot lean the camera; the 0.3 s differencing keeps the lag small.
        while (accelHist.isNotEmpty() && nowMs - accelHist.first().first > 400L) accelHist.removeFirst()
        accelHist.add(nowMs to aMedian)
        val aSpanS = (nowMs - accelHist.first().first) / 1000.0
        val accel = if (aSpanS >= 0.25) (aMedian - accelHist.first().second) / aSpanS else 0.0
        val leanTgt = if (!enabled || kmh < SpeedCam.LEAN_MIN_KMH || heightPx <= 0) 0.0
        else (accel / SpeedCam.LEAN_ACCEL_REF).coerceIn(-1.0, 1.0) * SpeedCam.LEAN_FRAC * heightPx
        val dt = dtS.coerceAtLeast(0f).toDouble()
        if (dt > 0.0) {
            spring(0, zt * fade, dt, SpeedCam.MAIN_TAU_S, SpeedCam.ZOOM_RATE_PER_S)
            spring(1, pt * fade, dt, SpeedCam.MAIN_TAU_S, SpeedCam.TILT_RATE_PER_S)
            spring(2, at * fade, dt, SpeedCam.MAIN_TAU_S, Double.MAX_VALUE)
            spring(3, leanTgt * fade, dt, SpeedCam.LEAN_TAU_S, Double.MAX_VALUE)
        }
        return Out(x[0], x[1], x[2], x[3], fade, kmh)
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

/** Settings > Navigation "Speed-sensitive camera", on by default (pref `nav_speed_camera`). Off, the drive zooms as before. */
object SpeedCameraPref {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "nav_speed_camera"
}
