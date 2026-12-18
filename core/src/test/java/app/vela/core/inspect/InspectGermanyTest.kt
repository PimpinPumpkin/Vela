package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Germany, official publications under section 40 (1a) LFGB (sp-foodeurope-1202): the Bavarian state office's list of 2026-12-02 and the Pankow district
 * office's list of 2026-07-27, bundled. The places are premises on those lists, written the way the map writes a German address.
 */
class InspectGermanyTest {
    private val def = InspectionEuropeLists.all.first { it.id == "de-lfgb40" }
    private fun source(day: String = "2026-12-02") = OrdersListSource(def, today = { LocalDate.parse(day) })
    private val src = source()
    private fun ask(name: String, addr: String?) = runBlocking { src.lookup(name, addr, 49.45, 11.08) }

    @Test fun listedPremisesGetTheirPublication() {
        val cases = listOf(
            "Luna Asia Imbiss" to "Pfannenschmiedsgasse 8, 90402 N\u00fcrnberg, Germany",
            "Istanbul Restaurant" to "K\u00f6nigstra\u00dfe 60, 90402 N\u00fcrnberg, Germany",
            "Restaurant Da Cosimo" to "Babenh\u00e4user Str. 70, 63762 Gro\u00dfostheim, Germany",
            "Restaurant Poseidon" to "Hindenburgring 82, 86899 Landsberg am Lech, Germany",
            "Kaiserburg" to "Obere Kr\u00e4mersgasse 20, 90403 N\u00fcrnberg, Germany",
            "Cito Restaurant" to "Lichtentaler Straße 31, 76530 Baden-Baden, Germany",
            "Houdini" to "Lychener Stra\u00dfe 35, 10437 Berlin, Germany",
        )
        for ((n, a) in cases) {
            val r = ask(n, a)
            assertNotNull("no row for $n", r)
            assertEquals("PENALTY", r!!.kind)
            assertNull(r.status)
            assertTrue(r.headline, r.headline.startsWith("Published under section 40 LFGB on 2026-"))
            assertFalse(r.headline.any { it > '\u00ff' })
        }
    }

    @Test fun anotherBusinessOrAnotherAddressGetsNothing() {
        // the same building, another business; the same name at another number and in another city
        assertNull(ask("Caf\u00e9 Central", "Pfannenschmiedsgasse 8, 90402 N\u00fcrnberg, Germany"))
        assertNull(ask("Istanbul Restaurant", "K\u00f6nigstra\u00dfe 62, 90402 N\u00fcrnberg, Germany"))
        assertNull(ask("Istanbul Restaurant", "Hauptstra\u00dfe 5, 80331 M\u00fcnchen, Germany"))
        assertNull(ask("Luna Asia Imbiss", "Pfannenschmiedsgasse, 90402 N\u00fcrnberg, Germany"))
        assertNull(ask("Luna Asia Imbiss", null))
    }

    @Test fun aPublicationExpiresAfterSixMonths() {
        assertNotNull(runBlocking { source("2027-03-01").lookup("Luna Asia Imbiss", "Pfannenschmiedsgasse 8, 90402 N\u00fcrnberg, Germany", 49.45, 11.08) })
        assertNull(runBlocking { source("2027-07-01").lookup("Luna Asia Imbiss", "Pfannenschmiedsgasse 8, 90402 N\u00fcrnberg, Germany", 49.45, 11.08) })
    }

    @Test fun theListIsBundledAndCoversGermany() {
        assertTrue(src.size() > 200)
        assertTrue(src.covers(48.14, 11.58, null))
        assertFalse(src.covers(53.35, -6.26, null))
    }
}
