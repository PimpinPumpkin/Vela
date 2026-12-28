package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * What the live check of 2026-12-25 found broken while the tests on saved pages stayed green: each test pins the REQUEST the server accepts now
 * together with the reply it gave to it. A saved reply alone proves nothing: Dallas and Kansas City answered 400 to the app's own question. The replies are the bytes the app received,
 * cut in the middle and never tidied: Hong Kong's page was read in a copy with its line breaks removed, and not as sent.
 */
class LiveFeedFormsTest {
    private val today = LocalDate.of(2026, 12, 25)
    private fun req(lat: Double, lng: Double) = SafetyRequest(LatLng(lat, lng), SafetyWindow(today))
    private fun res(name: String) = (javaClass.getResourceAsStream("/safety/$name") ?: error("missing $name")).readBytes().decodeToString()
    private fun counts(d: PointData) = d.records.groupingBy { it.category }.eachCount()

    @Test fun `dallas and kansas city ask for the point column, never for a latitude`() = runBlocking {
        val http = FakeHttp { ok("[]") }
        val sources = SafetySources.default(SafetyFetcher(http))
        sources.getValue("dallas").load(req(32.7807, -96.7970))
        sources.getValue("kcmo").load(req(39.0997, -94.5786))
        assertEquals(3, http.urls.size)
        val (dallas, before, now) = http.urls.map { decoded(it) }
        assertTrue(dallas, "\$select=date1,geocoded_column,offincident,signal,nibrs_crime,time1&" in dallas)
        assertTrue(before, "dmnp-9ajg.json?\$select=from_date,location,offense,description,from_time,report&" in before)
        assertTrue(now, "f7wj-ckmw.json?\$select=from_date,location,offense,description,from_time,report&" in now)
    }

    @Test fun `kansas city counts a case once, not every person in it, over both years`() = runBlocking {
        val http = FakeHttp { url -> ok(res(if ("dmnp-9ajg" in url) "live_kcmo_2025.json" else "live_kcmo_2026.json")) }
        val d = SafetySources.default(SafetyFetcher(http)).getValue("kcmo").load(req(39.0997, -94.5786)) as PointData
        // 60 rows of the kinds the app reads are 33 cases.
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 17, SafetyCategory.VEHICLE to 14, SafetyCategory.ROBBERY to 1, SafetyCategory.WEAPONS to 1), counts(d))
        assertTrue(d.records.all { it.lat in 39.0..39.2 && it.lng in -94.7..-94.5 })
        assertTrue(d.records.any { it.epochDay < LocalDate.of(2026, 1, 1).toEpochDay() } && d.records.any { it.epochDay > LocalDate.of(2026, 1, 1).toEpochDay() })
    }

    @Test fun `dallas and boston read the replies as sent`() = runBlocking {
        val dallas = SafetySources.default(SafetyFetcher(FakeHttp { ok(res("live_dallas.json")) })).getValue("dallas").load(req(32.7807, -96.7970)) as PointData
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 13, SafetyCategory.VEHICLE to 6), counts(dallas))
        assertEquals(LocalDate.of(2026, 12, 23).toEpochDay(), dallas.records.maxOf { it.epochDay })
        val boston = BostonSource(SafetyFetcher(FakeHttp { ok(res("live_boston.json")) })).load(req(42.3554, -71.0605)) as PointData
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 7, SafetyCategory.ROBBERY to 2, SafetyCategory.WEAPONS to 2), counts(boston))
    }

    @Test fun `boston compares its text coordinates as text`() {
        val sql = BostonSource(SafetyFetcher(FakeHttp { null })).sql(req(42.3554, -71.0605))
        assertFalse(sql, "NULLIF" in sql || "CAST" in sql)
        assertTrue(sql, "\"Lat\" >= '42.352687' AND \"Lat\" <= '42.358113' AND \"Long\" >= '-71.056853' AND \"Long\" <= '-71.064147'" in sql)
    }

    @Test fun `south africa reads the newest year on the outlines that fit its stations`() = runBlocking {
        val http = FakeHttp { url -> if ("stats_202526" in decoded(url)) ok(res("live_za_capetown.json")) else null }
        val d = SouthAfricaSource(SafetyFetcher(http)).load(req(-33.9249, 18.4241)) as AreaData
        assertEquals(1, http.urls.size)
        assertTrue("from stats_202526 n join stats_202425 g on n.station=g.station where ST_Intersects(g.the_geom," in decoded(http.urls[0]))
        assertEquals("Cape Town Central", d.areaName)
        assertEquals("2025/26", d.period)
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 874, SafetyCategory.ROBBERY to 1944, SafetyCategory.VEHICLE to 2024), d.counts)
        assertEquals(436_967 * 1000 / 63_019_998.6975646, d.referencePer1000.getValue(SafetyCategory.VIOLENCE), 1e-9)
        // Before the new year is out the table does not exist: the year before answers.
        val old = FakeHttp { url -> if ("from stats_202526" in decoded(url)) null else ok(res("live_za_capetown.json")) }
        assertEquals("2024/25", (SouthAfricaSource(SafetyFetcher(old)).load(req(-33.9249, 18.4241)) as AreaData).period)
    }

    @Test fun `melbourne and adelaide answer while the statistics bureau's map server is closed`() = runBlocking {
        val http = FakeHttp { url ->
            when {
                "geo.abs.gov.au" in url -> null
                "G01_LGA" in url -> ok(res("live_abs_twin_lga_melbourne.json"))
                "SEIFA_by_2021_SAL" in url -> ok(res("live_abs_twin_sal_adelaide.json"))
                else -> null
            }
        }
        val sources = SafetySources.default(SafetyFetcher(http))
        val m = sources.getValue("au-vic-csa").load(req(-37.8136, 144.9631)) as AreaData
        assertEquals("Melbourne", m.areaName)
        assertEquals(5477, m.counts[SafetyCategory.VIOLENCE])
        val a = sources.getValue("au-sa-police").load(req(-34.9285, 138.6007)) as AreaData
        assertEquals("Adelaide", a.areaName)
        assertEquals(18_202, a.residents)
    }

    @Test fun `hong kong reads the police's year page when the data file is a year behind`() = runBlocking {
        val place = """{"address":{"city":"Hong Kong","ISO3166-2-lvl3":"CN-HK","country_code":"cn"}}"""
        val http = FakeHttp { url ->
            when {
                "nominatim" in url -> ok(place)
                "police_in_figure/2025/2025_en.html" in url -> ok(res("hk_police_in_figures_2025.html"))
                url.endsWith("police-in-figures-crimes.json") -> ok(res("hk_pif_2024.json"))
                else -> null
            }
        }
        val src = HkPifSource(SafetyFetcher(http))
        val d = src.load(req(22.3193, 114.1694)) as AreaData
        assertEquals("2025", d.period)
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 8823, SafetyCategory.ROBBERY to 66, SafetyCategory.THEFT_PERSON to 257, SafetyCategory.VEHICLE to 440), d.counts)
        assertTrue("${d.residents}", d.residents!! in 7_490_000..7_500_000)
        assertNull("a page of another year is not this year's", src.parsePage(res("hk_police_in_figures_2025.html"), 2026))
    }
}
