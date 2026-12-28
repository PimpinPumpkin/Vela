package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SafetyWorldFixTest {
    private val today = LocalDate.of(2026, 11, 30)
    private val bangkok = LatLng(13.75, 100.50)
    private val chiangMai = LatLng(18.79, 98.98)
    private val ruralTh = LatLng(10.0, 99.0)

    @Test fun `two cities in one country do not share one cache entry`() = runBlocking {
        val cityA = WorldCity("TestCityA", "TH", bangkok.lat, bangkok.lng, 5.0, 2023, mapOf(SafetyCategory.ROBBERY to 30.0), mapOf(SafetyCategory.ROBBERY to 100))
        val cityB = WorldCity("TestCityB", "TH", chiangMai.lat, chiangMai.lng, 5.0, 2023, mapOf(SafetyCategory.ROBBERY to 3.0), mapOf(SafetyCategory.ROBBERY to 10))
        val prev = SafetyWorld.cities
        SafetyWorld.cities = listOf(cityA, cityB)
        try {
            val repo = SafetyRepository(emptyMap(), store = MemorySafetyStore(), clock = { 0L }, today = { today }, world = SafetyWorldSource())
            val a = repo.assess(bangkok)
            assertNotNull(a)
            assertEquals(SafetyTier.CITY, a!!.tier)
            assertEquals("TestCityA", a.areaName)
            val b = repo.assess(chiangMai)
            assertNotNull(b)
            assertEquals(SafetyTier.CITY, b!!.tier)
            assertEquals("TestCityB", b.areaName)
            val r = repo.assess(ruralTh)
            assertNotNull(r)
            assertEquals(SafetyTier.COUNTRY, r!!.tier)
            assertEquals("Thailand", r.areaName)
        } finally {
            SafetyWorld.cities = prev
        }
    }

    @Test fun `antimeridian box helpers wrap instead of crossing the world`() {
        assertEquals(180.0, SafetyRepository.centerLng(179.5, -179.5), 1e-9)
        assertTrue(SafetyRepository.lngInBox(179.8, 179.5, -179.5))
        assertTrue(SafetyRepository.lngInBox(-179.8, 179.5, -179.5))
        assertFalse(SafetyRepository.lngInBox(0.0, 179.5, -179.5))
        assertEquals(1.0, SafetyRepository.boxWidthDeg(179.5, -179.5), 1e-9)
        assertEquals(180.0, SafetyRepository.normLng(180.0), 1e-9)
    }
}
