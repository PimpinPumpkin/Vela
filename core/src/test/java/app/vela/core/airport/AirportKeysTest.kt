package app.vela.core.airport

import app.vela.core.config.CalibrationStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An airport whose service wants a key is asked only while the remote settings have one. */
class AirportKeysTest {
    private val before = AirportKeys.read

    @After fun reset() { AirportKeys.read = before }

    @Test fun withoutItsKeyAnAirportIsNotSupported() {
        AirportKeys.read = { emptyMap() }
        val r = AirportWaitRepository()
        for (iata in listOf("DFW", "DEN", "LAS", "CHS")) assertFalse(iata, r.isSupported(iata))
        for (iata in listOf("SFO", "LHR", "YVR")) assertTrue(iata, r.isSupported(iata))
        AirportKeys.read = { mapOf("DEN" to "k") }
        assertTrue(r.isSupported("DEN"))
    }

    @Test fun theRemoteSettingsCarryTheKeys() {
        assertEquals(mapOf("DEN" to "k"), CalibrationStore.parseBundle("""{"version": 99, "airportWaitKeys": {"DEN": "k"}}""")!!.airportWaitKeys)
        assertTrue(CalibrationStore.parseBundle("""{"version": 99}""")!!.airportWaitKeys.isEmpty())
    }
}
