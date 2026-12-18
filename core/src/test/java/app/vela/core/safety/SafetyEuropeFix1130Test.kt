package app.vela.core.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Review fixes for sp-safety-eu-1130 (REVIEW-A1-1 points 3-5). Points 1-2 are profile-box
 * issues in other jobs' domains: point 1 is already fixed and covered by SafetyApacFix1130Test
 * R10, point 2 is a text fix in REPORT.md (not applied, so no test here).
 */
class SafetyEuropeFix1130Test {

    // Point 3: unprojected distance picked Vantaa for eastern Helsinki and vice versa.
    @Test fun `nearest euro scales longitude by cos latitude`() {
        val helsinki = nearestEuro(FinlandSource.CITIES, 60.22, 25.04)
        assertEquals("KU091", helsinki?.code)
        val vantaa = nearestEuro(FinlandSource.CITIES, 60.25, 24.93)
        assertEquals("KU092", vantaa?.code)
    }

    // Point 4: the server-side types filter dropped type-1 violent offences catFor maps to VIOLENCE.
    @Test fun `czechia types filter keeps type 1`() {
        assertTrue(CzechiaSource.TYPES.split(",").contains("1"))
        val url = CzechiaSource(SafetyFetcher(FakeHttp { null }))
            .urlFor("554782", LocalDate.of(2025, 10, 1), LocalDate.of(2025, 10, 31))
        assertTrue(url, url.contains("types=1,"))
        assertEquals(SafetyCategory.VIOLENCE, CzechiaSource(SafetyFetcher(FakeHttp { null })).catFor(listOf(1)))
    }

    private fun zurichRow(year: String, kreis: String, title: String, count: String, pop: String) =
        "$year,261,Zürich,2610,$kreis,311.0,StGB,1,$title,$count,90,10,$pop,10.0"

    // Point 5a: a newer year on a non-Zürich row must not wipe the latest complete Zürich year.
    @Test fun `zurich keeps latest zurich year past newer non-zurich rows`() {
        val body = "Ausgangsjahr,x\n" +
            zurichRow("2025", "Kreis 1", "Total gegen Leib und Leben", "100", "10000") + "\n" +
            "2026,131,Adliswil,,,311.0,StGB,1,Total gegen Leib und Leben,69,67,2,19707,3.5\n"
        val d = ZurichSource(SafetyFetcher(FakeHttp { null })).fromCsv(body) ?: error("expected 2025 data")
        assertEquals("2025", d.period)
        assertEquals(100, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(10000, d.residents)
    }

    // Point 5b: a matching row with blank population must not add its crimes without residents.
    @Test fun `zurich skips matching rows with blank population atomically`() {
        val body = "Ausgangsjahr,x\n" +
            zurichRow("2025", "Kreis 1", "Total gegen Leib und Leben", "100", "10000") + "\n" +
            zurichRow("2025", "Kreis 9", "Total gegen Leib und Leben", "50", "") + "\n"
        val d = ZurichSource(SafetyFetcher(FakeHttp { null })).fromCsv(body) ?: error("expected data")
        assertEquals(100, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(10000, d.residents)
    }
}
