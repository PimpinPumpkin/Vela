package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** South Australia by suburb (bundled SA Police table, ABS suburb point lookup). */
class AustraliaSaTest {
    private val adelaide = LatLng(-34.9285, 138.6007)
    private val melbourne = LatLng(-37.8, 145.0)

    private fun res(name: String): String =
        (javaClass.getResourceAsStream("/safety/$name") ?: error("missing fixture $name")).readBytes().decodeToString()

    private class Http(val text: (String) -> String?) : SafetyHttp {
        val urls = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            urls += url
            return text(url)?.let { SafetyReply(200, it) }
        }
    }

    private fun req(p: LatLng) = SafetyRequest(p, SafetyWindow(LocalDate.of(2026, 12, 1)))

    @Test fun `the bundled table holds over a thousand suburbs with residents`() {
        val t = SaSuburbData.table
        assertEquals("2025-26", t.period)
        assertTrue(t.suburbs.size > 1000)
        assertTrue(t.state.residents in 1_500_000..2_000_000)
        assertTrue(t.suburbs.values.all { it.residents > 0 })
        assertTrue(t.suburbs.containsKey("40002"))
    }

    @Test fun `a point in adelaide answers suburb counts against the state rate`() = runBlocking {
        val http = Http { res("abs_sal_adelaide.json") }
        val d = AustraliaSaSource(SafetyFetcher(http)).load(req(adelaide)) as AreaData
        assertEquals("Adelaide", d.areaName)
        assertEquals("2025-26", d.period)
        assertEquals("the South Australian rate", d.referenceName)
        assertEquals(
            setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE, SafetyCategory.THEFT_PERSON), d.tracked,
        )
        val row = SaSuburbData.table.suburbs.getValue("40002")
        assertEquals(row.violence, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(row.residents, d.residents)
        assertTrue(http.urls.single().contains("geometry=138.60070,-34.92850"))
        // The city center has few residents and many visitors: its theft from persons is far above the state rate.
        val a = SafetyScorer.scoreArea(d, adelaide, "x", 0L)
        assertTrue(a.notices.any { it.category == SafetyCategory.THEFT_PERSON })
    }

    @Test fun `another state or a failed lookup is no data and a second ask is cached`() = runBlocking {
        assertNull(AustraliaSaSource(SafetyFetcher(Http { res("abs_sal_melbourne.json") })).load(req(melbourne)))
        assertNull(AustraliaSaSource(SafetyFetcher(Http { null })).load(req(adelaide)))
        val http = Http { res("abs_sal_adelaide.json") }
        val src = AustraliaSaSource(SafetyFetcher(http))
        src.load(req(adelaide))
        src.load(req(adelaide))
        assertEquals(2, http.urls.size) // one lookup per ask (the suburb is only known after it), the answer itself is built once
    }

    @Test fun `south australia and queensland each have their own profile`() {
        assertEquals("au-sa", SafetyProfiles.at(adelaide)?.id)
        assertEquals("au-qld", SafetyProfiles.at(LatLng(-27.47, 153.03))?.id)
        assertTrue(SafetySources.default(SafetyFetcher(Http { null })).containsKey("au-sa-police"))
        assertTrue(SafetySources.default(SafetyFetcher(Http { null })).containsKey("au-qld-qps"))
    }

    @Test fun `the mapper reads the SA police labels as the table builder did`() {
        fun cat(t: String) = OffenceMapper.map(t)?.category
        assertEquals(SafetyCategory.THEFT_PERSON, cat("THEFT Theft from a person"))
        assertEquals(SafetyCategory.VEHICLE, cat("THEFT Motor vehicle theft and related offences"))
        assertEquals(SafetyCategory.ROBBERY, cat("ROBBERY, BLACKMAIL, AND EXTORTION Robbery"))
        assertEquals(SafetyCategory.VIOLENCE, cat("ASSAULT Serious Assault"))
        assertEquals(SafetyCategory.VIOLENCE, cat("SEXUAL OFFENCES Non-aggravated sexual assault"))
        assertNull(cat("THEFT Theft from retail premises"))
        assertNull(cat("THEFT Receive or handle proceeds of crime"))
    }
}
