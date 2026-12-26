package app.vela.core.feedback

import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HapticsDefaultTest {
    @Test fun turnVibrationIsOffByDefaultForEveryTravelMode() {
        for (mode in TravelMode.values()) assertFalse("$mode", Haptics.defaultFor(mode))
    }

    @Test fun eachModeHasItsOwnPreferenceKey() {
        val keys = TravelMode.values().map { Haptics.keyFor(it) }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals("haptics_drive", Haptics.keyFor(TravelMode.DRIVE))
    }
}
