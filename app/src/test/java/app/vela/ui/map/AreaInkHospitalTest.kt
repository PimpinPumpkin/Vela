package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class AreaInkHospitalTest {
    @Test fun hospitalGroundLightensAtGoogleZoom17DayAndNight() {
        assertEquals(listOf(15f to "#FCE8E6", 16f to "#FFFAF9"), AreaInk.browse("HOSPITAL", dark = false))
        assertEquals(listOf(15f to "#3D3D57", 16f to "#2B3A55"), AreaInk.browse("HOSPITAL", dark = true))
    }
}
