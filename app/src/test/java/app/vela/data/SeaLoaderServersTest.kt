package app.vela.data

import app.vela.core.config.CalibrationStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The remote settings can move a water source's server or switch it off. */
class SeaLoaderServersTest {
    @Test fun aServerIsMovedByItsHost() {
        val moved = CalibrationStore.parseBundle("""{"version": 99, "waterServers": {"marine-api.open-meteo.com": "https://example.org", "api.met.no": "", "x.org": "http://y.org"}}""")!!.waterServers
        assertEquals("https://example.org/v1/marine?a=1", SeaLoader.moved("https://marine-api.open-meteo.com/v1/marine?a=1", moved))
        assertNull(SeaLoader.moved("https://api.met.no/weatherapi", moved))
        assertEquals("https://x.org/a", SeaLoader.moved("https://x.org/a", moved))
    }
}
