package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Russia's and Kyrgyzstan's bundled regions, and Honduras read from the police form (a made-up reply). */
class RussiaKyrgyzHondurasTest {
    private class Page(val body: String?) : SafetyHttp {
        var posted: String? = null
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            posted = body
            return this.body?.let { SafetyReply(200, it) }
        }
    }

    private val day = LocalDate.of(2026, 12, 26)
    private val request = { lat: Double, lng: Double -> SafetyRequest(LatLng(lat, lng), SafetyWindow(day)) }

    @Test fun `russian and kyrgyz places read their region, with the year`() {
        val sources = SafetySources.default(SafetyFetcher(Page(null)))
        val tula = runBlocking { sources.getValue("ru-region").load(request(54.1961, 37.6182)) } as AreaData
        assertEquals("2022", tula.period)
        assertTrue(tula.dated)
        assertEquals("all crimes together", tula.only)
        assertTrue(tula.counts.getValue(SafetyCategory.ALL_OFFENSES) > 1000)
        val naryn = runBlocking { sources.getValue("kg-region").load(request(41.4287, 75.9911)) } as AreaData
        assertEquals("2025", naryn.period)
        assertTrue("Naryn" in naryn.areaName)
    }

    @Test fun `the honduran form is asked for twelve full months`() {
        assertEquals(LocalDate.of(2025, 12, 1) to LocalDate.of(2026, 11, 30), HondurasPoliceSource.window(day))
        // In the first days of a month the month before is still being entered.
        assertEquals(LocalDate.of(2025, 11, 1) to LocalDate.of(2026, 10, 31), HondurasPoliceSource.window(LocalDate.of(2026, 12, 3)))
    }

    private fun page(rows: Int): String {
        val names = AreaTables.load(HondurasPoliceSource.TABLE).rows.keys.take(rows)
        // The keys are what the parser makes of the page's names, so a row written from a key reads back as that key.
        return "<table>" + names.mapIndexed { i, k -> "<tr>\n<td >${i + 1}</td>\n<td>${k.substringAfter('/')} (${k.substringBefore('/')})</td>\n<td>7</td></tr>" }
            .joinToString("") + "</table>"
    }

    @Test fun `a honduran municipality reads its homicides against the country`() {
        val table = AreaTables.load(HondurasPoliceSource.TABLE)
        assertTrue(table.rows.size > 290)
        val at = LatLng(14.0723, -87.1921) // Tegucigalpa
        val key = table.keyAt(at.lat, at.lng)!!
        val http = Page(page(table.rows.size))
        val source = HondurasPoliceSource("police", SafetyFetcher(http), { day })
        val data = runBlocking { source.load(request(at.lat, at.lng)) } as AreaData
        assertEquals("incact_cod=homicidios&anio=&fch_inicio=01-12-2025&fch_fin=30-11-2026&ejecutar-busqueda=SI", http.posted)
        assertEquals(table.rows.getValue(key).name, data.areaName)
        assertEquals(7, data.counts[SafetyCategory.VIOLENCE])
        assertEquals("the year to November 2026", data.period)
        assertEquals("homicides only", data.only)
        assertEquals(7.0 * table.rows.size * 1000 / table.ref!!.residents, data.referencePer1000.getValue(SafetyCategory.VIOLENCE), 1e-9)
    }

    @Test fun `a short or missing reply gives no figure`() {
        val short = HondurasPoliceSource("police", SafetyFetcher(Page(page(40))), { day })
        assertNull(runBlocking { short.load(request(14.0723, -87.1921)) })
        val down = HondurasPoliceSource("police", SafetyFetcher(Page(null)), { day })
        assertNull(runBlocking { down.load(request(14.0723, -87.1921)) })
    }

    @Test fun `the parser drops the letters the transport cannot read`() {
        val rows = HondurasPoliceSource.parse("<tr><td>1</td><td>DISTRITO CENTRAL (FRANCISCO MORAZ\uFFFDN)</td><td>292</td></tr>")
        assertEquals(mapOf("franciscomorazn/distritocentral" to 292), rows)
    }
}
