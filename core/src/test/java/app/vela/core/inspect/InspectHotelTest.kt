package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hotels stand on some hygiene lists: they are looked up in the lists inside the app and nowhere else. */
class InspectHotelTest {
    private class Net(var asked: Int = 0) : FoodInspectionSource {
        override val id = "np-net"
        override fun covers(lat: Double, lng: Double, country: String?) = true
        override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? { asked++; return null }
    }

    @Test fun aHotelAsksTheListsInsideTheAppOnly() = runBlocking {
        val net = Net()
        val all = FoodInspections(listOf<FoodInspectionSource>(net) + listedSources() + indicSources(), InspectionCache(null))
        assertEquals("B", all.listed("Rupakot Resort", null, 28.15, 84.15)?.grade)
        assertEquals("np-dftqc", all.listed("Hotel Vrindavan", null, 27.01, 84.88)?.sourceId)
        assertEquals("A", all.listed("The Westin Resort Guam", "Tumon, 96913, Guam", 13.52, 144.80)?.grade)
        assertNull(all.listed("Hotel Nowhere", null, 27.01, 84.88))
        assertEquals(0, net.asked)
    }

    /** A list in the app is read each time: neither its record nor an older build's stands in for the list as it is now. */
    @Test fun aListInsideTheAppIsNeverAnsweredFromTheCache() = runBlocking {
        val cache = InspectionCache(null)
        val old = InspectionRecord("ARCSA", null, "Inspected, no result published", "Inspected, no result published", null, "2024-05-01", emptyList(), null, null, "COUNT", "ec-arcsa")
        cache.put("-1.48600|-77.99800|victorino's restaurante", old)
        val all = FoodInspections(listedSources(), cache, "1")
        assertNull(all.known("Victorino's Restaurante", "Calle Azuay, Puyo, Ecuador", -1.4860, -77.9980))
        assertEquals("Rated A for hygiene", all.lookup("Victorino's Restaurante", "Calle Azuay, Puyo, Ecuador", -1.4860, -77.9980)?.headline)
        assertNull(all.known("Victorino's Restaurante", "Calle Azuay, Puyo, Ecuador", -1.4860, -77.9980))
    }

    @Test fun everySourceThatListsHotelsShipsInTheApp() {
        val ids = FoodInspections.catalog(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.OkHttpSafetyHttp()), InspectionHttp { error("no request") }).filter { it.listsHotels }.map { it.id }.toSet()
        assertEquals(setOf("ec-arcsa", "gu-dph", "bd-bfsa", "np-dftqc", "pk-kpfsa-star"), ids)
    }

    /** The categories are the ones the map showed on a phone set to English, 2026-12-25. */
    @Test fun hotelsAndEateriesAreToldApartInTheLocalScript() {
        for (c in listOf("\u0935\u093f\u0936\u094d\u0930\u093e\u092e\u093e\u0932\u092f", "\u0932\u091c", "\u0939\u0949\u091f\u0947\u0932", "\u0939\u094b\u091f\u0932", "4-star hotel", "Hotel", "Guest house", "Resort hotel")) {
            assertTrue(c, InspectionFoodPlace.isLodging(c, null))
            assertFalse(c, InspectionFoodPlace.isFoodPlace(c, null))
        }
        for (c in listOf("\u0928\u0947\u092a\u093e\u0932\u0940 \u0930\u0947\u0938\u094d\u0924\u0930\u093e\u0902 \u00b7 Rs 500", "\u092d\u094b\u091c\u0928\u093e\u0932\u092f", "\u09b0\u09c7\u09b8\u09cd\u09a4\u09cb\u0981\u09b0\u09be", "\u09ac\u09c7\u0995\u09be\u09b0\u09bf")) {
            assertTrue(c, InspectionFoodPlace.isFoodPlace(c, null))
        }
        assertTrue(InspectionFoodPlace.isLodging(null, "SearchResult.TYPE_LODGING"))
        for (c in listOf("Barber shop", "Bank", null)) assertFalse("$c", InspectionFoodPlace.isLodging(c, null))
    }
}
