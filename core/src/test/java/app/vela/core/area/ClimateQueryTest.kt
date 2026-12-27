package app.vela.core.area

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

class ClimateQueryTest {
    @Test fun stubWithNoAddressTakesTheCountryAtItsPoint() {
        assertEquals("Paris, United States weather by month", ClimateQuery.text("Paris", null, LatLng(33.66, -95.55)))
        assertEquals("Paris, France weather by month", ClimateQuery.text("Paris", null, LatLng(48.8566, 2.3522)))
    }

    @Test fun addressGivesCityRegionAndCountry() {
        assertEquals("Davis, California, United States weather by month", ClimateQuery.text("Davis", "Davis, CA, USA", LatLng(38.54, -121.74)))
        assertEquals("Manchester, Pittsburgh, Pennsylvania, United States weather by month",
            ClimateQuery.text("Manchester", "Pittsburgh, PA, USA", LatLng(40.455, -80.03)))
        assertEquals("Richmond District, San Francisco, California, United States weather by month",
            ClimateQuery.text("Richmond District", "San Francisco, CA", LatLng(37.78, -122.48)))
        assertEquals("Paris weather by month", ClimateQuery.text("Paris", null, null))
    }

    @Test fun nameThatIsTheCountryIsNotRepeated() {
        assertEquals("Singapore weather by month", ClimateQuery.text("Singapore", null, LatLng(1.35, 103.82)))
    }
}
