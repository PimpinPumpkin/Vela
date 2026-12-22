package app.vela.core.indoor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The country only decides whether floor labels shift by one (US and CA count the ground floor as 1). */
class IndoorCountryTest {
    @Test fun usPlaces() {
        assertEquals("US", IndoorCountry.of(38.5449, -121.7405)) // Davis
        assertEquals("US", IndoorCountry.of(38.5816, -121.4944)) // Sacramento
        assertEquals("US", IndoorCountry.of(37.7749, -122.4194)) // San Francisco
        assertEquals("US", IndoorCountry.of(47.6062, -122.3321)) // Seattle, just under the 49th
        assertEquals("US", IndoorCountry.of(40.7128, -74.0060)) // New York
        assertEquals("US", IndoorCountry.of(21.3069, -157.8583)) // Honolulu
        assertEquals("US", IndoorCountry.of(61.2181, -149.9003)) // Anchorage
        assertEquals("US", IndoorCountry.of(29.7604, -95.3698)) // Houston
        assertEquals("US", IndoorCountry.of(32.7157, -117.1611)) // San Diego, north of the border line
    }

    @Test fun canadianPlaces() {
        assertEquals("CA", IndoorCountry.of(49.2827, -123.1207)) // Vancouver
        assertEquals("CA", IndoorCountry.of(43.6532, -79.3832)) // Toronto
        assertEquals("CA", IndoorCountry.of(45.5019, -73.5674)) // Montreal
        assertEquals("CA", IndoorCountry.of(44.6488, -63.5752)) // Halifax
        assertEquals("CA", IndoorCountry.of(62.4540, -114.3718)) // Yellowknife
    }

    @Test fun everywhereElseKeepsTheOsmNumbers() {
        assertNull(IndoorCountry.of(51.5074, -0.1278)) // London
        assertNull(IndoorCountry.of(35.6812, 139.7671)) // Tokyo
        assertNull(IndoorCountry.of(52.5200, 13.4050)) // Berlin
        assertNull(IndoorCountry.of(-33.8688, 151.2093)) // Sydney
        assertNull(IndoorCountry.of(25.2048, 55.2708)) // Dubai
        assertNull(IndoorCountry.of(19.4326, -99.1332)) // Mexico City
        assertNull(IndoorCountry.of(25.6866, -100.3161)) // Monterrey, south of the border polyline
        assertNull(IndoorCountry.of(32.4487, -116.9)) // Tijuana side of the western border
    }

    @Test fun theRepositoryDefaultIsTheLookup() {
        // the label rule lives in IndoorLevelNames; with a country it shifts, without one it does not
        val refs = listOf("-1", "0", "1")
        assertEquals(listOf("-1", "1", "2"), IndoorLevelNames.displayNames(refs, emptyMap(), IndoorCountry.of(38.5449, -121.7405)).values.toList())
        assertEquals(listOf("-1", "0", "1"), IndoorLevelNames.displayNames(refs, emptyMap(), IndoorCountry.of(51.5074, -0.1278)).values.toList())
    }
}
