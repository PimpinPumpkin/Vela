package app.vela.core.safety

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Census gazetteer's internal point of San Francisco is the Farallon Islands, so a view over the Mission District resolved to Contra Costa County.
 * A city agency takes the bundled city row's center when its name matches one within 100 km.
 */
class UsAgencyCenterTest {
    @Test fun `a san francisco point resolves to the city agency not a neighbor county`() {
        val mission = UsAgencies.at(LatLng(37.7599, -122.4148))!!
        assertEquals(UsScope.CITY, mission.scope)
        assertTrue(mission.name, mission.name.contains("San Francisco"))
        assertTrue(Math.abs(mission.row.lng - -122.42) < 0.1)   // the drawn tint sits over the city, not at sea
        val local = SafetyUsLocal.at(LatLng(37.7599, -122.4148))
        assertTrue(local != null && local.scope == UsScope.CITY)
    }

    @Test fun `oakland keeps its own agency and an unincorporated place near walnut creek reads the county`() {
        val oakland = UsAgencies.at(LatLng(37.8044, -122.2712))!!
        assertEquals(UsScope.CITY, oakland.scope)
        assertTrue(oakland.name.contains("Oakland"))
        val alamo = UsAgencies.at(LatLng(37.8502, -122.0322))!!
        assertEquals(UsScope.COUNTY, alamo.scope)
        assertTrue(alamo.name.contains("Contra Costa"))
        val walnutCreek = UsAgencies.at(LatLng(37.9101, -122.0652))!!
        assertTrue(walnutCreek.name.contains("Walnut Creek"))
    }

    /** Consolidated city-county governments: the FBI table holds the county (or no agency row), so the place reads that county or its state. */
    private val consolidated = mapOf(
        "las vegas" to "nevada", "charlotte" to "north carolina", "jacksonville" to "florida", "honolulu" to "hawaii",
        "indianapolis" to "indiana", "nashville" to "tennessee", "louisville" to "jefferson",
    )

    @Test fun `the fifty largest bundled us cities resolve to their own agency or a documented consolidated county`() {
        val us = SafetyWorld.cities.filter { it.iso2 == "US" && !it.borough }.sortedByDescending { it.population }.take(50)
        assertEquals(50, us.size)
        val bad = ArrayList<String>()
        for (c in us) {
            val word = c.name.lowercase().takeWhile { it.isLetter() || it == ' ' }.trim().split(' ').first()
            val got = UsAgencies.at(LatLng(c.lat, c.lng))
            val full = c.name.lowercase().substringBefore(',').trim()
            // Hawaii has no state row in the agency table, so Honolulu resolves to nothing here and its bundled city row answers.
            val ok = (got == null && full == "honolulu") || got != null && (got.name.lowercase().contains(word) || consolidated[full]?.let { got.name.lowercase().contains(it) } == true)
            if (!ok) bad += "${c.name} -> ${got?.scope} ${got?.name}"
        }
        assertTrue(bad.toString(), bad.isEmpty())
    }
}
