package app.vela.core.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UkRailOperatorsTest {
    private val gb = "20261202_06:42_gb-national-rail_C37915_20260518_20261211"

    @Test fun operatorCodesGiveTheBrand() {
        assertEquals("Elizabeth", UkRailOperators.label("XR215100", gb))
        assertEquals("Heathrow Exp", UkRailOperators.label("HX010000", gb))
        assertEquals("Gt Anglia", UkRailOperators.label("LE240900", gb))
        assertEquals("Sleeper", UkRailOperators.label("CS100401", gb))
    }

    @Test fun onlyTheBritishFeedAndOnlyThatShape() {
        assertEquals("", UkRailOperators.label("XR215100", "20261202_15:33_jp-japan-rail_156021"))
        assertEquals("", UkRailOperators.label("XR215100", null))
        assertEquals("", UkRailOperators.label("EST 9106", gb))
        assertEquals("", UkRailOperators.label("ZZ215100", gb))
        assertEquals("", UkRailOperators.label("XR21510", gb))
    }

    @Test fun tableHasNoIdentifiers() {
        assertTrue(UkRailOperators.table.size == 29)
        assertEquals(null, UkRailOperators.table["ES"]) // Eurostar is not an agency of the national rail feed
        for ((k, v) in UkRailOperators.table) { assertEquals(2, k.length); assertTrue(v, !LineLabel.isIdLike(v)) }
    }
}
