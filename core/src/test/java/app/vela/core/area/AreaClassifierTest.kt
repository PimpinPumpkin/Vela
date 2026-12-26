package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Test

class AreaClassifierTest {
    private fun place(areaType: String? = null, category: String? = null, name: String = "Davis") =
        Place(id = "g:1", name = name, location = LatLng(38.5449, -121.7405), category = category, areaType = areaType)

    @Test fun localityIsCity() {
        assertEquals(AreaKind.CITY, AreaClassifier.classify(place(areaType = "locality")))
        assertEquals(AreaKind.CITY, AreaClassifier.classify("locality", null))
        assertEquals(AreaKind.CITY, AreaClassifier.classify(null, "City"))
    }

    @Test fun adminLevelIsRegionAndCountryIsCountry() {
        assertEquals(AreaKind.REGION, AreaClassifier.classify(place(areaType = "administrative_area_level_1")))
        assertEquals(AreaKind.REGION, AreaClassifier.classify(place(areaType = "administrative_area_level_2")))
        assertEquals(AreaKind.COUNTRY, AreaClassifier.classify(place(areaType = "country")))
    }

    @Test fun businessAddressAndPinAreNeverAreas() {
        assertEquals(AreaKind.OTHER, AreaClassifier.classify(place(areaType = "establishment", category = "Restaurant")))
        assertEquals(AreaKind.OTHER, AreaClassifier.classify(place(areaType = "street_address")))
        assertEquals(AreaKind.OTHER, AreaClassifier.classify(place(areaType = null, category = "Coffee shop")))
        assertEquals(AreaKind.OTHER, AreaClassifier.classify(place(areaType = null, category = null)))
        assertEquals(AreaKind.NEIGHBORHOOD, AreaClassifier.classify(place(areaType = "neighborhood")))
    }

    @Test fun decodesLocalityMarkerFromMeasuredShape() {
        // Bytes hold "Davis, CA" plus the token "locality", base64 as the reply carries it.
        assertEquals("locality", AreaClassifier.decodePlaceType("CgtEYXZpcywgQ0GSAQhsb2NhbGl0eeABAA=="))
        assertEquals(
            "administrative_area_level_1",
            AreaClassifier.decodePlaceType("Cg9DYWxpZm9ybmlhLCBVU5IBGmFkbWluaXN0cmF0aXZlX2FyZWFfbGV2ZWxfMeABAA=="),
        )
        assertEquals("country", AreaClassifier.decodePlaceType("Cg5Vbml0ZWQgU3RhdGVzkgEHY291bnRyeeABAA=="))
        assertEquals("locality", AreaClassifier.decodePlaceType("locality"))
        assertEquals(null, AreaClassifier.decodePlaceType("not-base64!!!"))
        assertEquals(null, AreaClassifier.decodePlaceType(null))
    }
}
