package app.vela.core.data.footprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FootprintPlaceTypeTest {
    @Test fun localityWithEmptyCategoryIsCity() {
        assertTrue(FootprintRules.isAdminArea(null, "locality"))
        assertEquals(HighlightKind.AREA_DASHED, FootprintRules.kindOf(null, "locality"))
        assertEquals(AreaHint.CITY, FootprintRules.hintOf(null, "locality"))
    }
    @Test fun adminLevelsAreRegionAndCountryIsCountry() {
        assertTrue(FootprintRules.isAdminArea("", "administrative_area_level_1"))
        assertTrue(FootprintRules.isAdminArea(null, "administrative_area_level_2"))
        assertEquals(AreaHint.REGION, FootprintRules.hintOf(null, "administrative_area_level_1"))
        assertEquals(AreaHint.COUNTRY, FootprintRules.hintOf(null, "country"))
    }
    @Test fun businessAndNeighborhoodStayOut() {
        assertFalse(FootprintRules.isAdminArea("Restaurant", "establishment"))
        // A neighborhood draws its outline and no pin .
        assertTrue(FootprintRules.isAdminArea(null, "neighborhood"))
        assertEquals(HighlightKind.NONE, FootprintRules.kindOf(null, "establishment"))
    }
    @Test fun categoryStillWins() {
        assertTrue(FootprintRules.isAdminArea("City", null))
        assertEquals(HighlightKind.BUILDING, FootprintRules.kindOf("Restaurant", "locality"))
    }
}
