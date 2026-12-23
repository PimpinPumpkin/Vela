package app.vela.core.source

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** ChargePoint's list around a point: a recorded reply with the posts moved to Davis and renamed. */
class ChargerSourcesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val now = Instant.parse("2026-12-22T23:35:00Z").toEpochMilli()
    private var asked = 0
    private val reply = checkNotNull(javaClass.getResource("/source/live/charge_us.json")).readText()

    @Before fun fresh() = SourceHealth.reset()

    private fun plugs(name: String, address: String?, lat: Double, lng: Double, body: String = reply, category: String = "Electric vehicle charging station", on: Boolean = true) = runBlocking {
        SourceHealth.reset(); asked = 0
        LiveSources({ _, _ -> asked++; SourceAnswer.Page(200, "", body) }, tmp.newFolder(), { now }, { Calibration.DEFAULT })
            .charger(Place("p", name, LatLng(lat, lng), category = category, address = address)) { on }?.plugs?.joinToString { "${it.plug} ${it.kw}: ${it.free} of ${it.known}" }
    }

    @Test fun `the plugs of the station are counted by what they say now`() {
        assertEquals("J1772 6.6: 6 of 6", plugs("EV Charging Station", "225 C St, Davis, CA 95616", 38.5444, -121.7399))
        assertEquals("J1772 6.6: 3 of 4", plugs("ChargePoint Charging Station", null, 38.5421, -121.7436))
    }

    @Test fun `another company's station, another spot and plugs that say nothing give nothing`() {
        assertNull(plugs("Flo Charging Station", null, 38.5421, -121.7436))
        assertNull(plugs("ChargePoint Charging Station", null, 38.5521, -121.7436))
        assertNull(plugs("ChargePoint Charging Station", null, 38.5421, -121.7436, reply.replace("\"available\"", "\"unknown\"").replace("\"in_use\"", "\"unreachable\"")))
        for (i in 0..9) assertNull(plugs("ChargePoint Charging Station", null, 38.5421, -121.7436, reply.take(reply.length * i / 10)))
    }

    @Test fun `only a charging station is asked about, and only with the switch on`() {
        assertNull(plugs("ChargePoint Charging Station", null, 38.5421, -121.7436, category = "Gas station")); assertEquals(0, asked)
        assertNull(plugs("ChargePoint Charging Station", null, 38.5421, -121.7436, on = false)); assertEquals(0, asked)
        assertNull(plugs("ChargePoint Charging Station", null, 38.5421, -121.7436, checkNotNull(javaClass.getResource("/source/wall_cloudflare.html")).readText()))
        assertTrue(!SourceHealth.canTry(SourceHealth.Site.CHARGEPOINT, now))
    }
}
