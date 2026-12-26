package app.vela.core.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LineLabelIdShapeTest {
    @Test fun lettersInFrontOfATripNumberAreAnIdentifier() {
        assertTrue(LineLabel.isIdLike("xr2341000"))
        assertTrue(LineLabel.isIdLike("XR2341000"))
        assertTrue(LineLabel.isIdLike("T-20261201-884512"))
        assertTrue(LineLabel.isIdLike("a3f09c2e77b1"))
    }

    @Test fun riderNamesAreNotIdentifiers() {
        for (name in listOf("453", "N29", "SL8", "EL1", "W15", "X26", "607", "7016", "10001", "JY", "E", "C Line", "RapidRide", "M15-SBS", "Line 12 Express", "A320", "RB 26", "S41", "U6", "T1", "510a"))
            assertFalse(name, LineLabel.isIdLike(name))
    }

    @Test fun theLongNameStandsInForAnIdentifier() {
        assertEquals("Elizabeth", LineLabel.of("xr2341000", "Elizabeth line"))
        assertEquals("", LineLabel.of("xr2341000"))
        assertEquals("", LineLabel.of("", "xr2341000"))
    }
}
