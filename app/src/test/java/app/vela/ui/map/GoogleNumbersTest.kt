package app.vela.ui.map

import app.vela.core.gtiles.GBadge
import app.vela.core.gtiles.GRoadNumbers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleNumbersTest {
    private fun badge(text: String, ink: Int, iso: String, cls: String = "primary") = GoogleNumbers.badge(GBadge(text, ink, cls, 10f, 0, 0), iso)

    @Test fun `the letter style says the sign where the number does not`() {
        assertEquals("int.b", badge("80", 20195, "US")?.form)
        assertEquals("us.w", badge("50", 20164, "US")?.form)
        assertEquals("round.w", badge("113", 20196, "US")?.form)
        assertEquals("rect.w", badge("E6", 20165, "US")?.form)
        assertEquals("tri.b", badge("20", 19300, "JP")?.form)
        assertEquals("exit", badge("72A", 5938, "US")?.form)
        assertEquals("gate", badge("A3a", GRoadNumbers.STATION_EXIT_INK, "JP")?.form)
    }

    @Test fun `every sign named by a letter style can be drawn, and a plain one takes its color`() {
        for ((ink, iso) in listOf(20120 to "CA", 20288 to "CA", 20140 to "CA", 20174 to "JP", 19543 to "JP")) {
            assertTrue(RoadBadges.known(checkNotNull(badge("1", ink, iso)).form))
        }
        val plain = checkNotNull(badge("A-339", 19287, "ES", "secondary"))
        assertEquals("r", plain.form)
        assertTrue(RoadBadges.known(plain.form))
    }
}
