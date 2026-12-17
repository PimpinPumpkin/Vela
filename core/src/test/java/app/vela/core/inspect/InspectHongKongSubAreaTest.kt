package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/**
 * The district the map writes for a place (Tai Wai) is a named area inside the district the list writes (Sha Tin): sp-foodmoto-1202, seen on a phone,
 * "My Cafe", "Chui Tin Street, Tai Wai, Hong Kong" against the list's "SUN CHUI SHOPPING CENTRE, SUN CHUI ESTATE, 2 CHUI TIN STREET, SHA TIN".
 */
class InspectHongKongSubAreaTest {
    private val src = FehdSuspensionSource(
        { InspectHongKongSubAreaTest::class.java.getResourceAsStream("/app/vela/core/inspect/hk_suspended.html")!!.bufferedReader(Charsets.UTF_8).readText() },
        { LocalDate.parse("2026-12-02") },
    )
    private fun ask(name: String, addr: String) = runBlocking { src.lookup(name, addr, 22.37, 114.18) }

    @Test fun taiWaiIsInsideShaTin() {
        val r = ask("My Cafe", "Chui Tin Street, Tai Wai, Hong Kong")
        assertNotNull(r)
        assertEquals("CLOSED_BY_ORDER", r!!.kind)
        assertEquals(true, FehdSuspensionSource.inSameArea("Chui Tin Street, Tai Wai, Hong Kong", "SHOP 14, SUN CHUI ESTATE, 2 CHUI TIN STREET, SHA TIN, NEW TERRITORIES"))
    }

    @Test fun otherDistrictsStillDisagree() {
        assertNull(ask("My Cafe", "Chui Tin Street, Tsuen Wan, Hong Kong"))
        assertEquals(false, FehdSuspensionSource.inSameArea("Chui Tin Street, Tai Wai, Hong Kong", "G/F, 149 FUK WA STREET, SHAM SHUI PO, KOWLOON"))
    }
}
