package app.vela.core.safety

import app.vela.core.model.LatLng
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live keyless Queensland Police Service division source tests. */
class QueenslandPoliceSourceTest {
    private fun dates(months: Int, end: LocalDate = LocalDate.of(2026, 11, 1)): List<LocalDate> =
        (months - 1 downTo 0).map { end.minusMonths(it.toLong()) }

    private fun numbersJson(months: Int = 14): String {
        val rows = dates(months).mapIndexed { i, d ->
            // Older rows before the newest 12 carry 999 to verify only the newest 12 months are summed.
            val m = if (i < months - 12) 999 else 1
            """["$d",${1000 * m},${1 * m},${0 * m},${100 * m},${20 * m},${10 * m},${30 * m},${400 * m},${25 * m}]"""
        }.joinToString(",")
        return """{"schema":["offence_date","all_offences","homicide_murder","homicide_other","assault","sexual","robbery","unlawful_use_of_motor_vehicle","other_theft_excl_unlawful_entry","weapons_act"],"data":[$rows]}"""
    }

    private fun divRatesJson(months: Int = 14): String {
        // 1,000 offences/month at 2,000 per 100k/month implies 50,000 residents.
        val rows = dates(months).map { d -> """["$d",2000.0]""" }.joinToString(",")
        return """{"schema":["offence_date","all_offences"],"data":[$rows]}"""
    }

    private fun stateRatesJson(months: Int = 14): String {
        // Monthly per-100k rates: sum of 12 months / 100 = annual per 1,000.
        val rows = dates(months).map { d ->
            """["$d",1000.0,0.05,0.10,80.0,20.0,4.0,25.0,200.0,15.0]"""
        }.joinToString(",")
        return """{"schema":["offence_date","all_offences","homicide_murder","homicide_other","assault","sexual","robbery","unlawful_use_of_motor_vehicle","other_theft_excl_unlawful_entry","weapons_act"],"data":[$rows]}"""
    }

    private class Site(
        val division: String = "BRISBANE CITY",
        val numbers: String? = null,
        val divRates: String? = null,
        val stateRates: String? = null,
    ) : SafetyHttp {
        val asked = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            asked += url
            val reply = when {
                "QPS_Divisions_RO" in url -> if (division.isEmpty()) """{"features":[]}""" else """{"features":[{"attributes":{"NAME":"$division"}}]}"""
                "/division/" in url && "/numbers" in url -> numbers
                "/division/" in url && "/rates" in url -> divRates
                "/qld/All/" in url -> stateRates
                else -> null
            } ?: return null
            return SafetyReply(200, reply)
        }
    }

    private fun req(lat: Double, lng: Double) = SafetyRequest(LatLng(lat, lng), SafetyWindow(LocalDate.of(2026, 12, 15)))

    @Test fun `sums newest twelve months for division, derives residents and caches state and division replies`() = runBlocking {
        val site = Site("BRISBANE CITY", numbersJson(), divRatesJson(), stateRatesJson())
        val src = QueenslandPoliceSource(SafetyFetcher(site))
        val d = src.load(req(-27.4705, 153.0260)) as AreaData
        assertEquals("Brisbane City", d.areaName)
        assertEquals("police division", SafetyPageModels.levelNounOf(d.levelLabel!!))
        assertEquals(AreaUnit.PRECINCT, d.unit)
        assertEquals("Dec 2025 to Nov 2026", d.period)
        assertEquals("the Queensland rate", d.referenceName)
        assertTrue(d.generalTheft && d.compare)
        assertEquals(50_000, d.residents)
        assertEquals(12 * (1 + 0 + 100 + 20), d.counts[SafetyCategory.VIOLENCE])
        assertEquals(12 * 10, d.counts[SafetyCategory.ROBBERY])
        assertEquals(12 * 30, d.counts[SafetyCategory.VEHICLE])
        assertEquals(12 * 400, d.counts[SafetyCategory.THEFT_PERSON])
        assertEquals(12 * 25, d.counts[SafetyCategory.WEAPONS])
        assertEquals(12 * (0.05 + 0.10 + 80.0 + 20.0) / 100.0, d.referencePer1000[SafetyCategory.VIOLENCE]!!, 1e-9)
        assertEquals(12 * 4.0 / 100.0, d.referencePer1000[SafetyCategory.ROBBERY]!!, 1e-9)
        assertEquals(12 * 15.0 / 100.0, d.referencePer1000[SafetyCategory.WEAPONS]!!, 1e-9)
        assertTrue(site.asked.any { "/division/BRISBANE%20CITY/" in it })

        // Second lookup in same division reuses cached division and statewide stats.
        assertNotNull(src.load(req(-27.4710, 153.0270)))
        assertEquals(1, site.asked.count { "/qld/All/" in it })
        assertEquals(1, site.asked.count { "/division/" in it && "/numbers" in it })
    }

    @Test fun `outside divisions, short series and failures return null cleanly`() = runBlocking {
        val outside = Site(division = "")
        assertTrue(runCatching { QueenslandPoliceSource(SafetyFetcher(outside)).load(req(-29.052, 152.02)) }.exceptionOrNull() is OutsideCoverage)
        assertEquals(1, outside.asked.size)

        val short = Site("BRISBANE CITY", numbersJson(months = 6), divRatesJson(months = 6), stateRatesJson(months = 6))
        assertNull(QueenslandPoliceSource(SafetyFetcher(short)).load(req(-27.4705, 153.0260)))

        val broken = Site("BRISBANE CITY", "not json", divRatesJson(), stateRatesJson())
        assertNull(QueenslandPoliceSource(SafetyFetcher(broken)).load(req(-27.4705, 153.0260)))
    }

    @Test fun `a point in no division does not hold back the source`() = runBlocking {
        val site = Site("BRISBANE CITY", numbersJson(), divRatesJson(), stateRatesJson())
        var inside = false
        val http = SafetyHttp { url, headers, body ->
            if ("QPS_Divisions_RO" in url && !inside) SafetyReply(200, """{"features":[]}""") else site.get(url, headers, body)
        }
        val repo = SafetyRepository(mapOf("au-qld-qps" to QueenslandPoliceSource(SafetyFetcher(http))), today = { LocalDate.of(2026, 12, 15) })
        assertNull(repo.layerData(-29.06, 152.01, -29.04, 152.03))
        repo.assess(LatLng(-29.052, 152.02))
        inside = true
        assertNotNull(repo.layerData(-27.48, 153.02, -27.46, 153.04))
    }

    @Test fun `queensland cities route to au-qld while nsw border towns stay on nsw`() {
        assertEquals("au-qld", SafetyProfiles.at(LatLng(-27.4705, 153.0260))?.id)
        assertEquals("au-qld", SafetyProfiles.at(LatLng(-28.0023, 153.4295))?.id)
        assertEquals("au-qld", SafetyProfiles.at(LatLng(-16.9186, 145.7781))?.id)
        assertEquals("au-qld", SafetyProfiles.at(LatLng(-19.2590, 146.8169))?.id)
        assertEquals("au-qld", SafetyProfiles.at(LatLng(-28.55, 150.31))?.id)
        assertEquals("nsw", SafetyProfiles.at(LatLng(-28.18, 153.54))?.id)
        assertEquals("nsw", SafetyProfiles.at(LatLng(-28.64, 153.61))?.id)
    }
}
