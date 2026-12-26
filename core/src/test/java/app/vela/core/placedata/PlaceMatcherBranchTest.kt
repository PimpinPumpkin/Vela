package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.destinationPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Open-data names against Apple's and Bing's names of the same store (`branchNameScore`). The pairs are the misses of the
 * Overture rows of the published places archive in New York, replayed against the app's Apple and Bing requests.
 */
class PlaceMatcherBranchTest {
    private fun cand(name: String, at: LatLng?, address: String? = null) = ParsedPlace(PlaceDataSource.BING, name, at, address)

    private val keyFood = Place("o1", "Key Food", LatLng(40.789908, -73.975604), address = "2401 Broadway, New York, NY 10025")
    private val citarella = Place("o2", "Citarella", LatLng(40.781005, -73.981628), address = "2135 Broadway, New York, NY 10023")
    private val dagostino = Place("o3", "D'Agostino", LatLng(40.789437, -73.969687), address = "633 Columbus Ave, New York, NY 10025")
    private val keyFoodSpaced = Place("o4", "KeyFood", LatLng(40.787589, -73.975343), address = "530 Amsterdam Ave, New York, US-NY 10024")

    @Test fun `a branch qualifier at the same address is the store`() {
        for ((p, name, addr) in listOf(
            Triple(keyFood, "Key Food Upper West Side", "2401 Broadway, New York, NY 10024"),
            Triple(citarella, "Citarella Gourmet Market", "2135 Broadway, New York, NY 10023"),
            Triple(dagostino, "D'Agostino at 91st Street", "633 Columbus Ave, New York, NY 10024"),
        )) {
            val r = PlaceMatcher.evaluate(p, cand(name, p.location.destinationPoint(5.0, 0.0), addr))
            assertTrue("$name should match ${p.name}", r.accepted)
            assertEquals(0.5, r.nameScore, 0.0)
        }
        // The open-data side may carry the longer form too: a store number and a type word.
        val gristedes = Place("o5", "Gristedes Supermarkets #056", LatLng(40.785538, -73.973098), address = "504 Columbus Ave, New York, NY 10024")
        assertTrue(PlaceMatcher.evaluate(gristedes, cand("Gristedes", gristedes.location.destinationPoint(16.0, 0.0), "504 Columbus Ave, New York, NY 10024")).accepted)
    }

    @Test fun `the same letters spaced differently match by position alone`() {
        val r = PlaceMatcher.evaluate(keyFoodSpaced, cand("Key Food", keyFoodSpaced.location.destinationPoint(16.0, 0.0), "530 Amsterdam Ave, New York, NY 10024"))
        assertTrue(r.accepted)
        assertEquals(0.9, r.nameScore, 0.0)
        assertTrue(PlaceMatcher.evaluate(keyFoodSpaced, cand("Key Food", keyFoodSpaced.location.destinationPoint(40.0, 90.0))).accepted)
    }

    @Test fun `a branch name needs both the street address and the distance`() {
        // Another Key Food branch nearby: no address match.
        assertFalse(PlaceMatcher.evaluate(keyFood, cand("Key Food Supermarkets", keyFood.location.destinationPoint(40.0, 0.0), "530 Amsterdam Ave, New York, NY 10024")).accepted)
        // The right address but the point is 400 m off: the extra words make it too weak.
        assertFalse(PlaceMatcher.evaluate(keyFood, cand("Key Food Upper West Side", keyFood.location.destinationPoint(400.0, 0.0), "2401 Broadway, New York, NY 10024")).accepted)
        // No address on the candidate and near: still not enough for a branch name.
        assertFalse(PlaceMatcher.evaluate(citarella, cand("Citarella Gourmet Market", citarella.location.destinationPoint(5.0, 0.0))).accepted)
    }

    @Test fun `a department or another thing at the store's address is not the store`() {
        val target = Place("o6", "Target", LatLng(37.7840, -122.4070), address = "789 Mission St, San Francisco, CA 94103")
        for (other in listOf("Target Optical", "Target Pharmacy", "Target Parking", "Target Cafe")) {
            assertFalse(other, PlaceMatcher.evaluate(target, cand(other, target.location, "789 Mission St, San Francisco, CA 94103")).accepted)
        }
        assertEquals(0.0, PlaceMatcher.branchNameScore("Safeway", "Safeway Fuel Station"), 0.0)
        // Different words after a shared first word are another place.
        assertEquals(0.0, PlaceMatcher.branchNameScore("Fairway Cafe", "Fairway Market"), 0.0)
        assertEquals(0.0, PlaceMatcher.branchNameScore("U Save Plumbing & Hardware", "U-Save Plumbing Supply"), 0.0)
    }

    @Test fun `the exact name still outranks a branch name in one list`() {
        val list = listOf(
            cand("Key Food Upper West Side", keyFood.location.destinationPoint(3.0, 0.0), "2401 Broadway, New York, NY 10024"),
            cand("Key Food", keyFood.location.destinationPoint(6.0, 0.0), "2401 Broadway, New York, NY 10024"),
        )
        assertEquals("Key Food", PlaceMatcher.best(keyFood, list)!!.first.name)
    }

    @Test fun `the same phone line accepts an open-data point far off the store`() {
        val p = Place("o7", "Zuni Cafe", LatLng(37.7735, -122.4215), address = "Market St, San Francisco, CA", phone = "+1 415-552-2522")
        val c = ParsedPlace(PlaceDataSource.APPLE, "Zuni Cafe", p.location.destinationPoint(969.0, 45.0), "1658 Market St, San Francisco, CA 94102", phone = "(415) 552-2522")
        assertTrue(PlaceMatcher.evaluate(p, c).accepted)
        // Another line, or no phone, at that distance is not the place.
        assertFalse(PlaceMatcher.evaluate(p, c.copy(phone = "(415) 555-0100")).accepted)
        assertFalse(PlaceMatcher.evaluate(p.copy(phone = null), c).accepted)
        // A chain's toll-free number is on every branch and proves nothing; a short code never matches.
        assertFalse(PlaceMatcher.samePhone("1-800-555-0199", "+1 800 555 0199"))
        assertFalse(PlaceMatcher.samePhone("911", "911"))
        // Country code and trunk zero drop out (Paris).
        assertTrue(PlaceMatcher.samePhone("+33 1 42 60 38 14", "01 42 60 38 14"))
    }

    @Test fun `a squashed name matches the spaced name with a filler word after it`() {
        val spaced = cand("Key Food Supermarkets", keyFoodSpaced.location.destinationPoint(16.0, 0.0), "530 Amsterdam Ave, New York, NY 10024")
        val r = PlaceMatcher.evaluate(keyFoodSpaced, spaced)
        assertTrue(r.accepted)
        assertEquals(0.9, r.nameScore, 0.0)
        for (filler in listOf("Store", "Market", "Inc", "Grocery")) {
            assertTrue(filler, PlaceMatcher.evaluate(keyFoodSpaced, spaced.copy(name = "Key Food $filler")).accepted)
        }
        // The filler is only set aside, never the whole name, and a department word is not a filler.
        val target = Place("o8", "Target", LatLng(37.7840, -122.4070), address = "789 Mission St, San Francisco, CA 94103")
        assertFalse(PlaceMatcher.evaluate(target, cand("Target Pharmacy", target.location, "789 Mission St, San Francisco, CA 94103")).accepted)
        assertEquals(0.0, PlaceMatcher.branchNameScore("KeyFood", "Key Food Pharmacy"), 0.0)
        // Another store entirely stays refused at the same spot.
        assertFalse(PlaceMatcher.evaluate(keyFoodSpaced, spaced.copy(name = "Fairway Supermarkets")).accepted)
    }

    @Test fun `a street in French and in English spelling is the same street`() {
        val flore = Place("o9", "Cafe de Flore", LatLng(48.8541, 2.3326), address = "172 Boulevard Saint-Germain, 75006 Paris")
        // 400 m off, so only the street can vouch for it.
        val far = flore.location.destinationPoint(400.0, 90.0)
        assertTrue(PlaceMatcher.evaluate(flore, cand("Cafe de Flore", far, "172 Bd Saint-Germain")).accepted)
        assertFalse(PlaceMatcher.evaluate(flore, cand("Cafe de Flore", far, "174 Bd Saint-Germain")).accepted)
        assertTrue(PlaceMatcher.sameStreet("34 Rue Yves Toudic", "34 Yves Toudic St"))
        assertTrue(PlaceMatcher.sameStreet("2001 Market Blvd", "2001 Market Boulevard"))
        assertFalse(PlaceMatcher.sameStreet("2401 Broadway", "2402 Broadway"))
        assertFalse(PlaceMatcher.sameStreet(null, "1 Market St"))
        // Restaurant Guru's check is this same function, not a copy.
        assertTrue(PlaceMatcher.sameStreet("20 Rue de Douai", "20 Douai"))
    }

    @Test fun `the shared name score other callers use is unchanged`() {
        assertEquals(0.0, PlaceMatcher.nameScore("KeyFood", "Key Food"), 0.0)
        assertEquals(0.0, PlaceMatcher.nameScore("Citarella", "Citarella Gourmet Market"), 0.0)
        assertEquals(0.0, PlaceMatcher.branchNameScore("Key Food", "Key Food"), 0.0)
        assertEquals(0.0, PlaceMatcher.branchNameScore("Ace", "Ace Hardware Store"), 0.0) // too short to carry a branch
    }
}
