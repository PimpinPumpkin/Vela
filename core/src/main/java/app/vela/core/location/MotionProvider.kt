package app.vela.core.location

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * World-frame horizontal acceleration — the accelerometer half of the nav puck's speed fusion
 * ([SpeedKalman]): between GPS fixes the puck's modeled speed follows the *measured* forward
 * acceleration, so it brakes and launches WITH the car instead of gliding at the last fix's
 * speed. Fuses `TYPE_LINEAR_ACCELERATION` (gravity already removed — an AOSP virtual sensor,
 * no GMS) with `TYPE_ROTATION_VECTOR` to rotate the device-frame reading into the world frame
 * (x = East, y = North), emitting low-passed `[east, north]` m/s². The projection onto the
 * travel bearing happens at the consumer ([forwardAccel]) where the bearing is known.
 *
 * Degoogled: raw [SensorManager] only, same as [HeadingProvider]. Missing either sensor →
 * [available] false and the flow closes immediately; the Kalman then predicts with `a = 0`,
 * which is exactly the old constant-speed behavior.
 */
@Singleton
class MotionProvider @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val sensorManager = context.getSystemService<SensorManager>()
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    val available: Boolean get() = accelSensor != null && rotationSensor != null

    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    // The game rotation vector leaves the magnetometer out (a car's steel and speakers bend it); only
    // which way is UP is read from it here, and that comes from gravity either way.
    private val upSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: rotationSensor

    /**
     * The car's rate of turn, degrees per second, positive turning clockwise seen from above
     * ([GyroHeading]): the gyroscope's reading in the phone's own axes, projected onto the world's
     * vertical, so it holds however the phone is mounted. Lightly low-passed (about 30 ms). Closes at
     * once without a gyroscope.
     */
    fun yawRate(): Flow<Float> = callbackFlow {
        val sm = sensorManager
        val gyro = gyroSensor
        val up = upSensor
        if (sm == null || gyro == null || up == null) { close(); return@callbackFlow }
        val rot = FloatArray(9)
        var haveRot = false
        var rate = 0f
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_GYROSCOPE -> {
                        if (!haveRot) return
                        // Row 3 of the rotation matrix is the world's up axis in the phone's frame.
                        val wz = rot[6] * e.values[0] + rot[7] * e.values[1] + rot[8] * e.values[2]
                        // Counter-clockwise about up is positive in rad/s; a bearing turns clockwise.
                        val dps = -Math.toDegrees(wz.toDouble()).toFloat()
                        rate += (dps - rate) * 0.5f
                        trySend(rate)
                    }
                    else -> {
                        SensorManager.getRotationMatrixFromVector(rot, e.values)
                        haveRot = true
                    }
                }
            }

            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(listener, up, SensorManager.SENSOR_DELAY_GAME)
        sm.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        awaitClose { sm.unregisterListener(listener) }
    }

    /** Low-passed world-frame horizontal acceleration `[east, north]` (m/s²). Emits while
     *  collected, 25 times a second at most; unregisters on close. Worked on a thread of its own. */
    fun worldAccel(): Flow<FloatArray> = callbackFlow {
        val sm = sensorManager
        val accel = accelSensor
        val rotation = rotationSensor
        if (sm == null || accel == null || rotation == null) { close(); return@callbackFlow }
        val rot = FloatArray(9)
        var haveRot = false
        var sentNs = 0L
        var east = 0f
        var north = 0f
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_ROTATION_VECTOR -> {
                        SensorManager.getRotationMatrixFromVector(rot, e.values)
                        haveRot = true
                    }
                    Sensor.TYPE_LINEAR_ACCELERATION -> {
                        if (!haveRot) return
                        // Device → world (rows of the rotation matrix are the world axes):
                        // x = East, y = North. The vertical component is dropped — road speed
                        // only cares about the horizontal plane.
                        val ax = e.values[0]; val ay = e.values[1]; val az = e.values[2]
                        val e0 = rot[0] * ax + rot[1] * ay + rot[2] * az
                        val n0 = rot[3] * ax + rot[4] * ay + rot[5] * az
                        // Low-pass (~0.2 s at the UI sensor rate): braking is a sustained signal,
                        // engine/road vibration is not.
                        east += (e0 - east) * 0.25f
                        north += (n0 - north) * 0.25f
                        if (sentNs != 0L && e.timestamp - sentNs in 0 until EMIT_STEP_NS) return
                        if (trySend(floatArrayOf(east, north)).isSuccess) sentNs = e.timestamp
                    }
                }
            }

            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        val thread = android.os.HandlerThread("vela-motion").apply { start() }
        val handler = android.os.Handler(thread.looper)
        val ok = runCatching {
            sm.registerListener(listener, rotation, SensorManager.SENSOR_DELAY_UI, handler) &&
                sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI, handler)
        }.getOrDefault(false)
        if (!ok) { sm.unregisterListener(listener); thread.quitSafely(); close(); return@callbackFlow }
        awaitClose {
            sm.unregisterListener(listener)
            thread.quitSafely()
        }
    }

    private companion object {
        const val EMIT_STEP_NS = 40_000_000L
    }
}
