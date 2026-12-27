package app.vela.ui.nav

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.core.content.ContextCompat
import app.vela.R
import app.vela.core.nav.StepTally

/**
 * The steps of a walk (Settings > Navigation "Count steps on a walk", off by default), from the phone's own step sensor, in the bar and
 * on the arrival card. The sensor counts by itself and hands its readings over every ten seconds, so it costs next to nothing; it is
 * listened to only while a walk is guided. The count stays on the phone, in memory, until the next walk.
 */
object StepCounter {
    val on = mutableStateOf(false)
    /** Steps since Start, null with nothing to show. */
    val steps = mutableStateOf<Long?>(null)

    private val tally = StepTally()
    private var listener: SensorEventListener? = null
    private var walking = false

    fun init(context: Context) { on.value = prefs(context).getBoolean(KEY, false) }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    /** Android 10 and later ask before an app may read the step sensor. */
    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    fun hasSensor(context: Context): Boolean =
        context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null

    /** What the walk needs now: a count from nothing at its start, no listening while it is paused or over. */
    internal fun follow(context: Context, walk: Boolean, paused: Boolean) {
        val app = context.applicationContext
        val count = walk && on.value && allowed(app)
        if (count && !walking) { tally.start(); steps.value = null }
        if (walk && !count) steps.value = null
        walking = count
        if (count && !paused) listen(app) else quiet(app)
    }

    private fun listen(context: Context) {
        if (listener != null) return
        val manager = context.getSystemService(SensorManager::class.java) ?: return
        val sensor = manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { if (listener === this) steps.value = tally.read(e.values[0].toLong()) }
            override fun onAccuracyChanged(s: Sensor?, accuracy: Int) = Unit
        }
        if (runCatching { manager.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL, BATCH_US, Handler(Looper.getMainLooper())) }.getOrDefault(false)) listener = l
    }

    private fun quiet(context: Context) {
        val l = listener ?: return
        listener = null
        runCatching { context.getSystemService(SensorManager::class.java)?.unregisterListener(l) }
    }

    private const val BATCH_US = 10_000_000
    private const val KEY = "step_count_walking"
    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}

/** Listens while [walk] is guided and not [paused]. */
@Composable
internal fun StepCounterEffect(walk: Boolean, paused: Boolean) {
    val context = LocalContext.current
    val on = StepCounter.on.value
    LaunchedEffect(walk, paused, on) { StepCounter.follow(context, walk, paused) }
}

/** "1,240 steps", or null when there is no count. */
@Composable
internal fun stepsText(): String? = StepCounter.steps.value?.let {
    pluralStringResource(R.plurals.nav_steps_walked, it.toInt(), java.text.NumberFormat.getIntegerInstance().format(it))
}
