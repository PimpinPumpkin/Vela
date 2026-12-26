package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyHttp
import kotlinx.serialization.json.Json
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

    /** Every way Chicago's list writes the sushi counter of the same chain of stores (2026-12-26), and the forms other lists use. */
    @Test fun howeverTheTenantIsWrittenTheHostNeverGetsItsRecord() {
        for (tenant in listOf(
            "AFC SUSHI@JEWEL-OSCO #3368", "AFC SUSHI@JEWEL-OSCO#3454", "AFC SUSHI @JEWEL-OSCO #3345", "AFC SUSHI @ JEWEL OSCO  #3082", "AFC SUSHI COUNTER @ JEWEL FOOD STORE", "ACE SUSHI @ JEWEL OSCO 33349",
            "AFC SUSHI AT JEWEL OSCO", "AFC SUSHI IN JEWEL-OSCO", "AFC SUSHI (INSIDE JEWEL OSCO)", "AFC SUSHI INSIDE JEWEL OSCO",
        )) for (host in listOf("Jewel-Osco", "Jewel Osco", "Jewel", "Jewel Food Store")) assertNull("$host / $tenant", ask(host, tenant))
    }

    /** 550 N State St: the counter and the store stand on the list, the store under a plainer name. */
    @Test fun theStoreBesideItsCounterGetsItsOwnRecord() {
        assertEquals("JEWEL FOOD STORE #3368", ask("Jewel-Osco", "AFC SUSHI@JEWEL-OSCO #3368", "JEWEL FOOD STORE #3368"))
        assertEquals("JEWEL FOOD STORE #3368", ask("Jewel-Osco", "JEWEL FOOD STORE #3368", "AFC SUSHI@JEWEL-OSCO #3368"))
        assertNull(ask("Jewel-Osco", "AFC SUSHI@JEWEL-OSCO #3368", "JEWEL THAI KITCHEN")) // another business of the same first word
        assertNull(ask("Jewel-Osco", "AFC SUSHI@JEWEL-OSCO #3368", "JEWEL HOTEL"))
        assertNull(ask("Jewel-Osco", "AFC SUSHI@JEWEL-OSCO #3368", "PEET'S COFFEE"))
        assertNull(ask("Golden Dragon", "GOLDEN BAKERY")) // nothing on the list says so
    }

    /** The counter's rows are the city's own (2026-12-26): its license may carry the store's name as its second name. The store's row stands in for a listed one. */
    @Test fun aLicenseOfTheTenantIsNotTheHostsUnderItsSecondNameEither() {
        fun row(license: String, dba: String, aka: String) =
            """{"license_":"$license","dba_name":"$dba","aka_name":"$aka","address":"7342 W FOSTER AVE ","latitude":"41.97454294770947","longitude":"-87.81134688421793"}"""
        val chicago = ChicagoSource(SafetyFetcher(SafetyHttp { _, _, _ -> null }))
        fun rows(vararg r: String) = chicago.premises(Json.parseToJsonElement(r.joinToString(",", "[", "]")))
        val counter = row("2944283", "AFC SUSHI @ JEWEL OSCO #1296", "JEWEL OSCO")
        fun found(name: String, all: List<Premises>) = InspectionMatcher.match(name, "7342 W Foster Ave, Chicago, IL 60656", LatLng(41.9745, -87.8113), all)
        assertNull(found("Jewel-Osco", rows(counter)))
        assertNull(found("Jewel-Osco", rows(row("1516497", "AFC SUSHI @JEWEL-OSCO #3345", "JEWEL"))))
        val both = rows(counter, row("1392", "JEWEL OSCO", "JEWEL"))
        val store = found("Jewel-Osco", both)!!
        assertEquals(listOf("1392"), chicago.licenses(store, both)) // the counter's visits are not mixed into the store's history
        val stand = found("AFC Sushi", both)!!
        assertEquals(listOf("2944283"), chicago.licenses(stand, both)) // nor the other way round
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
        assertEquals("JACK IN THE BOX #3401", ask("Jack in the Box", "JACK IN THE BOX #3401"))
        assertEquals("SUPERDAWG DRIVE IN", ask("Superdawg", "SUPERDAWG DRIVE IN"))
        assertEquals("SHAKE SHACK AT TERMINAL 4", ask("ShakeShack", "SHAKE SHACK AT TERMINAL 4"))
    }
}
