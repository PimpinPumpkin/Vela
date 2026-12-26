package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The district tables as areas of the zoomed-out safety layer ([DistrictOverview]). */
class DistrictOverviewTest {
    private fun items(s: Double, w: Double, n: Double, e: Double, on: Boolean = true) = SafetyOverview.items(OverviewTier.CITY, s, w, n, e, on)

    @Test fun `without the dial the overview is what it was`() {
        assertTrue(items(17.5, 73.0, 20.0, 75.0, on = false).none { it.district })
        assertTrue(SafetyOverview.items(OverviewTier.CITY, 17.5, 73.0, 20.0, 75.0).none { it.district })
    }

    @Test fun `india draws its states in a wide view and its districts in a near one`() {
        val wide = items(8.0, 68.0, 34.0, 90.0).filter { it.district }.map { it.name }
        assertTrue("$wide", "Maharashtra" in wide && "Pune" !in wide)
        val near = items(17.5, 73.0, 20.0, 75.0).filter { it.district }
        assertTrue("${near.map { it.name }}", near.any { it.name == "Pune" } && near.none { it.name == "Maharashtra" })
        for (i in near) {
            assertTrue(i.name, i.rings.isNotEmpty() && i.lat in 6.0..38.0 && i.lng in 68.0..98.0)
            assertEquals("2022", i.year)
        }
    }

    @Test fun `mexico stays whole in a wide view and is never cut by level`() {
        val wide = items(14.0, -118.0, 33.0, -86.0).filter { it.district }
        assertEquals(AreaTables.load("mx_states.json").rows.values.map { it.name }.sorted(), wide.map { it.name }.sorted())
        val oaxaca = items(15.6, -98.6, 18.7, -93.8).filter { it.district }
        assertTrue("${oaxaca.size}", oaxaca.size in 300..DistrictOverview.MAX_AREAS)
        assertTrue("every level is there", oaxaca.map { it.label }.toSet().size >= 2)
    }

    @Test fun `thefts only show under their chip and never as an overall level`() {
        val tokai = items(34.6, 136.7, 35.3, 137.6).filter { it.district } // around Nagoya
        assertTrue(tokai.isNotEmpty())
        for (i in tokai) {
            assertTrue(i.gradeless)
            assertNull(i.name, SafetyOverview.labelUnder(i, null))
            assertNull(i.name, SafetyOverview.labelUnder(i, setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.WEAPONS)))
        }
        assertTrue(tokai.any { SafetyOverview.labelUnder(it, setOf(SafetyCategory.THEFT_PERSON, SafetyCategory.BIKE_THEFT)) != null })
    }

    @Test fun `fukuoka is drawn once, from the table with every kind, and a borough never speaks for its whole city`() {
        val fukuoka = items(33.52, 130.33, 33.66, 130.48).filter { it.district }
        assertEquals(1, fukuoka.count { it.name == "Hakata, Fukuoka" })
        assertTrue(fukuoka.filter { it.name.endsWith(", Fukuoka") }.none { it.gradeless })
        assertNull(DistrictOverview.cityClass("MX", "Mexico City", 19.4326, -99.1332))
        assertNotNull(DistrictOverview.cityClass("IT", "Rome", 41.9, 12.5))
    }

    @Test fun `a city lies over its province and its circle says what the area under it says`() {
        val rome = items(41.0, 11.8, 42.6, 13.2)
        val areas = rome.filter { it.district && it.name == "Rome" }
        assertEquals("the province and the city", 2, areas.size)
        val city = areas.last() // the smaller one is drawn last, so on top
        val circle = rome.first { !it.district && it.name == "Rome" }
        assertEquals(city.label, circle.label)
        assertEquals(city.byCategory, circle.byCategory)
        assertNotNull(city.byCategory[SafetyCategory.THEFT_PERSON])
    }

    @Test fun `the label point is the middle of the ring`() {
        val c = DistrictOverview.centroid(doubleArrayOf(38.0, -122.0, 38.0, -121.0, 39.0, -121.0, 39.0, -122.0))
        assertEquals(38.5, c[0], 1e-9)
        assertEquals(-121.5, c[1], 1e-9)
    }
}
