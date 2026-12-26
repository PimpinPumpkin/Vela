package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Taipei hygiene on a listed restaurant as the map's own search returns it (Din Tai Fung at Taipei 101, read from the public search on
 * 2026-12-04): an English map name, a Chinese native name and an English address with the road translated. The English name alone cannot
 * meet the Chinese list, the native name does; and a miss cached by an older build never hides the match a newer build finds.
 */
class InspectTaiwanLivePlaceTest {
    private val name = "Din Tai Fung 101"
    private val native = "鼎泰豐 101店"
    private val address = "110, Taiwan, Taipei City, Xinyi District, Xicun Village, City Hall Rd, 45號B1"
    private val lat = 25.0333371
    private val lng = 121.5646596

    /** The source as an older matcher saw it: same id, no match. */
    private class OldMatcher : FoodInspectionSource {
        override val id = "tw-taipei-hygiene"
        override fun covers(lat: Double, lng: Double, country: String?) = true
        override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? = null
    }

    @Test fun theAddressParsesToTheListedRoadAndNumber() {
        val a = TaiwanMatch.parse(address)!!
        assertEquals("信義區", a.district)
        assertEquals("45", a.number)
        assertEquals("市府路", a.road)
    }

    @Test fun theNativeNameFindsTheListedRow() {
        val src = TaiwanHygieneSource()
        assertNull("an English map name never meets the Chinese list", runBlocking { src.lookup(name, address, lat, lng) })
        InspectionMatcher.lastMatch = null
        assertNotNull(runBlocking { src.lookup(native, address, lat, lng) })
        assertEquals("鼎泰豐-台北101店", InspectionMatcher.lastMatch?.name)
    }

    @Test fun theCatalogEntryPointAnswersWithBothNames() {
        val r = runBlocking { FoodInspections(listOf(TaiwanHygieneSource()), InspectionCache(null), "b1").lookup(name, address, lat, lng, native) }
        assertNotNull(r)
        assertEquals("Hygiene grade: Excellent", r!!.headline)
        assertEquals("tw-taipei-hygiene", r.sourceId)
    }

    @Test fun aMissFromAnOlderBuildIsNotReused() {
        val cache = InspectionCache(null)
        assertNull(runBlocking { FoodInspections(listOf(OldMatcher()), cache, "0.3.0-test-rb10c/1").lookup(name, address, lat, lng, native) })
        // The same build still reuses its own miss for the day.
        assertNull(runBlocking { FoodInspections(listOf(TaiwanHygieneSource()), cache, "0.3.0-test-rb10c/1").lookup(name, address, lat, lng, native) })
        // A new build asks again and finds the row.
        assertNotNull(runBlocking { FoodInspections(listOf(TaiwanHygieneSource()), cache, "0.3.0-test-rb10d/1").lookup(name, address, lat, lng, native) })
    }
}
