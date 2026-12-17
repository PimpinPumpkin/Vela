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
 * Hungary, Nebih's list of violations (sp-foodeurope-1202): the authority's list (portal.nebih.gov.hu/jogsertesek) read on 2026-12-02 and bundled. The places are
 * premises on that list, written the way the map writes a Hungarian address.
 */
class InspectHungaryTest {
    private val def = InspectionEuropeLists.all.first { it.id == "hu-nebih-violations" }
    private fun source(day: String = "2026-12-02") = OrdersListSource(def, today = { LocalDate.parse(day) })
    private val src = source()
    private fun ask(name: String, addr: String?) = runBlocking { src.lookup(name, addr, 47.50, 19.05) }

    @Test fun listedPremisesGetTheirPublication() {
        val cases = listOf(
            "Pause Bar" to "Beregsz\u00e1szi utca 6, Budaörs, 2040 Hungary",
            "Pause Bar" to "Budaörs, Beregsz\u00e1szi u. 6, 2040 Hungary",
            "Sajwan Ji" to "Budapest, Wessel\u00e9nyi u. 54, 1075 Hungary",
            "Hobi Biszt\u00f3 - Gyros & Fast Food" to "1055 Budapest, Szent Istv\u00e1n krt. 3., Hungary",
            "Hobi Biszt\u00f3 - Gyros & Fast Food" to "Budapest, Szent\u00a0Istv\u00e1n krt.\u00a03, 1055 Hungary",
            "Hobi Biszt\u00f3 - Gyros & Fast Food" to "Budapest, Szent Istv\u00e1n krt. 3, 1055 Hungary",
            "Forni di Napoli" to "Budapest, Szent Istv\u00e1n krt. 7-9, 1055 Hungary",
            "Jiangeder" to "K\u0151b\u00e1nyai \u00fat 43/A, Budapest, 1101 Hungary",
            "Win and Win Import Export 2204" to "Ak\u00e1cfa u. 9/b, Budapest, 1072 Hungary",
            "Ropog\u00f3s Bistro" to "R\u00e1kosi \u00fat 9, Budapest, 1161 Hungary",
            "Alis Taverna" to "Kir\u00e1ly u. 21, Budapest, 1075 Hungary",
            "Golden D\u00f6ner" to "Podmaniczky u. 57, Budapest, 1064 Hungary",
            "NAGY SZ\u00c9RAJ" to "Szent Istv\u00e1n k\u00f6r\u00fat 13, Budapest, 1055 Hungary",
            "Gasztvit\u00e1l K\u00f6z\u00e9tkeztet\u00e9si" to "Hung\u00e1ria k\u00f6r\u00fat 30, Budapest, 1087 Hungary",
        )
        for ((n, a) in cases) {
            val r = ask(n, a)
            assertNotNull("no row for $n", r)
            assertEquals("PENALTY", r!!.kind)
            assertNull(r.status)
            assertTrue(r.headline, r.headline.startsWith("Published by the food chain authority on 20"))
            assertFalse(r.headline.any { it > '\u00ff' })
        }
    }

    @Test fun anotherBusinessOrAnotherAddressGetsNothing() {
        // the same building, another business; the same name at another number and in another city
        assertNull(ask("Caf\u00e9 Central", "Kir\u00e1ly u. 21, Budapest, 1075 Hungary"))
        assertNull(ask("Alis Taverna", "Kir\u00e1ly u. 23, Budapest, 1075 Hungary"))
        assertNull(ask("Alis Taverna", "F\u0151 utca 21, Debrecen, 4024 Hungary"))
        assertNull(ask("Pause Bar", "Budaörs, 2040 Hungary"))
        assertNull(ask("Pause Bar", null))
        // the building of the listed Garam Pepe holds another restaurant (as the map lists them)
        assertNotNull(ask("Garam Pepe", "Budapest, H\u0171v\u00f6sv\u00f6lgyi \u00fat 114, 1021 Hungary"))
        assertNull(ask("Don Pepe H\u0171v\u00f6sv\u00f6lgyi", "Budapest, H\u0171v\u00f6sv\u00f6lgyi \u00fat 114, 1021 Hungary"))
        assertNull(ask("Forni di Napoli", "Budapest, Szent Istv\u00e1n krt. 10-12, 1055 Hungary"))
    }

    @Test fun aPublicationExpiresAfterAYear() {
        assertNull(runBlocking { source("2028-01-01").lookup("Pause Bar", "Beregsz\u00e1szi utca 6, Budaörs, 2040 Hungary", 47.46, 18.96) })
        assertTrue(src.size() > 100)
        assertTrue(src.covers(47.50, 19.05, null))
        assertFalse(src.covers(50.08, 14.43, null))
    }
}
