package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A country / first-level region named exactly, with no Google type, still opens as the area. */
class AreaNamesTest {
    private fun place(name: String, address: String? = null, category: String? = null, type: String? = null, id: String = name) =
        Place(id = id, name = name, location = LatLng(48.0, 11.0), address = address, category = category, areaType = type)

    @Test fun countriesAndRegionsAreNamedAreas() {
        for (n in listOf("Germany", "Japan")) assertEquals(n, "country", AreaNames.typeOf(n, null))
        assertEquals("administrative_area_level_1", AreaNames.typeOf("Texas", "United States"))
        assertEquals("administrative_area_level_1", AreaNames.typeOf("Bavaria", "Germany"))
        assertEquals("administrative_area_level_1", AreaNames.typeOf("Ontario", "Canada"))
        assertEquals("administrative_area_level_1", AreaNames.typeOf("Bavaria", null))
    }

    @Test fun aBusinessThatSharesTheNameIsNotTheArea() {
        assertNull(AreaNames.typeOf("Germany", "United Arab Emirates"))
        assertNull(AreaNames.typeOf("Bavaria", "Dubai, United Arab Emirates"))
        assertNull(AreaNames.typeOf("Davis Food Co-op", "Davis, CA"))
        assertNull(AreaClassifier.inferredType(place("Germany", category = "Restaurant")))
    }

    @Test fun inferredTypeFeedsTheClassifier() {
        val bavaria = AreaClassifier.withInferredType(place("Bavaria", "Germany"))
        assertEquals(AreaKind.REGION, AreaClassifier.classify(bavaria))
        assertEquals(AreaKind.COUNTRY, AreaClassifier.classify(AreaClassifier.withInferredType(place("Japan"))))
        // Google's own type is never overwritten.
        assertEquals("locality", AreaClassifier.withInferredType(place("Texas", type = "locality")).areaType)
    }

    @Test fun exactAreaQueryPutsTheAreaAheadOfABusiness() {
        val shop = place("Germany", "United Arab Emirates", category = "Restaurant", id = "shop")
        val area = place("Germany", id = "area")
        val out = AreaClassifier.areaFirst("Germany", listOf(shop, area))
        assertEquals("area", out.first().id)
        assertEquals("country", out.first().areaType)
        assertEquals(2, out.size)
    }

    @Test fun otherQueriesAreUntouched() {
        val shop = place("Germany Restaurant", category = "Restaurant", id = "shop")
        val area = place("Germany", id = "area")
        val list = listOf(shop, area)
        assertTrue(AreaClassifier.areaFirst("Germany restaurant", list) === list)
        val lead = listOf(area, shop)
        assertTrue(AreaClassifier.areaFirst("Germany", lead) === lead)
    }
}
