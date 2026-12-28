package app.vela.core.data

import app.vela.core.config.CalibrationStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The remote settings can move a weather service's server or switch it off. */
class HazardClientServersTest {
    @Test fun aServerIsMovedByItsHost() {
        val moved = CalibrationStore.parseBundle("""{"version": 99, "weatherWarningServers": {"api.weather.gov": "https://example.org/nws", "eonet.gsfc.nasa.gov": "", "www.gdacs.org": "http://example.org"}}""")!!.weatherWarningServers
        assertEquals("https://example.org/nws/alerts/active?point=38.5,-121.7", HazardClient.moved("https://api.weather.gov/alerts/active?point=38.5,-121.7", moved))
        assertNull(HazardClient.moved("https://eonet.gsfc.nasa.gov/api/v3/events", moved))
        assertEquals("not https: left as it was", "https://www.gdacs.org/x", HazardClient.moved("https://www.gdacs.org/x", moved))
        assertEquals("https://api.weather.gc.ca/x", HazardClient.moved("https://api.weather.gc.ca/x", moved))
    }
}
