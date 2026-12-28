package app.vela.core.airport

import app.vela.core.config.CalibrationStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The remote settings can carry the value of an airport whose service wants one. */
class AirportKeysTest {
    private val before = AirportKeys.read

    @After fun reset() { AirportKeys.read = before }

    @Test fun anAirportWithItsKeyNeedsNoPage() {
        AirportKeys.read = { emptyMap() }
        val r = AirportWaitRepository()
        assertTrue(r.needsPage("DEN"))
        AirportKeys.read = { mapOf("DEN" to "k") }
        assertFalse(r.needsPage("DEN"))
    }

    @Test fun theRemoteSettingsCarryTheKeys() {
        assertEquals(mapOf("DEN" to "k"), CalibrationStore.parseBundle("""{"version": 99, "airportWaitKeys": {"DEN": "k"}}""")!!.airportWaitKeys)
        assertTrue(CalibrationStore.parseBundle("""{"version": 99}""")!!.airportWaitKeys.isEmpty())
    }
}
