package app.vela.ui.map

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.getSystemService

/**
 * Heading follow, the locate button's second tap: the map sits on you and turns with the way the phone faces (in a moving car too), tilted.
 * [on] is the whole state: the button reads it for its look, the map's follow loop for the camera. It ends with the follow
 * (a pan, a place, a route, a drive), at a third tap and at a tap on the compass.
 */
internal object HeadingFollow {
    val on = mutableStateOf(false)

    /** Ended by two fingers turning or zooming the map: no flight back to north then. */
    private var turned = false

    fun leave() { turned = false; on.value = false }
    fun leaveByTurn() { if (on.value) { turned = true; on.value = false } }
    fun takeTurned(): Boolean = turned.also { turned = false }

    /** The locate button was tapped. True: center the map on you. False: the tap only entered or left the heading. */
    fun tapCenters(context: Context, following: Boolean): Boolean {
        val can = !app.vela.ui.NorthLock.on.value && CompassSensor.present(context)
        return when (HeadingFollowMath.tap(following, on.value, can)) {
            HeadingFollowMath.Tap.ENTER_HEADING -> { turned = false; on.value = true; false }
            HeadingFollowMath.Tap.LEAVE_HEADING -> { leave(); false }
            HeadingFollowMath.Tap.CENTER -> { leave(); true }
        }
    }
}

/**
 * The device's TRUE-north azimuth for the map camera, from the rotation-vector sensor, registered only while
 * heading follow runs (the view model's own feed for the dot's beam comes in steps of 2 degrees, up to five a second,
 * which would turn the map in visible steps). Smoothed in time, not per event, so the rate of the sensor does not
 * change how it feels, and corrected by the magnetic declination at the fix (the plain sensor reads magnetic north,
 * 12 to 15 degrees off in much of North America).
 */
internal object CompassSensor {
    /** Smoothed true azimuth in degrees [0,360), NaN while no reading has arrived. Read from the map ticker. */
    @Volatile var azimuth: Float = Float.NaN
        private set

    private var manager: SensorManager? = null
    private var listener: SensorEventListener? = null
    @Volatile private var declination = 0f
    private var declinationKey = Long.MIN_VALUE

    /** Tell the sensor where the device is (the declination changes by a degree over ~100 km, so a coarse key is enough). */
    fun setLocation(lat: Double, lng: Double) {
        val key = Math.round(lat * 4.0) * 100_000L + Math.round(lng * 4.0)
        if (key == declinationKey) return
        declinationKey = key
        declination = GeomagneticField(lat.toFloat(), lng.toFloat(), 0f, System.currentTimeMillis()).declination
    }

    /** False on a device with no rotation sensor: there is no heading to follow. */
    fun present(context: Context): Boolean =
        context.applicationContext.getSystemService<SensorManager>()?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null

    fun start(context: Context) {
        if (listener != null) return
        val sm = context.applicationContext.getSystemService<SensorManager>() ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return
        @Suppress("DEPRECATION")
        val display = context.applicationContext.getSystemService<WindowManager>()?.defaultDisplay
        val rot = FloatArray(9)
        val remapped = FloatArray(9)
        val orientation = FloatArray(3)
        var lastNs = 0L
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                val (ax, ay) = when (display?.rotation) {
                    Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                    Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                    Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                    else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                }
                SensorManager.remapCoordinateSystem(rot, ax, ay, remapped)
                SensorManager.getOrientation(remapped, orientation)
                val raw = (Math.toDegrees(orientation[0].toDouble()).toFloat() + declination + 720f) % 360f
                val dt = if (lastNs == 0L) 0f else ((e.timestamp - lastNs) / 1e9f).coerceIn(0f, 0.5f)
                lastNs = e.timestamp
                azimuth = HeadingFollowMath.smooth(azimuth, raw, dt)
            }

            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        manager = sm
        listener = l
        azimuth = Float.NaN
        sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        listener?.let { manager?.unregisterListener(it) }
        listener = null
        manager = null
        azimuth = Float.NaN
    }
}

/**
 * The rules of heading follow (see [HeadingFollow]), free of Android: what a locate tap does, how the compass azimuth is smoothed,
 * and when the map has to turn at all. A phone lying still reads a compass that wobbles by a fraction of a degree;
 * turning the map for that would be a render per sensor event, so the camera turns only once the error is worth a
 * visible edge and then keeps going until it has caught up.
 */
internal object HeadingFollowMath {
    /** The azimuth's time constant (s). Time based, so the sensor's event rate does not change how it feels. */
    const val SENSOR_TAU_S = 0.18f

    /** The camera bearing's own time constant toward the smoothed azimuth (s). */
    const val CAMERA_TAU_S = 0.2f

    /** A turn starts at this error (deg): one pixel at the corner of a 720 x 1604 map is about 0.07 deg, the sensor's noise floor about 0.4. */
    const val START_DEG = 0.6

    /** A started turn runs until the error is below this (deg). */
    const val STOP_DEG = 0.12

    /** Camera tilt while following the heading (deg), and the zoom the second and the third locate tap land at (Google's 17 and 16). */
    const val TILT_DEG = 45.0
    const val ENTER_ZOOM = 16.0
    const val LEAVE_ZOOM = 15.0

    /** A pan that ends with the dot this near the middle of the map (dp) has not left it: the follow goes on (Google). */
    const val HOLD_DP = 20.0

    /**
     * Where the first locate tap lands, Google's rule: the user's own zoom [zoom]; from further out than 12, 14; never so near that the
     * circle of a fix good to [accuracyM] outgrows the shorter side of the map, [sideDp].
     */
    fun locateZoom(zoom: Double, accuracyM: Float?, sideDp: Double, latDeg: Double): Double {
        // MapLibre's scale: meters per dp at zoom 0 with 512 px tiles.
        val fits = if (accuracyM == null || accuracyM <= 0f || sideDp <= 0.0) MAX_ZOOM
        else kotlin.math.floor(kotlin.math.ln(sideDp * 78271.517 * kotlin.math.cos(Math.toRadians(latDeg)) / (2.0 * accuracyM)) / kotlin.math.ln(2.0)).coerceIn(1.0, MAX_ZOOM)
        return if (zoom > fits) fits else if (zoom < 12.0) minOf(fits, 14.0) else zoom
    }
    private const val MAX_ZOOM = 21.0

    /** During the second tap's flight, a compass this far off the aimed bearing re-aims it (deg). */
    const val REAIM_DEG = 3.0

    /** The idle pace of the ticker while heading follow runs (ms): a turn of the phone must start the map within a few frames. */
    const val IDLE_TICK_MS = 50L

    /** What a locate tap does, given whether the map already sits on you, whether it follows the heading, and whether it [canTurn] at all. */
    enum class Tap { CENTER, ENTER_HEADING, LEAVE_HEADING }

    fun tap(following: Boolean, heading: Boolean, canTurn: Boolean = true): Tap = when {
        !following || !canTurn -> Tap.CENTER
        heading -> Tap.LEAVE_HEADING
        else -> Tap.ENTER_HEADING
    }

    /** Signed shortest turn from [from] to [to], -180..180. */
    fun delta(from: Double, to: Double): Double = ((to - from + 540.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** One low-pass step along the short way round; [prev] NaN starts at [raw]. Result in [0,360). */
    fun smooth(prev: Float, raw: Float, dt: Float): Float {
        if (prev.isNaN()) return raw
        val d = delta(prev.toDouble(), raw.toDouble()).toFloat()
        val k = 1f - kotlin.math.exp(-dt / SENSOR_TAU_S)
        return ((prev + d * k) % 360f + 360f) % 360f
    }

    /** Whether the camera should be turning, with the hysteresis described above. */
    fun turning(errDeg: Double, wasTurning: Boolean): Boolean =
        kotlin.math.abs(errDeg) > (if (wasTurning) STOP_DEG else START_DEG)
}
