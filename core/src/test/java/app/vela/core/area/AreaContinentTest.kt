package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AreaContinentTest {
    private val continents = listOf("Europe", "Asia", "Africa", "North America", "South America", "Antarctica", "Oceania")

    private fun place(name: String, category: String? = null, type: String? = null, address: String? = null, hours: List<String> = emptyList()) =
        Place(id = name, name = name, location = LatLng(50.0, 10.0), category = category, areaType = type, address = address, hours = hours)

    @Test fun categoryAndTypeClassifyAContinent() {
        assertEquals(AreaKind.CONTINENT, AreaClassifier.classify(null, "Continent"))
        assertEquals(AreaKind.CONTINENT, AreaClassifier.classify("continent", null))
        for (c in continents) assertTrue(AreaClassifier.isArea(place(c, category = "Continent")))
    }

    @Test fun exactNameFillsTheGapOnlyWithNoCategory() {
        for (c in continents) {
            val p = AreaClassifier.withInferredType(place(c))
            assertEquals(c, AreaKind.CONTINENT, AreaClassifier.classify(p))
        }
    }

    @Test fun lookAlikeBusinessesStayBusinesses() {
        for (n in listOf("Europe Cafe", "Asia Market", "Hotel Europa", "Africa Restaurant")) {
            val p = AreaClassifier.withInferredType(place(n, category = "Restaurant", address = "12 Main St, Davis, CA", hours = listOf("Mon 9-5")))
            assertEquals(n, AreaKind.OTHER, AreaClassifier.classify(p))
        }
        // A listing named "Europe" with its own category and a street address is a business, not the continent.
        val shop = place("Europe", category = "Cafe", address = "5 Rue X, Paris", hours = listOf("Mon 9-5"))
        assertEquals(AreaKind.OTHER, AreaClassifier.classify(AreaClassifier.withInferredType(shop)))
        assertFalse(AreaContinents.isContinentName("Europe Cafe"))
    }

}

class AreaContinentLeadTest {
    private fun p(n: String, c: String?) = Place(id = n, name = n, location = LatLng(1.0, 1.0), category = c)

    @Test fun typedContinentOpensTheContinentNotTheBusinessesAfterIt() {
        val rows = listOf(p("Asia", "Continent"), p("East Asian Kitchen", "Asian restaurant"))
        assertEquals("Asia", AreaContinents.exactLead("asia", rows)?.name)
    }

    @Test fun otherQueriesAndLeadsOpenNothing() {
        val rows = listOf(p("Asia", "Continent"))
        assertNull(AreaContinents.exactLead("Asia food", rows))
        assertNull(AreaContinents.exactLead("Asia", listOf(p("Asia Market", "Grocery store"))))
        assertEquals("Chile", AreaContinents.exactLead("Chile", listOf(p("Chile", "Country"), p("Chile barrio", "Laser tag")))?.name)
        assertNull(AreaContinents.exactLead("Germany", listOf(p("Germany Cafe", "Cafe"))))
    }

}

class AreaNeighborhoodNoPinTest {
}
