package app.vela.core.inspect

import app.vela.core.safety.SafetyRepository
import app.vela.core.safety.SafetyWorldSource
import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** What is asked ahead of the place page is there for its first frame. */
class AskAheadTest {
    private class Counting : FoodInspectionSource {
        var asks = 0
        override val id = "count"
        override fun covers(lat: Double, lng: Double, country: String?) = true
        override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord {
            asks++
            return InspectionRecord("A", InspectionStatus.PASS, "5", "Food hygiene rating 5", "5", "2026-01-01", emptyList(), null)
        }
    }

    @Test fun `the answer asked at the pin serves the listing a few meters away without a second request`() = runBlocking {
        val source = Counting()
        val all = FoodInspections(listOf(source), InspectionCache(null))
        assertNull(all.known("Corner Cafe", null, 51.51240, -0.12700))
        all.lookup("Corner Cafe", null, 51.51240, -0.12700)
        assertNotNull(all.known("Corner Cafe", "1 High Street", 51.51255, -0.12705)?.record)
        all.lookup("Corner Cafe", "1 High Street", 51.51255, -0.12705)
        assertEquals(1, source.asks)
        assertNull(all.known("Corner Cafe", null, 51.52000, -0.12700))
    }

    @Test fun `the bundled crime answer is held for the first frame with no request`() {
        val repo = SafetyRepository(emptyMap(), world = SafetyWorldSource(null))
        val at = LatLng(51.5105, -0.1205)
        assertNull(repo.ready(at))
        assertNotNull(repo.ahead(at))
        assertNotNull(repo.ready(at))
        assertNull(repo.requestSource(at))
    }
}
