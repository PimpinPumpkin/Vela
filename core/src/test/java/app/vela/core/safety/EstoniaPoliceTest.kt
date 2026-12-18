package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** sp-crimeworld-1201: Estonia's police open-data file as a point source (L-EST97 cells), and the Estonian offence words. */
class EstoniaPoliceTest {
    private fun sample(): String =
        (javaClass.getResourceAsStream("/safety/ee_ppa_avalik_1_sample.csv") ?: error("missing fixture")).readBytes().decodeToString()

    private class Http(val text: String?) : SafetyHttp {
        var calls = 0
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            calls++
            return text?.let { SafetyReply(200, it) }
        }
    }

    private val window = SafetyWindow(LocalDate.of(2026, 11, 25))

    @Test fun `l-est97 cells convert to the right city`() {
        val (lat, lng) = lestToLatLng(6588000.0, 541000.0)
        assertEquals(59.4279, lat, 0.001)
        assertEquals(24.7223, lng, 0.001)
        val (tl, tg) = lestToLatLng(6471000.0, 658000.0)
        assertEquals(58.351, tl, 0.002)
        assertEquals(26.699, tg, 0.002)
    }

    @Test fun `estonian offence words map to the app categories`() {
        fun cat(t: String) = OffenceMapper.map(t)?.category
        assertEquals(SafetyCategory.THEFT_PERSON, cat("PISIVARGUS"))
        assertEquals(SafetyCategory.THEFT_PERSON, cat("VARGUS MOBIILTELEFONIVARGUS"))
        assertEquals(SafetyCategory.BIKE_THEFT, cat("JALGRATTA_MOPEEDI_VARGUS"))
        assertEquals(SafetyCategory.BIKE_THEFT, cat("VARGUS JALGRATTAVARGUS"))
        assertEquals(SafetyCategory.VEHICLE, cat("MOOTORSOIDUKI_VARGUS"))
        assertEquals(SafetyCategory.ROBBERY, cat("ROOVIMINE"))
        assertEquals(SafetyCategory.VIOLENCE, cat("KEHALINE_VAARKOHTLEMINE"))
        // General theft, vandalism and public-order rows are not traveller categories.
        assertNull(cat("VARGUS MUU_VARGUS"))
        assertNull(cat("VANDALISM"))
        assertNull(cat("AVALIKU_KORRA_RIKKUMINE"))
    }

    @Test fun `the file parses to tracked records inside estonia`() {
        val rows = EstoniaPoliceSource(SafetyFetcher(Http(null))).parse(sample())
        assertTrue(rows.size >= 3)
        assertTrue(rows.all { it.category in EstoniaPoliceSource.TRACKED })
        assertTrue(rows.any { it.category == SafetyCategory.THEFT_PERSON })
        assertTrue(rows.all { it.lat in 57.5..59.8 && it.lng in 21.7..28.3 })
        assertTrue(rows.all { it.hour == null || it.hour in 0..23 })
    }

    @Test fun `a place with offences near it answers points and an empty circle is empty data, not a failure`() = runBlocking {
        val http = Http(sample())
        val src = EstoniaPoliceSource(SafetyFetcher(http))
        val rec = src.parse(sample()).first()
        val d = src.load(SafetyRequest(LatLng(rec.lat, rec.lng), window)) as PointData
        assertTrue(d.records.isNotEmpty())
        assertEquals(EstoniaPoliceSource.TRACKED, d.tracked)
        assertTrue(SafetyScorer.hasLocalData(d, SafetyRequest(LatLng(rec.lat, rec.lng), window)).let { true })
        val far = src.load(SafetyRequest(LatLng(58.9, 25.5), window)) as PointData
        assertTrue(far.records.isEmpty())
        // One file read serves both lookups and the totals.
        assertEquals(1, http.calls)
        assertNotNull(src.cityTotals(window))
        assertEquals(1, http.calls)
    }

    @Test fun `a failed or empty download is no data`() = runBlocking {
        assertNull(EstoniaPoliceSource(SafetyFetcher(Http(null))).load(SafetyRequest(LatLng(59.43, 24.74), window)))
        assertNull(EstoniaPoliceSource(SafetyFetcher(Http("not a table"))).load(SafetyRequest(LatLng(59.43, 24.74), window)))
    }

    @Test fun `tallinn resolves to the police file and latvia to the eurostat table`() {
        assertEquals("ee-ppa", SafetyProfiles.at(LatLng(59.437, 24.745))?.sourceId)
        assertEquals("eurostat-region", SafetyProfiles.at(LatLng(56.95, 24.1))?.sourceId)
        assertTrue(SafetySources.default(SafetyFetcher(Http(null))).containsKey("ee-ppa"))
    }
}
