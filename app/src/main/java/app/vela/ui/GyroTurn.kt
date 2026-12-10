package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Settings > Diagnostics, "Turn the arrow with the gyroscope": the drive arrow's heading follows
 * the car's measured rate of turn ([app.vela.core.location.GyroHeading]), held to the route's
 * shape, instead of the route's bearing a little ahead, so it turns when the car does. On by
 * default; off goes back to the bearing ahead. It can be flipped mid-drive.
 */
object GyroTurn {
    val on = mutableStateOf(true)

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "gyro_turn"
}

/**
 * Where the drive arrow's yaw rate comes from: the phone's gyroscope, or with the adb dial
 * `gyroTrace` (SPEC 11.5, adb only) a recorded nav trace's `gyro_dps` played back by time
 * ([app.vela.core.replay.GyroPlayback]), for a mock drive of a recorded trip on a phone lying on a
 * desk. The trace's clock is set by `gyroTraceAt`, the `elapsedRealtime` at which the trace's
 * `t_ms` 0 falls, which `scripts/mockdrive/MockDrive.java` sets when it sends a trip's first fix.
 */
object YawSource {

    /** The trace the `gyroTrace` dial names, or null for the gyroscope. Reads a file: call it off
     *  the main thread, once per drive. */
    fun playback(context: android.content.Context): app.vela.core.replay.GyroPlayback? =
        load(AppTune.text("gyroTrace")) { name -> traceFile(context, name) }

    /** The trace [name] names, opened with [find]; null when [name] is unset or nothing readable. */
    internal fun load(name: String?, find: (String) -> java.io.File?): app.vela.core.replay.GyroPlayback? {
        val n = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val f = find(n)?.takeIf { it.isFile } ?: return null
        return runCatching { f.bufferedReader().useLines { app.vela.core.replay.GyroPlayback.parse(it) } }.getOrNull()
            ?.also { android.util.Log.i("VelaGyro", "yaw from a nav trace: ${it.rows} rows over ${(it.lastMs - it.firstMs) / 1000} s") }
    }

    /** [name] as a path, else a file in the app's external files folder (where `adb push` can
     *  put one), else a trace this phone recorded (`files/navtrace/<trip id>.csv`). */
    private fun traceFile(context: android.content.Context, name: String): java.io.File? {
        if (name.startsWith("/")) return java.io.File(name)
        return listOfNotNull(
            context.getExternalFilesDir(null)?.let { java.io.File(it, name) },
            java.io.File(java.io.File(context.filesDir, "navtrace"), name),
            java.io.File(java.io.File(context.filesDir, "navtrace"), "$name.csv"),
        ).firstOrNull { it.isFile }
    }

    /** The `elapsedRealtime` at which the trace's time 0 falls, or null while unset. */
    fun traceZero(): Double? = AppTune.local("gyroTraceAt")

    /**
     * The yaw rates the arrow reads: [gyro] when there is no [playback]; otherwise the trace's rate
     * at `clock() - zero()` every [periodMs], NaN while [zero] is unset, so the arrow follows the
     * road until the mock drive starts the clock.
     */
    fun rates(
        gyro: kotlinx.coroutines.flow.Flow<Float>,
        playback: app.vela.core.replay.GyroPlayback?,
        zero: () -> Double? = ::traceZero,
        clock: () -> Long = android.os.SystemClock::elapsedRealtime,
        periodMs: Long = PERIOD_MS,
    ): kotlinx.coroutines.flow.Flow<Float> {
        if (playback == null) return gyro
        return kotlinx.coroutines.flow.flow {
            while (true) {
                val z = zero()
                emit(if (z == null) Float.NaN else playback.at(clock() - z.toLong()))
                kotlinx.coroutines.delay(periodMs)
            }
        }
    }

    /** A played trace is read this often: about the gyroscope's own rate at SENSOR_DELAY_GAME. */
    const val PERIOD_MS = 20L
}
