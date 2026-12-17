package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-foodworld-1201: a leading unit never becomes the house number, and a place with no usable row falls through to the next source. All addresses are synthetic. */
class InspectAddressUnitTest {
    private fun key(a: String) = InspectionMatcher.addressKey(a)

    @Test fun leadingUnitsKeyOnTheStreetNumber() {
        val shapes = mapOf(
            "210 - 456 5 Avenue NW" to ("456" to "ave"),
            "Unit 4, 22 High St, Leeds LS1 4AB" to ("22" to "high"),
            "#210 1234 Main St, Springfield" to ("1234" to "main"),
            "Suite 5 - 80 King St W, Toronto" to ("80" to "king"),
            "3/45 George St, Sydney NSW 2000" to ("45" to "george"),
            "Level 2/50 Bridge St, Sydney" to ("50" to "bridge"),
            "Shop 2, 100 Pitt St, Sydney" to ("100" to "pitt"),
            "2nd Floor, 123 Main St, Boston" to ("123" to "main"),
            "Apt 5B, 100 Elm St, Dayton" to ("100" to "elm"),
            "G01/100 Queen St, Melbourne" to ("100" to "queen"),
            "Unit 7 - 15 Rue Saint-Jean, Quebec" to ("15" to "rue"),
            "Ste 300, 900 Market St, San Francisco" to ("900" to "market"),
        )
        for ((addr, want) in shapes) assertEquals(addr, want, key(addr))
    }

    @Test fun addressesWithoutAUnitKeyAsBefore() {
        assertEquals("3" to "brugata", key("Brugata 3, 0186 Oslo"))
        assertEquals("12" to "rue", key("12 Rue de Rivoli, 75001 Paris"))
        assertEquals("305" to "harrison", key("Armory, 305 Harrison St"))
        assertEquals("5" to "steinstrasse", key("Steinstrasse 5, 10115 Berlin"))
        assertEquals("12" to "lotus", key("Lotus Strasse 12, Wien"))
        assertEquals("456" to "ave", key("456 5 Ave NW #210"))
        assertEquals("1005" to "1st", key("1005 N 1st Street"))
    }

    @Test fun aUnitPrefixedFeedAddressMeetsThePlainMapAddress() {
        assertTrue(InspectionMatcher.sameAddress("210 - 456 5 Avenue NW", "456 5 Ave NW #210, Springfield"))
        assertTrue(InspectionMatcher.sameAddress("Unit 4, 22 High St", "22 High Street, Leeds"))
        assertFalse(InspectionMatcher.sameAddress("210 - 456 5 Avenue NW", "457 5 Ave NW"))
    }

    @Test fun aUnitPrefixedPremisesIsMatchedByAddressWithoutAPosition() {
        val p = Premises("Brasserie Nord", "210 - 456 5 Avenue NW", Double.NaN, Double.NaN, "k1")
        val got = InspectionMatcher.match("Brasserie Nord", "456 5 Ave NW, Springfield", app.vela.core.model.LatLng(50.0, -100.0), listOf(p))
        assertEquals("k1", got?.key)
        assertEquals("address", InspectionMatcher.lastMatch?.rule)
    }

    @Test fun aRowWithoutAResultIsNotAHitAndAnotherSourceIsAsked() = runBlocking {
        val body = """{"facilities":[{"id":1,"external_id":"x","name":"Noggins on Coburg","address":"6124 COBURG","city":"HALIFAX","province":"NS","latitude":44.6392039,"longitude":-63.5899993,
            "source_region":"Nova Scotia","latest_result":null,"latest_date":null,"inspection_count":0}]}"""
        val ow = OpenWarningSource(InspectionHttp { body })
        assertNull(ow.lookup("Noggins on Coburg", "6124 Coburg Rd, Halifax, NS B3H 2A9", 44.6392039, -63.5899993))
        val rec = InspectionRecord("Second feed", InspectionStatus.PASS, "Pass", "Pass", null, "2026-11-01", listOf(InspectionEntry("2026-11-01", "Pass", InspectionStatus.PASS)), null)
        val first = object : FoodInspectionSource {
            override val id = "first"
            override fun covers(lat: Double, lng: Double, country: String?) = true
            override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? = ow.lookup(name, address, lat, lng)
        }
        val second = object : FoodInspectionSource {
            override val id = "second"
            override fun covers(lat: Double, lng: Double, country: String?) = true
            override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? = rec
        }
        val got = FoodInspections(listOf(first, second), InspectionCache(null)).lookup("Noggins on Coburg", "6124 Coburg Rd, Halifax, NS B3H 2A9", 44.6392039, -63.5899993)
        assertEquals("Second feed", got?.authority)
        assertEquals("second", got?.sourceId)
    }
}
