package app.vela.core.area

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The line that says what a country is never says "Country" for a territory. */
class AreaDescriptionTest {
    @Test fun `the fallback never calls a territory a country`() {
        for (name in listOf("Hong Kong", "Macau", "Puerto Rico", "Greenland", "Gibraltar")) {
            val label = Continents.countryLabel(name)
            assertNotEquals("$name read as $label", true, label.startsWith("Country"))
        }
        assertEquals("Special administrative regions of China", Continents.countryLabel("Hong Kong"))
        assertEquals("Special administrative regions of China", Continents.countryLabel("Macau"))
        assertEquals("Territory of the United States", Continents.countryLabel("Puerto Rico"))
        assertEquals("Autonomous territory of Denmark", Continents.countryLabel("Greenland"))
    }

    @Test fun `taiwan and scotland get no invented line`() {
        assertTrue(Continents.noLine("Taiwan"))
        assertTrue(Continents.noLine("Scotland"))
        assertFalse(Continents.noLine("Hong Kong"))
        assertFalse(Continents.noLine("France"))
    }

    @Test fun `a sovereign state keeps Google's phrase`() {
        assertEquals("Country in Europe", Continents.countryLabel("France"))
        assertEquals("Country in South Asia", Continents.countryLabel("Nepal"))
    }
}
