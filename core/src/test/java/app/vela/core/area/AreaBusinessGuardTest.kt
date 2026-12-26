package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A business is never an area, whatever its name or the words in its reply say. */
class AreaBusinessGuardTest {
    private fun place(
        name: String, id: String = name, address: String? = null, category: String? = null, type: String? = null,
        hours: List<String> = emptyList(), rating: Double? = null, reviews: Int? = null,
    ) = Place(
        id = id, name = name, location = LatLng(35.69, 139.70), address = address, category = category,
        areaType = type, hours = hours, rating = rating, reviewCount = reviews,
    )

    /** The reply's marker shape: name line (field 1), type string (field 18), a trailing varint. */
    private fun blob(line: String, type: String): String {
        val l = line.toByteArray(); val t = type.toByteArray()
        val b = byteArrayOf(0x0a, l.size.toByte()) + l + byteArrayOf(0x92.toByte(), 0x01, t.size.toByte()) + t +
            byteArrayOf(0xe0.toByte(), 0x01, 0x00)
        return Base64.getEncoder().encodeToString(b)
    }

    @Test fun wordsInTheDisplayLineAreNotTypes() {
        assertEquals("establishment", AreaClassifier.decodePlaceType(blob("Shinjuku City, Tokyo", "establishment")))
        assertEquals("establishment", AreaClassifier.decodePlaceType(blob("Country Kitchen, Tokyo", "establishment")))
        assertNull(AreaClassifier.decodePlaceType(blob("Shinjuku City, Tokyo", "ramen_restaurant")))
        assertEquals("locality", AreaClassifier.decodePlaceType(blob("Davis, CA", "locality")))
        assertEquals("country", AreaClassifier.decodePlaceType(blob("Japan", "country")))
    }

    @Test fun businessesWithAreaWordsInTheNameAreNotAreas() {
        val names = listOf("Taishoken Maruichi Shinjuku Higashi Minamiguchi", "Shinjuku", "Higashi", "Kyoto Ramen",
            "Texas Roadhouse", "Hokkaido Ramen Santouka", "Ontario Pizza", "Georgia Cafe")
        for (n in names) {
            val p = place(n, category = "Restaurant", address = "1-2-3 Shinjuku, Tokyo", rating = 4.2, reviews = 900)
            assertEquals(n, AreaKind.OTHER, AreaClassifier.classify(p))
            assertNull(n, AreaClassifier.inferredType(p))
            // Even with no category yet (a bare pick), a rating with reviews or hours keeps it a business.
            assertNull(n, AreaClassifier.inferredType(place(n, rating = 4.2, reviews = 900)))
            assertNull(n, AreaClassifier.inferredType(place(n, hours = listOf("Mon 11:00-22:00"))))
        }
        assertNull(AreaClassifier.inferredType(place("Japan", category = "Restaurant", address = "Paris, France")))
        assertNull(AreaClassifier.inferredType(place("Japan", address = "Paris, France")))
        assertFalse(AreaClassifier.isArea(place("Japan", rating = 4.4, reviews = 300)))
    }

    @Test fun aStrayAreaTypeOnAListingWithHoursOrAStreetAddressDoesNotMakeItAnArea() {
        assertEquals(AreaKind.OTHER, AreaClassifier.classify(place("Ramen", type = "locality", hours = listOf("Mon 11:00-22:00"))))
        assertEquals(AreaKind.OTHER, AreaClassifier.classify(place("Ramen", type = "locality", category = "Ramen restaurant", address = "3-1 Shinjuku")))
        // The real areas stay areas.
        assertEquals(AreaKind.CITY, AreaClassifier.classify(place("Tokyo", type = "locality", address = "Japan")))
        assertEquals(AreaKind.CITY, AreaClassifier.classify(place("Tokyo", type = "locality", category = "Capital city", address = "Japan")))
        assertEquals(AreaKind.COUNTRY, AreaClassifier.classify(place("Japan")
            .let { AreaClassifier.withInferredType(it) }))
    }

    /** The phone sequence: four areas, a store, then a restaurant inside the last area. Even if the
     *  holder were never cleared, nothing but the exact area place draws area content. */
    @Test fun germanyBavariaOntarioJapanStoreRestaurant() {
        val areas = listOf("Germany" to "country", "Bavaria" to "administrative_area_level_1",
            "Ontario" to "administrative_area_level_1", "Japan" to "country")
            .map { (n, t) -> place(n, id = "g:$n", type = t) }
        val store = place("Liberty London", id = "g:liberty", category = "Department store", address = "Regent St, London W1B 5AH")
        val ramen = place("Taishoken Maruichi Shinjuku Higashi Minamiguchi", id = "g:ramen",
            category = "Ramen restaurant", address = "Shinjuku City, Tokyo, Japan")
        var loadedFor: String? = null
        for (a in areas) {
            loadedFor = a.id
            assertTrue(a.name, AreaClassifier.ownsAreaContent(a, loadedFor))
            areas.filter { it !== a }.forEach { assertFalse(AreaClassifier.ownsAreaContent(it, loadedFor)) }
        }
        // loadedFor still names Japan (stale holder): neither business shows any of it.
        assertFalse(AreaClassifier.ownsAreaContent(store, loadedFor))
        assertFalse(AreaClassifier.ownsAreaContent(ramen, loadedFor))
        assertFalse(AreaClassifier.isArea(ramen))
        // The restaurant's reply blob, with "City" in its display line, still reads as a business.
        val typed = ramen.copy(areaType = AreaClassifier.decodePlaceType(blob("Shinjuku City, Tokyo", "establishment")))
        assertFalse(AreaClassifier.isArea(typed))
        // And back to an area.
        loadedFor = areas.last().id
        assertTrue(AreaClassifier.ownsAreaContent(areas.last(), loadedFor))
    }

    @Test fun areaContentBelongsOnlyToItsOwnAreaPlace() {
        val japan = place("Japan", id = "g:japan", type = "country")
        val shop = place("Liberty London", id = "g:shop", category = "Department store", address = "Regent St 210")
        val ramen = place("Taishoken Maruichi Shinjuku Higashi Minamiguchi", id = "g:ramen", category = "Ramen restaurant")
        val bavaria = place("Bavaria", id = "g:bav", type = "administrative_area_level_1")
        var loadedFor: String? = null
        fun shows(p: Place) = AreaClassifier.ownsAreaContent(p, loadedFor)

        loadedFor = japan.id
        assertTrue(shows(japan))
        assertFalse(shows(shop)); assertFalse(shows(ramen))      // Japan's content still loaded, business now shown
        assertFalse(shows(bavaria))                              // another area before its own load lands
        loadedFor = bavaria.id
        assertTrue(shows(bavaria)); assertFalse(shows(japan)); assertFalse(shows(ramen))
        // Even a mis-keyed holder (content id equal to a business) draws nothing on a business.
        loadedFor = ramen.id
        assertFalse(shows(ramen))
    }
}
