package app.vela.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MaxspeedZonesTest {
    @Test fun aCountrysCodeIsItsNumber() {
        assertEquals(50.0, OsmMaxspeed.fromTags("DE:urban")!!, 0.0)
        assertEquals(100.0, OsmMaxspeed.fromTags("DE:rural")!!, 0.0)
        assertEquals(80.0, OsmMaxspeed.fromTags("fr:rural")!!, 0.0)
        assertEquals(130.0, OsmMaxspeed.fromTags(" IT:motorway ")!!, 0.0)
        assertEquals(60 * 1.609344, OsmMaxspeed.fromTags("GB:nsl_single")!!, 1e-9)
        assertEquals(70 * 1.609344, OsmMaxspeed.fromTags("UK:nsl_dual")!!, 1e-9)
    }

    @Test fun aCodeWithoutOneNumberStaysUnknown() {
        for (raw in listOf("DE:motorway", "BE:rural", "NL:motorway", "RO:rural", "XX:urban", "DE:zone30", "DE:living_street", "DE", "a:b:c", "none")) {
            assertNull(raw, OsmMaxspeed.fromTags(raw))
        }
    }

    @Test fun aPostedNumberIsReadAsBefore() {
        assertEquals(50.0, OsmMaxspeed.fromTags("50")!!, 0.0)
        assertEquals(30 * 1.609344, OsmMaxspeed.fromTags("30 mph")!!, 1e-9)
        assertEquals(70.0, OsmMaxspeed.fromTags("70", "DE:rural", null)!!, 0.0)
        assertEquals(100.0, OsmMaxspeed.fromTags(null, "DE:rural", null)!!, 0.0)
    }
}
