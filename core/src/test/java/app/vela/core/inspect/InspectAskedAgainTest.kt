package app.vela.core.inspect

import app.vela.core.safety.OkHttpSafetyHttp
import app.vela.core.safety.SafetyFetcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which sources a place asks, and when a miss is asked again. */
class InspectAskedAgainTest {
    private class Source(override val id: String, val west: Double, val east: Double, val asked: ArrayList<String>) : FoodInspectionSource {
        override fun covers(lat: Double, lng: Double, country: String?) = lng in west..east
        override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? { asked.add(id); return null }
    }

    /** The version of a test copy never changes, the time of its installation does. */
    @Test fun aMissOfAnOlderBuildIsAskedAgain() = runBlocking {
        val asked = ArrayList<String>()
        val source = Source("us-ca-test", -180.0, 180.0, asked)
        val cache = InspectionCache(null)
        repeat(2) { FoodInspections(listOf(source), cache, "0.3.0/1/100").lookup("Corner Cafe", "300 G St, Davis, CA 95616", 38.5449, -121.7405) }
        assertEquals(1, asked.size)
        FoodInspections(listOf(source), cache, "0.3.0/1/200").lookup("Corner Cafe", "300 G St, Davis, CA 95616", 38.5449, -121.7405)
        assertEquals(2, asked.size)
    }

    @Test fun anAddressNamesItsStateOrProvince() {
        for ((address, region) in listOf(
            "311 DeMers Ave, Grand Forks, ND 58201" to "us-nd", "311 DeMers Ave, Grand Forks, North Dakota 58201, USA" to "us-nd", "4501 State Line Rd, Kansas City, KS 66103" to "us-ks",
            "500 N State Line Ave, Texarkana, AR 71854, USA" to "us-ar", "4910 50 St, Lloydminster, SK S9V 0M7" to "ca-sk", "5007 50 Ave, Lloydminster, AB T9V 0W5, Canada" to "ca-ab",
            "4910 50 St, Lloydminster, Saskatchewan" to "ca-sk", "1100 15th St NW, Washington, DC 20005" to "us-dc", "12 Main St, Portland, ME" to "us-me", "60 Yonge St, Toronto, ON M5E 1H5" to "ca-on",
            "1 High Street, London, W1D 3AF" to null, "Main Street 5" to null, null to null,
        )) assertEquals(address, region, AddressRegion.of(address))
    }

    @Test fun atALineOnlyTheSourcesOfTheAddressedStateAreAsked() = runBlocking {
        val asked = ArrayList<String>()
        val both = listOf(Source("us-nd-test", -98.0, -96.0, asked), Source("us-mn-test", -98.0, -90.0, asked), Source("passorfail", -98.0, -90.0, asked))
        suspend fun ask(address: String): List<String> {
            asked.clear()
            FoodInspections(both, InspectionCache(null)).lookup("Corner Cafe", address, 47.9253, -97.0329)
            return asked.toList()
        }
        assertEquals(listOf("us-nd-test", "passorfail"), ask("311 DeMers Ave, Grand Forks, ND 58201"))
        assertEquals(listOf("us-nd-test", "us-mn-test", "passorfail"), ask("311 DeMers Ave, Grand Forks")) // it names none: both sides
        val minnesota = FoodInspections(both.subList(1, 2), InspectionCache(null))
        assertFalse(minnesota.covers(47.9253, -97.0329, "311 DeMers Ave, Grand Forks, ND 58201"))
        assertTrue(minnesota.covers(47.9253, -97.0329))
        // Lloydminster lies on both sides of the line
        val catalog = FoodInspections.catalog(SafetyFetcher(OkHttpSafetyHttp()), InspectionHttp { null })
        for (lng in listOf(-110.004, -109.995)) for (id in listOf("ca-ab-ahs", "ca-sk-insite")) assertTrue("$id $lng", catalog.first { it.id == id }.covers(53.2783, lng, null))
    }
}
