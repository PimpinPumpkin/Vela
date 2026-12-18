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
 * Ireland, Food Safety Authority of Ireland closure and prohibition orders (sp-foodeurope-1202). The bundled list is the authority's own PDF reports read on
 * 2026-12-02; the places are premises on that list, written the way the map writes an Irish address.
 */
class InspectIrelandTest {
    private val def = InspectionEuropeLists.all.first { it.id == "ie-fsai-orders" }
    private fun source(day: String = "2026-12-02") = OrdersListSource(def, today = { LocalDate.parse(day) })
    private val src = source()
    private fun ask(name: String, addr: String?) = runBlocking { src.lookup(name, addr, 53.35, -6.26) }

    @Test fun listedPremisesGetTheirOrder() {
        val cases = listOf(
            "Xinfu" to "10 Dorset St Lower, Dublin 1, Ireland",
            "Pizza Max" to "64 Talbot St, North City, Dublin 1, Ireland",
            "Fragrant River" to "67 N Strand Rd, Dublin 3, Ireland",
            "Emporio" to "42 Prospect Hill, Galway, H91, Ireland",
            "Sushimi" to "62 Mary St, North City, Dublin 1, Ireland",
            "Pizza Petito" to "9 Orwell Rd, Rathgar, Dublin 6, D06 EA07, Ireland",
            "Abbey Slice" to "Main St, Abbeyfeale, Co. Limerick, V94, Ireland",
            "Eskimo Pizza and Indian Curry Restaurant" to "Main St, Ballyheigue, Co. Kerry, V92, Ireland",
        )
        for ((n, a) in cases) {
            val r = ask(n, a)
            assertNotNull("no row for $n", r)
            assertEquals("CLOSED_BY_ORDER", r!!.kind)
            assertTrue(r.headline, r.headline.contains("order served on 20"))
            assertFalse(r.headline.any { it > 'ÿ' })
        }
    }

    @Test fun openClosureIsClosedAndLiftedOneIsNot() {
        assertEquals(InspectionStatus.CLOSED, ask("Xinfu", "10 Dorset St Lower, Dublin 1, Ireland")!!.status)
        val lifted = ask("Fragrant River", "67 N Strand Rd, Dublin 3, Ireland")!!
        assertEquals(InspectionStatus.FAIL, lifted.status)
        assertTrue(lifted.headline.contains("lifted on"))
        // the same open order three months later is a past order, not a closed shop
        val later = source("2027-03-01")
        assertEquals(InspectionStatus.FAIL, runBlocking { later.lookup("Xinfu", "10 Dorset St Lower, Dublin 1, Ireland", 53.35, -6.26) }!!.status)
    }

    @Test fun anotherBusinessOrAnotherAddressGetsNothing() {
        // the same building, another business; the same name on another street; the same number on another street
        assertNull(ask("Cafe Bar Dorset", "10 Dorset St Lower, Dublin 1, Ireland"))
        assertNull(ask("Pizza Max", "5 Grafton St, Dublin 2, Ireland"))
        assertNull(ask("Xinfu", "12 Dorset St Lower, Dublin 1, Ireland"))
        assertNull(ask("Xinfu", "10 Parnell St, Dublin 1, Ireland"))
        // a listed town with another business, and a name with no street address at all
        assertNull(ask("Centra", "Main St, Abbeyfeale, Co. Limerick, V94, Ireland"))
        assertNull(ask("Abbey Slice", "Main St, Newcastle West, Co. Limerick, Ireland"))
        assertNull(ask("Xinfu", null))
    }

    @Test fun anOldOrderIsNotShown() {
        // an order served more than a year before the day asked
        assertNull(runBlocking { source("2027-12-01").lookup("Pizza Max", "64 Talbot St, North City, Dublin 1, Ireland", 53.35, -6.26) })
    }

    @Test fun noRequestIsMade() {
        assertTrue(src.size() > 50)
        assertTrue(src.covers(53.35, -6.26, null))
        assertFalse(src.covers(52.5, 13.4, null))
    }
}
