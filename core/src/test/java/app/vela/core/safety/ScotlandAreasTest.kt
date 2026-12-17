package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-crimeroute-1202: Scotland by council area (Police Scotland ward counts summed to the 32 councils, bundled outlines). */
class ScotlandAreasTest {
    private val glasgow = LatLng(55.8642, -4.2518)
    private val edinburgh = LatLng(55.9533, -3.1883)
    private val aberdeen = LatLng(57.1497, -2.0943)
    private val ruralCouncil = LatLng(55.0701, -3.6051) // Dumfries and Galloway, inside the England, Wales and Northern Ireland box

    private class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    private fun answer(p: LatLng): SafetyAssessment =
        runBlocking { SafetyRepository(SafetySources.default(SafetyFetcher(Http())), world = SafetyWorldSource()).assess(p) } ?: error("no answer at $p")

    @Test fun `the table holds the 32 councils with residents, three counts each and outlines`() {
        val t = AreaTables.load(ScotlandAreas.RESOURCE)
        assertEquals(32, t.rows.size)
        assertEquals(32, t.rings.size)
        assertTrue(t.rows.values.all { it.residents > 10_000 && it.violence != null && it.robbery != null && it.vehicle != null })
        assertEquals(t.rows.values.sumOf { it.residents }, t.ref!!.residents)
        assertEquals(t.rows.values.sumOf { it.violence!! }, t.ref!!.violence)
    }

    @Test fun `the first profile of a Scottish place is the council table, ahead of the England and Wales box`() {
        for (p in listOf(glasgow, edinburgh, aberdeen, ruralCouncil)) assertEquals(p.toString(), "scot-council", SafetyProfiles.at(p)?.sourceId)
    }

    @Test fun `glasgow edinburgh aberdeen and a rural council answer at council area level, never the country row`() {
        val names = mapOf(glasgow to "Glasgow City", edinburgh to "City of Edinburgh", aberdeen to "Aberdeen City", ruralCouncil to "Dumfries and Galloway")
        for ((p, name) in names) {
            val a = answer(p)
            assertEquals(p.toString(), "scot-council", a.sourceId)
            assertEquals(name, a.areaName)
            assertEquals("council area level", a.tierLabel)
            assertNotNull(a.classification)
        }
    }

    @Test fun `a point just off the outline reads the nearest council, a far one reads none`() {
        // A 0.02 degree square: 300 m west of its edge reads the area, 900 m does not.
        val ring = doubleArrayOf(55.00, -4.00, 55.00, -3.98, 55.02, -3.98, 55.02, -4.00)
        val t = AreaTable("2025", "the rate", null, emptyMap(), mapOf("S1" to listOf(ring)))
        assertEquals("S1", t.keyAt(55.01, -3.99))
        assertEquals("S1", AreaEdge.keyNear(t, 55.01, -4.0 - 300.0 / (111_320.0 * Math.cos(Math.toRadians(55.01)))))
        assertNull(AreaEdge.keyNear(t, 55.01, -4.0 - 900.0 / (111_320.0 * Math.cos(Math.toRadians(55.01)))))
    }

    @Test fun `a point in England is no data for the Scottish source`() = runBlocking {
        val src = ScotlandAreas.source(SafetyFetcher(Http()))
        assertNull(src.load(SafetyRequest(LatLng(53.4808, -2.2426), SafetyWindow(java.time.LocalDate.of(2026, 12, 1)))))
    }
}
