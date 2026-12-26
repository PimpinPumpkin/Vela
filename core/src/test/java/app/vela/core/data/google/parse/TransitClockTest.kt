package app.vela.core.data.google.parse

import app.vela.core.data.ClockFormat
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class TransitClockTest {
    @After fun reset() {
        ClockFormat.use24h = false
        ClockFormat.locale = java.util.Locale.US
    }

    private fun tuple(epoch: Long, zone: String, text: String, offset: Int?) =
        Json.parseToJsonElement(if (offset == null) """[$epoch,"$zone","$text"]""" else """[$epoch,"$zone","$text",$offset]""")

    // 2026-12-10 02:42 UTC. Los Angeles is on standard time (UTC-8) then under any rules.
    private val epoch = 1_796_870_520L

    @Test fun googlesOffsetPlacesTheTimeOverTheZonesRules() {
        // A region that moved to permanent daylight time: Google says UTC-7 while the phone's
        // rules for the zone still say UTC-8.
        assertEquals("7:42 PM", TransitParser.clock(tuple(epoch, "America/Los_Angeles", "7:42 PM", -25_200)))
    }

    @Test fun theZoneIsUsedWhenThereIsNoOffset() {
        assertEquals("6:42 PM", TransitParser.clock(tuple(epoch, "America/Los_Angeles", "6:42 PM", null)))
    }
}
