package app.vela.core.inspect

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Miss and wrong-match patterns found by running 28 restaurants of four cities through the app on an emulator (2026-11-30). Each
 * candidate row is a real Food Standards Agency record near the pin a map placed for the place (the pin read from its Plus Code).
 */
class InspectMatcherPatternsTest {
    private fun fsa(name: String, address: String, lat: Double, lng: Double) = Premises(name, address, lat, lng, name)

    private val dishoomPin = LatLng(51.5125625, -0.1268125)
    private val dishoomRows = listOf(
        fsa("Dishoom", "12 UPPER ST MARTIN'S LANE, WC2H 9FB", 51.5124433, -0.1268853),
        fsa("Brother Marcus Covent Garden", "23 SLINGSBY PLACE, WC2E 9AB", 51.5127256, -0.1261691),
        fsa("Olea Social", "10 UPPER ST MARTIN'S LANE, WC2H 9FB", 51.5127, -0.1270),
    )

    @Test fun aSharedPlaceSuffixIsNotTheSameBusiness() {
        // "Covent Garden" is shared; the businesses are not
        assertFalse(InspectionMatcher.sameBusiness("Dishoom Covent Garden", "Brother Marcus Covent Garden"))
        assertFalse(InspectionMatcher.sameBusiness("Savoy Grill", "Wolfox Savoy"))
        assertFalse(InspectionMatcher.sameBusiness("Dishoom Covent Garden", "Covent Garden Fish & Chips"))
        val only = listOf(dishoomRows[1])
        assertNull(InspectionMatcher.match("Dishoom Covent Garden", "12 Upper St Martin's Ln, London WC2H 9FB, United Kingdom", dishoomPin, only))
    }

    @Test fun aBranchNameOnTheMapFindsTheFeedsBrandName() {
        val p = InspectionMatcher.match("Dishoom Covent Garden", "12 Upper St Martin's Ln, London WC2H 9FB, United Kingdom", dishoomPin, dishoomRows)
        assertEquals("Dishoom", p!!.name)
        // the street or area in the map's name ("Nando's Glasshouse Street", "Wagamama Great Marlborough Street")
        val nandos = LatLng(51.51045, -0.13515)
        assertNotNull(InspectionMatcher.match("Nando's Glasshouse Street", "46 Glasshouse St, London W1B 5DR", nandos, listOf(fsa("Nandos", "46 GLASSHOUSE STREET, W1B 5DR", 51.51046, -0.13515))))
        assertNotNull(InspectionMatcher.match("wagamama great marlborough street", "42 Great Marlborough St, London W1F 7JL", LatLng(51.5143, -0.1405), listOf(fsa("Wagamama", "42 GREAT MARLBOROUGH STREET", 51.51425, -0.14048))))
        assertNotNull(InspectionMatcher.match("McDonald's - Leicester Square", "48 Leicester Square, London WC2H 7LU", LatLng(51.5105, -0.1300), listOf(fsa("McDonald's", "COMMUNICATIONS HOUSE 48 LEICESTER SQUARE", 51.5106, -0.1301))))
    }

    @Test fun theSameAddressMatchesWithoutAPosition() {
        val rows = listOf(fsa("Dishoom", "12 UPPER ST MARTIN'S LANE, WC2H 9FB", Double.NaN, Double.NaN))
        assertNotNull(InspectionMatcher.match("Dishoom Covent Garden", "12 Upper St Martin's Ln, London WC2H 9FB", dishoomPin, rows))
        // a single generic word is not enough
        assertFalse(InspectionMatcher.sameBusiness("Pizza Express", "Pizza"))
        assertFalse(InspectionMatcher.sameBusiness("The Grill House", "Grill"))
    }

    @Test fun aBrandSpelledAsOneWordOrTwo() {
        assertTrue(InspectionMatcher.sameBusiness("PizzaExpress", "Pizza Express"))
        assertTrue(InspectionMatcher.sameBusiness("Pret A Manger", "Pret a Manger"))
        assertNotNull(InspectionMatcher.match("PizzaExpress", "9-12 Bow St, London WC2E 7AH", LatLng(51.51302, -0.12354), listOf(fsa("Pizza Express", "BASEMENT AND GROUND FLOOR 9-12 BOW STREET, WC2E 7AH", 51.51305, -0.12354))))
    }

    @Test fun aHotelRestaurantPinnedAtTheStreetDoorIsStillFound() {
        // the feed geocodes it at the hotel (83 m away); the next name, "Wolfox Savoy", is 49 m away and is not the same business
        val pin = LatLng(51.5100, -0.1203)
        val rows = listOf(
            fsa("Wolfox Savoy", "93-95 STRAND, WC2R 0DW", 51.51044, -0.12030),
            fsa("Savoy Grill", "GROUND FLOOR SAVOY HOTEL 1 SAVOY HILL, WC2R 0BP", 51.50925, -0.12060),
        )
        assertEquals("Savoy Grill", InspectionMatcher.match("Savoy Grill", "100 Strand, London WC2R 0EZ", pin, rows)!!.name)
        // two Savoy Grills in range would be two branches: nothing is taken past 60 m
        val two = rows + fsa("Savoy Grill", "SOMEWHERE ELSE", 51.5094, -0.1210)
        assertNull(InspectionMatcher.match("Savoy Grill", "100 Strand, London WC2R 0EZ", pin, two))
    }

    @Test fun twoBrandsUnderOneRoofAreMatchedOnlyByTheirOwnName() {
        // sp-inspect5 ruling: a map that names the combined restaurant gets no record from one of the two brands at the address
        val pin = LatLng(41.8935625, -87.6315625)
        val rows = listOf(
            Premises("PASHA RESTAURANT", "642-644 N CLARK ST", 41.8936, -87.6311, "a"),
            Premises("PORTILLO'S HOT DOGS", "100 W ONTARIO ST", 41.89333, -87.63124, "b"),
            Premises("BELLI'S CHICAGO LLC", "648 N CLARK ST", 41.8937, -87.6313, "c"),
        )
        assertNull(InspectionMatcher.match("Portillo's & Barnelli's Chicago", "100 W Ontario St, Chicago, IL 60610", pin, rows))
        assertEquals("b", InspectionMatcher.match("Portillo's Hot Dogs", "100 W Ontario St, Chicago, IL 60610", pin, rows)!!.key)
    }

    @Test fun joinedBrandWordsAndOneWordNames() {
        assertTrue(InspectionMatcher.sameBusiness("The Lamb and Flag", "Lamb & Flag"))
        assertTrue(InspectionMatcher.sameBusiness("Nando's Soho", "Nandos"))
        assertFalse(InspectionMatcher.sameBusiness("Nando's Soho", "Nobu"))
    }
}
