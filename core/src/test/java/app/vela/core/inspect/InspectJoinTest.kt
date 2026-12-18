package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two-step authorities (premises by position, then inspections by key), constant-outcome feeds and the counties added by sp-inspect4. Replies are trimmed real ones (2026-11-30). */
class InspectJoinTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private fun json(name: String) = Json.parseToJsonElement(text(name))
    private fun src(id: String, http: InspectionHttp = InspectionHttp { null }) = GenericInspectionSource(InspectionAuthorities.all.first { it.id == id }, http) { "2026-12-01" }

    /** The premises reply first, then whatever the second URL names. */
    private fun twoStep(premises: String, inspections: String, log: MutableList<String>) = InspectionHttp { url ->
        log.add(url)
        if (log.size == 1) text(premises) else text(inspections)
    }

    @Test fun joinEntriesAreWellFormed() {
        for (a in InspectionAuthorities.all.filter { it.join != null }) {
            assertTrue(a.id, a.join!!.kind in setOf("socrata", "arcgis"))
            assertTrue(a.id, a.cols.key.isNotEmpty())
            assertTrue(a.id, a.cols.date.isEmpty())
        }
    }

    @Test fun santaClaraTwoStepsJoinOnBusinessId() = runBlocking {
        val log = ArrayList<String>()
        val s = src("us-ca-santaclara", twoStep("scc_premises.json", "scc_inspections.json", log))
        val r = s.lookup("Hobee's Restaurant", "261 North 2nd Street", 37.3403895, -121.8928266)!!
        assertEquals(2, log.size)
        assertTrue(log[0], log[0].startsWith("https://data.sccgov.org/resource/vuw7-jmjk.json?\$select=") && "within_circle%28geo_address%2C37.340390%2C-121.892827%2C80%29" in log[0])
        assertEquals("https://data.sccgov.org/resource/2u2d-8jej.json?\$select=business_id%2Cdate%2Cresult&\$where=business_id%3D%27PR0396336%27&\$order=date%20DESC&\$limit=60", log[1])
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Green placard", r.headline)
        assertEquals("2026-08-21", r.lastDate)
        assertEquals(6, r.history.size)
        assertEquals(InspectionStatus.CONDITIONAL, r.history[1].status)
        assertEquals("RESULT", r.kind)
    }

    @Test fun aPremisesThatDoesNotMatchCostsOnlyOneRequest() = runBlocking {
        val log = ArrayList<String>()
        val s = src("us-ca-santaclara", twoStep("scc_premises.json", "scc_inspections.json", log))
        assertNull(s.lookup("Totally Different Diner", "1 Other Street", 37.3403895, -121.8928266))
        assertEquals(1, log.size)
    }

    @Test fun wakeCountyScoreBands() = runBlocking {
        val log = ArrayList<String>()
        val s = src("us-nc-wake", twoStep("wake_premises.json", "wake_inspections.json", log))
        val r = s.lookup("The Big Easy", "222 Fayetteville Street", 35.7775881, -78.6397666)!!
        assertTrue(log[1], "where=HSISID%3D%2704092014711%27" in log[1])
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Score 94", r.headline)
        assertEquals("94", r.grade)
        assertEquals("2026-06-17", r.lastDate)
    }

    @Test fun wakeScoreBelowSeventyFails() {
        val s = src("us-nc-wake")
        val v = verdictOf(Json.parseToJsonElement("""{"SCORE":68.5}""") as kotlinx.serialization.json.JsonObject, s.a.join!!.scale)!!
        assertEquals(InspectionStatus.FAIL, v.status)
        val b = verdictOf(Json.parseToJsonElement("""{"SCORE":84}""") as kotlinx.serialization.json.JsonObject, s.a.join!!.scale)!!
        assertEquals(InspectionStatus.CONDITIONAL, b.status)
    }

    @Test fun fairfaxJoinsOnRecordId() = runBlocking {
        val log = ArrayList<String>()
        val s = src("us-va-fairfax", twoStep("fairfax_premises.json", "fairfax_inspections.json", log))
        val r = s.lookup("The Wine House", "3950 University Drive", 38.8473675, -77.305537)!!
        assertTrue(log[1], "where=RECORDID%3D%27HFOOD-000013474%27" in log[1])
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Passed", r.headline)
        assertEquals("2026-07-21", r.lastDate)
        assertEquals(InspectionStatus.CONDITIONAL, r.history[1].status)
        assertEquals("Partial pass", r.history[1].result)
    }

    @Test fun fairfaxSelfClosedIsClosed() {
        val s = src("us-va-fairfax")
        val v = verdictOf(Json.parseToJsonElement("""{"INSPECTIONRESULT":"Failed - Self Closed"}""") as kotlinx.serialization.json.JsonObject, s.a.join!!.scale)!!
        assertEquals(InspectionStatus.CLOSED, v.status)
    }

    @Test fun sacramentoReadsTheLayerInOneStep() = runBlocking {
        val s = src("us-ca-sacramento", InspectionHttp { text("sac.json") })
        val r = s.lookup("Tandoori Fire", "1009 9th Street", 38.5802853, -121.4948078)!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Passed", r.headline)
        assertEquals("2026-07-06", r.lastDate)
        assertTrue(s.queryUrl("Tandoori Fire", null, 38.58, -121.49)!!.contains("distance=80"))
    }

    @Test fun sacramentoWordsThatAreNotOutcomesAreSkipped() {
        val s = src("us-ca-sacramento")
        fun v(w: String) = verdictOf(Json.parseToJsonElement("""{"Inspection_Result":"$w"}""") as kotlinx.serialization.json.JsonObject, s.a.scale)
        assertNull(v("NOT APPLICABLE"))
        assertNull(v("REINSTATEMENT OF PERMIT FOLLOWING SUSPENSION"))
        assertEquals(InspectionStatus.CLOSED, v("SUSPENSION OF PERMIT TO OPERATE")!!.status)
        assertEquals(InspectionStatus.CONDITIONAL, v("MINOR VIOLATIONS")!!.status)
    }

    @Test fun montrealConvictionsAreAConstantOutcome() {
        val s = src("ca-qc-montreal")
        val list = s.parse(json("mtl_convictions.json"))
        assertEquals(1, list.map { it.first.key }.toSet().size)
        val rec = list.first().second
        assertEquals(InspectionStatus.FAIL, rec.status)
        assertEquals("Convicted of a food hygiene offense", rec.headline)
        assertEquals("2026-11-16", rec.lastDate)
        assertEquals(4, rec.history.size)
        assertNotNull(list.first().first.address)
        val url = s.queryUrl("Boulangerie Malak", null, 45.5, -73.6)!!
        assertEquals("https://donnees.montreal.ca/api/3/action/datastore_search?resource_id=7f939a08-be8a-45e1-b208-d8744dca8fc6&q=boulangerie%20malak&limit=50&sort=date_jugement%20desc", url)
    }
}
