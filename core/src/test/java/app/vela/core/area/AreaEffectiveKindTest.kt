package app.vela.core.area

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AreaEffectiveKindTest {
    @Test fun regionWithATravelPageIsACity() {
        assertEquals(AreaKind.CITY, AreaEffectiveKind.of(AreaKind.REGION, true))
        assertEquals(AreaKind.REGION, AreaEffectiveKind.of(AreaKind.REGION, false))
        assertEquals(AreaKind.COUNTRY, AreaEffectiveKind.of(AreaKind.COUNTRY, true))
    }

    @Test fun hotelsOnCityAndNeighborhoodOnly() {
        assertTrue(AreaEffectiveKind.hasHotels(AreaKind.CITY))
        assertTrue(AreaEffectiveKind.hasHotels(AreaKind.NEIGHBORHOOD))
        for (k in listOf(AreaKind.REGION, AreaKind.COUNTRY, AreaKind.CONTINENT)) assertFalse(k.name, AreaEffectiveKind.hasHotels(k))
    }

}
