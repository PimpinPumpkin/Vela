package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * South Carolina food grades (us-sc-foodgrades, a premises layer joined to the inspections table) and East Baton Rouge Parish retail food inspections
 * (us-la-ebr, one row per violation). Fixtures are trimmed to the shape of the live replies (2026-12-03) with invented business names and real
 * street names of Columbia, Charleston and Baton Rouge. No network.
 */
class InspectScEbrTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private fun src(id: String, http: InspectionHttp) = GenericInspectionSource(InspectionAuthorities.all.first { it.id == id }, http) { "2026-12-03" }
    private fun twoStep(premises: String, inspections: String, log: MutableList<String>) = InspectionHttp { url -> log.add(url); if (log.size == 1) premises else inspections }
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")

    // ---- South Carolina

    @Test fun scEntryReadsTheGradeTableByPermit() {
        val a = InspectionAuthorities.all.first { it.id == "us-sc-foodgrades" }
        assertEquals("PERMIT_ID", a.join!!.on)
        assertEquals("INSP_DATE", a.join!!.date)
        assertEquals("POSTED_GRADE", a.join!!.scale.field)
        assertTrue(a.join!!.endpoint.endsWith("/FeatureServer/4"))
        assertTrue(a.endpoint.endsWith("/FeatureServer/0"))
        assertEquals("https://dataviz.dph.sc.gov/foodgrades/", a.url)
    }

    @Test fun scMatchesByNamePlusPositionAndReadsTheGradeHistory() = runBlocking {
        val log = ArrayList<String>()
        val s = src("us-sc-foodgrades", twoStep(text("usau_sc_premises.json"), text("usau_sc_inspections.json"), log))
        val r = s.lookup("Saltmarsh Oyster Bar", "1224 Gervais St, Columbia, SC 29201", 34.0010, -81.0350)!!
        assertEquals(2, log.size)
        // the premises request: a point query within 80 m; the layer's own stale INSP_DATE is never asked for
        assertTrue(dec(log[0]), "geometry=-81.035000,34.001000" in dec(log[0]) && "distance=80" in dec(log[0]))
        assertFalse(dec(log[0]), "INSP_DATE" in dec(log[0]))
        assertTrue(dec(log[1]), "PERMIT_ID='40-206-00101'" in dec(log[1]) && "orderByFields=INSP_DATE DESC" in dec(log[1]))
        assertEquals("Grade A", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("2026-11-18", r.lastDate)
        assertEquals("RESULT", r.kind)
        assertEquals("South Carolina Department of Public Health", r.authority)
        assertEquals("https://dataviz.dph.sc.gov/foodgrades/", r.sourceUrl)
        // the padded grades ("A  ") are trimmed; two rows of one day are one visit; blank grades are no visit
        assertEquals(
            listOf(
                InspectionEntry("2026-11-18", "Grade A", InspectionStatus.PASS, null),
                InspectionEntry("2026-06-02", "Grade B", InspectionStatus.CONDITIONAL, null),
                InspectionEntry("2025-12-10", "Grade C", InspectionStatus.FAIL, null),
            ),
            r.history,
        )
    }

    @Test fun scLevelsAreAPassBConditionalCFail() = runBlocking {
        suspend fun ask(grade: String): InspectionRecord {
            val inspections = """{"features":[{"attributes":{"PERMIT_ID":"10-206-00455","POSTED_GRADE":"$grade","INSP_DATE":1792454400000}}]}"""
            val s = src("us-sc-foodgrades", twoStep(text("usau_sc_premises.json"), inspections, ArrayList()))
            return s.lookup("King Street Biscuit Co", "412 King St, Charleston, SC 29403", 32.7850, -79.9400)!!
        }
        assertEquals(InspectionStatus.PASS, ask("A  ").status)
        assertEquals(InspectionStatus.CONDITIONAL, ask("B  ").status)
        assertEquals("Grade C", ask("C  ").headline)
        assertEquals(InspectionStatus.FAIL, ask("C").status)
        assertEquals("2026-10-20", ask("B ").lastDate)
    }

    @Test fun scNeverMatchesOnAnythingWeaker() = runBlocking {
        fun fresh(log: MutableList<String>, inspections: String = text("usau_sc_inspections.json")) = src("us-sc-foodgrades", twoStep(text("usau_sc_premises.json"), inspections, log))
        // the same street and number, another business: one request, no row
        val l1 = ArrayList<String>()
        assertNull(fresh(l1).lookup("Blue Anchor Pizzeria", "1224 Gervais St, Columbia, SC 29201", 34.0010, -81.0350))
        assertEquals(1, l1.size)
        // the name alone at a position 500 m away, with another street address
        val l2 = ArrayList<String>()
        assertNull(fresh(l2).lookup("Saltmarsh Oyster Bar", "900 Assembly St, Columbia, SC 29201", 34.0055, -81.0350))
        assertEquals(1, l2.size)
        // the right name at another house number of the same street
        assertNull(fresh(ArrayList()).lookup("Saltmarsh Oyster Bar", "1500 Gervais St, Columbia, SC 29201", 34.0100, -81.0350))
        // a premises that has no grade rows in the table: no row
        assertNull(fresh(ArrayList(), """{"features":[]}""").lookup("Cedar Hollow Smokehouse", "2001 Devine St, Columbia, SC 29205", 33.9930, -81.0150))
    }

    @Test fun scCoverage() {
        val s = src("us-sc-foodgrades", InspectionHttp { null })
        val inside = mapOf("Columbia" to (34.0007 to -81.0348), "Charleston" to (32.7765 to -79.9311), "Myrtle Beach" to (33.6891 to -78.8867), "Greenville" to (34.8526 to -82.3940))
        for ((n, p) in inside) assertTrue(n, s.covers(p.first, p.second, null))
        val outside = mapOf("Atlanta" to (33.7490 to -84.3880), "Raleigh" to (35.7796 to -78.6382), "Nashville" to (36.1627 to -86.7816), "Miami" to (25.7617 to -80.1918))
        for ((n, p) in outside) assertFalse(n, s.covers(p.first, p.second, null))
    }

    // ---- East Baton Rouge Parish

    @Test fun ebrParsesViolationRowsIntoOneRecordPerPermit() {
        val s = src("us-la-ebr", InspectionHttp { null })
        val list = s.parse(Json.parseToJsonElement(text("usau_ebr.json")))
        assertEquals(4, list.map { it.first.key }.toSet().size)
        val (p, r) = list.first { it.first.name == "MAGNOLIA BAYOU GRILL" }
        assertEquals("70001", p.key)
        assertEquals(30.4000, p.lat, 1e-9)
        assertEquals(-91.1100, p.lng, 1e-9)
        assertTrue(p.address!!, "7777 PERKINS RD" in p.address!! && "BATON ROUGE, LA 70808" in p.address!!)
        // three violations on the newest visit, one on the visit before; a count, never a grade
        assertEquals("3 violations", r.headline)
        assertNull(r.status)
        assertEquals("2025-09-30", r.lastDate)
        assertEquals("COUNT", r.kind)
        assertEquals(listOf("2025-09-30" to 3, "2025-03-12" to 1), r.history.map { it.date to it.violations })
        assertEquals("1 violation", r.history[1].result)
        assertEquals("Louisiana Department of Health, Office of Public Health", r.authority)
        assertEquals("https://data.brla.gov/d/ux2t-b9wr", r.sourceUrl)
    }

    @Test fun ebrAsksWithinEightyMetersNewestFirst() = runBlocking {
        val log = ArrayList<String>()
        val s = src("us-la-ebr", InspectionHttp { url -> log.add(url); text("usau_ebr.json") })
        val r = s.lookup("Magnolia Bayou Grill", "7777 Perkins Rd, Baton Rouge, LA 70808", 30.4000, -91.1100)!!
        assertEquals(1, log.size)
        val u = dec(log[0])
        assertTrue(u, u.startsWith("https://data.brla.gov/resource/ux2t-b9wr.json?"))
        assertTrue(u, "within_circle(geocoded_column,30.400000,-91.110000,80)" in u)
        assertTrue(u, "\$order=inspectiondate DESC" in u)
        assertEquals("3 violations", r.headline)
        // the two-line address of the feed ("street \n city, state zip") still keys on the house number and street
        val l = s.lookup("Lantern Field Cafe", "2200 Nicholson Dr, Baton Rouge, LA 70802", 30.4380, -91.1890)!!
        assertEquals("1 violation", l.headline)
        assertEquals("2025-08-14", l.lastDate)
    }

    @Test fun ebrNeverMatchesOnAnythingWeaker() = runBlocking {
        val s = src("us-la-ebr", InspectionHttp { text("usau_ebr.json") })
        // same street and number, another business
        assertNull(s.lookup("Blue Anchor Pizzeria", "7777 Perkins Rd, Baton Rouge, LA 70808", 30.4000, -91.1100))
        // the name alone 500 m away with another address
        assertNull(s.lookup("Magnolia Bayou Grill", "7000 Bluebonnet Blvd, Baton Rouge, LA 70809", 30.4045, -91.1100))
        // a listed premises asked at another house number on its street
        assertNull(s.lookup("Cypress Corner Deli", "2300 Government St, Baton Rouge, LA 70806", 30.4460, -91.1700))
        assertNotNull(s.lookup("Cypress Corner Deli", "1111 Government St, Baton Rouge, LA 70802", 30.4400, -91.1700))
    }

    @Test fun ebrCoverage() {
        val s = src("us-la-ebr", InspectionHttp { null })
        for ((n, p) in mapOf("Baton Rouge" to (30.4515 to -91.1871), "Zachary" to (30.6485 to -91.1563), "Baker" to (30.5880 to -91.1690))) assertTrue(n, s.covers(p.first, p.second, null))
        for ((n, p) in mapOf("Lafayette" to (30.2241 to -92.0198), "New Orleans" to (29.9511 to -90.0715), "Natchez" to (31.5604 to -91.4032), "Houston" to (29.7604 to -95.3698))) assertFalse(n, s.covers(p.first, p.second, null))
    }
}
