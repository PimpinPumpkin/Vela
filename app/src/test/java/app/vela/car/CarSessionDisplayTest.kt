package app.vela.car

import android.hardware.display.VirtualDisplay
import androidx.car.app.CarContext
import org.junit.Assert.assertTrue
import org.junit.Test

class CarSessionDisplayTest {
    // The car app library makes a virtual display named "CarAppService" for each session's
    // CarContext. Up to 1.8.0-alpha03 (1.7.0 included) it kept no reference and never released
    // it, so every car connection left one behind until Vela's process ended. From 1.8.0-beta01
    // CarContext keeps it in a field and releases it when the session ends (SPEC 10.6).
    @Test fun `the car app library keeps each session's display so the session's end can release it`() {
        val kept = CarContext::class.java.declaredFields.any { it.type == VirtualDisplay::class.java }
        assertTrue("androidx.car.app below 1.8.0-beta01 leaks a display per car session", kept)
    }
}
