package app.vela.core.data.footprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Second-pass area fixes: a US state is an admin area (finding 5). */
class FootprintPass2Test {
    @Test fun usStateIsAnAdminArea() {
        assertEquals(HighlightKind.AREA_DASHED, FootprintRules.kindOf(null, "us_state"))
        assertEquals(AreaHint.REGION, FootprintRules.hintOf(null, "us_state"))
        assertTrue(FootprintRules.isAdminArea(null, "us_state"))
        assertTrue(FootprintRules.isAdminArea("Delaware", "us_state"))
    }

    @Test fun adminKindsStillResolve() {
        assertEquals(HighlightKind.AREA_DASHED, FootprintRules.kindOf(null, "country"))
        assertEquals(AreaHint.COUNTRY, FootprintRules.hintOf(null, "country"))
        assertEquals(HighlightKind.AREA_DASHED, FootprintRules.kindOf(null, "locality"))
        assertEquals(AreaHint.CITY, FootprintRules.hintOf(null, "locality"))
        assertEquals(HighlightKind.AREA_DASHED, FootprintRules.kindOf(null, "administrative_area_level_1"))
    }
}
