package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sanitizing and default lead behavior for [CameraAlertDistance]. */
class CameraAlertDistanceTest {
    @Test fun `defaults are dynamic`() {
        assertEquals(CameraAlertDistance.DYNAMIC, CameraAlertDistance.speedCamMeters.intValue)
        assertEquals(CameraAlertDistance.DYNAMIC, CameraAlertDistance.flockMeters.intValue)
        assertNull(CameraAlertDistance.speedCamLeadM())
        assertNull(CameraAlertDistance.flockLeadM())
    }

    @Test fun `sanitize keeps dynamic and clamps custom distances`() {
        assertEquals(CameraAlertDistance.DYNAMIC, CameraAlertDistance.sanitize(0))
        assertEquals(CameraAlertDistance.DYNAMIC, CameraAlertDistance.sanitize(-50))
        assertEquals(CameraAlertDistance.MIN_CUSTOM_M, CameraAlertDistance.sanitize(10))
        assertEquals(500, CameraAlertDistance.sanitize(500))
        assertEquals(CameraAlertDistance.MAX_CUSTOM_M, CameraAlertDistance.sanitize(9_999))
    }

    @Test fun `leadMeters returns null for dynamic and meters for positive values`() {
        assertNull(CameraAlertDistance.leadMeters(CameraAlertDistance.DYNAMIC))
        assertEquals(750.0, CameraAlertDistance.leadMeters(750)!!, 0.0)
    }
}
