package app.vela.core.data.google.parse

import java.time.LocalDate
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Made-up day blocks in the reply's shape: `[2]` the date, `[6]` the sentence, the holiday and 1 confirmed or 2 not. */
class HolidayNoteTest {
    private fun day(flag: Int, text: String = "Labor Day might affect these hours") =
        Json.parseToJsonElement("""["Monday",1,[2026,9,7],[],null,null,["$text","Labor Day",$flag]]""")

    @Test
    fun onlyAnUnconfirmedHolidayWarns() {
        assertEquals("Labor Day might affect these hours", HolidayNote.of(day(2)))
        assertNull(HolidayNote.of(day(1, "Hours confirmed")))
        assertNull(HolidayNote.of(Json.parseToJsonElement("""["Tuesday",2,[2026,9,8],[]]""")))
        assertNull(HolidayNote.of(null))
    }

    @Test
    fun aListWithoutHoursKeepsTheSentenceForThatDayOnly() {
        HolidayNote.of(day(2))
        val holiday = LocalDate.of(2026, 9, 7)
        assertEquals("Labor Day might affect these hours", HolidayNote.over(listOf(null, null), holiday))
        assertEquals("Own sentence", HolidayNote.over(listOf(null, "Own sentence"), holiday))
        assertNull(HolidayNote.over(listOf(null), holiday.plusDays(1)))
    }
}
