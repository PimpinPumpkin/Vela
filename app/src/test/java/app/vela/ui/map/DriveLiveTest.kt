package app.vela.ui.map

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveLiveTest {
    @After
    fun reset() = DriveLive.set(navigating = false, paused = false)

    @Test
    fun onForTheWholeDriveButAPause() {
        assertTrue(DriveLive.of(navigating = true, paused = false))
        assertFalse(DriveLive.of(navigating = true, paused = true))
        assertFalse(DriveLive.of(navigating = false, paused = false))
        assertFalse(DriveLive.of(navigating = false, paused = true))
    }

    @Test
    fun offRouteKeepsTheDrivesLook() {
        // NavController writes the drive's state; off its route it is still navigating, unpaused.
        DriveLive.set(navigating = true, paused = false)
        assertTrue(DriveLive.on.value)
        DriveLive.set(navigating = true, paused = true)
        assertFalse(DriveLive.on.value)
        DriveLive.set(navigating = true, paused = false)
        assertTrue(DriveLive.on.value)
        DriveLive.set(navigating = false, paused = false)
        assertFalse(DriveLive.on.value)
    }

    @Test
    fun theMotionSensorsRunOnlyWithTheScreenOnADrive() {
        assertTrue(DriveLive.sensorsOn(started = true, live = true))
        assertFalse(DriveLive.sensorsOn(started = false, live = true)) // the screen off, the app behind another
        assertFalse(DriveLive.sensorsOn(started = true, live = false)) // the drive ended or paused
        assertFalse(DriveLive.sensorsOn(started = false, live = false))
    }
}
