package app.vela.core.inspect

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "X at Y" on an authority's list is the tenant X, never the host Y (names from the live lists of New York, Chicago and Kansas City, 2026-12-25). */
class InspectTenantTest {
    private val pin = LatLng(40.7529, -73.9787)
    private val street = "1 Vanderbilt Ave, New York, NY 10017"
    private fun listed(vararg names: String) = names.map { Premises(it, "1 VANDERBILT AVENUE, Manhattan 10017", Double.NaN, Double.NaN, it) }
    private fun ask(name: String, vararg names: String) = InspectionMatcher.match(name, street, pin, listed(*names))?.name

    @Test fun theHostGetsItsOwnRecordOrNone() {
        assertNull(ask("Ova", "EPICERIE BOULUD @ OVA"))
        assertEquals("OVA", ask("Ova", "EPICERIE BOULUD @ OVA", "OVA"))
        assertEquals("OVA", ask("Ova", "OVA", "EPICERIE BOULUD @ OVA"))
        assertNull(ask("The Combine", "Skyline at the Combine"))
        assertNull(ask("Jewel-Osco", "AFC SUSHI @ JEWEL OSCO #3224")) // the branch number belongs to the host
        assertEquals("JEWEL OSCO #3224", ask("Jewel-Osco", "AFC SUSHI @ JEWEL OSCO #3224", "JEWEL OSCO #3224"))
    }

    @Test fun theTenantKeepsItsRecordHoweverTheMapNamesIt() {
        assertEquals("EPICERIE BOULUD @ OVA", ask("Epicerie Boulud", "EPICERIE BOULUD @ OVA", "OVA"))
        assertEquals("EPICERIE BOULUD @ OVA", ask("Epicerie Boulud at Ova", "OVA", "EPICERIE BOULUD @ OVA"))
        assertEquals("EPICERIE BOULUD", ask("Epicerie Boulud at Ova", "OVA", "EPICERIE BOULUD"))
        assertEquals("MOMOTARO", ask("The Izakaya at Momotaro", "MOMOTARO")) // a room of the host without a record of its own
    }

    @Test fun anAtInsideANameThatIsNoTenantChangesNothing() {
        assertEquals("THE RESTAURANT AT MEADOWOOD", ask("The Restaurant at Meadowood", "THE RESTAURANT AT MEADOWOOD"))
        assertEquals("EAT AT JOE'S", ask("Eat at Joe's", "EAT AT JOE'S"))
        assertFalse(InspectionMatcher.isTenantOf("Eat at Joe's", "Joe's"))
        assertEquals("COFFEE AT BREADS BAKERY", ask("Breads Bakery", "COFFEE AT BREADS BAKERY")) // its own coffee bar
        assertEquals("CHICK-FIL-A AT BUCKTOWN", ask("Chick-fil-A", "CHICK-FIL-A AT BUCKTOWN"))
        assertTrue(InspectionMatcher.isTenantOf("Caviar Kaspia at the Mark", "The Mark"))
        assertFalse(InspectionMatcher.isTenantOf("Cattle Baron", "Baron")) // no word "at"
    }
}
