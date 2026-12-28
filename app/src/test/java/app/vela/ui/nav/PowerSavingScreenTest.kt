package app.vela.ui.nav

import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerSavingScreenTest {
    @Test fun aPlainTurnNamesItsStreetAndARoadByItsNumberDoesNot() {
        assertEquals("E 8th St", savingStreetName(ManeuverType.TURN_LEFT, "E 8th St", null))
        assertEquals("Russell Blvd", savingStreetName(ManeuverType.TURN_RIGHT, " Russell Blvd ", "CA 113"))
        assertNull(savingStreetName(ManeuverType.TURN_RIGHT, "CA-113 N", "CA 113"))
        assertNull(savingStreetName(ManeuverType.RAMP_RIGHT, "Richards Blvd", null))
        assertNull(savingStreetName(ManeuverType.TURN_LEFT, " ", null))
    }

    @Test fun theCompassLetterAndTheStreetWordAreSetSmall() {
        assertEquals("E" to "8th", leadingCompass("E 8th"))
        assertEquals("N" to "Broadway", leadingCompass("N Broadway"))
        assertEquals(null to "E", leadingCompass("E"))
        assertEquals(null to "El Camino Real", leadingCompass("El Camino Real"))
        assertEquals("E 8th" to "St", nameAndTail("E 8th St"))
        assertEquals("8th" to "St NW", nameAndTail("8th St NW"))
        assertEquals("Broadway" to "", nameAndTail("Broadway"))
    }

    @Test fun thePictureMovesAPixelAtATimeAndTurnsRound() {
        assertEquals(listOf(0, 1, 2, 1, 0, -1, -2, -1, 0, 1), (0..9).map { burnInAt(it, 2) })
        assertEquals(0, burnInAt(7, 0))
        // 720 x 1,604: 5 pixels each way across, 11 up and down, and the other way round on its side.
        assertEquals(5, burnInRoom(720, 720))
        assertEquals(11, burnInRoom(1604, 720))
    }

    @Test fun theLimitWaitsUntilTheCarHasMoved() {
        assertTrue(beforeMoving(moved = false, speedMps = null))
        assertTrue(beforeMoving(moved = false, speedMps = 0.39f))
        assertFalse(beforeMoving(moved = false, speedMps = 1.2f))
        assertFalse(beforeMoving(moved = true, speedMps = 0f)) // a red light keeps it
    }

    @Test fun unlockBroadcastIsWatchedOnlyWhenLockedOnEntry() {
        assertTrue(app.vela.ui.PowerSaving.shouldWatchUnlock(keyguardLocked = true))
        assertFalse(app.vela.ui.PowerSaving.shouldWatchUnlock(keyguardLocked = false))
    }
}
