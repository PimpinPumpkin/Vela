package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.GZIPOutputStream

/**
 * Germany, section 40 (1a) LFGB, Hesse, North Rhine-Westphalia and Saxony (sp-defood-1203). The fixture rows are what tools/inspect/build_de_lfgb40_states.py
 * makes of one trimmed saved page per state (invented businesses at real streets in Frankfurt, Cologne and Dresden); the script's own test pins that, this one
 * pins how the list reads them. The last test reads the bundled asset.
 */
class InspectGermanStatesTest {
    private val def = InspectionEuropeLists.all.first { it.id == "de-lfgb40" }

    private fun gz(text: String): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return bos.toByteArray()
    }

    private val fixture = gz(
        javaClass.getResourceAsStream("/app/vela/core/inspect/de_lfgb40/expected_rows.tsv")!!.use { String(it.readBytes(), Charsets.UTF_8) },
    )
    private fun source(day: String = "2026-12-03") = OrdersListSource(def, open = { ByteArrayInputStream(fixture) }, today = { LocalDate.parse(day) })
    private val src = source()
    private fun ask(name: String, addr: String?, lat: Double = 50.11, lng: Double = 8.68) = runBlocking { src.lookup(name, addr, lat, lng) }

    @Test fun theFixtureRowsOfTheThreeStatesAreRead() {
        val keys = src.listed().map { it.key.substringBeforeLast('-') }.toSet()
        assertEquals(setOf("de-he", "de-nw", "de-sn"), keys)
        assertEquals(6, src.size())
        assertEquals("Berger Straße 100", src.listed().first { it.name.startsWith("Gaststätte") }.street)
    }

    @Test fun listedPremisesOfHesseNrwAndSaxonyGetTheirPublication() {
        val cases = listOf(
            Triple("Gaststätte Zur Alten Mühle", "Berger Straße 100, 60316 Frankfurt am Main, Germany", "2026-11-25"),
            Triple("Imbiss Sonnenschein", "Zeil 20, 60313 Frankfurt am Main, Germany", "2026-11-20"),
            Triple("Pizzeria Fantasia", "Hohe Straße 50, 50667 Köln, Germany", "2026-11-20"),
            Triple("Muster Feinkost GmbH", "Ehrenstraße 20, 50672 Köln, Germany", "2026-11-18"),
            Triple("Cafe Beispiel", "Prager Straße 10, 01069 Dresden, Germany", "2026-11-24"),
            Triple("Imbiss Elbblick", "Königsbrücker Straße 40, 01099 Dresden, Germany", "2026-11-02"),
        )
        for ((n, a, date) in cases) {
            val r = ask(n, a)
            assertNotNull("no row for $n", r)
            assertEquals("PENALTY", r!!.kind)
            assertNull(r.status)
            assertEquals("Published under section 40 LFGB on $date", r.headline)
        }
    }

    @Test fun anotherBusinessInTheSameBuildingOrTheNameAloneGetsNothing() {
        assertNull(ask("Café Central", "Berger Straße 100, 60316 Frankfurt am Main, Germany"))
        assertNull(ask("Bäckerei Beispiel", "Hohe Straße 50, 50667 Köln, Germany"))
        assertNull(ask("Imbiss Elbblick", "Königsbrücker Straße 42, 01099 Dresden, Germany"))
        assertNull(ask("Gaststätte Zur Alten Mühle", null))
        assertNull(ask("Gaststätte Zur Alten Mühle", "Hauptstraße 5, 60311 Frankfurt am Main, Germany"))
        assertNull(ask("Cafe Beispiel", "Prager Straße, 01069 Dresden, Germany"))
    }

    @Test fun aPlaceOutsideAnyListedAddressShowsNothing() {
        assertNull(ask("Restaurant Nirgendwo", "Römerberg 1, 60311 Frankfurt am Main, Germany", 50.11, 8.68))
        assertNull(ask("Restaurant Nirgendwo", "Neumarkt 2, 50667 Köln, Germany", 50.94, 6.95))
        assertNull(ask("Restaurant Nirgendwo", "Altmarkt 3, 01067 Dresden, Germany", 51.05, 13.74))
    }

    @Test fun aPublicationExpiresAfterSixMonths() {
        val a = "Zeil 20, 60313 Frankfurt am Main, Germany"
        assertNotNull(runBlocking { source("2027-05-01").lookup("Imbiss Sonnenschein", a, 50.11, 8.68) })
        assertNull(runBlocking { source("2027-06-01").lookup("Imbiss Sonnenschein", a, 50.11, 8.68) })
    }

    @Test fun theBundledListNowHoldsTheThreeStates() {
        val bundled = OrdersListSource(def)
        val byState = bundled.listed().groupBy { it.key.split('-').take(2).joinToString("-") }
        for (s in listOf("de-by", "de-bw", "de-be", "de-he", "de-nw", "de-sn")) assertTrue("no rows of $s", (byState[s]?.size ?: 0) > 0)
        assertTrue(byState.getValue("de-he").size > 100)
        assertTrue(byState.getValue("de-nw").size > 10)
        assertTrue(byState.getValue("de-sn").size > 10)
        assertTrue(bundled.covers(50.11, 8.68, null) && bundled.covers(50.94, 6.95, null) && bundled.covers(51.05, 13.74, null))
    }
}
