package app.vela.core.weather

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

private fun fx(name: String): String =
    checkNotNull(LakeWaterTest::class.java.getResource("/lakes/$name")) { "missing fixture $name" }.readText()

/** Parsers read trimmed real replies saved from the live services on 2026-11-30. */
class LakeWaterTest {

    private val now = Instant.parse("2026-11-30T18:30:00Z").toEpochMilli()

    @Test fun alplakesZurichPicksLastStepNotAfterNow() {
        val r = AlplakesSource.parse(listOf(fx("alplakes_zurich.json")), 47.34, 8.55, now).reading!!
        assertEquals(9.247, r.waterC, 0.0001)
        assertEquals(Instant.parse("2026-11-30T18:00:00Z").toEpochMilli(), r.observedAtMs)
        assertTrue(LakeChain.accept(r, 47.34, 8.55, now))
    }

    @Test fun alplakesRejectsAPointFarFromTheNearestGridCell() {
        assertNull(AlplakesSource.parse(listOf(fx("alplakes_inland_far.json")), 46.55, 6.55, now).reading)
    }

    @Test fun alplakesUrlUsesTheLakesModel() {
        val u = AlplakesSource.firstUrl(47.34, 8.55, now)
        assertTrue(u, u.startsWith("https://alplakes-api.eawag.ch/simulations/point/mitgcm/zurich/202611301430/202611302230/0.5/47.3400/8.5500"))
        assertTrue(AlplakesSource.covers(45.49, 10.61))
        assertFalse(AlplakesSource.covers(40.0, -100.0))
    }

    @Test fun sykeTwoStepsFindsSaimaaStation() {
        val first = SykeSource.parse(listOf(fx("syke_lampo.json")), 61.07, 28.2, now)
        assertNull(first.reading)
        assertTrue(first.nextUrl!!.contains("Paikka_Id%20eq%201667"))
        val r = SykeSource.parse(listOf(fx("syke_lampo.json"), fx("syke_paikka.json")), 61.07, 28.2, now).reading!!
        assertEquals(3.1, r.waterC, 0.0)
        assertEquals("Saimaa, Lauritsala", r.detail)
        assertEquals(Instant.parse("2026-11-29T00:00:00Z").toEpochMilli(), r.observedAtMs)
        assertTrue(LakeChain.isDated(r.observedAtMs, now))
        assertEquals("Nov 29", LakeChain.dateLabel(r.observedAtMs))
        assertTrue(LakeChain.accept(r, 61.07, 28.2, now))
    }

    @Test fun sykeStationBeyondFifteenKmIsRejected() {
        val r = SykeSource.parse(listOf(fx("syke_lampo.json"), fx("syke_paikka.json")), 61.07, 25.0, now).reading
        assertFalse(r != null && LakeChain.accept(r, 61.07, 25.0, now))
    }

    @Test fun metNorwayGeirangerFjord() {
        val r = MetNorwaySource.parse(listOf(fx("met_geiranger.json")), 62.10, 7.20, now).reading!!
        assertEquals(6.4, r.waterC, 0.0)
        assertTrue(LakeChain.accept(r, 62.10, 7.20, now))
        assertEquals(
            "https://api.met.no/weatherapi/oceanforecast/2.0/complete?lat=62.10&lon=7.20",
            MetNorwaySource.firstUrl(62.10, 7.20, now),
        )
    }

    @Test fun usgsLakeChamplainBurlington() {
        val r = UsgsSource.parse(listOf(fx("usgs_champlain.json")), 44.48, -73.22, now).reading!!
        assertEquals(9.0, r.waterC, 0.0)
        assertEquals("LAKE CHAMPLAIN AT BURLINGTON, VT", r.detail)
        assertEquals(Instant.parse("2026-11-30T18:00:00Z").toEpochMilli(), r.observedAtMs)
        assertTrue(LakeChain.accept(r, 44.48, -73.22, now))
        assertTrue(UsgsSource.firstUrl(44.48, -73.22, now).contains("siteType=LK"))
    }

    @Test fun ndbcNearestBuoyWithAWaterTemperature() {
        val r = NdbcSource.parse(listOf(fx("ndbc_latest.txt")), 43.2, -86.3, now).reading!!
        assertEquals(6.8, r.waterC, 0.0)
        assertEquals("station 45161", r.detail)
        assertTrue(LakeChain.accept(r, 43.2, -86.3, now))
        // A beach 120 km from any lake buoy in the file gets nothing accepted.
        val far = NdbcSource.parse(listOf(fx("ndbc_latest.txt")), 41.92, -87.63, now).reading
        assertFalse(far != null && LakeChain.accept(far, 41.92, -87.63, now))
    }

    @Test fun glerlChicagoCellAndNaNCell() {
        val r = GlerlSource.parse(listOf(fx("glerl_chicago.csv")), 41.9176, -87.6264, now).reading!!
        assertEquals(8.31, r.waterC, 0.0)
        assertTrue(LakeChain.isDated(r.observedAtMs, now))
        assertTrue(LakeChain.accept(r, 41.9176, -87.6264, now))
        assertNull(GlerlSource.parse(listOf(fx("glerl_toronto_nan.csv")), 43.66, -79.31, now).reading)
        assertTrue(GlerlSource.firstUrl(41.9176, -87.6264, now).contains("GLSEA_ACSPO_GCS.csv?sst%5B(last)%5D"))
    }

    @Test fun acceptRejectsStaleImplausibleAndFar() {
        val ok = LakeReading(12.0, "x", now - 3600_000L, 47.0, 8.0)
        assertTrue(LakeChain.accept(ok, 47.0, 8.0, now))
        assertFalse(LakeChain.accept(ok.copy(observedAtMs = now - 4 * 24 * 3600_000L), 47.0, 8.0, now))
        assertFalse(LakeChain.accept(ok.copy(waterC = 45.0), 47.0, 8.0, now))
        assertFalse(LakeChain.accept(ok.copy(waterC = -9.0), 47.0, 8.0, now))
        assertFalse(LakeChain.accept(ok.copy(lat = 47.3), 47.0, 8.0, now))
    }

    @Test fun datedOnlyWhenOlderThanADay() {
        assertFalse(LakeChain.isDated(now - 23 * 3600_000L, now))
        assertTrue(LakeChain.isDated(now - 25 * 3600_000L, now))
    }

    @Test fun sourceLineNamesStationAndDistance() {
        val r = LakeReading(3.1, "SYKE", now, 61.079, 28.276, "Saimaa, Lauritsala")
        assertEquals("SYKE, Saimaa, Lauritsala, about 5 km away", LakeChain.sourceLine(r, 61.05, 28.2))
        val c = LakeChain.asConditions(r, 61.05, 28.2)
        assertTrue(c.hasReading)
        assertEquals(now, c.observedAtMs)
    }

    @Test fun chainStopsAtTwoRequestsAndReturnsFirstAcceptedReading() = runBlocking {
        val urls = ArrayList<String>()
        // Finland: SYKE needs two requests, then the budget is spent.
        val out = LakeChain.resolve(61.07, 28.2, now) { u ->
            urls += u
            if (u.contains("LampoPintavesi")) fx("syke_lampo.json") else fx("syke_paikka.json")
        }
        assertEquals(2, urls.size)
        assertEquals(3.1, out.reading!!.waterC, 0.0)
        assertTrue(out.complete)
    }

    @Test fun chainCountsFailedRequestsAndNeverExceedsTwo() = runBlocking {
        var n = 0
        // Chicago: GLERL (fails), USGS (fails): two requests, nothing found, not complete.
        val out = LakeChain.resolve(41.9176, -87.6264, now) { n++; null }
        assertEquals(2, n)
        assertNull(out.reading)
        assertFalse(out.complete)
        assertNotNull(LakeChain.sources.size)
    }

    @Test fun uncoveredPlaceAsksNobody() = runBlocking {
        var n = 0
        val out = LakeChain.resolve(-33.0, 151.0, now) { n++; null }
        assertEquals(0, n)
        assertNull(out.reading)
        assertTrue(out.complete)
    }
}
