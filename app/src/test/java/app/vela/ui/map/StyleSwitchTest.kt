package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which style change gets the old picture over it, and what a drive waits for. */
class StyleSwitchTest {
    private fun key(dark: Boolean, amoled: Boolean = false, sat: Boolean = false) = "file:///s.json|dark=$dark|amoled=$amoled|pal=MODERN|sat=$sat|hn=2"

    @Test fun onlyAChangeOfTheThemeKeepsTheOldPictureUp() {
        assertTrue(StyleSwitch.onlyTheme(key(false), key(true)))
        assertTrue(StyleSwitch.onlyTheme(key(true), key(false)))
        assertTrue(StyleSwitch.onlyTheme(key(false), key(true, amoled = true)))
        assertFalse("the first style of a start", StyleSwitch.onlyTheme(null, key(true)))
        assertFalse(StyleSwitch.onlyTheme(key(true), key(true)))
        assertFalse("satellite is another map", StyleSwitch.onlyTheme(key(false), key(true, sat = true)))
    }

    @Test fun satelliteComingOrGoingDrawsTheSameViewAnew() {
        assertTrue(StyleSwitch.sameView(key(false), key(false, sat = true)))
        assertTrue(StyleSwitch.sameView(key(true, sat = true), key(true)))
        assertTrue(StyleSwitch.sameView(key(false), key(true)))
        assertFalse("another palette", StyleSwitch.sameView(key(false), key(false).replace("MODERN", "CLASSIC")))
        assertFalse(StyleSwitch.sameView(null, key(true)))
    }

    @Test fun aDriveWaitsForItsRouteArrowsAndSigns() {
        assertEquals("vela-route", StyleSwitch.partOf("vela-route-traffic"))
        assertEquals("vela-turn-arrows", StyleSwitch.partOf("vela-turn-arrows-head"))
        assertEquals("vela-controls", StyleSwitch.partOf("vela-controls"))
        assertNull(StyleSwitch.partOf("vela-markers"))
    }
}
