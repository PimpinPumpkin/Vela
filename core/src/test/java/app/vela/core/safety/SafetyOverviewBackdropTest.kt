package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-crimeus-1201: country figures under a regional view, city circles by population, land shaded in the country view. */
class SafetyOverviewBackdropTest {
    // The Sao Paulo state view of the overview fixture: neighboring Parana and Minas Gerais are in view, so is the sea.
    private val south = -27.0; private val west = -52.0; private val north = -19.0; private val east = -43.0

    @Test fun `a regional view tints the land in it by its country figure`() {
        val back = SafetyOverview.backdrop(south, west, north, east)
        val br = back.firstOrNull { it.name == "Brazil" }
        assertTrue("Brazil's land is in the backdrop", br != null)
        assertTrue(br!!.rings.isNotEmpty())
        val cls = SafetyClassifier.country("BR", "Brazil", SafetyWorld.countries()["BR"]?.year)!!
        assertEquals(cls.label, br.label)
        assertTrue(br.rings.all { it.size / 2 <= SafetyOverview.BACKDROP_POINTS })
    }

    @Test fun `open sea has no backdrop`() {
        assertTrue(SafetyOverview.backdrop(-30.0, -30.0, -25.0, -25.0).isEmpty())
    }

    @Test fun `a municipality and a bundled city circle can both be in view and the circle grows with residents`() {
        assertTrue(SafetyOverview.cityRadiusKm(12_000_000) > SafetyOverview.cityRadiusKm(1_000_000))
        assertTrue(SafetyOverview.cityRadiusKm(1_000_000) > SafetyOverview.cityRadiusKm(100_000))
        assertEquals(5.2, SafetyOverview.cityRadiusKm(100_000), 0.05)
        val items = SafetyOverview.items(OverviewTier.CITY, south, west, north, east)
        assertTrue(items.any { it.rings.isNotEmpty() })
        assertTrue(items.any { it.rings.isEmpty() && !it.dot })
    }

    @Test fun `the country view shades the land of each country under its dot, thinned`() {
        val dots = SafetyOverview.items(OverviewTier.COUNTRY, 35.0, -10.0, 60.0, 30.0)
        val land = SafetyOverview.backdrop(35.0, -10.0, 60.0, 30.0, SafetyOverview.COUNTRY_POINTS)
        assertTrue(dots.isNotEmpty() && dots.all { it.dot })
        assertTrue(land.size >= dots.size / 2)
        assertTrue(land.all { it.rings.isNotEmpty() && it.rings.all { r -> r.size / 2 <= SafetyOverview.COUNTRY_POINTS } })
    }
}
