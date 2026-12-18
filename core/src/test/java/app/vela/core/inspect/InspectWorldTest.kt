package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-foodworld-1201: the state and county feeds added to the table. Replies are trimmed real ones (checked live 2026-12-01). */
class InspectWorldTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private fun src(id: String, http: InspectionHttp = InspectionHttp { null }) = GenericInspectionSource(InspectionAuthorities.all.first { it.id == id }, http) { "2026-12-01" }
    private fun fake(body: String, log: MutableList<String>? = null) = InspectionHttp { url -> log?.add(url); body }

    @Test fun newYorkStateReadsCriticalViolationCounts() = runBlocking {
        val log = ArrayList<String>()
        val s = src("us-ny-doh", fake(text("ny_state.json"), log))
        assertTrue(s.covers(42.7203, -73.7886, null))
        assertFalse(s.covers(51.5, -0.12, null))
        val r = s.lookup("The Crossings of Colonie", "580 Albany Shaker Rd, Albany, NY 12211", 42.720294, -73.788579)!!
        assertEquals(1, log.size)
        assertTrue(log[0], log[0].startsWith("https://health.data.ny.gov/resource/cnih-y5dw.json?\$select=") && "within_circle%28location1%2C42.720294%2C-73.788579%2C80%29" in log[0])
        assertNull(r.status)
        assertEquals("COUNT", r.kind)
        assertEquals("No critical violations", r.headline)
        assertEquals("2025-05-08", r.lastDate)
        assertEquals("New York State Department of Health (outside New York City)", r.authority)
        assertNull(s.lookup("Totally Different Diner", "1 Other Street", 42.720294, -73.788579))
    }

    @Test fun newYorkStateCountsStayNeutral() {
        val a = src("us-ny-doh").a.scale
        fun v(n: Int) = verdictOf(Json.parseToJsonElement("""{"total_critical_violations":"$n"}""") as kotlinx.serialization.json.JsonObject, a)!!
        assertNull(v(0).status)
        assertNull(v(5).status)
        assertEquals("1 critical violation", v(1).text)
        assertEquals("5 critical violations", v(5).text)
    }

    @Test fun boulderCountyUsesTheResultWord() = runBlocking {
        val s = src("us-co-boulder", fake(text("boulder.json")))
        val r = s.lookup("A Cup of Peace", "3216 Arapahoe Ave, Boulder, CO 80303", 40.01416, -105.25015)!!
        assertEquals(InspectionStatus.CONDITIONAL, r.status)
        assertEquals("Reinspection required", r.headline)
        assertEquals("2026-08-27", r.lastDate)
    }

    @Test fun princeGeorgesCountyIsFoundByNameAndHouseNumber() = runBlocking {
        val log = ArrayList<String>()
        val s = src("us-md-pgcounty", fake(text("pg_county.json"), log))
        val r = s.lookup("Wingstop", "14623 Baltimore Ave, Laurel, MD 20707", 39.0996, -76.8531)!!
        assertTrue(log[0], "%27%25WINGSTOP%25%27" in log[0] && "%2714623%25%27".let { "14623" in log[0] })
        assertEquals(InspectionStatus.FAIL, r.status)
        assertEquals("Critical Violations observed", r.headline)
        assertEquals("2026-05-17", r.lastDate)
        // a "Compliance Schedule" row is a follow-up task, not a visit result: it is not in the history
        assertFalse(r.history.any { it.result.startsWith("Compliance Schedule") })
        assertNull(s.lookup("Wingstop", "1 Other Street, Laurel, MD", 39.0996, -76.8531))
    }

    @Test fun cincinnatiReadsTheLatestVisitOutcome() = runBlocking {
        val s = src("us-oh-cincinnati", fake(text("cincinnati.json")))
        val r = s.lookup("White Castle", "7400 Vine St, Cincinnati, OH 45216", 39.19718, -84.47677)!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Approved - Violations Abated", r.headline)
        assertEquals("2026-10-06", r.lastDate)
        assertEquals(InspectionStatus.FAIL, r.history.first { it.date == "2026-09-18" }.status)
    }

    @Test fun detroitJoinsInspectionsByEstablishmentId() = runBlocking {
        val log = ArrayList<String>()
        val http = InspectionHttp { url -> log.add(url); if (log.size == 1) text("detroit_premises.json") else text("detroit_inspections.json") }
        val s = src("us-mi-detroit", http)
        val r = s.lookup("Music Hall Center", "350 Madison St, Detroit, MI 48226", 42.337026, -83.045767)!!
        assertEquals(2, log.size)
        assertTrue(log[1], "establishment_id%3D%271106%27" in log[1])
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("In compliance", r.headline)
        assertEquals("2026-09-27", r.lastDate)
        assertEquals(InspectionStatus.FAIL, r.history[1].status)
        assertNotNull(r.sourceUrl)
    }

    @Test fun alleghenyCountyReadsThePlacardWord() = runBlocking {
        val log = ArrayList<String>()
        val s = src("us-pa-allegheny", fake(text("allegheny.json"), log))
        val r = s.lookup("Primanti Brothers", "1832 Carson St, Pittsburgh, PA 15203", 40.4285, -79.9783)
        assertNotNull(r)
        assertTrue(log[0], "datastore_search_sql" in log[0] && "PRIMANTI" in log[0])
        assertEquals(InspectionStatus.PASS, r!!.status)
        assertEquals("Inspected & Permitted", r.headline)
        assertEquals("2026-05-06", r.lastDate)
    }
}
