package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.MessageDigest
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull

/** A cached miss is reused only while the inputs it was made with are the ones asked now (SPEC 5.6l). */
class InspectMissFingerprintTest {
    private val rec = InspectionRecord("A", InspectionStatus.PASS, "Pass", "Passed inspection", null, "2026-01-01", emptyList(), null)

    private class Counting(val answer: (String?) -> InspectionRecord?) : FoodInspectionSource {
        var calls = 0
        override val id = "t"
        override fun covers(lat: Double, lng: Double, country: String?) = true
        override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
            calls++
            return answer(address)
        }
    }

    @Test fun thinAddressMissThenFullAddressLooksAgainAndHits() = runBlocking {
        val src = Counting { a -> if (a != null && a.contains("12")) rec else null }
        val repo = FoodInspections(listOf(src), InspectionCache(null))
        assertNull(repo.lookup("Cafe", "Chui Tin Street, Tai Wai", 22.37, 114.18)); assertEquals(1, src.calls)
        assertNotNull(repo.lookup("Cafe", "12 Chui Tin Street, Tai Wai", 22.37, 114.18)); assertEquals(2, src.calls)
    }

    @Test fun sameInputsTwiceIsOneLookup() = runBlocking {
        val src = Counting { null }
        val repo = FoodInspections(listOf(src), InspectionCache(null))
        assertNull(repo.lookup("Cafe", "Chui Tin Street", 22.37, 114.18))
        assertNull(repo.lookup("Cafe", "  chui tin  STREET ", 22.37, 114.18)); assertEquals(1, src.calls)
    }

    @Test fun nativeNameAppearingLooksAgain() = runBlocking {
        val src = Counting { null }
        val repo = FoodInspections(listOf(src), InspectionCache(null))
        repo.lookup("Cafe", null, 22.37, 114.18); assertEquals(1, src.calls)
        repo.lookup("Cafe", null, 22.37, 114.18, nativeName = "咖啡店"); assertEquals(3, src.calls) // both names asked
    }

    @Test fun aHitIsServedFromCacheWhateverTheInputs() = runBlocking {
        val src = Counting { rec }
        val repo = FoodInspections(listOf(src), InspectionCache(null))
        assertNotNull(repo.lookup("Cafe", "Chui Tin Street", 22.37, 114.18))
        assertNotNull(repo.lookup("Cafe", "12 Chui Tin Street", 22.37, 114.18)); assertEquals(1, src.calls)
    }

    @Test fun anOldFormatMissOnDiskIsIgnored() {
        val dir = java.nio.file.Files.createTempDirectory("inspfp").toFile()
        val h = MessageDigest.getInstance("SHA-1").digest("k".toByteArray()).joinToString("") { "%02x".format(it) }
        File(dir, "$h.json").writeText("""{"at":1000000}""")
        val c = InspectionCache(dir) { 1_000_000L }
        assertNull(c.get("k", "fp"))
        assertNull(c.get("k"))
        c.put("k", null, "fp")
        assertNotNull(InspectionCache(dir) { 1_000_000L }.get("k", "fp"))
        assertNull(InspectionCache(dir) { 1_000_000L }.get("k", "other"))
        dir.deleteRecursively()
    }
}
